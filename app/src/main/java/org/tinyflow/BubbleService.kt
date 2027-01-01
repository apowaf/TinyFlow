// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.app.KeyguardManager
import android.content.*
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.*
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

class BubbleService : AccessibilityService() {
    companion object {
        internal val snoozeUntil = MutableStateFlow(0L)
        fun resumeBubble() { snoozeUntil.value = 0L }
        val connected = MutableStateFlow(false)
        // Keep shortcut launches out until processing and any recovery prompt are done.
        internal var persistentBusy = false
            private set
    }

    private val library by lazy { DictationLibrary.get(this) }
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private var shakeListener: SensorEventListener? = null
    private val wake = Runnable { resumeBubble() }

    private fun snooze() {
        if (session.active || MicService.running.value == null) return
        snoozeUntil.value = SystemClock.elapsedRealtime() + 600_000L
    }

    private fun changeSnooze(until: Long) {
        main.removeCallbacks(wake)
        shakeListener?.let { sensors.unregisterListener(it) }
        shakeListener = null
        if (until == 0L) {
            schedule()
            return
        }
        hide()
        main.postDelayed(wake, (until - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        val detector = ShakeDetector()
        val listener = object : SensorEventListener {
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            override fun onSensorChanged(event: SensorEvent) {
                if (shakeListener !== this) return
                val v = event.values
                if (detector.sample(event.timestamp / 1_000_000, v[0], v[1], v[2])) resumeBubble()
            }
        }
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val shake = sensor != null && sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
        if (shake) shakeListener = listener
        toast(if (shake) "TinyFlow snoozed for 10 minutes. Shake to resume."
            else "TinyFlow snoozed for 10 minutes. Open TinyFlow to resume.")
    }

    private val session = Session()
    private var generation = 0L
    private var cursor = -1
    private var draft: BubbleDraft? = null
    private var typing: DraftPreview? = null
    private var settling = false
    private var interrupted = false
    private val unacknowledged = Runnable { loseDraft() }

    private fun dropDraft() {
        main.removeCallbacks(unacknowledged)
        typing?.stop()
        typing = null
        draft = null
        settling = false
    }

    private fun loseDraft() {
        if (draft == null) return
        interrupted = true
        dropDraft()
        toast("Live editing stopped. Check the draft before continuing.")
    }

    private fun dispatch(action: BubbleDraft.Action) {
        val current = draft ?: return
        if (action == BubbleDraft.Action.Wait) return
        main.removeCallbacks(unacknowledged)
        if (action == BubbleDraft.Action.Idle) {
            if (settling) dropDraft()
            return
        }
        if (current.target != target()) return loseDraft()
        val box = inputMethod?.currentInputConnection ?: return loseDraft()
        main.postDelayed(unacknowledged, 1500)
        when (action) {
            is BubbleDraft.Action.Select -> box.setSelection(action.start, action.end)
            is BubbleDraft.Action.Write -> box.commitText(action.value, 1, null)
            else -> loseDraft()
        }
    }

    private fun settleDraft(text: String) {
        val current = draft ?: return
        settling = true
        dispatch(current.request(text))
    }
    private var pressedEditor: Target? = null
    private var bubble: FloatingBubble? = null
    private var sounds: InteractionSounds? = null
    private var processing = false
    private var awaitingRecovery = false
    private var partialText: String? = null
    private val choreographer by lazy { Choreographer.getInstance() }
    private var scheduled = false
    private val refresh = Choreographer.FrameCallback {
        scheduled = false
        if (bubble != null) update()
    }
    private var timedOut = false
    private val timeout = Runnable {
        timedOut = true
        finishDictation()
    }
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                library.clearRecent()
                hide()
            } else schedule()
        }
    }

    override fun onCreateInputMethod() = object : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            editorChanged()
            cursor = attribute.initialSelStart.takeIf { it == attribute.initialSelEnd } ?: -1
        }

        override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int,
            newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
            super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
            val composing = candidatesStart >= 0 && candidatesEnd > candidatesStart
            cursor = if (!composing && newSelStart == newSelEnd) newSelStart else -1
            draft?.let { dispatch(it.selection(newSelStart, newSelEnd, composing)) }
        }

        override fun onFinishInput() {
            super.onFinishInput()
            editorChanged()
        }
    }

    private fun editorChanged() {
        dropDraft()
        cursor = -1
        generation++
        bubble?.resetTouch()
        if (session.active) cancelDictation()
        schedule()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (bubble != null) return
        sounds = InteractionSounds(this)
        bubble = FloatingBubble(this, ::beginDictation, ::finishDictation, ::prime, ::discardPrime, ::snooze,
            switchLanguage = { if (MicService.running.value?.switchLanguage() == true) Models.selected(this) else null }) {
            if (session.active) {
                cancelDictation()
                sounds?.play(Cue.CANCEL)
            }
        }
        registerReceiver(screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }, RECEIVER_NOT_EXPORTED)
        connected.value = true
        scope.launch {
            DictationHost.active.collect { active ->
                if (active) {
                    bubble?.resetTouch()
                    hide()
                } else schedule()
            }
        }
        scope.launch { snoozeUntil.collect { changeSnooze(it) } }
        scope.launch {
            val bubbleEvents = serviceInfo.eventTypes
            MicService.running.collect { mic ->
                // No window/focus event delivery while the persistent bubble is off.
                serviceInfo = serviceInfo.apply { eventTypes = if (mic == null) 0 else bubbleEvents }
                if (mic == null) {
                    resumeBubble()
                    hide()
                    bubble?.detach()
                } else {
                    bubble?.prepare()
                    schedule()
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) { schedule() }

    private fun schedule() {
        // Merge focus and window events into one query before the next display frame.
        if (scheduled || bubble == null || MicService.running.value == null) return
        scheduled = true
        choreographer.postFrameCallback(refresh)
    }

    // Inspect window bounds and editor metadata only. Never request node trees or surrounding text.
    private val keyboard = Rect()
    private fun target(): Target? {
        if (DictationHost.active.value) return null
        if (MicService.running.value == null) return null
        val deadline = snoozeUntil.value
        if (deadline != 0L) {
            if (SystemClock.elapsedRealtime() < deadline) return null
            resumeBubble()
        }
        val method = inputMethod ?: return null
        val editor = method.currentInputEditorInfo ?: return null
        if (!method.currentInputStarted || method.currentInputConnection == null ||
            !isEligible(editor.inputType)) return null
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !getSystemService(android.os.PowerManager::class.java).isInteractive) return null
        val visible = windows
        val app = visible.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            ?: return null
        val ime = visible.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            ?: return null
        ime.getBoundsInScreen(keyboard)
        if (keyboard.isEmpty) return null
        return Target(generation, app.id, editor.packageName ?: return null)
    }

    private var openingTop = -1
    private var shown = false
    // Some keyboards report a partially raised window and never send a final bounds event.
    private val settle = Runnable {
        if (shown && target() != null) bubble?.show(keyboard.top)
    }
    private val reveal = Runnable {
        if (target() == null) hide()
        else {
            shown = true
            bubble?.show(keyboard.top)
            main.postDelayed(settle, 220L)
            main.postDelayed(settle, 540L)
        }
    }

    private fun update() {
        val current = target() ?: return hide()
        val wasActive = session.active
        session.refresh(current)
        if (wasActive && !session.active) cancelDictation()
        // Coalesce changing IME bounds while opening, without restarting on unrelated events.
        if (!shown && openingTop != keyboard.top) {
            openingTop = keyboard.top
            main.removeCallbacks(reveal)
            main.postDelayed(reveal, 65L)
        }
    }

    private fun prime() {
        if (session.active || settling) return
        pressedEditor = target() ?: return
        MicService.running.value?.prime()
    }

    private fun discardPrime() {
        pressedEditor = null
        MicService.running.value?.discardPrime()
    }

    private fun beginDictation() {
        if (session.active) return
        if (settling) {
            bubble?.listening(false)
            return discardPrime()
        }
        val mic = MicService.running.value ?: return hide()
        val current = target() ?: return hide()
        if (pressedEditor != null && pressedEditor != current) return discardPrime()
        pressedEditor = null
        session.start(current)
        persistentBusy = true
        timedOut = false
        library.clearRecent()
        bubble?.listening(true)
        interrupted = false
        if (cursor >= 0 && FloatingBubble.preferences(this).getBoolean(LIVE_TYPING, true)) {
            draft = BubbleDraft(current, cursor)
        }
        typing = draft?.let { currentDraft ->
            DraftPreview(main) { words ->
                if (draft === currentDraft && session.active && !processing) dispatch(currentDraft.request(words))
            }
        }
        val caption = bubble?.captionListener()
        val preview = typing?.listener(caption) ?: caption
        sounds?.play(Cue.START)
        main.postDelayed(timeout, 5 * 60_000L)
        mic.dictateRecoverable({ bubble?.level(it) }, { text ->
            if (awaitingRecovery && text.isNotBlank()) {
                partialText = text
                bubble?.recovery("Keep partial text?", "Insert partial transcript")
            } else insert(text)
        }, ::cancelDictation, preview) {
            typing?.stop()
            draft?.let { dispatch(it.request("")) }
            main.removeCallbacks(timeout)
            timedOut = false
            processing = true
            awaitingRecovery = true
            bubble?.processing()
        }
    }

    private fun finishDictation() {
        partialText?.let { return insert(it) }
        if (processing || !session.active) return
        typing?.stop()
        main.removeCallbacks(timeout)
        processing = true
        bubble?.processing()
        val mic = MicService.running.value ?: return cancelDictation()
        mic.finish()
        if (!timedOut) sounds?.play(Cue.ACCEPT)
    }

    private fun insert(text: String) {
        if (!processing) return
        val valid = session.confirm(target())
        val live = draft != null || interrupted
        if (valid) settleDraft(if (timedOut || text.isBlank()) "" else text)
        else dropDraft()
        cancelDictation()
        when {
            !valid -> toast("Editor changed. Nothing inserted.")
            text.isBlank() -> toast("No speech detected. Try again.")
            else -> {
                val remember = inputMethod?.currentInputEditorInfo?.let { allowsHistory(it.imeOptions) } == true
                if (remember) library.rememberText(text, confirmed = !timedOut)
                if (timedOut) {
                    toast(if (remember) "Five-minute limit reached. Copy your text from TinyFlow within two minutes."
                        else "Five-minute limit reached. Private text discarded.")
                    return
                }
                if (live) {
                    if (interrupted && remember) toast("Editor changed. Copy the full transcript from TinyFlow.")
                    return
                }
                val connection = inputMethod?.currentInputConnection
                if (connection == null) toast(if (remember) "Copy the transcript from TinyFlow." else "Editor unavailable.")
                else connection.commitText(text, 1, null)
            }
        }
    }

    private fun cancelDictation(message: String? = null) {
        main.removeCallbacks(timeout)
        typing?.stop()
        if (!settling) settleDraft("")
        session.cancel()
        persistentBusy = false
        awaitingRecovery = false
        partialText = null
        processing = false
        MicService.running.value?.cancel()
        bubble?.listening(false)
        message?.let(::toast)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun hide() {
        main.removeCallbacks(reveal)
        main.removeCallbacks(settle)
        openingTop = -1
        shown = false
        bubble?.hide()
        if (session.active) cancelDictation()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hide()
        bubble?.resetBounds()
        schedule()
    }

    override fun onInterrupt() = hide()

    private fun disconnect() {
        if (bubble == null) return
        connected.value = false
        resumeBubble()
        changeSnooze(0L)
        library.clearRecent()
        hide()
        if (scheduled) choreographer.removeFrameCallback(refresh)
        scheduled = false
        bubble?.detach()
        bubble = null
        sounds?.close()
        sounds = null
        unregisterReceiver(screen)
        main.removeCallbacksAndMessages(null)
        scope.coroutineContext.cancelChildren()
        stopService(Intent(this, MicService::class.java))
    }

    override fun onUnbind(intent: Intent): Boolean {
        disconnect()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        disconnect()
        scope.cancel()
        super.onDestroy()
    }
}
