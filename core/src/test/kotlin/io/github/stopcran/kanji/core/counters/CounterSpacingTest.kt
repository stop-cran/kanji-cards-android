package io.github.stopcran.kanji.core.counters

import io.github.stopcran.kanji.core.content.CounterCard
import io.github.stopcran.kanji.core.content.CounterExpression
import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.content.CounterReverse
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.core.telemetry.QueueDecisionAction
import io.github.stopcran.kanji.core.telemetry.QueueDecisionCandidate
import io.github.stopcran.kanji.core.telemetry.QueueDecisionSummary
import io.github.stopcran.kanji.core.telemetry.SchedulingPolicy
import io.github.stopcran.kanji.core.telemetry.SessionRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

class CounterSpacingTest {
    private val now = Instant.parse("2026-03-10T12:00:00Z")
    private val h = Duration.ofHours(48).toMillis()

    private fun card(id: String) = CounterCard(
        id = id, text = "机の上にペンが三{}あります。", noun = "ペン", phrase = "三本", reading = "さんぼん",
        good = listOf("本", "三本"), kana = listOf("さんぼん"), distractors = listOf("匹", "冊", "回"),
    )

    private val ids = listOf("hon-pen-1", "hon-bag-1", "hon-book-1", "hon-cup-1")
    private val hon = CounterFile(
        1, "hon", "本", "ほん", "long things", cards = ids.map(::card),
        reverse = listOf(CounterReverse("hon-noun-1", "hon-pen-1", ids)),
    )
    private val index = CounterIndex(listOf(hon))
    private val none = emptyMap<String, SrsState>()

    /** A review due [late] ago after an interval of [interval]; urgency = late / interval. */
    private fun due(late: Duration, interval: Duration = Duration.ofDays(10)): SrsState {
        val dueAt = now - late
        return SrsState(CardPhase.Review, stability = 5.0, difficulty = 5.0, due = dueAt, lastReview = dueAt - interval, reps = 3, lapses = 0)
    }

    private fun upcoming() = SrsState(CardPhase.Review, 5.0, 5.0, now + Duration.ofDays(3), now - Duration.ofDays(2), 3, 0)

    private fun answer(id: String, mode: StudyMode = StudyMode.CounterReading, ago: Long = Duration.ofHours(1).toMillis()) =
        CounterAnswer(id, mode.name, now.toEpochMilli() - ago)

    @Suppress("LongParameterList")
    private fun request(
        own: Map<String, SrsState>,
        spacing: CounterSpacing?,
        budget: Int = 0,
        mode: CounterMode = CounterMode.Choose,
        seed: Int = 1,
        extra: Int? = null,
        choose: Map<String, SrsState> = none,
    ) = CounterQueueRequest(mode, own, choose, now, budget, extra, Random(seed), spacing)

    private fun actions(plan: CounterQueuePlan) = plan.decisions.associate { it.verdict.item.kanji to it.action }

    private val oneDayLate = Duration.ofDays(1)

    @Test
    fun horizonIncludesExactlyFortyEightHoursAndNotOneMillisecondMore() {
        val at = { ago: Long -> CounterSpacing(listOf(answer("hon-pen-1", ago = ago))).recent("hon-pen-1", CounterMode.Choose, now) }
        assertNotNull(at(h - 1))
        assertNotNull(at(h))
        assertNull(at(h + 1))
        val own = mapOf("hon-pen-1" to due(oneDayLate), "hon-bag-1" to due(oneDayLate))
        val inside = CounterQueues.plan(index, request(own, CounterSpacing(listOf(answer("hon-pen-1", ago = h)))))
        assertEquals(QueueDecisionAction.Deferred, actions(inside)["hon-pen-1"])
        val outside = CounterQueues.plan(index, request(own, CounterSpacing(listOf(answer("hon-pen-1", ago = h + 1)))))
        assertTrue(outside.decisions.isEmpty())
        assertEquals(2, outside.queue.size)
    }

    @Test
    fun answersInTheSameModeDoNotDefer() {
        val own = mapOf("hon-pen-1" to due(oneDayLate), "hon-bag-1" to due(oneDayLate))
        val plan = CounterQueues.plan(index, request(own, CounterSpacing(listOf(answer("hon-pen-1", StudyMode.CounterChoose)))))
        assertTrue(plan.decisions.isEmpty())
        assertEquals(setOf("hon-pen-1", "hon-bag-1"), plan.queue.map { it.kanji }.toSet())
    }

    @Test
    fun anAnswerFromAnotherModeOrScopeDefersAndTheLatestIsReported() {
        val own = mapOf("hon-pen-1" to due(oneDayLate), "hon-bag-1" to due(oneDayLate))
        val older = answer("hon-pen-1", StudyMode.CounterType, ago = Duration.ofHours(30).toMillis())
        // Expression mode never lists this sentence: the answer still comes from outside the Choose scope.
        val latest = answer("hon-pen-1", StudyMode.CounterExpression, ago = Duration.ofHours(2).toMillis())
        val plan = CounterQueues.plan(index, request(own, CounterSpacing(listOf(older, latest))))
        assertEquals(listOf("hon-bag-1"), plan.queue.map { it.kanji })
        val d = plan.decisions.single()
        assertEquals(QueueDecisionAction.Deferred, d.action)
        assertEquals(latest, d.verdict.other)
        assertEquals(1, plan.omittedDue)
    }

    @Test
    fun urgencyOverrideServesExactlyHalfAndHoldsJustBelow() {
        val interval = Duration.ofDays(2)
        val half = due(Duration.ofDays(1), interval)
        val below = due(Duration.ofSeconds((interval.seconds * 0.49).toLong()), interval)
        val other = due(oneDayLate)
        val spacing = CounterSpacing(listOf(answer("hon-pen-1"), answer("hon-bag-1")))
        val plan = CounterQueues.plan(index, request(mapOf("hon-pen-1" to half, "hon-bag-1" to below, "hon-book-1" to other), spacing))
        val a = actions(plan)
        assertEquals(QueueDecisionAction.OverrideUrgency, a["hon-pen-1"])
        assertEquals(QueueDecisionAction.Deferred, a["hon-bag-1"])
        assertEquals(setOf("hon-pen-1", "hon-book-1"), plan.queue.map { it.kanji }.toSet())
    }

    @Test
    fun deferralCapServesExactlyTwoDaysLate() {
        val twoDays = due(Duration.ofDays(2))
        val justUnder = due(Duration.ofDays(2).minusMillis(1))
        val other = due(oneDayLate)
        val spacing = CounterSpacing(listOf(answer("hon-pen-1"), answer("hon-bag-1")))
        val plan = CounterQueues.plan(index, request(mapOf("hon-pen-1" to twoDays, "hon-bag-1" to justUnder, "hon-book-1" to other), spacing))
        val a = actions(plan)
        assertEquals(QueueDecisionAction.OverrideOverdue, a["hon-pen-1"])
        assertEquals(QueueDecisionAction.Deferred, a["hon-bag-1"])
        val d = plan.decisions.first { it.verdict.item.kanji == "hon-pen-1" }
        assertEquals(2.0, d.verdict.daysOverdue!!, 1e-9)
        assertEquals(0.2, d.verdict.urgency!!, 1e-9)
    }

    @Test
    fun nounQuestionsAreNeverDeferredBySentenceAnswers() {
        val solid = SrsState(CardPhase.Review, 3.0, 5.0, Instant.EPOCH, Instant.EPOCH, 3, 0)
        val choose = ids.take(3).associateWith { solid }
        val spacing = CounterSpacing(ids.map { answer(it, StudyMode.CounterChoose) } + ids.map { answer(it) })
        val own = mapOf("hon-noun-1" to due(oneDayLate))
        val plan = CounterQueues.plan(index, request(own, spacing, mode = CounterMode.Noun, choose = choose))
        assertEquals(listOf("hon-noun-1"), plan.queue.map { it.kanji })
        assertTrue(plan.decisions.isEmpty())
    }

    @Test
    fun expressionIsDeferredByAReadingAnswerToTheSameExpression() {
        fun expr(id: String) = CounterExpression(id, "20 years old.", "二十歳", listOf("二十歳"), "はたち", listOf("はたち"), "Age.")
        val file = CounterFile(2, "age", "歳", "さい", "Age", expressions = listOf(expr("age-1"), expr("age-2")))
        val ages = CounterIndex(listOf(file))
        for (seed in 0 until 10) {
            val plain = CounterQueues.build(ages, request(none, null, budget = 1, mode = CounterMode.Expression, seed = seed)).map { it.kanji }
            val plan = CounterQueues.plan(ages, request(none, CounterSpacing(listOf(answer("age-1"))), budget = 1, mode = CounterMode.Expression, seed = seed))
            assertEquals(listOf("age-2"), plan.queue.map { it.kanji })
            val expected = if (plain == listOf("age-1")) mapOf("age-1" to QueueDecisionAction.Deferred) else emptyMap()
            assertEquals(expected, actions(plan))
            assertEquals(0, plan.omittedDue)
        }
    }

    @Test
    fun deferredNewItemsComeLastWithinTheSameAllowance() {
        val spacing = CounterSpacing(listOf(answer("hon-pen-1")))
        for (seed in 0 until 20) {
            val plain = CounterQueues.build(index, request(none, null, budget = 4, seed = seed))
            val plan = CounterQueues.plan(index, request(none, spacing, budget = 4, seed = seed))
            assertEquals(plain.map { it.kanji }.filter { it != "hon-pen-1" } + "hon-pen-1", plan.queue.map { it.kanji })
            assertEquals(QueueDecisionAction.NewOrderedLast, actions(plan)["hon-pen-1"])
        }
        // A held new item the allowance would not have reached gets no decision row.
        for (seed in 0 until 20) {
            val plain = CounterQueues.build(index, request(none, null, budget = 1, seed = seed)).map { it.kanji }
            val plan = CounterQueues.plan(index, request(none, spacing, budget = 1, seed = seed))
            assertEquals(1, plan.queue.size)
            assertFalse(plan.queue.single().kanji == "hon-pen-1")
            val expected = if ("hon-pen-1" in plain) mapOf("hon-pen-1" to QueueDecisionAction.Deferred) else emptyMap()
            assertEquals(expected, actions(plan))
        }
    }

    @Test
    fun heldDueKeepTheNoiseOrderOfTheOthersAndDrawNoExtraRandomness() {
        val own = ids.associateWith { due(Duration.ofHours(it.length.toLong() * 3)) }
        val spacing = CounterSpacing(listOf(answer("hon-bag-1")))
        for (seed in 0 until 20) {
            val r1 = Random(seed)
            val r2 = Random(seed)
            val plain = CounterQueues.build(index, CounterQueueRequest(CounterMode.Choose, own, none, now, 0, rnd = r1))
            val plan = CounterQueues.plan(index, CounterQueueRequest(CounterMode.Choose, own, none, now, 0, rnd = r2, spacing = spacing))
            assertEquals(plain.map { it.kanji }.filter { it != "hon-bag-1" }, plan.queue.map { it.kanji })
            assertEquals(r1.nextLong(), r2.nextLong())
        }
    }

    @Test
    fun withNothingHeldTheQueueAndDrawSequenceAreUnchanged() {
        val own = mapOf("hon-pen-1" to due(oneDayLate), "hon-bag-1" to due(Duration.ofHours(5)))
        val spacing = CounterSpacing(listOf(answer("hon-pen-1", StudyMode.CounterChoose), answer("hon-book-1", ago = h + 1)))
        for (seed in 0 until 30) {
            for (extra in listOf(null, 2, 10)) {
                val r1 = Random(seed)
                val r2 = Random(seed)
                val plain = CounterQueues.build(index, CounterQueueRequest(CounterMode.Choose, own, none, now, 2, extra, r1))
                val plan = CounterQueues.plan(index, CounterQueueRequest(CounterMode.Choose, own, none, now, 2, extra, r2, spacing))
                assertEquals(plain, plan.queue)
                assertEquals(r1.nextLong(), r2.nextLong())
                assertTrue(plan.decisions.isEmpty())
            }
        }
    }

    @Test
    fun heldDueAreOmittedWhileAnAffordableNewItemRemains() {
        val own = mapOf("hon-pen-1" to due(oneDayLate))
        val plan = CounterQueues.plan(index, request(own, CounterSpacing(listOf(answer("hon-pen-1"))), budget = 1))
        assertEquals(1, plan.queue.size)
        assertTrue(plan.queue.single().isNew)
        assertEquals(QueueDecisionAction.Deferred, actions(plan)["hon-pen-1"])
        assertEquals(1, plan.omittedDue)
    }

    @Test
    fun workConservationServesHeldDueWhenNothingElseIsAffordable() {
        val own = mapOf("hon-pen-1" to due(oneDayLate), "hon-bag-1" to due(oneDayLate))
        val spacing = CounterSpacing(listOf(answer("hon-pen-1"), answer("hon-bag-1")))
        // Fresh items exist but the allowance is spent: the session is not left empty.
        val spent = CounterQueues.plan(index, request(own, spacing, budget = 0))
        assertEquals(setOf("hon-pen-1", "hon-bag-1"), spent.queue.map { it.kanji }.toSet())
        assertEquals(setOf(QueueDecisionAction.ServedWorkConservation), actions(spent).values.toSet())
        assertEquals(0, spent.omittedDue)
        // Every affordable fresh item is held too: held due and the held new are served.
        val allHeld = CounterSpacing(ids.map { answer(it) })
        val held = CounterQueues.plan(index, request(own, allHeld, budget = 1))
        assertEquals(3, held.queue.size)
        assertEquals(0, held.omittedDue)
        assertEquals(2, held.decisions.count { it.action == QueueDecisionAction.ServedWorkConservation })
        assertEquals(1, held.decisions.count { it.action == QueueDecisionAction.NewOrderedLast })
    }

    @Test
    fun spacingAppliesAfterTheGates() {
        // Type opens only for sentences started in Type or solid in Choose; conservation must not reopen a closed one.
        val solid = SrsState(CardPhase.Review, 3.0, 5.0, Instant.EPOCH, Instant.EPOCH, 3, 0)
        val own = mapOf("hon-pen-1" to due(oneDayLate))
        val plan = CounterQueues.plan(
            index,
            request(
                own, CounterSpacing(ids.map { answer(it, StudyMode.CounterChoose) }), budget = 5, mode = CounterMode.Type,
                choose = mapOf("hon-bag-1" to solid),
            ),
        )
        assertEquals(setOf("hon-pen-1", "hon-bag-1"), plan.queue.map { it.kanji }.toSet())
        assertEquals(QueueDecisionAction.ServedWorkConservation, actions(plan)["hon-pen-1"])
        assertEquals(QueueDecisionAction.NewOrderedLast, actions(plan)["hon-bag-1"])
    }

    @Test
    fun extraPracticeOrdersHeldOverdueAfterUpcomingAndMayLeaveThemOut() {
        val own = mapOf(
            "hon-pen-1" to due(oneDayLate), "hon-bag-1" to due(oneDayLate), "hon-book-1" to due(oneDayLate), "hon-cup-1" to upcoming(),
        )
        val spacing = CounterSpacing(listOf(answer("hon-pen-1")))
        val full = CounterQueues.plan(index, request(own, spacing, extra = 10))
        assertEquals("hon-cup-1", full.queue[2].kanji)
        assertEquals("hon-pen-1", full.queue.last().kanji)
        assertEquals(QueueDecisionAction.ExtraOrderedLast, actions(full)["hon-pen-1"])
        var reached = 0
        for (seed in 0 until 20) {
            val plain = CounterQueues.build(index, request(own, null, extra = 2, seed = seed)).map { it.kanji }
            val short = CounterQueues.plan(index, request(own, spacing, extra = 2, seed = seed))
            assertEquals(setOf("hon-bag-1", "hon-book-1"), short.queue.map { it.kanji }.toSet())
            if ("hon-pen-1" in plain) reached++
            val expected = if ("hon-pen-1" in plain) mapOf("hon-pen-1" to QueueDecisionAction.Deferred) else emptyMap()
            assertEquals(expected, actions(short))
        }
        assertTrue(reached > 0)
        // Only the held item is overdue and nothing is fresh: it is served first.
        val alone = mapOf("hon-pen-1" to due(oneDayLate)) + listOf("hon-bag-1", "hon-book-1", "hon-cup-1").associateWith { upcoming() }
        val conserved = CounterQueues.plan(index, request(alone, spacing, extra = 2))
        assertEquals("hon-pen-1", conserved.queue.first().kanji)
        assertEquals(QueueDecisionAction.ServedWorkConservation, actions(conserved)["hon-pen-1"])
    }

    @Test
    fun extraPracticeHoldsFreshBehindOtherFreshButNeverPartitionsUpcoming() {
        val own = mapOf("hon-cup-1" to upcoming())
        val spacing = CounterSpacing(listOf(answer("hon-pen-1"), answer("hon-cup-1")))
        val plan = CounterQueues.plan(index, request(own, spacing, extra = 10))
        assertEquals(listOf("hon-pen-1", "hon-cup-1"), plan.queue.takeLast(2).map { it.kanji })
        assertEquals(mapOf("hon-pen-1" to QueueDecisionAction.NewOrderedLast), actions(plan))
    }

    @Test
    fun sessionDecisionsWriteCandidatesThenASummary() {
        val own = mapOf("hon-pen-1" to due(oneDayLate), "hon-bag-1" to due(oneDayLate))
        val spacing = CounterSpacing(listOf(answer("hon-pen-1")))
        val plan = CounterQueues.plan(index, request(own, spacing))
        val rows = plan.sessionDecisions("d1", spacing)
        assertEquals(listOf("d1", "d1"), rows.map { it.decisionId })
        val c = rows[0].payload as QueueDecisionCandidate
        assertEquals(SchedulingPolicy.COUNTER_CROSS_MODE, c.policy)
        assertEquals(SessionRoute.Ordinary, c.route)
        assertEquals("hon-pen-1", c.item)
        assertEquals(StudyMode.CounterChoose.name, c.mode)
        assertEquals(QueueDecisionAction.Deferred, c.action)
        assertEquals((now - oneDayLate).toEpochMilli(), c.originalDueMs)
        assertEquals(48.0, c.horizonHours, 0.0)
        assertEquals(0.5, c.override, 0.0)
        assertEquals(2, c.maxLateDays)
        assertEquals(StudyMode.CounterReading.name, c.otherMode)
        assertEquals(now.toEpochMilli() - Duration.ofHours(1).toMillis(), c.otherAnsweredAtMs)
        val s = rows[1].payload as QueueDecisionSummary
        assertEquals(1, s.considered)
        assertEquals(1, s.queueSize)
        assertEquals(mapOf(QueueDecisionAction.Deferred to 1), s.actionCounts)
        // A build with nothing held still records its summary.
        val quiet = CounterQueues.plan(index, request(own, CounterSpacing(emptyList()), extra = 5)).sessionDecisions("d2", CounterSpacing(emptyList()))
        val summary = quiet.single().payload as QueueDecisionSummary
        assertEquals(SessionRoute.Extra, summary.route)
        assertEquals(0, summary.considered)
    }
}
