// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

internal fun canCommitVoice(sameEditor: Boolean, locked: Boolean, inputType: Int?): Boolean =
    sameEditor && !locked && inputType != null && isEligible(inputType)

internal data class VoiceField(val app: String, val id: Int, val name: String?) {
    fun matchesRestart(other: VoiceField?, sameConnection: Boolean): Boolean =
        app.isNotBlank() && this == other && (sameConnection || id > 0)
}

private fun EditorInfo.field() = VoiceField(packageName.orEmpty(), fieldId, fieldName)

/** The IME owns the input connection; only the floating controls are visible. */
class VoiceInputMethodService : InputMethodService() {
    private var bubble: ShortcutBubble? = null
    private var generation = 0L
    private var field: VoiceField? = null
    private var connection: InputConnection? = null
    private var composing = ""
    private var anchor = -1
    private var moved = false

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int,
        newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (anchor < 0 || moved || connection !== currentInputConnection) return
        // Some editors combine successive composition notifications.
        val expected = if (composing.isEmpty()) newSelStart == anchor
            else candidatesStart == anchor && candidatesEnd == newSelStart
        if (newSelStart != newSelEnd || !expected) {
            moved = true
            composing = ""
            if (unlocked() && isEligible(currentInputEditorInfo?.inputType ?: 0)) {
                connection?.finishComposingText()
            }
        }
    }

    private fun unlocked() = !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun onEvaluateFullscreenMode() = false

    // A zero-height input view anchors the bubble without reserving keyboard space.
    override fun onCreateInputView(): View = object : View(this) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), 0)
        }
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (bubble != null) {
            val next = currentInputConnection
            // restartInput can replace the connection without moving focus. Anonymous
            // fields need the original connection because they have no stable ID.
            if (restarting && next != null && unlocked() && isEligible(info.inputType) &&
                field?.matchesRestart(info.field(), next === connection) == true) {
                if (composing.isNotEmpty() && next !== connection) moved = true
                connection = next
                return
            }
            switchBack()
            return
        }
        val id = ++generation
        val decor = window.window?.decorView ?: return switchBack()
        decor.post {
            if (generation != id) return@post
            val token = decor.windowToken
            val editor = currentInputConnection
            if (token == null || editor == null || !isEligible(info.inputType) || !unlocked() ||
                checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ||
                !Models.pack(this).ready) {
                switchBack()
                return@post
            }
            field = info.field()
            connection = editor
            moved = false
            anchor = if (info.initialSelStart == info.initialSelEnd &&
                FloatingBubble.preferences(this).getBoolean(LIVE_TYPING, true)) info.initialSelStart else -1
            fun eligible(): Boolean {
                val current = currentInputEditorInfo
                val same = id == generation && connection != null && connection === currentInputConnection &&
                    field == current?.field()
                return canCommitVoice(same, !unlocked(), current?.inputType)
            }
            val update: ((String) -> Unit)? = if (anchor < 0) null else { text ->
                if (anchor >= 0 && !moved && eligible() && text != composing) {
                    if (connection?.setComposingText(text, 1) == true) composing = text
                    else if (composing.isEmpty()) anchor = -1 else moved = true
                }
            }
            val session = ShortcutBubble(this, token, { text, copyInstead ->
                val current = currentInputEditorInfo
                val destination = connection
                val result = deliverVoice(eligible(), copyInstead,
                    insert = {
                        val done = !moved && destination?.commitText(text, 1) == true
                        if (done) composing = ""
                        done
                    },
                    copy = { copySensitiveText(text) })
                if (result == Delivery.DONE && current != null &&
                    allowsHistory(info.imeOptions) && allowsHistory(current.imeOptions)) {
                    DictationLibrary.get(this).rememberText(text)
                }
                if (result == Delivery.DONE && id == generation) switchBack()
                result
            }, ::switchBack, update)
            bubble = session
            session.start()
        }
    }

    private fun stop() {
        generation++
        anchor = -1
        composing = ""
        field = null
        connection = null
        bubble?.close()
        bubble = null
    }

    private fun switchBack() {
        stop()
        if (!switchToPreviousInputMethod()) switchToNextInputMethod(false)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        stop()
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }
}
