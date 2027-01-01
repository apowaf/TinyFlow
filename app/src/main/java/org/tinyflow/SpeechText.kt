// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import android.os.Handler
import java.text.BreakIterator
import java.util.Locale

/** Only finalized segments may expand a personal shortcut. A draft can still
 * change language, gain punctuation or turn into a longer dictionary phrase. */
internal class SegmentText(
    private val language: Language,
    private val clean: Boolean,
    private val dictionary: PhraseMatcher
) {
    private fun speech(raw: String) = if (clean) SpeechText.clean(raw, language) else raw

    fun preview(raw: String, committed: Int): Pair<String, Int> {
        if (!clean) return raw to committed
        val draft = speech(raw)
        // Cleanup can join a repetition across the committed/provisional boundary.
        val fixed = when (committed) {
            0 -> 0
            raw.length -> draft.length
            else -> speech(raw.take(committed)).commonPrefixWith(draft).length
        }
        return draft to fixed
    }

    fun finish(raw: String) = dictionary.apply(speech(raw), language)
}

/** Conservative, language-specific disfluencies. Unlisted languages and punctuation pass through. */
internal object SpeechText {
    private class Rules(fillers: String, repeats: String = "") {
        val fillers = fillers.split(' ').toSet()
        val repeats = repeats.split(' ').toSet()
    }
    private val rules = mapOf(
        "en" to Rules("um uh umm uhm uhh erm", "the a an of for to my your and but if i we they it in at with was i'm it's"),
        "fr" to Rules("euh euhh heu", "le la les un une et de du des je il elle on que qui dans"),
        "de" to Rules("äh ähm ähh öh öhm", "der die das ein eine und ich wir zu mit von den dem"),
        "es" to Rules("ehm emm", "el la los las un una y de del que en yo a con"),
        "it" to Rules("ehm uhm mmh", "il la le un una e di che a in io per"),
        "pt" to Rules("hmm ahn", "o a os as um uma e de da do que em eu para"),
        "ar" to Rules("امم اممم", "في من على إلى الى أن ان أنا انا هذا هذه مع عن"),
        "ru" to Rules("э ээ эээ эм эмм", "я и в на с по к у он мы это что"),
        "uk" to Rules("е-е ем емм ее", "я і й в на з по до у ми це що"),
        "pl" to Rules("yyy yy eee", "i w na z do to a że ja jest"),
        "cs" to Rules("ehm eee ééé hmm", "a v na s do to že já je"),
        "sk" to Rules("ehm eee ééé hmm", "a v na s do to že ja je"),
        "tr" to Rules("ıı ııı ııh"), "az" to Rules("ıı ııı")
    )
    private val words = Regex("""\S+""")
    private const val stops = ".?!؟…"
    private const val marks = ".,?!،؟…;:"

    fun clean(text: String, language: Language): String {
        val rule = rules[language.code.substringBefore('-')] ?: return text
        val out = StringBuilder()
        var last = ""
        var end = 0
        var capitalize = false
        var paragraph = ""
        for (match in words.findAll(text)) {
            val token = match.value
            val bare = token.trimEnd { it in marks }.lowercase(Locale.ROOT)
            val gap = text.substring(end, match.range.first)
            val separator = if (paragraph.isNotEmpty() && '\n' !in gap) paragraph else gap
            end = match.range.last + 1
            if (bare.isNotEmpty() && bare in rule.fillers) {
                if ('\n' in separator) paragraph = separator
                if (out.isEmpty() || out.last() in stops) capitalize = token.first().isUpperCase() || capitalize
                if (out.isNotEmpty() && out.last() !in stops && token.last() in stops) {
                    if (out.last() in ",،") out.setLength(out.length - 1)
                    out.append(token.last())
                }
                continue
            }
            paragraph = ""
            if (bare.isNotEmpty() && bare == last && bare in rule.repeats &&
                '\n' !in separator && out.last() !in stops) {
                while (out.isNotEmpty() && out.last() in marks) out.setLength(out.length - 1)
                out.append(token.takeLastWhile { it in marks })
                continue
            }
            if (out.isNotEmpty()) out.append(separator)
            out.append(if (capitalize) token.replaceFirstChar { it.titlecase(Locale.ROOT) } else token)
            last = bare
            capitalize = false
        }
        return out.toString()
    }
}

/** A guess may enter the draft once two successive hypotheses agree through a word boundary. */
internal class StableWords {
    private var previous = ""
    fun update(text: String, committed: Int): String {
        val old = previous
        previous = text
        val same = old.commonPrefixWith(text).length
        val end = when {
            same == 0 -> 0
            old == text || (same == text.length && old.getOrNull(same)?.isWhitespace() == true) -> same
            else -> {
                val iterator = BreakIterator.getWordInstance(Locale.ROOT)
                iterator.setText(text)
                if (same < text.length && iterator.isBoundary(same)) same
                else iterator.preceding(same).coerceAtLeast(0)
            }
        }
        return text.take(maxOf(end, committed)).trimEnd()
    }
}

/** Spread a burst of new words across display ticks. Revisions replace the suffix immediately. */
internal fun nextDraft(shown: String, latest: String): String {
    if (!latest.startsWith(shown)) return latest
    val next = latest.indexOf(' ', shown.length + 1)
    return if (next < 0) latest else latest.substring(0, next)
}

internal class DraftPreview(private val main: Handler, private val write: (String) -> Unit) : Runnable {
    private val stable = StableWords()
    private var shown = ""
    private var latest = ""
    private var stopped = false
    private var scheduled = false

    fun listener(caption: ((String, Int) -> Unit)?): (String, Int) -> Unit = { text, count ->
        if (!stopped) {
            caption?.invoke(text, count)
            latest = stable.update(text, count)
            if (!scheduled && shown != latest) run()
        }
    }

    override fun run() {
        scheduled = false
        if (stopped || latest == shown) return
        shown = nextDraft(shown, latest)
        write(shown)
        if (!stopped) scheduled = main.postDelayed(this, 70)
    }

    fun stop() {
        stopped = true
        main.removeCallbacks(this)
    }
}
