// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.content.Context
import java.io.Closeable
import java.io.File
import java.io.IOException

internal const val AUTO_LANGUAGE = "detectLanguage"
internal const val CLEAN_SPEECH = "cleanSpeech"
internal const val LIVE_TYPING = "liveTyping"

internal fun threadCount(cores: Int, speeds: List<Int>): Int {
    val peak = speeds.maxOrNull() ?: 0
    val fast = if (peak > 0) speeds.count { it >= peak * .70 } else minOf(2, cores)
    return fast.coerceIn(1, cores.coerceIn(1, 4))
}

// Called on the inference thread. Android may restrict access to CPU frequencies.
internal val inferenceThreads by lazy {
    val cores = Runtime.getRuntime().availableProcessors()
    threadCount(cores, (0 until cores).mapNotNull {
        try {
            File("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq").readText().trim().toIntOrNull()
        } catch (_: IOException) { null } catch (_: SecurityException) { null }
    })
}

/** The model assigns probability to unlisted languages too. Require corroboration
 * across both window sizes before acting on a modest score. */
internal class LanguageEvidence {
    private var previous: Language? = null
    private var current: Language? = null

    fun accept(language: Language?, score: Float, samples: Int): Language? {
        if (samples <= 32_000) {
            previous = current
            current = language?.takeIf { samples >= 16_000 && score >= .5f }
        }
        if (score >= (if (samples < 24_000) .95f else .90f)) return language
        return language?.takeIf {
            samples > 32_000 && score >= .4f && (it == current || it == previous)
        }
    }
}

/** Only explicitly chosen, installed packs are candidates. Never download on the audio path. */
internal class LanguageDetector private constructor(
    private val handle: Long, private val options: List<Language>
) : Closeable {
    private val codes = options.joinToString(",") { it.code }
    private val evidence = LanguageEvidence()
    fun detect(pcm: ShortArray): Language? {
        val score = FloatArray(1)
        val code = TinyAsr.detect(handle, pcm, codes, score)
        return evidence.accept(options.find { it.code == code }, score[0], pcm.size)
    }
    override fun close() = TinyAsr.freeDetector(handle)

    companion object {
        fun open(context: Context, initial: Language): LanguageDetector? {
            if (!FloatingBubble.preferences(context).getBoolean(AUTO_LANGUAGE, false)) return null
            val options = (listOf(initial) + Models.choices(context)).distinctBy { it.shortCode }
                .filter { Models.pack(context, it).ready }
            if (options.size < 2) return null
            val pack = Models.pack(context, initial)
            val handle = try {
                TinyAsr.detector(Models.detectorBytes(pack), pack.vad.readBytes(), inferenceThreads)
            } catch (_: IOException) { 0L }
            if (handle == 0L) {
                Models.detectorError.value = true
                return null
            }
            return LanguageDetector(handle, options)
        }
    }
}

/** Buffer only in automatic mode. A manual change takes priority for the rest of this recording.
 * Label the entire window retrospectively, so its first syllables go to the selected recognizer. */
internal class LanguageRouter(
    private val take: () -> AudioFrame,
    private val cancelled: () -> Boolean,
    private val initial: Language,
    private val detect: (ShortArray) -> Language?
) {
    private val ready = ArrayDeque<AudioFrame>()
    private var active = initial
    private var manual = false
    private var previous = ShortArray(0)
    private var uncertainStart: List<AudioFrame>? = null
    var restarting = false
        private set

    fun resumed() { restarting = false }

    fun next(): AudioFrame {
        if (ready.isNotEmpty()) return ready.removeFirst()
        if (manual) return take()
        val samples = ShortArray(32_000)
        var used = 0
        var boundary: AudioFrame? = null
        val group = ArrayList<AudioFrame>()
        while (used <= samples.size - 640 && !cancelled()) {
            val frame = take()
            if (frame.pcm == null || frame.language != initial) {
                boundary = frame
                manual = true
                break
            }
            frame.pcm.copyInto(samples, used)
            used += frame.pcm.size
            group.add(frame)
        }
        if (cancelled()) return AudioFrame(active, null)
        if (used > 0) {
            val window = samples.copyOf(used)
            val guess = detect(window)
            // An uncertain opening is transcribed provisionally. If the next window
            // resolves the language, replay the opening once in the new session.
            val opening = uncertainStart
            val combined = if (previous.isNotEmpty() && (opening != null || guess == null || used < 16_000))
                detect(previous + window) else null
            val chosen = combined ?: guess
            if (opening != null && combined != null && combined != active) {
                restarting = true
                for (frame in opening) ready.addLast(frame.copy(language = combined))
            }
            uncertainStart = if (previous.isEmpty() && guess == null && !manual) group else null
            if (chosen != null) active = chosen
            previous = window
            for (frame in group) ready.addLast(frame.copy(language = active))
        }
        boundary?.let { ready.addLast(it) }
        return ready.removeFirst()
    }
}
