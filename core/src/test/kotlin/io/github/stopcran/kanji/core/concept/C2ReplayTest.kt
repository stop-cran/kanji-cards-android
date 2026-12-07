package io.github.stopcran.kanji.core.concept

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class C2ReplayTest {
    private val evaluator = C2Evaluator()
    private val start = Instant.parse("2026-01-10T12:00:00Z").toEpochMilli()
    private val anchored = ReplaySuccess("session", start, listOf(start, start + 1))
    private fun input(successes: List<ReplaySuccess> = listOf(anchored)) = G2ReplayInput(
        rs = "fr", zone = "UTC", verifiedSuccesses = 0, priorSuccesses = successes,
        coverageStart = "2026-01-01", prunedThrough = null, eventsTruncated = false,
    )

    @Test
    fun noPriorOrNeverWrittenSuccessesRemainEvaluableAfterPruningAndTruncation() {
        listOf(emptyList(), listOf(ReplaySuccess(null, null)), listOf(anchored)).forEach { rows ->
            val candidate = input(rows).copy(coverageStart = null, prunedThrough = "2026-02-01", eventsTruncated = true)
            assertTrue(evaluator.replayEvaluable(candidate))
        }
        assertTrue(evaluator.replayEvaluable(input(emptyList()).copy(eventsTruncated = true)))
        assertTrue(evaluator.replayEvaluable(input(listOf(ReplaySuccess(null, null))).copy(prunedThrough = "2026-02-01")))
    }

    @Test
    fun missingNonNullSessionIsInconclusiveRegardlessOfPruning() {
        val unresolved = input(listOf(ReplaySuccess("missing", null)))
        assertFalse(evaluator.replayEvaluable(unresolved))
        assertFalse(evaluator.replayEvaluable(unresolved.copy(prunedThrough = "2025-01-01")))
        assertFalse(evaluator.replayEvaluable(unresolved.copy(eventsTruncated = true)))
    }

    @Test
    fun preCoverageSuccessIsExcludedAndMixedAnchorUsesOnlyAnchoredSession() {
        val old = anchored.copy(startedAtMs = Instant.parse("2025-12-28T12:00:00Z").toEpochMilli())
        assertTrue(evaluator.replayEvaluable(input(listOf(old)).copy(prunedThrough = "2026-02-01", eventsTruncated = true)))
        assertTrue(evaluator.replayEvaluable(input(listOf(old, anchored)).copy(prunedThrough = "2026-01-07")))
        assertFalse(evaluator.replayEvaluable(input(listOf(old, anchored)).copy(prunedThrough = "2026-01-08")))
        val boundary = anchored.copy(startedAtMs = Instant.parse("2025-12-30T12:00:00Z").toEpochMilli())
        assertFalse(evaluator.replayEvaluable(input(listOf(boundary)).copy(prunedThrough = "2025-12-28")))
    }

    @Test
    fun pruneAnchorIsSessionStartNotReviewDateAndUsesStrictTwoDateSlack() {
        assertTrue(evaluator.replayEvaluable(input().copy(prunedThrough = "2026-01-07")))
        assertFalse(evaluator.replayEvaluable(input().copy(prunedThrough = "2026-01-08")))
        assertFalse(evaluator.replayEvaluable(input().copy(prunedThrough = "2026-01-09")))
        val longOpen = anchored.copy(retainedLinkTimes = listOf(start, start + 20 * DAY))
        assertFalse(evaluator.replayEvaluable(input(listOf(longOpen)).copy(prunedThrough = "2026-01-15")))
    }

    @Test
    fun truncationComparesInstantsNotDatesAndRequiresFirstRetainedInstant() {
        listOf("UTC", "+14:00", "-12:00").forEach { zone ->
            assertTrue(evaluator.replayEvaluable(input().copy(zone = zone, eventsTruncated = true, truncatedBeforeAtMs = start - 1)))
            assertFalse(evaluator.replayEvaluable(input().copy(zone = zone, eventsTruncated = true, truncatedBeforeAtMs = start)))
            assertFalse(evaluator.replayEvaluable(input().copy(zone = zone, eventsTruncated = true, truncatedBeforeAtMs = start + 1)))
        }
        assertFalse(evaluator.replayEvaluable(input().copy(eventsTruncated = true)))
    }

    @Test
    fun retainedBackwardDatedLinkOfAnchoredSessionIsInconclusive() {
        assertFalse(evaluator.replayEvaluable(input(listOf(anchored.copy(retainedLinkTimes = listOf(start - 1))))))
        assertTrue(evaluator.replayEvaluable(input(listOf(anchored.copy(retainedLinkTimes = listOf(start))))))
        val later = anchored.copy(sessionId = "later", startedAtMs = start + DAY, retainedLinkTimes = listOf(start - 1))
        assertFalse(evaluator.replayEvaluable(input(listOf(anchored, later))))
    }

    @Test
    fun rowsPastFrRequireTwoVerifiedSuccessesAndEarlierRowsDoNot() {
        listOf("sd", "if", "tu", "tw", "up", "um", "am", "sm", "ne", "si", "cg", "fc", "el").forEach { reason ->
            assertFalse(evaluator.replayEvaluable(input().copy(rs = reason, verifiedSuccesses = 1)))
            assertTrue(evaluator.replayEvaluable(input().copy(rs = reason, verifiedSuccesses = 2)))
        }
        listOf("tr", "pm", "ck", "gr", "nr").forEach {
            assertTrue(evaluator.replayEvaluable(input().copy(rs = it)))
        }
    }

    companion object {
        private const val DAY = 86_400_000L
    }
}
