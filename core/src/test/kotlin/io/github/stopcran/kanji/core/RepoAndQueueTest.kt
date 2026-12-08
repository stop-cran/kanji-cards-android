package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.RepoSource
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.QueueBuilder
import io.github.stopcran.kanji.core.srs.SrsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import kotlin.random.Random

class RepoAndQueueTest {
    private val affinityNow = Instant.parse("2026-01-10T00:00:00Z")

    @Test fun absentOrUniformWeightsKeepLegacyShuffleAndRandomDraws() {
        val ids = (1..20).map { "new-$it" }
        repeat(30) { seed ->
            val expectedRandom = Random(seed)
            val expected = ids.shuffled(expectedRandom).take(4)
            val expectedNext = expectedRandom.nextInt()
            for (weight in listOf<((String) -> Double)?>(null, { 1.0 }, { 5.0 })) {
                val random = Random(seed)
                val actual = QueueBuilder.plan(ids, emptyMap(), affinityNow, 4, rnd = random, freshWeight = weight)
                assertEquals(expected, actual.queue.map { it.kanji })
                assertEquals(expectedNext, random.nextInt())
            }
        }
    }

    @Test fun weightedFreshOrderKeepsBudgetPrefixesEligibilityDueOrderAndHolds() {
        val ids = (1..20).map { "new-$it" }
        val due = SrsState(CardPhase.Review, 3.0, 5.0, affinityNow.minusSeconds(100), affinityNow.minusSeconds(1000), 2)
        val states = mapOf("due-a" to due, "due-b" to due.copy(due = affinityNow.minusSeconds(900)))
        val eligible = ids.drop(2).toSet()
        val weight = { id: String -> if (id.endsWith("0")) 5.0 else 1.0 }
        repeat(30) { seed ->
            fun plan(budget: Int, weighted: Boolean = true, hold: Boolean = false) = QueueBuilder.plan(
                ids + states.keys, states, affinityNow, budget, rnd = Random(seed), newEligible = eligible,
                hold = if (hold) { item -> item.kanji.endsWith("0") } else null,
                freshWeight = if (weighted) weight else null,
            )
            val all = plan(30).queue
            assertEquals(eligible, all.filter { it.isNew }.map { it.kanji }.toSet())
            assertEquals(all.size, all.map { it.kanji }.distinct().size)
            assertEquals(plan(30, false).queue.filterNot { it.isNew }, all.filterNot { it.isNew })
            assertEquals(all.filter { it.isNew }.take(3), plan(3).queue.filter { it.isNew })
            assertTrue(plan(0).queue.none { it.isNew })
            val held = plan(30, hold = true)
            assertEquals(setOf("new-10", "new-20"), held.heldNew.map { it.kanji }.toSet())
            assertEquals(held.heldNew, held.queue.filter { it.isNew }.takeLast(2))
        }
    }

    @Test fun weightsFailExplicitlyAndAreNotConsultedForDeterministicOrder() {
        for (invalid in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) {
                QueueBuilder.plan(listOf("a", "b"), emptyMap(), affinityNow, 1, freshWeight = { invalid })
            }
        }
        val deterministic = QueueBuilder.plan(
            listOf("a", "b"), emptyMap(), affinityNow, 1, noise = 0.0, freshWeight = { error("Not a random build") },
        )
        assertEquals(listOf("a"), deterministic.queue.map { it.kanji })
    }

    @Test
    fun extraPracticeOrdersOverdueUnseenThenUpcomingWithLimit() {
        val now = Instant.parse("2025-01-10T00:00:00Z")
        fun st(due: Instant) = SrsState(CardPhase.Review, 3.0, 5.0, due, now.minusSeconds(1000))
        val states = mapOf("A" to st(now.plusSeconds(900)), "B" to st(now.plusSeconds(100)), "C" to st(now.minusSeconds(5)))
        val q = QueueBuilder.extra(listOf("A", "B", "C", "D"), states, now, noise = 0.0).map { it.kanji }
        assertEquals(listOf("C", "D", "B", "A"), q)
        assertEquals(2, QueueBuilder.extra(listOf("A", "B", "C", "D"), states, now, limit = 2, noise = 0.0).size)
    }

    @Test
    fun parsesGitHubUrls() {
        val s = RepoSource.parse("https://github.com/stop-cran/learning-japanese", "main")!!
        assertEquals("stop-cran/learning-japanese", s.id)
        assertEquals("https://codeload.github.com/stop-cran/learning-japanese/zip/refs/heads/main", s.zipUrl)
        assertEquals("https://codeload.github.com/stop-cran/learning-japanese/zip/" + "a".repeat(40), s.commitZipUrl("a".repeat(40)))
        assertEquals("a/b", RepoSource.parse("https://github.com/A/B.git/", "dev/x")!!.id)
    }

    @Test
    fun rejectsOtherHostsAndOddBranches() {
        assertNull(RepoSource.parse("http://github.com/a/b", "main"))
        assertNull(RepoSource.parse("https://evil.com/a/b", "main"))
        assertNull(RepoSource.parse("https://github.com/a/b/tree/main", "main"))
        assertNull(RepoSource.parse("https://github.com/a/b", "../x"))
        assertNull(RepoSource.parse("https://github.com/a/b", "a b"))
    }

    @Test
    fun queueOrdersDueThenCapsNew() {
        val now = Instant.parse("2026-01-10T00:00:00Z")
        val states = mapOf(
            "A" to SrsState(CardPhase.Review, 3.0, 5.0, now.minusSeconds(100), now.minusSeconds(1000)),
            "B" to SrsState(CardPhase.Review, 3.0, 5.0, now.minusSeconds(500), now.minusSeconds(1000)),
            "C" to SrsState(CardPhase.Review, 3.0, 5.0, now.plusSeconds(500), now.minusSeconds(1000)),
        )
        val q = QueueBuilder.build(listOf("A", "B", "C", "D", "E", "F"), states, now, newCardsRemainingToday = 2, noise = 0.0)
        assertEquals(listOf("B", "A", "D", "E"), q.map { it.kanji })
    }

    @Test
    fun reviewAndNewEligibilityCanDifferInNormalAndExtraQueues() {
        val now = Instant.parse("2026-01-10T00:00:00Z")
        val started = SrsState(CardPhase.Review, 3.0, 5.0, now.minusSeconds(1), now.minusSeconds(1000), 2)
        val upcoming = started.copy(due = now.plusSeconds(1000))
        val states = mapOf("n5-due" to started, "n5-upcoming" to upcoming)
        val pool = listOf("n5-due", "n5-upcoming", "n5-unseen", "n4-new", "n4-new-2")
        val newEligible = setOf("n4-new", "n4-new-2")
        val ordinary = QueueBuilder.build(pool, states, now, 1, noise = 0.0, newEligible = newEligible)
        assertEquals(listOf("n5-due", "n4-new"), ordinary.map { it.kanji })
        assertEquals(listOf(false, true), ordinary.map { it.isNew })
        val extra = QueueBuilder.extra(pool, states, now, limit = 3, noise = 0.0, newEligible = newEligible)
        assertEquals(listOf("n5-due", "n4-new", "n4-new-2"), extra.map { it.kanji })
        assertEquals(4, QueueBuilder.extra(pool, states, now, noise = 0.0, newEligible = newEligible).size)
    }

    @Test
    fun extraPracticeLimitsNewCardsBeforeFillingTheSession() {
        val now = Instant.parse("2026-01-10T00:00:00Z")
        val upcoming = SrsState(CardPhase.Review, 3.0, 5.0, now.plusSeconds(1000), now.minusSeconds(1000), 2)
        val pool = listOf("new-1", "new-2", "started")
        val states = mapOf("started" to upcoming)
        assertEquals(
            listOf("started"),
            QueueBuilder.extra(pool, states, now, limit = 2, noise = 0.0, newCardsLimit = 0).map { it.kanji },
        )
        assertEquals(
            listOf("new-1", "started"),
            QueueBuilder.extra(pool, states, now, limit = 2, noise = 0.0, newCardsLimit = 1).map { it.kanji },
        )
    }

    @Test
    fun noiseShufflesButKeepsRoughUrgency() {
        val now = Instant.parse("2026-01-10T00:00:00Z")
        fun st(overdueHours: Long) = SrsState(CardPhase.Review, 3.0, 5.0, now.minusSeconds(overdueHours * 3600), now.minusSeconds((overdueHours + 24) * 3600))
        val states = mapOf("A" to st(30), "B" to st(24), "C" to st(1))
        val ids = listOf("A", "B", "C", "N1", "N2", "N3", "N4")
        val firsts = (0 until 200).map { QueueBuilder.build(ids, states, now, 2, rnd = kotlin.random.Random(it)).map { q -> q.kanji } }
        assertEquals(true, firsts.map { it.take(3) }.toSet().size > 3)
        assertEquals(true, firsts.all { it.size == 5 && it.toSet().size == 5 })
        assertEquals(true, firsts.all { r -> r.indexOf("A") < r.indexOf("C") || r.indexOf("B") < r.indexOf("C") })
        assertEquals(true, firsts.flatten().filter { it.startsWith("N") }.toSet().size > 2)
    }
}