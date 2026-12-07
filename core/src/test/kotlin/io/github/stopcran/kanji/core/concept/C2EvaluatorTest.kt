package io.github.stopcran.kanji.core.concept

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class C2EvaluatorTest {
    private val evaluator = C2Evaluator()
    private val now = Instant.parse("2026-01-01T12:00:00Z").toEpochMilli()
    private val target = ReviewKey("counter", "synthetic0", "CounterChoose")
    private val successful = listOf(row("a", 10, 1), row("b", 10, 2), row("c", 11, 3))

    @Suppress("LongParameterList")
    private fun row(cx: String, days: Int, id: Long, grade: Int = 3, production: Boolean = false, verified: Boolean = true) =
        EvidenceRow(ReviewKey("counter", cx, "CounterChoose"), cx, now - days * DAY, id, grade,
            production = production, verified = verified)

    private fun input(rows: List<EvidenceRow> = successful) = DecisionInput(
        atMs = now, zone = "UTC", target = target, targetCx = "target", cid = "c1", mv = "m1",
        production = false, pm = 1, ph = 2, pl = now - 3 * DAY, vr = 3, grade = 3, postPhase = 2,
        b = 100, bd = now + 99 * DAY, priorSameKeyVerifiedSuccesses = 2,
        targetHistory = emptyList(), asOf = rows, hw = rows.maxOfOrNull { it.id } ?: 0,
        contexts = (rows.map { it.cx } + listOf("target", "a", "b", "c")).distinct(),
    )

    @Test
    fun eligibleOutputIsExactAndNeverAppliesADueChange() {
        assertEquals(
            Decision("e", "el", "c1", 3, 3, 2, 1, 3, 0, 0, 0, 3, 0, 2, 3,
                100, 99, 130, 128, 29, 1300, 0),
            evaluator.decide(input()),
        )
    }

    @Test
    fun statusesAndMappingReasonsUseFirstMatchAndClearUnknownCounts() {
        val base = input()
        val cases = listOf(
            base.copy(mv = null) to ("v" to "up"),
            base.copy(provenanceKnown = false) to ("v" to "up"),
            base.copy(cid = null) to ("u" to "um"),
            base.copy(ambiguous = true, cid = null) to ("a" to "am"),
            base.copy(contexts = listOf("target", "a", "b")) to ("s" to "sm"),
            input(emptyList()) to ("n" to "ne"),
            input(successful + row("d", 1, 4, grade = 1)) to ("w" to "ne"),
            input(successful.map { it.copy(atMs = now - 10 * DAY) }) to ("p" to "ne"),
            base to ("e" to "el"),
        )
        cases.forEach { (candidate, expected) ->
            val result = evaluator.decide(candidate)
            assertEquals(expected.first, result.st)
            assertEquals(expected.second, result.rs)
            if (result.st in listOf("v", "u", "a")) {
                assertNull(result.cid)
                assertEquals(0L, result.ne)
                assertEquals(0, result.nk)
                assertEquals(0, result.ns)
            }
        }
    }

    @Test
    fun dominanceCounterexampleIsSixtyPercentWeak() {
        val rows = (1L..100L).map { row("a", 10, it).copy(key = target.copy(item = "a$it")) } +
            listOf(row("b", 11, 101), row("c", 11, 102), row("b", 10, 103, 1), row("c", 10, 104, 1))
        val decision = evaluator.decide(input(rows))
        assertEquals(104L, decision.ne)
        assertEquals(102, decision.ni)
        assertEquals(3, decision.ns)
        assertEquals(2, decision.nf)
        assertEquals("w", decision.st)
    }

    @Test
    fun burstExampleIsEightyPercentPartialAfterCap() {
        val rows = (1L..197L).map { row("burst$it", 10, it) } +
            listOf(row("good", 11, 198), row("bad", 11, 199, 1))
        val decision = evaluator.decide(input(rows))
        assertEquals(4, decision.ns)
        assertEquals(1, decision.nf)
        assertEquals("p", decision.st)
        assertEquals(199L, decision.ne)
    }

    @Test
    fun capOrdersProductionThenUnsignedUtf8AndIsInputOrderIndependent() {
        val rows = listOf(row("z", 10, 1, production = true), row("a", 10, 2),
            row("\uE000", 10, 3), row("\uD800\uDC00", 10, 4), row("z", 11, 5, production = true))
        val result = evaluator.decide(input(rows))
        assertEquals(result, evaluator.decide(input(rows.reversed())))
        assertEquals(4, result.ns)
        assertEquals(3, result.nc)
        assertEquals(1, result.np)
        // UTF-16 would select U+10000 before U+E000. A second success distinguishes the selected context.
        val extended = rows + row("\uE000", 11, 6)
        assertEquals(3, evaluator.decide(input(extended)).nc)
    }

    @Test
    fun worstOutcomeWinsAcrossItemsModesAndVerificationWithinContextDate() {
        val mixed = listOf(row("a", 10, 1), row("a", 10, 2, 2),
            row("b", 10, 3, 2), row("b", 10, 4, 1),
            row("c", 10, 5, production = true), row("c", 10, 6, verified = false),
            row("d", 10, 7).copy(key = target.copy(item = "other", mode = "CounterType"), mode = "CounterType"))
        val result = evaluator.decide(input(mixed))
        assertEquals(1, result.ns)
        assertEquals(1, result.nh)
        assertEquals(1, result.nf)
        assertEquals(1, result.nx)
        assertEquals(2, result.nm)
        assertEquals(0, result.np)
    }

    @Test
    fun failuresHardAndUnverifiedSuccessAreNotCapped() {
        val rows = (1L..20L).map { row("x$it", 10, it, grade = if (it <= 10) 1 else 2, verified = false) } +
            (21L..40L).map { row("x$it", 10, it, verified = false) } +
            (41L..50L).map { row("x$it", 10, it) }
        val result = evaluator.decide(input(rows))
        assertEquals(3, result.ns)
        assertEquals(10, result.nf)
        assertEquals(10, result.nh)
        assertEquals(20, result.nx)
    }

    @Test
    fun successCapAcrossAllTwentyOneDatesIsSixtyThreeWithExactRawCounts() {
        val rows = (1..21).flatMap { day -> (1..4).map { cx -> row("cx$cx", day, ((day - 1) * 4 + cx).toLong()) } }
        val result = evaluator.decide(input(rows))
        assertEquals(84L, result.ne)
        assertEquals(63, result.ns)
        assertEquals(21, result.na)
        assertEquals(21, result.nd)
        assertEquals(4, result.ni)
    }

    @Test
    fun productionIsAnyRowInVerifiedUnitAndTargetRequiresTwoContexts() {
        val rows = successful + row("a", 10, 4, production = true)
        val once = evaluator.decide(input(rows).copy(production = true))
        assertEquals(1, once.np)
        assertEquals("p", once.st)
        val twice = evaluator.decide(input(rows + row("c", 11, 5, production = true)).copy(production = true))
        assertEquals("e", twice.st)
        assertEquals(2, twice.np)
    }

    @Test
    fun wholeTargetContextIsExcludedIncludingOtherItemsAndModes() {
        val excluded = row("target", 1, 4, 1).copy(key = target.copy(item = "peer", mode = "CounterType"), mode = "CounterType")
        val result = evaluator.decide(input(successful + excluded))
        assertEquals("e", result.st)
        assertEquals(3L, result.ne)
        assertEquals(1, result.nm)
        assertEquals(3, result.nk)
    }

    @Test
    fun asOfUsesHighWaterAndPreviousTwentyOneUtcDates() {
        val rows = successful + listOf(row("d", 0, 4, 1), row("e", 22, 5, 1),
            row("f", 21, 6), row("g", 1, 7, 1))
        val result = evaluator.decide(input(rows).copy(hw = 6))
        assertEquals(4L, result.ne)
        assertEquals(4, result.ns)
        assertEquals(3, result.na)
        assertEquals("e", result.st)
    }

    @Test
    fun utcDatesBoundTheWindowAndTheRecordedZoneIsIgnored() {
        val time = Instant.parse("2026-03-09T01:00:00Z").toEpochMilli()
        val date = Instant.ofEpochMilli(time).atZone(ZoneOffset.UTC).toLocalDate()
        val rows = listOf(-21, -1, 0, -22).mapIndexed { index, days ->
            row("cx$index", 10, index + 1L).copy(atMs = date.plusDays(days.toLong()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        } + row("late", 10, 5L).copy(atMs = Instant.parse("2026-03-08T23:30:00Z").toEpochMilli())
        val utc = evaluator.decide(input(rows).copy(atMs = time, zone = "UTC", pl = time - 3 * DAY))
        assertEquals(3L, utc.ne)
        assertEquals(2, utc.na)
        listOf("America/New_York", "+14:00", "-12:00").forEach {
            assertEquals(utc, evaluator.decide(input(rows).copy(atMs = time, zone = it, pl = time - 3 * DAY)))
        }
    }

    @Test
    fun ratioBoundariesAndRecentFailuresAreExact() {
        val rows = (1L..9L).map { row("s$it", it.toInt() + 8, it) } + row("fail", 21, 10, 1)
        assertEquals("e", evaluator.decide(input(rows)).st)
        assertEquals("p", evaluator.decide(input(rows.drop(1))).st)
        assertEquals("w", evaluator.decide(input(rows.drop(6))).st)
        assertEquals("w", evaluator.decide(input(rows.dropLast(1) + row("fail", 7, 10, 1))).st)
        assertEquals("e", evaluator.decide(input(rows.dropLast(1) + row("fail", 8, 10, 1))).st)
    }

    @Test
    fun precedenceRowsZeroThroughSevenOverrideLaterReasons() {
        val base = input().copy(mv = null, grade = 2, pm = 2, ph = 0, pl = now, priorSameKeyVerifiedSuccesses = 0)
        assertEquals("tr", evaluator.decide(base.copy(atMs = -1)).rs)
        assertEquals("pm", evaluator.decide(base.copy(pl = now + 1)).rs)
        val clock = base.copy(pm = 1, pl = now + 1)
        assertEquals("ck", evaluator.decide(clock).rs)
        val grade = clock.copy(pl = now)
        assertEquals("gr", evaluator.decide(grade).rs)
        val phase = grade.copy(grade = 3)
        assertEquals("nr", evaluator.decide(phase).rs)
        val reps = phase.copy(ph = 2)
        assertEquals("fr", evaluator.decide(reps).rs)
        val spacing = reps.copy(priorSameKeyVerifiedSuccesses = 2)
        assertEquals("sd", evaluator.decide(spacing).rs)
        val lapse = spacing.copy(pl = now - 2 * DAY, targetHistory = listOf(TargetReview("other", now - DAY, 1)))
        assertEquals("if", evaluator.decide(lapse).rs)
    }

    @Test
    fun clockSkewChecksRawExcludedOldAndSameDayRowsBeforeAsOf() {
        assertEquals("ck", evaluator.decide(input(successful + row("target", -1, 4))).rs)
        assertEquals("ck", evaluator.decide(input().copy(targetHistory = listOf(TargetReview("other", now + 1, 3)))).rs)
        assertEquals("el", evaluator.decide(input(successful + row("target", -1, 4)).copy(hw = 3)).rs)
    }

    @Test
    fun representabilityBoundsHaveExactRowZeroNulls() {
        val base = input()
        listOf(base.copy(atMs = -1), base.copy(atMs = C2Evaluator.MAX_T + 1), base.copy(hw = -1),
            base.copy(pl = -1), base.copy(pl = C2Evaluator.MAX_TIMESTAMP + 1),
            base.copy(bd = -1), base.copy(bd = C2Evaluator.MAX_TIMESTAMP + 1),
            base.copy(atMs = C2Evaluator.MAX_T, bd = C2Evaluator.MAX_T + 37 * DAY)).forEach {
            assertEquals(Decision("v", "tr", null, dc = null, da = null), evaluator.decide(it))
        }
        assertNotEquals("tr", evaluator.decide(base.copy(bd = C2Evaluator.MAX_TIMESTAMP)).rs)
        assertNotEquals("tr", evaluator.decide(base.copy(atMs = C2Evaluator.MAX_T, bd = C2Evaluator.MAX_T + 3 * DAY)).rs)
        assertEquals("n", evaluator.decide(input(emptyList())).st)
    }

    @Test
    fun nonpositiveIdMakesProvenanceUnknownEvenOutsideLookback() {
        val result = evaluator.decide(input(successful + row("target", 100, 0)))
        assertEquals("v", result.st)
        assertEquals(0L, result.ne)
        assertEquals("up", result.rs)
        assertEquals("v", evaluator.decide(input().copy(targetHistory = listOf(TargetReview("other", now - 100 * DAY, 3, id = 0)))).st)
    }

    @Test
    fun missingPersistedStateAndArbitrarySeedRepsKeepTheirOwnGate() {
        assertEquals("pm", evaluator.decide(input().copy(pm = 2, ph = null, pl = null)).rs)
        assertEquals("nr", evaluator.decide(input().copy(pm = 0)).rs)
        listOf(Int.MIN_VALUE, -1, Int.MAX_VALUE).forEach {
            assertEquals("sd", evaluator.decide(input().copy(pl = null, vr = it)).rs)
        }
        assertEquals("sd", evaluator.decide(input().copy(pl = now - DAY + 1)).rs)
        assertNotEquals("sd", evaluator.decide(input().copy(pl = now - DAY)).rs)
        val sameDate = input().copy(atMs = now + 10 * 3_600_000L, pl = now - 15 * 3_600_000L, zone = "+14:00")
        assertNotEquals("sd", evaluator.decide(sameDate).rs)
    }

    @Test
    fun datesAreUtcAndZoneIsIgnoredIncludingNull() {
        val time = Instant.parse("2026-03-09T10:00:00Z").toEpochMilli()
        val rows = listOf(
            row("early", 10, 1L).copy(atMs = Instant.parse("2026-03-05T12:00:00Z").toEpochMilli()),
            row("late", 10, 2L).copy(atMs = Instant.parse("2026-03-08T23:30:00Z").toEpochMilli()),
        )
        val results = listOf(null, "UTC", "+01:00").map {
            evaluator.decide(input(rows).copy(atMs = time, zone = it, pl = time - 3 * DAY))
        }
        assertEquals(2L, results.first().ne)
        results.forEach { assertEquals(results.first(), it) }
    }

    @Test
    fun spacingUsesElapsedTimeAndUtcDatesNotLocalDst() {
        val start = Instant.parse("2026-11-01T04:00:00Z").toEpochMilli()
        val finish = Instant.parse("2026-11-02T04:30:00Z").toEpochMilli()
        assertNotEquals("sd", evaluator.decide(input().copy(atMs = finish, pl = start, zone = "America/New_York")).rs)
        val nearMidnight = Instant.parse("2026-11-02T00:10:00Z").toEpochMilli()
        assertEquals("sd", evaluator.decide(input().copy(atMs = nearMidnight, pl = nearMidnight - DAY + 1)).rs)
    }

    @Test
    fun targetAgainIncludesCurrentDateAllModesAndTwentyOneDayBoundary() {
        listOf(0, 21).forEach {
            assertEquals("if", evaluator.decide(input().copy(targetHistory = listOf(TargetReview("other", now - it * DAY, 1)))).rs)
        }
        assertEquals("el", evaluator.decide(input().copy(targetHistory = listOf(TargetReview("other", now - 22 * DAY, 1)))).rs)
    }

    @Test
    fun g2UsesCallerVerifiedCountNotCanonicalTargetHistory() {
        val old = List(10) { TargetReview("CounterChoose", now - (it + 2) * DAY, 3) }
        assertEquals("fr", evaluator.decide(input().copy(priorSameKeyVerifiedSuccesses = 1, targetHistory = old)).rs)
        assertEquals("el", evaluator.decide(input().copy(priorSameKeyVerifiedSuccesses = 2, targetHistory = old)).rs)
    }

    private fun grammar() = input().copy(target = target.copy(mode = "Grammar"), prompt = "choose")

    @Test
    fun grammarUnknownDetailAnywhereBeatsLatestTypedGoodAndTypedWeakness() {
        val good = TargetReview("Grammar", now - 2 * DAY, 3, "type")
        val unknown = TargetReview("Grammar", now - 100 * DAY, 3, "choose", detailOk = false)
        assertEquals("tu", evaluator.decide(grammar().copy(targetHistory = listOf(unknown, good))).rs)
        assertEquals("tu", evaluator.decide(grammar().copy(targetHistory = listOf(good, unknown.copy(atMs = now - DAY)))).rs)
        listOf(null, "", "invalid").forEach {
            assertEquals("tu", evaluator.decide(grammar().copy(prompt = it)).rs)
            assertEquals("tu", evaluator.decide(grammar().copy(targetHistory = listOf(good.copy(promptType = it)))).rs)
        }
    }

    @Test
    fun grammarLatestTypedMustBeGoodNotHardOrEasy() {
        val older = TargetReview("Grammar", now - 100 * DAY, 2, "type")
        val newer = older.copy(atMs = now - 2 * DAY, grade = 3)
        assertEquals("tw", evaluator.decide(grammar().copy(targetHistory = listOf(older))).rs)
        assertEquals("tw", evaluator.decide(grammar().copy(targetHistory = listOf(older.copy(grade = 4)))).rs)
        assertEquals("el", evaluator.decide(grammar().copy(targetHistory = listOf(newer, older))).rs)
        assertEquals("tw", evaluator.decide(grammar().copy(targetHistory = listOf(newer, older.copy(atMs = newer.atMs, id = 2)))).rs)
        assertEquals("el", evaluator.decide(grammar().copy(targetHistory = listOf(newer.copy(id = 3), older.copy(atMs = newer.atMs, id = 2)))).rs)
    }

    @Test
    fun grammarTypedGatesPrecedeUnknownMappingAndConceptStatus() {
        val weak = TargetReview("Grammar", now - 2 * DAY, 2, "type")
        assertEquals("tu", evaluator.decide(grammar().copy(mv = null, prompt = null, targetHistory = listOf(weak))).rs)
        assertEquals("tw", evaluator.decide(grammar().copy(mv = null, targetHistory = listOf(weak))).rs)
        assertEquals("up", evaluator.decide(grammar().copy(mv = null)).rs)
    }

    @Test
    fun queuedProductionTypeNotHistoricalChooseDeterminesStatus() {
        assertEquals("e", evaluator.decide(grammar()).st)
        assertEquals("p", evaluator.decide(grammar().copy(prompt = "type", production = true)).st)
    }

    @Test
    fun lossyTargetKeepsEarlierReasonAndNeverIncrementsNx() {
        val lossy = input().copy(targetLossless = false)
        assertEquals("up", evaluator.decide(lossy).rs)
        assertEquals("gr", evaluator.decide(lossy.copy(grade = 2)).rs)
        assertEquals(0, evaluator.decide(lossy).nx)
        assertEquals("v", evaluator.decide(lossy).st)
    }

    @Test
    fun siAndCgAndFcKeepZeroDeltaAndDefaultFactor() {
        val cases = listOf(input().copy(b = 2) to "si", input().copy(postPhase = 1) to "si",
            input().copy(b = 3) to "cg", input().copy(b = 365) to "cg", input().copy(b = 500) to "cg",
            input().copy(b = 5, vr = 2, target = target.copy(item = "synthetic6")) to "cg",
            input().copy(b = 6, vr = 2, target = target.copy(item = "synthetic6")) to "fc")
        cases.forEach { (candidate, reason) ->
            val result = evaluator.decide(candidate)
            assertEquals(reason, result.rs)
            assertEquals(0L, result.dc)
            assertEquals(0L, result.da)
            assertEquals(1000, result.ef)
            if (reason == "si") assertNull(result.a)
            if (candidate.postPhase != 2) {
                assertNull(result.b)
                assertNull(result.fb)
            }
        }
        val fc = evaluator.decide(cases.last().first)
        assertEquals(5L, fc.fb)
        assertEquals(7L, fc.fa)
    }

    @Test
    fun statusAndUnknownReasonPrecedeIntervalAndCapGates() {
        assertEquals("ne", evaluator.decide(input(emptyList()).copy(b = 2)).rs)
        assertEquals("up", evaluator.decide(input().copy(mv = null, b = 2)).rs)
        val fc = input().copy(b = 6, target = target.copy(item = "synthetic6"))
        assertEquals("sd", evaluator.decide(fc.copy(pl = null)).rs)
    }

    @Test
    fun earlyReasonsStillComputeFullStatusAndCountsAndNeverAdjustedIntervals() {
        listOf(input().copy(pm = 2), input().copy(grade = 2), input().copy(grade = 4),
            input().copy(ph = 1), input().copy(priorSameKeyVerifiedSuccesses = 0), input().copy(pl = null)).forEach {
            val result = evaluator.decide(it)
            assertEquals("e", result.st)
            assertEquals(3L, result.ne)
            assertEquals(3, result.ns)
            assertNull(result.a)
            assertNull(result.fa)
            assertEquals(0L, result.dc)
        }
    }

    companion object {
        private const val DAY = 86_400_000L
    }
}
