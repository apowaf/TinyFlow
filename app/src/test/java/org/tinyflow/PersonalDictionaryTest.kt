// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import org.junit.Assert.*
import org.junit.Test

class PersonalDictionaryTest {
    private val brand = Replacement("tiny flow", "TinyFlow")

    @Test fun preservesPunctuationAndIgnoresSubstrings() {
        val matcher = PhraseMatcher(listOf(brand, Replacement("cat", "pet")))
        assertEquals("TinyFlow. TinyFlow! catapult _cat cat9 (pet)",
            matcher.apply("Tiny flow. TINY FLOW! catapult _cat cat9 (cat)", Language.EN))
    }

    @Test fun longestWinsAndReplacementIsLiteral() {
        val matcher = PhraseMatcher(listOf(Replacement("tiny", "little"), brand,
            Replacement("TinyFlow", "wrong"), Replacement("cost", "$5\\day")))
        assertEquals("TinyFlow fee: $5\\day",
            matcher.apply("tiny flow fee: cost", Language.EN))
    }

    @Test fun languageAndExactCaseOverrideGeneralRules() {
        val matcher = PhraseMatcher(listOf(Replacement("us", "general"),
            Replacement("us", "English", Language.EN), Replacement("US", "USA", Language.EN, true)))
        assertEquals("USA English", matcher.apply("US us", Language.EN))
        assertEquals("general general", matcher.apply("US us", Language.BN))
    }

    @Test fun accentsAndCombiningMarksRemainPartOfWords() {
        val matcher = PhraseMatcher(listOf(Replacement("ক", "X"), Replacement("প্রিয়", "💚")))
        assertEquals("কা X 💚!", matcher.apply("কা ক প্রিয়!", Language.BN))
    }

    @Test fun eachSegmentUsesItsOwnLanguage() {
        val matcher = PhraseMatcher(listOf(brand, Replacement("tiny flow", "বাংলা", Language.BN)))
        val frames = listOf(AudioFrame(Language.EN, shortArrayOf(1)),
            AudioFrame(Language.BN, shortArrayOf(2)), AudioFrame(Language.BN, null)).iterator()
        val result = transcribeSegments(frames::next, { false }) { lang, next ->
            assertNotNull(next())
            assertNull(next())
            matcher.apply("tiny flow", lang)
        }
        assertEquals("TinyFlow বাংলা", result)
    }

    @Test fun disabledOrEmptyDictionaryLeavesTextIntact() {
        assertEquals("tiny flow", PhraseMatcher(emptyList()).apply("tiny flow", Language.EN))
    }

    @Test fun exportRoundTripPreservesLanguageCaseAndSpecialCharacters() {
        val rules = listOf(brand, Replacement("name", "A & B\n\"家\"", Language.BN, true))
        assertEquals(rules, PersonalDictionary.decode(PersonalDictionary.encode(rules)))
    }

    @Test fun mergingNeverOverwritesAnExistingEntry() {
        val incoming = listOf(Replacement("Tiny Flow", "changed"), brand.copy(language = Language.EN),
            brand.copy(matchCase = true), brand)
        assertEquals(listOf(brand, incoming[1], incoming[2]), PersonalDictionary.merge(listOf(brand), incoming))
    }

    @Test fun importRejectsInvalidOrOversizedDictionaries() {
        for (bad in listOf(brand.copy(phrase = ""), brand.copy(replacement = "  "),
                brand.copy(phrase = "x".repeat(201)), brand.copy(phrase = "a\nb"))) {
            assertThrows(IllegalArgumentException::class.java) {
                PersonalDictionary.decode(PersonalDictionary.encode(listOf(brand, bad)))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            PersonalDictionary.merge(listOf(brand), List(500) { Replacement("item $it", "word") })
        }
        val json = PersonalDictionary.encode(listOf(brand.copy(language = Language.EN)))
        assertThrows(NoSuchElementException::class.java) {
            PersonalDictionary.decode(json.replace("\"en\"", "\"unknown\""))
        }
    }
}
