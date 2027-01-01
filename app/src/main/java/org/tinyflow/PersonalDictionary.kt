// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import org.json.JSONArray
import org.json.JSONObject

internal data class Replacement(
    val phrase: String,
    val replacement: String,
    val language: Language? = null,
    val matchCase: Boolean = false
) {
    fun conflicts(other: Replacement) = language == other.language && matchCase == other.matchCase &&
        phrase.equals(other.phrase, ignoreCase = !matchCase)

    fun valid() = phrase.isNotBlank() && replacement.isNotBlank() &&
        phrase.length <= MAX_PHRASE && replacement.length <= MAX_REPLACEMENT &&
        phrase.none { it.isISOControl() } && replacement.none { it.isISOControl() && it != '\n' }

    companion object {
        const val MAX_PHRASE = 200
        const val MAX_REPLACEMENT = 2000
    }
}

internal object PersonalDictionary {
    const val MAX_RULES = 500
    const val MAX_FILE_BYTES = 8_000_000

    fun encode(rules: List<Replacement>): String {
        val entries = JSONArray()
        for (rule in rules) entries.put(JSONObject()
            .put("phrase", rule.phrase)
            .put("replacement", rule.replacement)
            .put("language", rule.language?.code.orEmpty())
            .put("matchCase", rule.matchCase))
        return JSONObject().put("version", 1).put("entries", entries).toString()
    }

    fun decode(json: String): List<Replacement> {
        val root = JSONObject(json)
        require(root.get("version") == 1)
        val array = root.getJSONArray("entries")
        require(array.length() <= MAX_RULES)
        return List(array.length()) { i ->
            val entry = array.getJSONObject(i)
            val code = entry.get("language") as String
            val language = if (code.isEmpty()) null else Language.entries.first { it.code == code }
            Replacement((entry.get("phrase") as String).trim(), (entry.get("replacement") as String).trim(),
                language, entry.get("matchCase") as Boolean).also { require(it.valid()) }
        }
    }

    fun merge(existing: List<Replacement>, incoming: List<Replacement>): List<Replacement> {
        val result = existing.toMutableList()
        for (rule in incoming) if (result.none { it.conflicts(rule) }) result.add(rule)
        require(result.size <= MAX_RULES)
        return result
    }
}

/** One literal pass per finalized segment. Generated text never triggers another rule. */
internal class PhraseMatcher(rules: List<Replacement>) {
    private val byInitial = rules.sortedWith(compareByDescending<Replacement> { it.phrase.length }
        .thenByDescending { it.language != null }.thenByDescending { it.matchCase })
        .groupBy { it.phrase.first().uppercaseChar().lowercaseChar() }

    private fun word(c: Int) = Character.isLetterOrDigit(c) || c == '_'.code ||
        when (Character.getType(c)) {
            Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt() -> true
            else -> false
        }

    fun apply(text: String, language: Language): String {
        if (byInitial.isEmpty()) return text
        val output = StringBuilder()
        var index = 0
        var start = 0
        while (index < text.length) {
            val candidates = byInitial[text[index].uppercaseChar().lowercaseChar()]
            val match = candidates?.firstOrNull { rule ->
                val end = index + rule.phrase.length
                (rule.language == null || rule.language == language) &&
                    text.regionMatches(index, rule.phrase, 0, rule.phrase.length, !rule.matchCase) &&
                    (index == 0 || !word(text.codePointBefore(index)) || !word(text.codePointAt(index))) &&
                    (end == text.length || !word(text.codePointBefore(end)) || !word(text.codePointAt(end)))
            }
            if (match == null) index++ else {
                // A repeated short trigger must not exhaust memory during long dictations.
                if (output.length + index - start + match.replacement.length > 1_000_000) return text
                output.append(text, start, index).append(match.replacement)
                index += match.phrase.length
                start = index
            }
        }
        return if (start == 0) text else output.append(text, start, text.length).toString()
    }
}
