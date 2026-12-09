package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.words.PracticeSuggestion
import io.github.stopcran.kanji.core.words.TypedAnswer
import io.github.stopcran.kanji.core.words.TypedVerdict
import io.github.stopcran.kanji.core.words.WordCard
import io.github.stopcran.kanji.core.words.WordDirection
import io.github.stopcran.kanji.core.words.WordQueues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TypedAnswerTest {
    private fun card(
        word: String,
        reading: String,
        title: String,
        type: String? = "wago",
        alternatives: List<String> = emptyList(),
    ) = WordCard(word, reading, title, type, emptyList(), typingAlternatives = alternatives)

    private val joke = card("冗談", "じょうだん", "joke; jest")
    private val look = card("見る", "みる", "to see")
    private val watch = card("観る", "みる", "to see")
    private val kana = card("ありがとう", "ありがとう", "thanks")
    private val other = card("談話", "だんわ", "conversation")
    private val all = listOf(joke, look, watch, kana, other)

    private fun verdict(input: String, target: WordCard) = TypedAnswer.grade(input, target, all).verdict

    @Test
    fun exactWrittenFormIsExactIgnoringSpacesAndWidth() {
        assertEquals(TypedVerdict.Exact, verdict("冗談", joke))
        assertEquals(TypedVerdict.Exact, verdict("  冗 談 ", joke))
        assertEquals(TypedVerdict.Exact, verdict("ありがとう", kana))
    }

    @Test
    fun kanaWordAcceptsKatakanaSpelling() {
        assertEquals(TypedVerdict.Exact, verdict("アリガトウ", kana))
    }

    @Test
    fun readingInKanaForKanjiWordIsKanaOnly() {
        assertEquals(TypedVerdict.KanaOnly, verdict("じょうだん", joke))
        assertEquals(TypedVerdict.KanaOnly, verdict("ジョウダン", joke))
        assertTrue(TypedAnswer.grade("じょうだん", joke, all).ok)
    }

    @Test
    fun synonymWithSameTitleAndTypeIsExactButReadingStaysKanaOnly() {
        assertEquals(TypedVerdict.Exact, verdict("観る", look))
        assertEquals(TypedVerdict.KanaOnly, verdict("みる", look))
        assertEquals(watch, TypedAnswer.grade("観る", look, all).matched)
    }

    @Test
    fun explicitAlternativeIsExactOnlyForItsOwningPromptAndDoesNotImplyTransitivity() {
        val target = card("ちょっと", "ちょっと", "a little; somewhat", alternatives = listOf("少し"))
        val alternative = card("少し", "すこし", "a little; a bit", alternatives = listOf("少々"))
        val transitiveOnly = card("少々", "しょうしょう", "a little")
        val cards = listOf(target, alternative, transitiveOnly)

        val accepted = TypedAnswer.grade("少し", target, cards)
        assertEquals(TypedVerdict.Alternative, accepted.verdict)
        assertEquals(alternative, accepted.matched)
        assertTrue(accepted.ok)
        assertEquals(TypedVerdict.Wrong, TypedAnswer.grade("ちょっと", alternative, cards).verdict)
        assertEquals(TypedVerdict.Wrong, TypedAnswer.grade("少々", target, cards).verdict)
        val reciprocal = alternative.copy(typingAlternatives = listOf("ちょっと", "少々"))
        assertEquals(TypedVerdict.Alternative, TypedAnswer.grade("ちょっと", reciprocal, cards).verdict)
    }

    @Test
    fun anAlternativeReadingAloneRemainsKanaOnly() {
        val target = card("ちょっと", "ちょっと", "a little; somewhat", alternatives = listOf("少し"))
        val alternative = card("少し", "すこし", "a little; a bit")
        val cards = listOf(target, alternative)
        val partial = TypedAnswer.grade("スコシ", target, cards)
        assertEquals(TypedVerdict.KanaOnly, partial.verdict)
        assertEquals(alternative, partial.matched)
        assertEquals(TypedVerdict.Wrong, TypedAnswer.grade("すこし", target.copy(typingAlternatives = emptyList()), cards).verdict)
    }

    @Test
    fun aboveLevelKanaAcceptanceUpgradesOnlyTheAskedWordsOwnReading() {
        fun grade(input: String, target: WordCard, cards: List<WordCard> = all) =
            TypedAnswer.grade(input, target, cards, kanaAccepted = true)
        for (input in listOf("じょうだん", "ジョウダン")) {
            val accepted = grade(input, joke)
            assertEquals(TypedVerdict.KanaAccepted, accepted.verdict)
            assertEquals(joke, accepted.matched)
            assertTrue(accepted.ok)
        }
        assertEquals(TypedVerdict.Exact, grade("冗談", joke).verdict)
        assertEquals(TypedVerdict.Exact, grade("観る", look).verdict)
        assertEquals(TypedVerdict.Wrong, grade("だんわ", joke).verdict)

        val target = card("一寸", "ちょっと", "a little; somewhat", alternatives = listOf("少し"))
        val alternative = card("少し", "すこし", "a little; a bit")
        val cards = listOf(target, alternative)
        assertEquals(TypedVerdict.Alternative, grade("少し", target, cards).verdict)
        val partial = grade("すこし", target, cards)
        assertEquals(TypedVerdict.KanaOnly, partial.verdict)
        assertEquals(alternative, partial.matched)
    }

    @Test
    fun partialCreditForADistinctReadingDoesNotRequireAKanjiSpelling() {
        val shirt = card("Tシャツ", "ティーシャツ", "T-shirt")
        val target = card("ティー", "ティー", "tee", alternatives = listOf(shirt.word))
        assertEquals(TypedVerdict.KanaOnly, TypedAnswer.grade("ティーシャツ", target, listOf(target, shirt)).verdict)
    }

    @Test
    fun differentWordIsWrongAndNamed() {
        val r = TypedAnswer.grade("談話", joke, all)
        assertEquals(TypedVerdict.Wrong, r.verdict)
        assertEquals(other, r.matched)
        assertFalse(r.ok)
        assertEquals(TypedVerdict.Wrong, verdict("", joke))
        assertEquals(TypedVerdict.Wrong, verdict("xyz", joke))
    }

    @Test
    fun suggestsBetterStockedDirectionOnlyWhenCurrentIsShort() {
        val ty = WordDirection.Type
        val jp = WordDirection.JpToEn
        assertEquals(null, PracticeSuggestion.alternative(ty, mapOf(ty to 6, jp to 10)))
        assertEquals(jp, PracticeSuggestion.alternative(ty, mapOf(ty to 1, jp to 10, WordDirection.EnToJp to 6)))
        assertEquals(null, PracticeSuggestion.alternative(ty, mapOf(ty to 1, jp to 4)))
        assertEquals(null, PracticeSuggestion.alternative(ty, emptyMap()))
    }

    @Test
    fun typingIsGatedByEnglishToJapaneseNotByForward() {
        val now = Instant.parse("2025-03-01T00:00:00Z")
        val known = SrsState(CardPhase.Review, 5.0, 5.0, now, now.minusSeconds(86_400), 3, 0)
        assertEquals(WordDirection.EnToJp, WordDirection.Type.gate)
        val locked = WordQueues.build(WordDirection.Type, listOf("a"), emptyMap(), mapOf("a" to SrsState()), now, 10, noise = 0.0)
        assertTrue(locked.isEmpty())
        val open = WordQueues.build(WordDirection.Type, listOf("a"), emptyMap(), mapOf("a" to known), now, 10, noise = 0.0)
        assertEquals(listOf("a"), open.map { it.kanji })
    }
}
