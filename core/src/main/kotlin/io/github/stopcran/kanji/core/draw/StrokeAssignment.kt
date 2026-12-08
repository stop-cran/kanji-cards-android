package io.github.stopcran.kanji.core.draw

/**
 * Minimum-cost rectangular assignment. Every row has its own unmatched alternative; unassigned columns
 * also cost [unmatched]. Null edges are forbidden. Stroke order is deliberately absent from the objective.
 */
internal fun strokeAssignment(costs: List<List<Double?>>, columns: Int, unmatched: Double): List<Pair<Int, Int>> =
    StrokeAssignment(costs, columns, unmatched).solve()

private class StrokeAssignment(private val costs: List<List<Double?>>, private val columns: Int, private val unmatched: Double) {
    private val rows = costs.size
    private val width = columns + rows
    private val u = DoubleArray(rows + 1)
    private val v = DoubleArray(width + 1)
    private val owner = IntArray(width + 1)
    private val previous = IntArray(width + 1)

    fun solve(): List<Pair<Int, Int>> {
        for (row in 1..rows) augment(row)
        return (1..columns).filter { owner[it] != 0 }.map { owner[it] - 1 to it - 1 }
    }

    private fun augment(row: Int) {
        owner[0] = row
        var column = 0
        val distance = DoubleArray(width + 1) { Double.POSITIVE_INFINITY }
        val visited = BooleanArray(width + 1)
        do {
            visited[column] = true
            val next = relax(column, visited, distance)
            val delta = distance[next]
            for (j in 0..width) {
                if (visited[j]) {
                    u[owner[j]] += delta
                    v[j] -= delta
                } else distance[j] -= delta
            }
            column = next
        } while (owner[column] != 0)
        do {
            val before = previous[column]
            owner[column] = owner[before]
            column = before
        } while (column != 0)
    }
    private fun relax(column: Int, visited: BooleanArray, distance: DoubleArray): Int {
        val current = owner[column]
        var next = 0
        var best = Double.POSITIVE_INFINITY
        for (j in 1..width) if (!visited[j]) {
            val edge = if (j <= columns) costs[current - 1][j - 1]?.minus(unmatched)
                ?: Double.POSITIVE_INFINITY else unmatched
            val reduced = edge - u[current] - v[j]
            if (reduced < distance[j]) {
                distance[j] = reduced
                previous[j] = column
            }
            if (distance[j] < best) {
                best = distance[j]
                next = j
            }
        }
        return next
    }
}
