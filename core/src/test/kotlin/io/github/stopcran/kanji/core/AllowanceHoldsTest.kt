package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.srs.AllowanceHolds
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.AllowancePolicy
import io.github.stopcran.kanji.core.srs.AllowanceSection
import io.github.stopcran.kanji.core.srs.AllowanceSection.Counters
import io.github.stopcran.kanji.core.srs.AllowanceSection.Grammar
import io.github.stopcran.kanji.core.srs.AllowanceSection.Kanji
import io.github.stopcran.kanji.core.srs.AllowanceSection.Words
import io.github.stopcran.kanji.core.srs.QueueBuilder
import io.github.stopcran.kanji.core.srs.SectionActivity
import io.github.stopcran.kanji.core.srs.SrsState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlin.random.Random

class AllowanceHoldsTest {
    private val today = LocalDate.of(2026, 12, 9)
    private val morning = today.atTime(9, 0)

    private fun ago(days: Long) = today.minusDays(days)

    /** Counters last introduced [counterDays] ago, started recently, nothing today; Kanji introduced [kanjiDays] ago. */
    private fun activity(counterDays: Long? = 5, kanjiDays: Long? = 1, counterStarted: LocalDate? = ago(1)) = mapOf(
        Counters to SectionActivity(0, counterDays?.let(::ago), counterStarted),
        Kanji to SectionActivity(0, kanjiDays?.let(::ago), today),
    )

    @Suppress("LongParameterList")
    private fun hold(
        at: LocalDateTime = morning,
        section: AllowanceSection = Kanji,
        activity: Map<AllowanceSection, SectionActivity> = activity(),
        fresh: Map<AllowanceSection, Int> = mapOf(Counters to 10, Grammar to 10),
        total: Int = 10,
        remaining: Int = 10,
    ) = AllowanceHolds.evaluate(section, total, remaining, at, activity, fresh)

    @Test
    fun protectedCounterSectionHoldsItsShare() {
        val h = hold(total = 20, remaining = 12)
        assertEquals(listOf(Counters), h.protectedSections)
        assertEquals(2, h.held)
        assertEquals(10, h.available)
        assertEquals("held", h.reason)
        assertTrue(h.limitsNewItems)
    }

    @Test
    fun releaseHourIsInclusive() {
        assertEquals(1, hold(at = today.atTime(LocalTime.of(17, 59, 59))).held)
        val released = hold(at = today.atTime(18, 0))
        assertEquals(0, released.held)
        assertTrue(released.released)
        assertEquals("released", released.reason)
        assertEquals(10, released.available)
        assertTrue(AllowanceHolds.candidates(Kanji, today.atTime(18, 0), activity()).isEmpty())
    }

    @Test
    fun d0IsInclusiveAndDeficitMustBeStrictlyLonger() {
        assertEquals(1, hold(activity = activity(counterDays = 4, kanjiDays = 0)).held)
        assertEquals(0, hold(activity = activity(counterDays = 3, kanjiDays = 0)).held)
        assertEquals(0, hold(activity = activity(counterDays = 5, kanjiDays = 5)).held)
        assertEquals(0, hold(activity = activity(counterDays = 5, kanjiDays = 6)).held)
        assertEquals(1, hold(activity = activity(counterDays = 6, kanjiDays = 5)).held)
    }

    @Test
    fun neverIntroducedIsInfinite() {
        assertEquals(1, hold(activity = activity(counterDays = null, kanjiDays = 30)).held)
        assertEquals(0, hold(activity = activity(counterDays = null, kanjiDays = null)).held)
        assertEquals(0, hold(activity = activity(counterDays = 30, kanjiDays = null)).held)
        assertNull(hold(activity = activity(counterDays = null, kanjiDays = 30)).others.single { it.section == Counters }.daysSinceIntroduction)
    }

    @Test
    fun activityWindowCoversEightLocalDates() {
        assertEquals(1, hold(activity = activity(counterStarted = ago(7))).held)
        assertEquals(0, hold(activity = activity(counterStarted = ago(8))).held)
        assertEquals(0, hold(activity = activity(counterStarted = null)).held)
    }

    @Test
    fun introductionTodayOrNoFreshItemsReleasesTheSection() {
        val introduced = activity() + (Counters to SectionActivity(1, today, today))
        assertEquals(0, hold(activity = introduced).held)
        val none = hold(fresh = mapOf(Counters to 0))
        assertEquals(0, none.held)
        assertEquals(0, none.others.single { it.section == Counters }.eligibleFresh)
        assertEquals("none", none.reason)
    }

    @Test
    fun shareRoundsDownWithAFloorOfOneAndIsCappedByEligibleFresh() {
        assertEquals(1, hold(total = 5, remaining = 5).held)
        assertEquals(1, hold(total = 19, remaining = 19).held)
        assertEquals(3, hold(total = 30, remaining = 30).held)
        assertEquals(2, hold(total = 30, remaining = 30, fresh = mapOf(Counters to 2)).held)
        assertEquals(1, AllowancePolicy.P2.perSection(0))
    }

    @Test
    fun severalProtectedSectionsAddUpAndAvailableNeverGoesNegative() {
        val both = activity() + (Grammar to SectionActivity(0, ago(10), ago(2)))
        val h = hold(activity = both, total = 30, remaining = 4)
        assertEquals(listOf(Grammar, Counters), h.protectedSections)
        assertEquals(6, h.held)
        assertEquals(0, h.available)
    }

    @Test
    fun kanjiAndWordsAreNeverProtected() {
        val starving = mapOf(
            Kanji to SectionActivity(0, ago(20), ago(1)),
            Words to SectionActivity(0, ago(20), ago(1)),
            Counters to SectionActivity(0, ago(1), today),
        )
        assertEquals(0, hold(section = Counters, activity = starving, fresh = mapOf(Kanji to 9, Words to 9)).held)
        assertTrue(AllowanceHolds.candidates(Counters, morning, starving).isEmpty())
    }

    @Test
    fun protectedSectionCanBeHeldForAnotherProtectedSection() {
        val act = mapOf(
            Grammar to SectionActivity(0, ago(2), today),
            Counters to SectionActivity(0, ago(9), ago(3)),
        )
        val h = hold(section = Grammar, activity = act)
        assertEquals(listOf(Counters), h.protectedSections)
        assertNull(h.others.single { it.section == Kanji }.eligibleFresh)
    }

    @Test
    fun candidatesExcludeSectionsDecidedWithoutCounting() {
        assertEquals(setOf(Counters), AllowanceHolds.candidates(Kanji, morning, activity()))
    }

    @Test
    fun floorRebuildsAnEmptyHeldStartWithTheSameSeed() {
        val h = hold(remaining = 1)
        assertEquals(0, h.available)
        val budgets = mutableListOf<Int>()
        val seeds = mutableListOf<Long>()
        val built = AllowanceHolds.build(h, h.remaining, Random(7)) { budget, rnd ->
            budgets += budget
            seeds += rnd.nextLong()
            List(budget) { "n$it" }
        }
        assertEquals(listOf(0, 1), budgets)
        assertEquals(seeds[0], seeds[1])
        assertEquals(listOf("n0"), built.queue)
        assertTrue(built.floorApplied)
        assertEquals(1, built.budget)
    }

    @Test
    fun dueReviewsOrNoRemainingNeedNoFloor() {
        val h = hold(remaining = 1)
        val due = AllowanceHolds.build(h, 1) { budget, _ -> listOf("due") + List(budget) { "n" } }
        assertEquals(listOf("due"), due.queue)
        assertFalse(due.floorApplied)
        val none = hold(remaining = 0)
        assertNull(none.floorBudget)
        assertFalse(AllowanceHolds.build(none, 0) { budget, _ -> List(budget) { "n" } }.floorApplied)
        val empty = AllowanceHolds.build(h, 1) { _, _ -> emptyList<String>() }
        assertFalse(empty.floorApplied)
        assertTrue(empty.queue.isEmpty())
    }

    @Test
    fun withoutAHoldTheQueueIsIdenticalToBefore() {
        val ids = (1..30).map { "k$it" }
        val now = Instant.parse("2026-12-09T09:00:00Z")
        val states = ids.take(10).associateWith { SrsState(phase = CardPhase.Review, reps = 1, due = now.minusSeconds(3600)) }
        val before = QueueBuilder.build(ids, states, now, 5, rnd = Random(3))
        val released = hold(at = today.atTime(19, 0))
        listOf(null, released).forEach { h ->
            val after = AllowanceHolds.build(h, 5, Random(3)) { budget, rnd -> QueueBuilder.build(ids, states, now, budget, rnd = rnd) }
            assertEquals(before, after.queue)
            assertEquals(5, after.budget)
        }
        assertEquals(Counters, AllowanceSection.ofMode("CounterReading"))
        assertNull(AllowanceSection.ofMode("ReadingOpenBook"))
    }

    @Test
    fun activityGroupsModesIntoSectionsByLocalDateAcrossDst() {
        val zone = java.time.ZoneId.of("Europe/Berlin")
        // 2026-03-29 is the spring-forward day: 23:30 local on 03-28 and 00:30 local on 03-29 are an hour apart in UTC.
        fun ms(date: String, time: String) = LocalDateTime.parse("${date}T$time").atZone(zone).toInstant().toEpochMilli()
        val activity = AllowanceHolds.activity(
            introductions = mapOf(
                "Quiz" to (ms("2026-03-25", "23:30") to 0),
                "Draw" to (ms("2026-03-29", "00:30") to 2),
                "CounterChoose" to (ms("2026-03-24", "10:00") to 0),
            ),
            starts = mapOf("CounterChoose" to ms("2026-03-28", "23:59"), "Reading" to ms("2026-03-29", "09:00")),
            zone = zone,
        )
        assertEquals(SectionActivity(2, LocalDate.of(2026, 3, 29), null), activity[Kanji])
        assertEquals(SectionActivity(0, LocalDate.of(2026, 3, 24), LocalDate.of(2026, 3, 28)), activity[Counters])
        // Reading is not a section and contributes nothing.
        assertEquals(setOf(Kanji, Counters), activity.keys)
        val at = AllowanceHolds.localAt(LocalDateTime.of(2026, 3, 29, 17, 59, 59).atZone(zone).toInstant(), zone)
        assertEquals(LocalDateTime.of(2026, 3, 29, 17, 59, 59), at)
        assertEquals(setOf(Counters), AllowanceHolds.candidates(Kanji, at, activity))
    }
}
