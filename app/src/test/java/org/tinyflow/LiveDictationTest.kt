// SPDX-License-Identifier: GPL-3.0-or-later
package org.tinyflow

import org.junit.Assert.*
import org.junit.Test
import org.tinyflow.BubbleDraft.Action.*
import org.tinyflow.Language.*

class LiveDictationTest {
    @Test fun recoveryAndPunctuationPrecedePersonalShortcuts() {
        val segment = SegmentText(EN, true, PhraseMatcher(listOf(
            Replacement("tiny", "premature expansion"),
            Replacement("tiny flow", "TinyFlow"),
            Replacement("TinyFlow", "second pass"),
            Replacement("um", "filler")
        )))
        assertEquals("Tiny" to 4, segment.preview("Um, tiny", 8))
        assertEquals("Tiny flower" to 4, segment.preview("Um, tiny flower", 8))
        assertEquals("Tiny flow?" to 10, segment.preview("Um, tiny flow?", 14))
        assertEquals("TinyFlow?", segment.finish("Um, tiny flow?"))
    }

    @Test fun languageCorrectionUsesOnlyTheFinalLanguagesDictionary() {
        val rules = PhraseMatcher(listOf(
            Replacement("chat", "conversation", EN),
            Replacement("chat", "félin", FR)
        ))
        assertEquals("chat" to 4, SegmentText(EN, false, rules).preview("chat", 4))
        val corrected = SegmentText(FR, false, rules)
        assertEquals("chat!" to 4, corrected.preview("chat!", 4))
        assertEquals("félin!", corrected.finish("chat!"))
    }

    @Test fun dictionaryExpansionReplacesOnlyTheAcknowledgedDraft() {
        val segment = SegmentText(EN, true, PhraseMatcher(listOf(Replacement("tiny flow", "TinyFlow"))))
        val editor = draft()
        val (words, _) = segment.preview("Try tiny flow", 13)
        assertEquals(Write("Try tiny flow"), editor.request(words))
        assertEquals(Wait, editor.request(segment.finish("Try tiny flow?")))
        assertEquals(Select(8, 17), editor.cursor(17))
        assertEquals(Write("TinyFlow?"), editor.selection(8, 17, false))
        assertEquals(Idle, editor.cursor(17))
    }

    private fun draft() = BubbleDraft(Target(1, 7, "editor"), 4)
    private fun BubbleDraft.cursor(at: Int) = selection(at, at, false)

    @Test fun appendsAndRevisesOnlyAfterAcknowledgement() {
        val draft = draft()
        assertEquals(Write("Can we go"), draft.request("Can we go"))
        assertEquals(Wait, draft.request("Can we go now"))
        assertEquals(Write(" now"), draft.cursor(13))
        assertEquals(Idle, draft.cursor(17))
        assertEquals(Select(11, 17), draft.request("Can we leave?"))
        assertEquals(Wait, draft.request("Can we leave now?"))
        assertEquals(Write("leave now?"), draft.selection(11, 17, false))
        assertEquals(Idle, draft.cursor(21))
        assertEquals(Idle, draft.request("Can we leave now?"))
    }

    @Test fun cancellationDuringCorrectionRollsBackOnlyOurRange() {
        val draft = draft()
        draft.request("A word")
        draft.cursor(10)
        assertEquals(Select(6, 10), draft.request("A world"))
        assertEquals(Wait, draft.request(""))
        assertEquals(Write(""), draft.selection(6, 10, false))
        assertEquals(Select(4, 6), draft.cursor(6))
        assertEquals(Write(""), draft.selection(4, 6, false))
        assertEquals(Idle, draft.cursor(4))
    }

    @Test fun interruptionNeverRewritesTheNewSelection() {
        for ((start, end, composing) in listOf(Triple(2, 2, false), Triple(0, 9, false), Triple(9, 9, true))) {
            val draft = draft()
            draft.request("hello")
            assertEquals(Lost, draft.selection(start, end, composing))
            assertEquals(Lost, draft.request(""))
            assertEquals(Lost, draft.request("hello!"))
        }
    }

    @Test fun noHalfSurrogateOrCombiningMarkIsSelected() {
        val draft = draft()
        draft.request("🙂 नमस्ते")
        draft.cursor(4 + "🙂 नमस्ते".length)
        assertEquals(Select(7, 4 + "🙂 नमस्ते".length), draft.request("🙂 नमस्कार"))
    }

    @Test fun twoGuessesOrACommitCanAdvanceText() {
        val stable = StableWords()
        assertEquals("", stable.update("I want t", 0))
        assertEquals("I want", stable.update("I want two", 0))
        assertEquals("I want two", stable.update("I want two tickets", 0))
        assertEquals("I want two tickets?", stable.update("I want two tickets?", 19))
        assertEquals("", stable.update("", 0))
        assertEquals("你好", stable.update("你好世界", 2))
    }

    @Test fun newWordsAppearInOrderAndCorrectionsReplaceTheDraft() {
        val target = "Can we go?"
        assertEquals("Can", nextDraft("", target))
        assertEquals("Can we", nextDraft("Can", target))
        assertEquals(target, nextDraft("Can we", target))
        assertEquals("Can we stay?", nextDraft(target, "Can we stay?"))
        assertEquals("你好世界", nextDraft("你好", "你好世界"))
        assertEquals("", nextDraft(target, ""))
    }

    @Test fun fillersPreserveQuestionsEmphasisAndParagraphs() {
        assertEquals("Can we go?", SpeechText.clean("Um, can we we go, uh?", EN))
        assertEquals("I think so.", SpeechText.clean("I, I think so, um.", EN))
        assertEquals("No, no. Very very good.", SpeechText.clean("No, no. Very very good.", EN))
        assertEquals("Where is it?\n\nIt is here.", SpeechText.clean("Where is it?\n\nIt is here.", EN))
        assertEquals("Where is it?\n\nIt is here.", SpeechText.clean("Where is it?\n\nUm, it is here.", EN))
        assertEquals("Um homem.", SpeechText.clean("Um homem.", PT))
        assertEquals("Er geht um das Haus.", SpeechText.clean("Er geht um das Haus.", DE))
        assertEquals("Je pense.", SpeechText.clean("Euh, je je pense.", FR))
        assertEquals("नमस्ते।", SpeechText.clean("नमस्ते।", HI))
        assertEquals(94, Language.entries.size)
    }

    @Test fun automaticModeReroutesAllFramesAndManualSelectionWins() {
        val frames = List(50) { AudioFrame(EN, ShortArray(640) { 5 }) } +
            AudioFrame(BN, shortArrayOf(3)) + AudioFrame(EN, shortArrayOf(4)) + AudioFrame(EN, null)
        val router = LanguageRouter(frames.iterator()::next, { false }, EN) { HI }
        val output = List(frames.size) { router.next() }
        assertEquals(List(50) { HI } + listOf(BN, EN, EN), output.map { it.language })
        frames.indices.forEach { assertSame(frames[it].pcm, output[it].pcm) }
    }

    @Test fun weakDetectionUsesMoreContextAndRetainsActiveLanguage() {
        val frames = List(100) { AudioFrame(EN, ShortArray(640)) } + AudioFrame(EN, null)
        val windows = mutableListOf<Int>()
        val router = LanguageRouter(frames.iterator()::next, { false }, EN) {
            windows += it.size
            if (windows.size == 1) HI else null
        }
        repeat(100) { assertEquals(HI, router.next().language) }
        assertNull(router.next().pcm)
        assertEquals(listOf(32000, 32000, 64000), windows)
    }

    @Test fun weakLanguageScoresNeedAgreementFromTwoWindowSizes() {
        val evidence = LanguageEvidence()
        assertNull(evidence.accept(EN, .59f, 32_000))
        assertNull(evidence.accept(null, 0f, 32_000))
        assertNull(evidence.accept(HI, .42f, 64_000))
        assertEquals(EN, evidence.accept(EN, .42f, 64_000))
        assertNull(evidence.accept(HI, .91f, 8_000))
        assertEquals(HI, evidence.accept(HI, .91f, 32_000))
    }

    @Test fun threadsFavorFastCoresAndStayBounded() {
        assertEquals(1, threadCount(1, emptyList()))
        assertEquals(2, threadCount(8, emptyList()))
        assertEquals(3, threadCount(6, listOf(150,150,150,240,250,280)))
        assertEquals(4, threadCount(8, List(8) { 250 }))
    }

    @Test fun correctedOpeningReplaysAudioOnceAndDiscardsTheProvisionalText() {
        val frames = List(100) { index -> AudioFrame(EN, ShortArray(640) { index.toShort() }) } + AudioFrame(EN, null)
        val router = LanguageRouter(frames.iterator()::next, { false }, EN) {
            if (it.size == 64_000) HI else null
        }
        val text = transcribeSegments(router::next, { false }) { lang, next ->
            val heard = generateSequence(next).map { it.first().toInt() }.toList()
            if (router.restarting) {
                assertEquals(EN, lang)
                assertEquals((0..49).toList(), heard)
                router.resumed()
                ""
            } else {
                assertEquals(HI, lang)
                assertEquals((0..99).toList(), heard)
                "final"
            }
        }
        assertEquals("final", text)
    }
}
