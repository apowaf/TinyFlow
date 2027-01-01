// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import kotlin.math.sqrt

interface DictationController {
    fun prime() {}
    fun discardPrime() {}
    fun switchLanguage(): Boolean = false
    fun dictate(level: (Float) -> Unit, result: (String) -> Unit, error: (String) -> Unit)
    fun dictateRecoverable(
        level: (Float) -> Unit, result: (String) -> Unit, error: (String) -> Unit,
        partial: ((String, Int) -> Unit)?, overloaded: () -> Unit
    ) = dictate(level, result, error)
    fun finish()
    fun cancel()
}

/** One dictation at a time across the bubble, voice IME and dictate panel. */
internal class DictationGate {
    private var holder: Any? = null

    @Synchronized fun tryAcquire(owner: Any): Boolean {
        if (holder != null) return false
        holder = owner
        return true
    }

    @Synchronized fun release(owner: Any) {
        if (holder === owner) holder = null
    }

    @get:Synchronized val isHeld get() = holder != null

    companion object { val shared = DictationGate() }
}

/** Hide the persistent bubble while a shortcut owns the controls. */
internal object DictationHost {
    val active = MutableStateFlow(false)

    // All launch decisions run on the main thread, before hiding another host.
    fun busy() = active.value || DictationGate.shared.isHeld || BubbleService.persistentBusy
}

/** One producer per touch. The final queue slot is reserved for EOF, even on overload. */
internal class Capture(
    @Volatile var language: Language,
    private val gate: DictationGate,
    frameCapacity: Int = 250 // Ten seconds of 40 ms TinyASR frames.
) {
    private val frames = ArrayBlockingQueue<AudioFrame>(frameCapacity + 1)
    @Volatile var stopRequested = false
        private set
    @Volatile var cancelled = false
        private set
    @Volatile var overloaded = false
        private set
    @Volatile var failure: String? = null

    fun reserve() = gate.tryAcquire(this)
    fun stop() { stopRequested = true }
    fun cancel() {
        cancelled = true
        stop()
    }

    fun add(frame: AudioFrame): Boolean {
        frames.add(frame)
        if (frames.remainingCapacity() > 1) return true
        overloaded = true
        stop()
        return false
    }

    fun take(): AudioFrame = frames.take()

    /** Called by the producer exactly once, and only after releasing the recorder. */
    fun recorderReleased() {
        gate.release(this)
        frames.add(AudioFrame(language, null))
    }
}

/**
 * Capture + TinyASR inference, independent of any particular host surface.
 * The bubble drives this through [MicService]; the voice IME and dictate
 * panel each own an instance. [onListeningChanged] lets the bubble's
 * foreground service refresh its notification.
 */
internal class DictationEngine(
    context: Context,
    private val onListeningChanged: (Boolean) -> Unit = {}
) : DictationController {
    private val appContext = context.applicationContext
    private val capture = Executors.newSingleThreadExecutor()
    private val inference = Executors.newSingleThreadExecutor()
    private var decoder: Decoder? = null
    private var decoderLanguage: Language? = null
    private val main = Handler(Looper.getMainLooper())
    // Host controls and callbacks are main-thread confined. Worker state belongs to Capture.
    private var closed = false
    private var listening = false
    private var pending: Capture? = null
    private var active: Request? = null
    private val expirePrime = Runnable { discardPrime() }

    private class Request(
        val stream: Capture,
        val level: (Float) -> Unit,
        val result: (String) -> Unit,
        val error: (String) -> Unit,
        val overloaded: (() -> Unit)?
    ) {
        var overloadNotified = false
    }

    private fun setListening(value: Boolean) {
        if (listening == value) return
        listening = value
        onListeningChanged(value)
    }

    override fun prime() {
        if (closed || pending != null || active != null) return
        val stream = Capture(Models.selected(appContext), DictationGate.shared)
        if (!stream.reserve()) return
        pending = stream
        main.postDelayed(expirePrime, 1000)
        capture.execute { record(stream) }
    }

    private fun record(stream: Capture) {
        var recorder: AudioRecord? = null
        try {
            if (stream.stopRequested) return
            check(appContext.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            val format = AudioFormat.ENCODING_PCM_16BIT
            val channel = AudioFormat.CHANNEL_IN_MONO
            val minimum = AudioRecord.getMinBufferSize(RATE, channel, format)
            check(minimum > 0)
            val audio = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                channel, format, maxOf(minimum, 16000))
            recorder = audio
            if (stream.stopRequested) return
            audio.startRecording()
            check(audio.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            while (!stream.stopRequested) {
                val language = stream.language
                val frame = ShortArray(RATE / 25)
                val n = audio.read(frame, 0, frame.size)
                if (stream.cancelled || (n <= 0 && stream.stopRequested)) break
                check(n > 0)
                if (!stream.add(AudioFrame(language, if (n == frame.size) frame else frame.copyOf(n)))) {
                    main.post { active?.takeIf { it.stream === stream }?.let(::notifyOverload) }
                    break
                }
                var power = 0.0
                for (i in 0 until n) power += frame[i].toDouble() * frame[i]
                val amplitude = (sqrt(power / n) / 4500).coerceAtMost(1.0).toFloat()
                main.post {
                    if (!stream.stopRequested && active?.stream === stream) active?.level?.invoke(amplitude)
                }
            }
        } catch (_: RuntimeException) {
            stream.failure = MIC_ERROR
        } finally {
            try {
                recorder?.release()
            } catch (_: RuntimeException) {
                stream.failure = MIC_ERROR
            } finally {
                stream.recorderReleased()
            }
        }
    }

    override fun discardPrime() {
        main.removeCallbacks(expirePrime)
        pending?.cancel()
        pending = null
    }

    override fun dictate(level: (Float) -> Unit, result: (String) -> Unit, error: (String) -> Unit) {
        startDictation(level, result, error, null, null)
    }

    /** Notification is not confirmation; hosts must require explicit recovery before insertion. */
    override fun dictateRecoverable(
        level: (Float) -> Unit, result: (String) -> Unit, error: (String) -> Unit,
        partial: ((String, Int) -> Unit)?, overloaded: () -> Unit
    ) = startDictation(level, result, error, partial, overloaded)

    private fun startDictation(
        level: (Float) -> Unit, result: (String) -> Unit, error: (String) -> Unit,
        partial: ((String, Int) -> Unit)?, overloaded: (() -> Unit)?
    ) {
        if (closed) return error("Microphone is unavailable.")
        if (active != null) return error("TinyFlow is already dictating.")
        if (pending == null) prime()
        val stream = pending ?: return error("TinyFlow is already dictating.")
        pending = null
        main.removeCallbacks(expirePrime)
        val request = Request(stream, level, result, error, overloaded)
        active = request
        val dictionary = DictationLibrary.get(appContext).matcher()
        val clean = FloatingBubble.preferences(appContext).getBoolean(CLEAN_SPEECH, true)
        val initial = stream.language
        inference.execute {
            if (stream.cancelled) return@execute
            try {
                val preview: ((String, Int) -> Unit)? = partial?.let { show ->
                    { words, committed ->
                        main.post {
                            if (active === request && !stream.stopRequested) show(words, committed)
                        }
                        Unit
                    }
                }
                var prefix = ""
                val text = LanguageDetector.open(appContext, initial).use { detector ->
                    val router = detector?.let { LanguageRouter(stream::take, { stream.cancelled }, initial, it::detect) }
                    val take = if (router == null) stream::take else router::next
                    transcribeSegments(take, { stream.cancelled }) { language, next ->
                        if (decoderLanguage != language) clearDecoder()
                        val engine = decoder ?: Decoder(Models.pack(appContext, language)).also {
                            decoder = it
                            decoderLanguage = language
                        }
                        fun format(raw: String) = dictionary.apply(
                            if (clean) SpeechText.clean(raw, language) else raw, language)
                        val progress: ((String, Int) -> Unit)? = preview?.let { show ->
                            { raw, count ->
                                val draft = format(raw)
                                // A replacement can span a provisional word boundary.
                                val fixed = format(raw.take(count)).commonPrefixWith(draft).length
                                show(prefix + draft, prefix.length + fixed)
                            }
                        }
                        val raw = engine.transcribe(next, { stream.cancelled || router?.restarting == true }, progress)
                        if (router?.restarting == true) {
                            router.resumed()
                            preview?.invoke("", 0)
                            return@transcribeSegments ""
                        }
                        val result = format(raw)
                        if (result.isNotBlank() && preview != null) {
                            prefix += "$result "
                            val completed = prefix.trimEnd()
                            preview(completed, completed.length)
                        }
                        result
                    }
                }
                main.post { complete(request, text, stream.failure) }
            } catch (_: Exception) {
                inferenceFailed(request, "Could not transcribe. Check your language model in TinyFlow.")
            } catch (_: LinkageError) {
                inferenceFailed(request, "TinyASR could not load on this device.")
            }
        }
        if (stream.overloaded) notifyOverload(request)
        else if (stream.failure == null) setListening(true)
    }

    private fun clearDecoder() {
        val previous = decoder
        decoder = null
        decoderLanguage = null
        previous?.close()
    }

    private fun inferenceFailed(request: Request, message: String) {
        request.stream.stop()
        try {
            clearDecoder()
        } finally {
            main.post { complete(request, "", request.stream.failure ?: message) }
        }
    }

    private fun notifyOverload(request: Request) {
        if (active !== request || request.overloadNotified) return
        request.overloadNotified = true
        setListening(false)
        if (active === request) request.overloaded?.invoke()
    }

    private fun complete(request: Request, text: String, failure: String?) {
        if (active !== request) return
        val overloaded = request.stream.overloaded
        if (overloaded) notifyOverload(request)
        if (active !== request) return
        active = null
        setListening(false)
        when {
            failure != null -> request.error(failure)
            overloaded && request.overloaded == null -> request.error(OVERLOAD_ERROR)
            else -> request.result(text)
        }
    }

    override fun switchLanguage(): Boolean {
        val stream = active?.stream ?: return false
        if (stream.stopRequested) return false
        val next = Models.cycle(appContext, stream.language) ?: return false
        stream.language = next
        onListeningChanged(true)
        return true
    }

    override fun finish() {
        active?.stream?.stop()
        setListening(false)
    }

    override fun cancel() {
        discardPrime()
        active?.stream?.cancel()
        active = null
        setListening(false)
    }

    fun close() {
        if (closed) return
        closed = true
        cancel()
        capture.shutdown()
        inference.execute(::clearDecoder)
        inference.shutdown()
        main.removeCallbacksAndMessages(null)
    }

    companion object {
        private const val RATE = 16000
        private const val MIC_ERROR = "Microphone unavailable. Check access or close other recording apps."
        private const val OVERLOAD_ERROR = "Speech recognition fell behind. Try a shorter recording."
    }
}
