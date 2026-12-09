package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.core.draw.StrokeMatcher
import java.io.File
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in, reference-only synthetic sweep of the production Kanji grading path (#180); see
 * `src/test/resources/kanji-synthetic/README.md#broad-sweep`. Every deliberately erroneous variant of every reference
 * in a content checkout is graded as `DrawViewModel.check` does, and the per-variant verdicts plus a summary are
 * written outside the repository. Skipped unless `KANJI_CARDS_SWEEP_CONTENT` and `KANJI_CARDS_SWEEP_OUT` are set.
 */
class KanjiGradingSweepTest {
    private val adapter = KanjiGradingSweepAdapter(StrokeMatcher())

    @Test
    fun sweep() {
        val contentPath = System.getenv("KANJI_CARDS_SWEEP_CONTENT")
        val outPath = System.getenv("KANJI_CARDS_SWEEP_OUT")
        assumeTrue(
            "set KANJI_CARDS_SWEEP_CONTENT and KANJI_CARDS_SWEEP_OUT",
            !contentPath.isNullOrBlank() && !outPath.isNullOrBlank(),
        )
        val root = File(contentPath!!)
        val out = File(outPath!!)
        require(root.isAbsolute && out.isAbsolute) { "sweep paths must be absolute" }
        val repo = File(System.getProperty("user.dir")).absoluteFile.parentFile.canonicalFile
        require(!out.canonicalFile.startsWith(repo)) { "sweep output must stay outside the repository: $out" }
        out.mkdirs()
        val limit = System.getenv("KANJI_CARDS_SWEEP_LIMIT")?.toIntOrNull()

        val parsed = ContentParser.parse(PublishableContentFixture.load(root))
        val refs = parsed.kanji.mapNotNull { card ->
            parsed.strokes[card.kanji]?.let { data ->
                Ref(card.kanji, data.strokes.map { s -> s.points.map { Pt(it[0], it[1]) } }, data.orderVariants)
            }
        }.distinctBy { it.kanji }.sortedBy { it.kanji }
        val pool = refs.groupBy { it.strokes.size }.mapValues { (_, v) -> v.map { it.kanji to it.strokes } }
        val selected = if (limit != null) refs.take(limit) else refs

        val started = System.nanoTime()
        val rows = selected.parallelStream().map { ref -> sweepOne(ref, refs, pool.getValue(ref.strokes.size)) }
            .toList().flatten()
        val seconds = (System.nanoTime() - started) / 1e9

        File(out, "variants.tsv").printWriter().use { w ->
            w.println("id\tcategory\tambiguity\tmatchClean\tfitCost\tissueCount\tissues\tnull\tempty\tother\ttarget\tgate")
            rows.forEach { w.println(it.line()) }
        }
        val corpus = Corpus(revision(root), revision(repo), refs.size, refs.count { it.orderVariants.isNotEmpty() }, selected.size)
        File(out, "summary.md").writeText(summary(corpus, rows, seconds))
        assertEquals(selected.size, rows.count { it.category == "control" })
        // Frame parity with KanjiSyntheticMatchTest: 牛's plain reference matches 午 cleanly and the gate names 牛.
        if (selected.any { it.kanji == "午" } && refs.any { it.kanji == "牛" }) {
            val row = rows.single { it.id == "午|lookalike:牛" }
            assertTrue(row.line(), row.matchClean && row.gate == "牛")
        }
    }

    private fun revision(dir: File): String {
        val head = git(dir, "rev-parse", "HEAD")
        val dirty = git(dir, "status", "--porcelain")
        return when {
            head.isNullOrEmpty() -> "unknown"
            dirty == null -> "$head (status unknown)"
            dirty.isEmpty() -> head
            else -> "$head (dirty)"
        }
    }

    private data class Ref(val kanji: String, val strokes: List<Stroke>, val orderVariants: List<List<Int>>)

    private data class Corpus(val revision: String, val app: String, val total: Int, val withVariants: Int, val swept: Int)

    /** One deliberately edited drawing; [other] names the lookalike whose reference was drawn. */
    private data class Variant(
        val id: String,
        val category: String,
        val ambiguity: String,
        val drawn: List<Stroke>,
        val other: String? = null,
    )

    private data class Row(
        val id: String,
        val category: String,
        val ambiguity: String,
        val matchClean: Boolean,
        val fitCost: Double,
        val issueCount: Int,
        val issues: String,
        /** Outcomes with candidates null (ML Kit unavailable), empty, the lookalike/other kanji on top, and the target on top. */
        val outcomes: List<DrawOutcome?>,
        val gate: String?,
    ) {
        fun line(): String {
            val cost = "%.4f".format(java.util.Locale.ROOT, fitCost)
            val verdicts = outcomes.map { it ?: "-" }
            return (listOf(id, category, ambiguity, matchClean, cost, issueCount, issues) + verdicts + listOf(gate ?: "-"))
                .joinToString("\t")
        }
    }

    private fun sweepOne(ref: Ref, all: List<Ref>, pool: List<Pair<String, List<Stroke>>>): List<Row> {
        val variants = listOf(Variant("control", "control", "", ref.strokes)) +
            missing(ref.strokes) + extras(ref.strokes) + swaps(ref) + reversals(ref.strokes) + joins(ref.strokes) +
            lookalikes(ref, all)
        return variants.map { grade(ref, it, pool) }
    }

    private fun missing(s: List<Stroke>): List<Variant> = if (s.size < 2) emptyList() else s.indices.map { i ->
        Variant("missing:${i + 1}", "missing", if (s[i].len() < SHORT) "short-stroke" else "", s.filterIndexed { k, _ -> k != i })
    }

    private fun extras(s: List<Stroke>) = listOf(
        Variant("extra:tick", "extra", "", s + listOf(listOf(Pt(100.0, 100.0), Pt(104.0, 104.0)))),
        Variant("extra:duplicate1", "extra", "", s + listOf(s[0].map { Pt(it.x + 6, it.y + 6) })),
        Variant("extra:diagonal", "extra", "", s + listOf(listOf(Pt(10.0, 10.0), Pt(99.0, 99.0)))),
    )

    private fun swaps(ref: Ref): List<Variant> {
        val s = ref.strokes
        val n = s.size
        val pairs = (0 until n - 1).map { it to it + 1 } + if (n >= 3) listOf(0 to n - 1) else emptyList()
        return pairs.map { (a, b) ->
            val order = (0 until n).map { if (it == a) b else if (it == b) a else it }
            val declared = order.map { it + 1 } in ref.orderVariants
            val similar = meanDist(s[a], s[b]) < SIMILAR
            Variant("swap:${a + 1}-${b + 1}", if (declared) "declared-order" else "swap",
                if (similar) "near-identical" else "", order.map { s[it] })
        }
    }

    private fun reversals(s: List<Stroke>): List<Variant> = s.indices.map { i ->
        val tiny = s[i].len() < SHORT || dist(s[i].first(), s[i].last()) < 0.15 * s[i].len()
        Variant("reversed:${i + 1}", "reversed", if (tiny) "tiny-or-closed" else "",
            s.mapIndexed { k, st -> if (k == i) st.reversed() else st })
    }

    private fun joins(s: List<Stroke>): List<Variant> = (0 until s.size - 1).map { i ->
        val near = dist(s[i].last(), s[i + 1].first()) < 3
        Variant("joined:${i + 1}+${i + 2}", "joined", if (near) "touching" else "",
            s.take(i) + listOf(s[i] + s[i + 1]) + s.drop(i + 2))
    }

    /** Every same-count kanji's plain reference drawn when [ref] is asked. */
    private fun lookalikes(ref: Ref, all: List<Ref>): List<Variant> =
        all.filter { it.kanji != ref.kanji && it.strokes.size == ref.strokes.size }
            .map { Variant("lookalike:${it.kanji}", "lookalike", "", it.strokes, it.kanji) }

    private fun grade(ref: Ref, v: Variant, pool: List<Pair<String, List<Stroke>>>): Row {
        // References stay in the 109-unit box as in DrawViewModel; only the drawing is in canvas pixels.
        val drawn = v.drawn.map { s -> s.map { canvas(it.x, it.y) } }
        val match = adapter.match(ref.strokes, ref.orderVariants, drawn)
        val issues = match.issues.map { it.type }.distinct().sorted().joinToString(",")
        var gate: String? = null
        val modes = listOf(null, emptyList(), v.other?.let { listOf(it) }, listOf(ref.kanji))
        val outcomes = modes.mapIndexed { k, candidates ->
            if (k == 2 && candidates == null) return@mapIndexed null
            val (outcome, hit) = adapter.outcome(ref.kanji, match, drawn, pool, candidates)
            if (hit != null) gate = hit
            outcome
        }
        return Row("${ref.kanji}|${v.id}", v.category, v.ambiguity, match.clean, match.fitCost, match.issues.size, issues, outcomes, gate)
    }

    private fun summary(corpus: Corpus, rows: List<Row>, seconds: Double): String = buildString {
        appendLine("# Kanji grading sweep")
        appendLine()
        appendLine(
            "Content revision: `${corpus.revision}`; app revision: `${corpus.app}`; kanji with strokes: ${corpus.total} " +
                "(declared order variants: ${corpus.withVariants}); swept: ${corpus.swept}; " +
                "variants: ${rows.size}; seconds: ${"%.1f".format(seconds)}",
        )
        appendLine()
        appendLine(
            "Clean counts by candidate mode (null = recogniser unavailable, empty, other = lookalike on top, " +
                "target = asked kanji on top); pass null = Clean or Mistakes (a pass) with the recogniser unavailable.",
        )
        appendLine()
        appendLine("| category | ambiguity | attempts | match clean | Clean null | Clean empty | Clean other | Clean target | pass null |")
        appendLine("|---|---|---|---|---|---|---|---|---|")
        rows.groupBy { it.category to it.ambiguity }.toSortedMap(compareBy({ it.first }, { it.second })).forEach { (key, g) ->
            fun clean(k: Int) = g.count { it.outcomes[k] == DrawOutcome.Clean }
            val other = if (key.first == "lookalike") clean(2).toString() else "-"
            val cells = listOf(
                key.first, key.second.ifEmpty { "-" }, g.size, g.count { it.matchClean }, clean(0), clean(1), other, clean(3),
                g.count { it.outcomes[0] != DrawOutcome.NotRecognized },
            )
            appendLine(cells.joinToString(" | ", "| ", " |"))
        }
        appendLine()
        appendLine("Erroneous variants graded Clean in any mode except target-on-top:")
        appendLine()
        rows.filter { r -> r.category != "control" && r.category != "declared-order" && r.outcomes.take(3).any { it == DrawOutcome.Clean } }
            .ifEmpty { appendLine("- none"); emptyList() }
            .forEach { appendLine("- `${it.line()}`") }
        appendLine()
        appendLine("Controls (exact reference copies) not graded Clean with the target on top:")
        appendLine()
        rows.filter { it.category == "control" && it.outcomes[3] != DrawOutcome.Clean }
            .ifEmpty { appendLine("- none"); emptyList() }
            .forEach { appendLine("- `${it.line()}`") }
        appendLine()
        appendLine("Closest lookalike pairs by issue count (plain reference of the other kanji drawn for the asked one):")
        appendLine()
        rows.filter { it.category == "lookalike" }.sortedWith(compareBy({ it.issueCount }, { it.id })).take(NEAREST)
            .forEach { appendLine("- `${it.line()}`") }
    }

    /** Trimmed stdout, or null if git fails. */
    private fun git(root: File, vararg args: String): String? = runCatching {
        val p = ProcessBuilder("git", "-C", root.absolutePath, *args).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText().trim()
        text.takeIf { p.waitFor() == 0 }
    }.getOrNull()

    private fun Stroke.len(): Double = zipWithNext().sumOf { (a, b) -> dist(a, b) }

    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)

    /** Mean distance in reference units between two strokes resampled to 32 points by arc length. */
    private fun meanDist(a: Stroke, b: Stroke): Double {
        val ra = resample(a)
        val rb = resample(b)
        return ra.indices.sumOf { dist(ra[it], rb[it]) } / ra.size
    }

    private fun resample(s: Stroke, n: Int = 32): Stroke {
        val cum = DoubleArray(s.size)
        for (i in 1 until s.size) cum[i] = cum[i - 1] + dist(s[i - 1], s[i])
        val total = cum.last()
        if (total < 1e-9) return List(n) { s.first() }
        var j = 1
        return List(n) { k ->
            val t = total * k / (n - 1)
            while (j < s.size - 1 && cum[j] < t) j++
            val seg = cum[j] - cum[j - 1]
            val f = if (seg < 1e-12) 0.0 else ((t - cum[j - 1]) / seg).coerceIn(0.0, 1.0)
            Pt(s[j - 1].x + (s[j].x - s[j - 1].x) * f, s[j - 1].y + (s[j].y - s[j - 1].y) * f)
        }
    }

    private companion object {
        /** Reference (109-unit, y-down) to a 300 px canvas, as in `kanji-synthetic/gen.py`. */
        const val SCALE = 240.0 / 109.0
        fun canvas(x: Double, y: Double) = Pt(30 + x * SCALE, 30 + y * SCALE)

        /** MatcherConfig.shortStroke, in reference units. */
        const val SHORT = 14.0

        /** Heuristic: mean point distance under MatcherConfig.matchLimit (0.17) of the 109-unit box. */
        const val SIMILAR = 0.17 * 109

        const val NEAREST = 15
    }
}
