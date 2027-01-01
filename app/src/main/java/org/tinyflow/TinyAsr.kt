// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import org.json.JSONArray
import java.io.Closeable

internal object TinyAsr {
    init { System.loadLibrary("tinyflow") }
    external fun load(asr: String, vad: String, para: String, threads: Int): Long
    external fun detector(weights: ByteArray, vad: ByteArray, threads: Int): Long
    external fun detect(handle: Long, pcm: ShortArray, candidates: String, score: FloatArray): String?
    external fun freeDetector(handle: Long)
    external fun start(model: Long, language: String): Long
    external fun push(session: Long, pcm: ShortArray, count: Int): ByteArray
    external fun finish(session: Long): ByteArray
    external fun end(session: Long)
    external fun unload(model: Long)
}

/** Keep the final transcript separate from the reversible draft. */
internal class Transcript(private val captions: Boolean = true) {
    private val text = StringBuilder()
    private var partialText = ""
    private var partialJoin = false

    fun accept(json: String) {
        val events = JSONArray(json)
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            when (event.getString("type")) {
                "commit" -> {
                    appendWords(text, event.optJSONArray("words") ?: JSONArray())
                    clearPartial()
                }
                "replace" -> {
                    text.clear() // TinyPar reflows the entire utterance on finish.
                    appendWords(text, event.optJSONArray("words") ?: JSONArray())
                    clearPartial()
                }
                "partial" -> if (captions) {
                    val open = event.optJSONArray("open") ?: JSONArray()
                    val tail = event.optJSONArray("tail") ?: JSONArray()
                    val preview = StringBuilder()
                    val openJoin = appendWords(preview, open)
                    val tailJoin = appendWords(preview, tail)
                    partialJoin = openJoin ?: tailJoin ?: false
                    partialText = preview.toString()
                }
                else -> continue
            }
        }
    }

    private fun clearPartial() {
        partialText = ""
        partialJoin = false
    }

    /** Appends words honoring TinyASR's join flag; returns the join flag of the first non-empty word. */
    private fun appendWords(sb: StringBuilder, words: JSONArray): Boolean? {
        var firstJoin: Boolean? = null
        for (j in 0 until words.length()) {
            val word = words.getJSONObject(j)
            val part = word.getString("text")
            if (part.isEmpty()) continue
            val join = word.optBoolean("join", false)
            if (firstJoin == null) firstJoin = join
            if (sb.isNotEmpty() && !join &&
                !sb.last().isWhitespace() && !part.first().isWhitespace()) sb.append(' ')
            sb.append(part)
        }
        return firstJoin
    }

    /** Text shown while listening: finalized words plus the current in-progress guess. */
    fun preview(): String {
        val committed = text.toString()
        if (partialText.isEmpty()) return committed
        if (committed.isEmpty()) return partialText
        val needsSpace = !partialJoin && !committed.last().isWhitespace() && !partialText.first().isWhitespace()
        return committed + (if (needsSpace) " " else "") + partialText
    }

    /** Number of committed UTF-16 characters in [preview]; used to color the live caption. */
    fun committedLength(): Int = text.length

    override fun toString() = text.toString().trim()
}

internal data class AudioFrame(val language: Language, val pcm: ShortArray?)

private const val RATE = 16_000
private const val ROTATE_AFTER_SAMPLES = 60L * RATE
private const val PAUSE_SAMPLES = 900 * RATE / 1000

private fun ShortArray.isQuiet(): Boolean {
    var power = 0L
    for (sample in this) {
        val value = sample.toInt()
        if (value !in -650..650) return false
        power += value * value
    }
    return power <= size.toLong() * 200 * 200
}

/**
 * End native full-context sessions on language changes or sustained quiet after the soft
 * sample budget. Never force a pause boundary in continuous speech or end microphone capture.
 */
internal fun transcribeSegments(
    take: () -> AudioFrame,
    cancelled: () -> Boolean,
    decode: (Language, () -> ShortArray?) -> String
): String {
    val text = StringBuilder()
    var pending: AudioFrame? = null
    fun peek() = pending ?: take().also { pending = it }

    while (!cancelled()) {
        val first = peek()
        if (cancelled() || first.pcm == null) break
        val language = first.language
        var samples = 0L
        var quietSamples = 0
        val part = decode(language) next@{
            if (cancelled() || quietSamples >= PAUSE_SAMPLES) return@next null
            val frame = peek()
            if (cancelled() || frame.language != language) return@next null
            val pcm = frame.pcm ?: return@next null
            pending = null
            samples += pcm.size
            if (samples >= ROTATE_AFTER_SAMPLES) {
                quietSamples = if (pcm.isQuiet()) quietSamples + pcm.size else 0
            }
            pcm
        }
        if (part.isNotBlank()) {
            if (text.isNotEmpty()) text.append(' ')
            text.append(part)
        }
    }
    return if (cancelled()) "" else text.toString()
}

/** The owning service serializes all calls, including cleanup, on one decoder thread. */
internal class Decoder(private val pack: Pack) : Closeable {
    private var model = run {
        Models.verifyInstalled(pack)
        TinyAsr.load(pack.asr.path, pack.vad.path, pack.para.path, inferenceThreads)
    }

    fun transcribe(next: () -> ShortArray?, cancelled: () -> Boolean,
                   onPartial: ((String, Int) -> Unit)? = null): String {
        check(model != 0L)
        val session = TinyAsr.start(model, pack.language.code)
        try {
            val transcript = Transcript(captions = onPartial != null)
            var shown = ""
            var shownCommitted = 0
            // The editor schedules word-by-word display. Keep each distinct hypothesis
            // so recognition bursts (including language detection) still establish stability.
            while (!cancelled()) {
                val chunk = next() ?: break
                val events = TinyAsr.push(session, chunk, chunk.size)
                if (events.size > 2) {
                    transcript.accept(events.decodeToString())
                    if (onPartial == null || cancelled()) continue
                    val committed = transcript.committedLength()
                    val preview = transcript.preview()
                    if (committed == shownCommitted && preview == shown) continue
                    shown = preview
                    shownCommitted = committed
                    onPartial(preview, committed)
                }
            }
            if (cancelled()) return ""
            transcript.accept(TinyAsr.finish(session).decodeToString())
            return transcript.toString()
        } finally {
            TinyAsr.end(session)
        }
    }

    override fun close() {
        if (model != 0L) TinyAsr.unload(model)
        model = 0
    }
}
