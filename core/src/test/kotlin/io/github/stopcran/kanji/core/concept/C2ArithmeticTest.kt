package io.github.stopcran.kanji.core.concept

import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.Fsrs
import io.github.stopcran.kanji.core.srs.Grade
import io.github.stopcran.kanji.core.srs.SrsState
import java.math.BigInteger
import java.time.Instant
import kotlin.math.roundToLong
import org.junit.Assert.*
import org.junit.Test

class C2ArithmeticTest {
    private val fsrs = Fsrs()
    private val t0 = Instant.ofEpochMilli(1767225600000)
    private val review = SrsState(CardPhase.Review, 10.0, 5.0, t0.plusSeconds(10 * 86400), t0, 3, 0)
    private val inverse = BigInteger.valueOf(-7046029254386353131L)
        .mod(BigInteger.ONE.shiftLeft(64)).modInverse(BigInteger.ONE.shiftLeft(64)).toLong()

    @Test
    fun frozenSeedVectorsIncludeJavaUtf16AndNegativeIntWidening() {
        assertEquals(-1602349800L, Fsrs.seed("synthetic0", "CounterChoose", 2))
        assertEquals(-1602349799L, Fsrs.seed("synthetic0", "CounterChoose", 3))
        assertEquals(102L, fsrs.fuzzed(100, Fsrs.seed("synthetic0", "CounterChoose", 2)))
        assertEquals(99L, fsrs.fuzzed(100, Fsrs.seed("synthetic0", "CounterChoose", 3)))
        assertEquals(-2072426210L, Fsrs.seed("synthetic6", "CounterChoose", 2))
        val boundary = Fsrs.seed("synthetic6", "CounterChoose", 2)
        assertEquals(5L, fsrs.fuzzed(6, boundary))
        assertEquals(7L, fsrs.fuzzed(7, boundary))
        assertEquals(8L, fsrs.fuzzed(8, boundary))
        assertEquals(73713064L, Fsrs.seed("\u00e9", "Grammar", 0))
        assertEquals(-1782490205L, Fsrs.seed("\uD842\uDFB7x", "Grammar", 1))
        assertEquals("f1", Fsrs.FUZZ_ALGORITHM_ID)
        assertEquals("c1", Fsrs.CONFIG_ID)
        assertEquals(36500, fsrs.maxIntervalDays)
    }

    @Test
    fun k1NewGood() {
        val seed = Fsrs.seed("synthetic0", "CounterChoose", 0)
        assertEquals(-1602349802L, seed)
        val result = fsrs.review(SrsState(), Grade.Good, t0, fuzzSeed = seed)
        assertState(result, 0x4009624dd2f1a9fc, 0x401521367d3c7fc6, 1767484800000, 1, 0, CardPhase.Review)
        assertIntervals(result, seed, 3, 3)
    }

    @Test
    fun k2NewGoodWithOneDayCap() {
        val seed = Fsrs.seed("synthetic0", "CounterChoose", 0)
        val result = fsrs.review(SrsState(), Grade.Good, t0, firstSuccessCapDays = 1.0, fuzzSeed = seed)
        assertState(result, 1.0.toRawBits(), 0x401521367d3c7fc6, 1767312000000, 1, 0, CardPhase.Review)
        assertIntervals(result, seed, 1, 1)
    }

    @Test
    fun k3ReviewGood() {
        val seed = Fsrs.seed("g-ex-1", "Grammar", 3)
        assertEquals(-781457665L, seed)
        val result = fsrs.review(review, Grade.Good, t0.plusSeconds(10 * 86400), fuzzSeed = seed)
        assertState(result, 0x40407a25528faa90, 0x4013f7a2fe440474, 1770854400000, 4, 0, CardPhase.Review)
        assertIntervals(result, seed, 33, 32)
    }

    @Test
    fun k4ReviewHard() {
        val seed = Fsrs.seed("g-ex-1", "Grammar", 3)
        val result = fsrs.review(review, Grade.Hard, t0.plusSeconds(10 * 86400), fuzzSeed = seed)
        assertState(result, 0x402ea0b916b11124, 0x4017329ecd5cdbdc, 1769385600000, 4, 0, CardPhase.Review)
        assertIntervals(result, seed, 15, 15)
    }

    @Test
    fun k5ReviewEasy() {
        val seed = Fsrs.seed("g-ex-1", "Grammar", 3)
        val result = fsrs.review(review, Grade.Easy, t0.plusSeconds(10 * 86400), fuzzSeed = seed)
        assertState(result, 0x4053a83bf0cbf6a7, 0x4010bca72f2b2d0d, 1774742400000, 4, 0, CardPhase.Review)
        assertIntervals(result, seed, 79, 77)
    }

    @Test
    fun k6ReviewAgain() {
        val result = fsrs.review(review, Grade.Again, t0.plusSeconds(10 * 86400), fuzzSeed = Fsrs.seed("g-ex-1", "Grammar", 3))
        assertState(result, 0x4000dc8fdb050631, 0x401a6d9a9c75b343, 1768090200000, 4, 1, CardPhase.Learning)
    }

    @Test
    fun k7ShortTermGood() {
        val seed = Fsrs.seed("g-ex-1", "Grammar", 3)
        val result = fsrs.review(review, Grade.Good, t0.plusSeconds(2 * 3600), fuzzSeed = seed)
        assertState(result, 0x402c27c9e2f6f56a, 0x4013f7a2fe440474, 1768442400000, 4, 0, CardPhase.Review)
        assertIntervals(result, seed, 14, 14)
    }

    @Test
    fun k8LongIntervalGood() {
        val seed = Fsrs.seed("synthetic6", "CounterType", 9)
        assertEquals(-608119352L, seed)
        val state = review.copy(stability = 300.0, difficulty = 3.0, reps = 9, lapses = 1)
        val result = fsrs.review(state, Grade.Good, t0.plusSeconds(300 * 86400L), fuzzSeed = seed)
        assertState(result, 0x408c811e000bbe5b, 0x4008021d6fa10538, 1869955200000, 10, 1, CardPhase.Review)
        assertIntervals(result, seed, 912, 889)
    }

    @Suppress("LongParameterList")
    private fun assertState(result: SrsState, sBits: Long, dBits: Long, due: Long, reps: Int, lapses: Int, phase: CardPhase) {
        assertEquals(sBits, result.stability.toRawBits())
        assertEquals(dBits, result.difficulty.toRawBits())
        assertEquals(due, result.due.toEpochMilli())
        assertEquals(reps, result.reps)
        assertEquals(lapses, result.lapses)
        assertEquals(phase, result.phase)
    }

    private fun assertIntervals(result: SrsState, seed: Long, b: Long, fb: Long) {
        assertEquals(b, fsrs.intervalDays(result.stability))
        assertEquals(fb, fsrs.fuzzed(b, seed))
    }

    @Test
    fun exposingFsrsDoesNotChangeExistingSchedulingIncludingCustomMaximumAndNullSeed() {
        for (maximum in listOf(10, 36500)) {
            val scheduler = Fsrs(maxIntervalDays = maximum)
            for (days in listOf(1L, 2, 3, 6, 7, 100, 36500)) {
                for (seed in listOf(null, Long.MIN_VALUE, -1782490205L, 0L, Int.MAX_VALUE.toLong())) {
                    assertEquals(legacyFuzz(days, seed, maximum), scheduler.fuzzed(days, seed))
                }
            }
            var state = SrsState()
            var time = t0
            for (grade in listOf(Grade.Good, Grade.Hard, Grade.Easy, Grade.Again, Grade.Good)) {
                val seed = Fsrs.seed("water", "Quiz", state.reps)
                val next = scheduler.review(state, grade, time, fuzzSeed = seed)
                val due = if (grade == Grade.Again) time.plusSeconds(600) else {
                    time.plusSeconds(legacyFuzz(scheduler.intervalDays(next.stability), seed, maximum) * 86400)
                }
                assertEquals(due, next.due)
                state = next
                time = due
            }
        }
    }

    private fun legacyFuzz(days: Long, seed: Long?, maximum: Int): Long {
        if (seed == null || days < 3) return days
        val spread = if (days < 7) 0.10 else 0.05
        val unit = ((seed * -7046029254386353131L) ushr 11).toDouble() / (1L shl 53).toDouble()
        return (days * (1 + spread * (2 * unit - 1))).roundToLong().coerceIn(2L, maximum.toLong())
    }

    @Test
    fun floorGridExactlyReproducesCgFcAndFactorBounds() {
        var cg = 0
        var fc = 0
        for (i in 0 until 1000) {
            val seed = gridSeed((i + 0.5) / 1000)
            for (b in 3L..365L) {
                val a = minOf(13 * b / 10, b + 30, 365, fsrs.maxIntervalDays.toLong())
                val fb = fsrs.fuzzed(b, seed)
                val fa = fsrs.fuzzed(a, seed)
                if (a <= b || fa <= fb) cg++ else if (10 * fa > 13 * fb) fc++ else {
                    assertTrue(10 * fa <= 13 * fb)
                    assertTrue((2000 * a + b) / (2 * b) <= 1300)
                }
            }
        }
        assertEquals(2180, cg)
        assertEquals(17211, fc)
    }

    @Test
    fun disclosedHalfUpComparisonGridIsNotTheProductionPolicy() {
        var cg = 0
        var largestFactor = 0L
        for (i in 0..2000) {
            val unit = i / 2000.0
            for (b in 3L..364L) {
                val a = minOf((13 * b + 5) / 10, b + 30, 365)
                val fb = fuzzAtUnit(b, unit)
                val fa = fuzzAtUnit(a, unit)
                if (a <= b || fa <= fb) cg++
                largestFactor = maxOf(largestFactor, (2000 * a + b) / (2 * b))
                assertTrue(5 * fa <= 8 * fb)
            }
        }
        assertEquals(25, cg)
        assertEquals(1400L, largestFactor)
        assertEquals(listOf(4L, 7L, 8L, 13L), listOf(3L, 5L, 6L, 10L).map { (13 * it + 5) / 10 })
    }

    private fun fuzzAtUnit(days: Long, unit: Double): Long {
        val spread = if (days < 7) 0.10 else 0.05
        return (days * (1 + spread * (2 * unit - 1))).roundToLong().coerceIn(2, 36500)
    }

    // Invert the odd multiplier mod 2^64 to exercise real Fsrs.fuzzed at each midpoint.
    private fun gridSeed(unit: Double): Long {
        val bits = (unit * (1L shl 53).toDouble()).toLong() shl 11
        return bits * inverse
    }
}
