package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.QueueBuilder
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.telemetry.QueueMeta
import io.github.stopcran.kanji.core.telemetry.QueueOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

class QueueOriginTest {
    private val now = Instant.parse("2026-01-10T12:00:00Z")
    private val ids = (1..30).map { "k$it" }
    private val states: Map<String, SrsState> = ids.mapIndexedNotNull { i, id ->
        when (i % 5) {
            0 -> null
            1 -> id to SrsState(CardPhase.Review, 3.0, 5.0, now.minus(Duration.ofHours(i.toLong())), now.minus(Duration.ofDays(4)), 2, 0)
            2 -> id to SrsState(CardPhase.Learning, 0.5, 6.0, now.minus(Duration.ofMinutes(i.toLong())), now.minus(Duration.ofHours(2)), 1, 1)
            3 -> id to SrsState(CardPhase.Review, 9.0, 4.0, now.plus(Duration.ofHours(i.toLong())), now.minus(Duration.ofDays(3)), 3, 0)
            else -> id to SrsState()
        }
    }.toMap()

    // Recorded from the pre-origin QueueBuilder: adding origins must not change any RNG draw or order.
    @Test
    fun fixedSeedSequencesAreUnchanged() {
        assertEquals(BUILD_SEED_7, QueueBuilder.build(ids, states, now, 5, rnd = Random(7)).map { it.kanji })
        assertEquals(BUILD_SEED_42, QueueBuilder.build(ids, states, now, 3, limit = 12, rnd = Random(42)).map { it.kanji })
        assertEquals(EXTRA_SEED_7, QueueBuilder.extra(ids, states, now, limit = 20, rnd = Random(7)).map { it.kanji })
    }

    @Test
    fun ordinaryQueueLabelsDueRelearnAndNew() {
        val queue = QueueBuilder.build(ids, states, now, 4, rnd = Random(3))
        for (item in queue) {
            val expected = when (states[item.kanji]?.phase) {
                CardPhase.Review -> QueueOrigin.Due
                CardPhase.Learning -> QueueOrigin.Relearn
                else -> QueueOrigin.New
            }
            assertEquals(item.kanji, expected, item.origin)
        }
        assertEquals(4, queue.count { it.origin == QueueOrigin.New })
        assertTrue(queue.any { it.origin == QueueOrigin.Relearn })
    }

    @Test
    fun extraQueueLabelsGroups() {
        val queue = QueueBuilder.extra(ids, states, now, limit = 30, rnd = Random(5))
        for (item in queue) {
            val s = states[item.kanji]
            val expected = when {
                s == null || s.phase == CardPhase.New -> QueueOrigin.ExtraFresh
                s.due.isAfter(now) -> QueueOrigin.ExtraUpcoming
                else -> QueueOrigin.ExtraOverdue
            }
            assertEquals(item.kanji, expected, item.origin)
        }
        val meta = QueueMeta.of(queue)
        assertEquals((0 until queue.size).toList(), queue.map { meta.getValue(it.kanji).position })
        assertTrue(queue.filter { it.origin == QueueOrigin.ExtraFresh }.all { meta.getValue(it.kanji).chargedToAllowance })
        assertFalse(queue.filter { it.origin == QueueOrigin.ExtraUpcoming }.any { meta.getValue(it.kanji).chargedToAllowance })
    }

    private companion object {
        val BUILD_SEED_7 = listOf(
            "k17", "k28", "k23", "k8", "k2", "k22", "k27", "k21", "k30", "k25", "k13", "k26", "k3", "k18", "k7", "k12", "k6",
        )
        val BUILD_SEED_42 = listOf("k28", "k27", "k20", "k8", "k25", "k22", "k3", "k13", "k17", "k23", "k18", "k12")
        val EXTRA_SEED_7 = listOf(
            "k17", "k28", "k23", "k8", "k2", "k22", "k27", "k13", "k3", "k18", "k7", "k12", "k21", "k30", "k25", "k26", "k6", "k5", "k20", "k11",
        )
    }
}
