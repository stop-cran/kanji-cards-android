package io.github.stopcran.kanji.core.draw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class StrokeAssignmentTest {
    @Test
    fun assignmentEscapesGreedyThreeCycleAndKeepsUnmatchedEndpoints() {
        val costs = listOf(
            listOf(0.01, 0.02, null),
            listOf(null, 0.01, 0.02),
            listOf(0.02, null, 0.16),
            listOf(null, null, null),
        )
        assertEquals(setOf(0 to 1, 1 to 2, 2 to 0), strokeAssignment(costs, 3, 0.085).toSet())
        assertTrue(strokeAssignment(emptyList(), 3, 0.085).isEmpty())
        assertTrue(strokeAssignment(listOf(emptyList()), 0, 0.085).isEmpty())
    }

    @Test
    fun agreesWithExhaustiveObjectiveOnSmallSparseRectangles() {
        val random = Random(176)
        repeat(150) {
            val rows = random.nextInt(1, 6)
            val columns = random.nextInt(1, 6)
            val costs = List(rows) { List(columns) { if (random.nextBoolean()) null else random.nextDouble(0.0, 0.25) } }
            fun exhaustive(row: Int, used: Set<Int>): Double {
                if (row == rows) return (columns - used.size) * 0.085
                val options = (0 until columns).filter { it !in used && costs[row][it] != null }
                return minOf(
                    0.085 + exhaustive(row + 1, used),
                    options.minOfOrNull { costs[row][it]!! + exhaustive(row + 1, used + it) } ?: Double.POSITIVE_INFINITY,
                )
            }
            val actual = strokeAssignment(costs, columns, 0.085)
            val objective = actual.sumOf { (d, r) -> costs[d][r]!! } + (rows + columns - 2 * actual.size) * 0.085
            assertEquals(exhaustive(0, emptySet()), objective, 1e-10)
        }
    }
}
