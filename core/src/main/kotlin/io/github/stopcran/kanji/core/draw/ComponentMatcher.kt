package io.github.stopcran.kanji.core.draw

/**
 * Matching against a composed reference (see [StrokeMatcher.match] with components). The whole drawing is first fitted
 * as usual, only to decide which drawn strokes belong to which glyph. Each glyph is then matched in its solo frame with
 * the ordinary tolerances, trying which of its drawn strokes are voicing marks; the marks are judged by [MarkJudge].
 * Order between marks and their glyph, and between glyphs, is checked last, so it never influences the assignment.
 */
internal class ComponentMatcher(private val matcher: StrokeMatcher) {
    /** One drawing in its three forms: the reference it is matched against, the raw strokes and their regularised copies. */
    private class Drawing(val reference: List<Stroke>, val raw: List<Stroke>, val regular: List<Stroke>, val global: FitTransform)

    /** Which drawn strokes of a glyph are taken as its marks and which as its base; [preferred] when the mark count is as expected. */
    private class Split(val marks: List<Int>, val base: List<Int>, val preferred: Boolean)

    private class Choice(
        val issues: List<StrokeIssue>,
        val matched: Int,
        val cost: Double,
        val split: Split,
        val links: Map<Int, List<Int>>,
        /** Raw drawing to the glyph's solo frame, as fitted on its base strokes. */
        val fit: FitTransform?,
    ) {
        val marks get() = split.marks
        val base get() = split.base
        val preferred get() = split.preferred
    }

    fun match(reference: List<Stroke>, raw: List<Stroke>, components: List<StrokeComponent>): MatchResult {
        val global = matcher.fitted(reference, raw)
        if (raw.isEmpty() || reference.isEmpty()) return global.result
        val regular = regularize(raw, matcher.cfg.smoothing, matcher.cfg.samples)
        val fit = global.result.fit ?: return global.result
        val drawing = Drawing(reference, raw, regular, fit)
        val glyphs = components.indices.filter { components[it].isGlyph }
        val owners = ownership(reference, regular.map(fit::apply), components, glyphs, global.links)
        val issues = ArrayList<StrokeIssue>()
        var matched = 0
        val placed = HashMap<Int, Choice>()
        for (g in glyphs) {
            val drawn = raw.indices.filter { owners[it] == g }
            val marks = components.indices.filter { components[it].owner == g && !components[it].isGlyph }
            val choice = best(drawing, components[g], marks.singleOrNull()?.let { components[it] }, drawn)
            placed[g] = choice
            issues += choice.issues
            matched += choice.matched
        }
        issues += markOrder(placed, glyphs) + glyphOrder(placed, glyphs)
        issues += layout(drawing, components, glyphs, placed)
        val sorted = issues.distinct().sortedWith(compareBy({ it.refIndex ?: Int.MAX_VALUE }, { it.type }))
        return MatchResult(sorted, reference.size, raw.size, matched, global.result.fitCost, overlayFit(components, placed) ?: fit)
    }

    /**
     * The main glyph's own frame (its base fit, mapped from solo back into the composed reference). The whole-drawing fit
     * would absorb a misplaced mark or small kana by squeezing the glyph, showing the wrong stroke as off.
     */
    private fun overlayFit(components: List<StrokeComponent>, placed: Map<Int, Choice>): FitTransform? {
        val main = components.indices.firstOrNull { components[it].kind == ComponentKind.Glyph } ?: return null
        val a = placed[main]?.fit ?: return null
        val t = components[main].toSolo
        return FitTransform(
            a.fromX, a.fromY, t.fromX + (a.toX - t.toX) / t.sx, t.fromY + (a.toY - t.toY) / t.sy, a.sx / t.sx, a.sy / t.sy,
        )
    }

    /** Glyph component index of each drawn stroke: the glyph of the reference stroke it was linked to, else the nearest glyph. */
    private fun ownership(
        reference: List<Stroke>,
        fitted: List<Stroke>,
        components: List<StrokeComponent>,
        glyphs: List<Int>,
        links: Map<Int, List<Int>>,
    ): IntArray {
        fun glyphOf(ref: Int): Int {
            val c = components.indexOfFirst { ref in it.strokes }
            return components[c].owner ?: c
        }
        if (glyphs.size == 1) return IntArray(fitted.size) { glyphs.single() }
        val boxes = glyphs.associateWith { g ->
            boxOf(components.filter { it === components[g] || it.owner == g }.flatMap { c -> c.strokes.map { reference[it] } })
        }
        return IntArray(fitted.size) { d ->
            links[d]?.firstOrNull()?.let(::glyphOf) ?: run {
                val c = boxOf(listOf(fitted[d]))
                glyphs.minBy { g -> boxes.getValue(g).let { b -> outside(b, c.cx, c.cy) } }
            }
        }
    }

    private fun outside(b: Box, x: Double, y: Double): Double =
        maxOf(b.minX - x, 0.0, x - b.maxX) + maxOf(b.minY - y, 0.0, y - b.maxY)

    /** Tries which drawn strokes of [glyph] are its [mark]; the choice with fewest issues wins. */
    private fun best(drawing: Drawing, glyph: StrokeComponent, mark: StrokeComponent?, drawn: List<Int>): Choice {
        val k = mark?.strokes?.count() ?: 0
        // 0 is always tried: a voiced kana drawn without its marks must report them missing, not blame base strokes.
        val sizes = if (mark == null) listOf(0) else listOf(k, k - 1, k + 1, 0).distinct().filter { it in 0..drawn.size }
        val shortest = drawn.sortedBy { drawing.raw[it].length() }.take(MARK_CANDIDATES)
        val candidates = (drawn.takeLast(MARK_CANDIDATES) + shortest).distinct()
        var best: Choice? = null
        for (s in sizes) for (marks in subsets(candidates, s)) {
            val sorted = marks.sorted()
            val choice = evaluate(drawing, glyph, mark, Split(sorted, drawn - sorted.toSet(), s == k))
            if (best == null || better(choice, best)) best = choice
        }
        return best ?: evaluate(drawing, glyph, mark, Split(emptyList(), drawn, true))
    }

    private fun better(a: Choice, b: Choice): Boolean = when {
        weight(a) != weight(b) -> weight(a) < weight(b)
        a.preferred != b.preferred -> a.preferred
        else -> a.cost < b.cost
    }

    /**
     * How wrong a choice is: each named fault counts, and a missing or surplus stroke counts double. Marks taken without
     * any glyph strokes cannot be judged for placement, so that unknown counts as one fault: otherwise reading every
     * drawn stroke as a mark would undercut a reading that keeps the glyph and names a real mark fault.
     */
    private fun weight(c: Choice): Int = c.issues.sumOf { i ->
        when (i.type) {
            IssueType.Missing, IssueType.Extra, IssueType.Joined, IssueType.Broken -> 2
            else -> i.faults.size.coerceAtLeast(1)
        }
    } + if (c.split.base.isEmpty() && c.split.marks.isNotEmpty()) 1 else 0

    private fun evaluate(drawing: Drawing, glyph: StrokeComponent, mark: StrokeComponent?, split: Split): Choice {
        val (reference, raw, regular) = Triple(drawing.reference, drawing.raw, drawing.regular)
        val (marks, base) = split.marks to split.base
        val soloBase = glyph.strokes.map { glyph.toSolo.apply(reference[it]) }
        val issues = ArrayList<StrokeIssue>()
        var matched = 0
        var cost = 1.0
        var links = emptyMap<Int, List<Int>>()
        var fit: FitTransform? = null
        if (base.isEmpty()) {
            glyph.strokes.forEach { issues += StrokeIssue(IssueType.Missing, it, null) }
        } else {
            val local = matcher.fitted(soloBase, base.map { raw[it] })
            val first = glyph.strokes.first
            issues += local.result.issues.map { i ->
                i.copy(refIndex = i.refIndex?.plus(first), drawnIndex = i.drawnIndex?.let { base[it] })
            }
            matched += local.result.matchedStrokes
            cost = local.result.fitCost
            fit = local.result.fit
            links = local.links.entries.associate { (d, r) -> base[d] to r.map { it + first } }
        }
        if (mark != null) {
            val soloMarks = mark.strokes.map { glyph.toSolo.apply(reference[it]) }
            val size = boxOf(soloBase).let { maxOf(it.w, it.h) }
            val toSolo = if (base.isEmpty()) {
                then(drawing.global, glyph.toSolo)
            } else {
                uniform(boxOf(base.map { raw[it] }), boxOf(soloBase))
            }
            val frame = MarkFrame(soloBase, base.map { toSolo.apply(regular[it]) }, size)
            val drawnMarks = marks.map { DrawnMark(it, toSolo.apply(regular[it])) }
            val verdict = if (mark.kind == ComponentKind.Handakuten) {
                MarkJudge.handakuten(soloMarks.single(), mark.strokes.first, drawnMarks, frame)
            } else {
                MarkJudge.dakuten(soloMarks, mark.strokes.first, drawnMarks, frame)
            }
            issues += verdict.issues
            matched += mark.strokes.count() - verdict.issues.count { it.type == IssueType.Missing }
            links = links + verdict.assigned.mapValues { listOf(it.value) }
        }
        return Choice(issues, matched, cost, split, links, fit.takeIf { base.isNotEmpty() })
    }

    /** Marks drawn before their glyph is finished. */
    private fun markOrder(placed: Map<Int, Choice>, glyphs: List<Int>): List<StrokeIssue> {
        val out = ArrayList<StrokeIssue>()
        for (g in glyphs) {
            val c = placed.getValue(g)
            // Unlinked base strokes are already reported as Extra and say nothing about the order.
            val base = c.base.filter { it in c.links }
            if (c.marks.isEmpty() || base.isEmpty()) continue
            val early = c.marks.filter { it < base.max() }
            val late = base.filter { it > c.marks.min() }
            val blameMarks = c.marks.all { it < base.min() } || early.size <= late.size
            out += (if (blameMarks) early else late).mapNotNull { d -> wrongOrder(c, d) }
        }
        return out
    }

    private fun wrongOrder(c: Choice, d: Int): StrokeIssue? = c.links[d]?.firstOrNull()?.let { StrokeIssue(IssueType.WrongOrder, it, d) }

    /** Glyphs drawn out of turn: strokes of a later glyph before an earlier one is finished. */
    private fun glyphOrder(placed: Map<Int, Choice>, glyphs: List<Int>): List<StrokeIssue> {
        val out = ArrayList<StrokeIssue>()
        for ((a, b) in glyphs.zipWithNext()) {
            val first = placed.getValue(a).let { it.base + it.marks }
            val second = placed.getValue(b).let { it.base + it.marks }
            if (first.isEmpty() || second.isEmpty()) continue
            val lateFirst = first.filter { it > second.min() }
            val earlySecond = second.filter { it < first.max() }
            val (blamed, owner) = if (earlySecond.size <= lateFirst.size) earlySecond to b else lateFirst to a
            out += blamed.mapNotNull { d -> wrongOrder(placed.getValue(owner), d) }
        }
        return out
    }

    /** Size and place of a small kana relative to the main one, judged on the raw drawing before any fitting. */
    private fun layout(
        drawing: Drawing,
        components: List<StrokeComponent>,
        glyphs: List<Int>,
        placed: Map<Int, Choice>,
    ): List<StrokeIssue> {
        val (reference, raw) = drawing.reference to drawing.raw
        val main = glyphs.firstOrNull { components[it].kind == ComponentKind.Glyph } ?: return emptyList()
        val out = ArrayList<StrokeIssue>()
        for (g in glyphs.filter { components[it].kind == ComponentKind.SmallGlyph }) {
            val drawnMain = placed.getValue(main).base
            val drawnSmall = placed.getValue(g).base
            if (drawnMain.isEmpty() || drawnSmall.isEmpty()) continue
            val rm = boxOf(components[main].strokes.map { reference[it] })
            val rs = boxOf(components[g].strokes.map { reference[it] })
            val dm = boxOf(drawnMain.map { raw[it] })
            val ds = boxOf(drawnSmall.map { raw[it] })
            val faults = ArrayList<ShapeFault>()
            val refRatio = big(rs) / big(rm)
            val ratio = big(ds) / big(dm)
            if (ratio > refRatio * SMALL_MAX) faults += ShapeFault.TooBig
            if (ratio < refRatio / SMALL_MIN) faults += ShapeFault.TooSmall
            val (rx, ry) = relative(rm, rs)
            val (x, y) = relative(dm, ds)
            if (y - ry > SMALL_SHIFT) faults += ShapeFault.TooLow
            if (ry - y > SMALL_SHIFT) faults += ShapeFault.TooHigh
            if (x - rx > SMALL_SHIFT) faults += ShapeFault.TooFarRight
            if (rx - x > SMALL_SHIFT) faults += ShapeFault.TooFarLeft
            if (faults.isNotEmpty()) {
                out += StrokeIssue(
                    IssueType.Placement, components[g].strokes.first, drawnSmall.first(), faults, component = ComponentKind.SmallGlyph,
                    otherRef = components[g].strokes.drop(1), otherDrawn = drawnSmall.drop(1),
                )
            }
        }
        return out
    }

    /**
     * Maps the drawn glyph box onto the reference one with one scale for both axes. Marks are judged in this frame
     * rather than in the per-axis fit, which stretches a narrow or squat base and with it the place of the marks.
     */
    private fun uniform(drawn: Box, ref: Box): FitTransform {
        val s = big(ref) / big(drawn)
        return FitTransform(drawn.cx, drawn.cy, ref.cx, ref.cy, s, s)
    }

    /** [first] followed by [second]. */
    private fun then(first: FitTransform, second: FitTransform) = FitTransform(
        first.fromX, first.fromY,
        second.toX + (first.toX - second.fromX) * second.sx, second.toY + (first.toY - second.fromY) * second.sy,
        first.sx * second.sx, first.sy * second.sy,
    )

    private fun big(b: Box): Double = maxOf(b.w, b.h).coerceAtLeast(1e-6)

    /** Centre of [inner] in units of [outer]'s size, measured from [outer]'s top-left corner. */
    private fun relative(outer: Box, inner: Box): Pair<Double, Double> =
        (inner.cx - outer.minX) / big(outer) to (inner.cy - outer.minY) / big(outer)

    private fun subsets(items: List<Int>, size: Int): List<List<Int>> {
        if (size == 0) return listOf(emptyList())
        if (items.size < size) return emptyList()
        val head = items.first()
        val tail = items.drop(1)
        return subsets(tail, size - 1).map { listOf(head) + it } + subsets(tail, size)
    }

    private companion object {
        /** Mark candidates: the last and the shortest few drawn strokes of a glyph (marks are short and usually last). */
        const val MARK_CANDIDATES = 4
        const val SMALL_MAX = 1.45
        const val SMALL_MIN = 2.0
        const val SMALL_SHIFT = 0.3
    }
}
