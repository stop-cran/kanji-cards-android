package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.words.VocabularyFamiliarity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant

class VocabularyFamiliarityTest {
    private val now = Instant.parse("2026-12-02T00:00:00Z")
    private fun review(stability: Double, daysAgo: Long, phase: CardPhase = CardPhase.Review) =
        SrsState(phase, stability, 5.0, now, now - Duration.ofDays(daysAgo), reps = 3)

    @Test
    fun familiarUsesSolidPhaseStabilityAndRetrievabilityAtTheSnapshot() {
        val states = listOf(
            "solid" to review(7.0, 1),
            "short" to review(6.9, 1),
            "learning" to review(30.0, 1, CardPhase.Learning),
            "decayed" to review(7.0, 20),
            "not-requested" to review(30.0, 1),
        )
        val familiar = VocabularyFamiliarity.familiar(states, setOf("solid", "short", "learning", "decayed"), now)
        assertEquals(setOf("solid"), familiar)
        assertEquals(emptySet<String>(), VocabularyFamiliarity.familiar(states, setOf("solid"), now + Duration.ofDays(30)))
    }

    @Test
    fun anySolidStackRowMakesAWordFamiliar() {
        val states = listOf("word" to review(1.0, 1), "word" to review(10.0, 1))
        assertEquals(setOf("word"), VocabularyFamiliarity.familiar(states, setOf("word"), now))
    }

    @Test
    fun visibleKeepsOrderRepeatsAndUnlinkedEntries() {
        val entries = listOf("a" to "known", "b" to null, "c" to "new", "d" to "known", "e" to "new")
        val shown = VocabularyFamiliarity.visible(entries, { it.second }, setOf("known"), showAll = false)
        assertEquals(listOf("b", "c", "e"), shown.map { it.first })
        assertEquals(entries, VocabularyFamiliarity.visible(entries, { it.second }, setOf("known"), showAll = true))
    }
}
