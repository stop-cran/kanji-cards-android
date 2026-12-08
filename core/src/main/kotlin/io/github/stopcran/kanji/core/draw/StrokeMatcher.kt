package io.github.stopcran.kanji.core.draw

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class Pt(val x: Double, val y: Double)

typealias Stroke = List<Pt>

/** Drawn and reference chords closer than 60 degrees to perpendicular (either way) are not the same stroke. */
private const val LEAN_COS = 0.5
private const val ASSIGNMENT_FAULT_COST = 0.03

internal fun Stroke.length(): Double {
    var s = 0.0
    for (i in 1 until size) s += hypot(this[i].x - this[i - 1].x, this[i].y - this[i - 1].y)
    return s
}

/** Resamples to [n] points evenly spaced by arc length (a zero-length stroke becomes n copies of its point). */
internal fun Stroke.resample(n: Int): Stroke {
    val total = length()
    if (size == 1 || total < 1e-9) return List(n) { first() }
    val out = ArrayList<Pt>(n)
    var seg = 1
    var acc = 0.0
    var segLen = hypot(this[1].x - this[0].x, this[1].y - this[0].y)
    for (k in 0 until n) {
        val target = total * k / (n - 1)
        while (seg < size - 1 && acc + segLen < target) {
            acc += segLen
            seg++
            segLen = hypot(this[seg].x - this[seg - 1].x, this[seg].y - this[seg - 1].y)
        }
        val t = if (segLen < 1e-12) 0.0 else ((target - acc) / segLen).coerceIn(0.0, 1.0)
        out += Pt(this[seg - 1].x + (this[seg].x - this[seg - 1].x) * t, this[seg - 1].y + (this[seg].y - this[seg - 1].y) * t)
    }
    return out
}

internal data class Box(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val w get() = maxX - minX
    val h get() = maxY - minY
    val cx get() = (minX + maxX) / 2
    val cy get() = (minY + maxY) / 2
}

internal fun boxOf(strokes: Collection<Stroke>): Box {
    val pts = strokes.flatten()
    return Box(pts.minOf { it.x }, pts.minOf { it.y }, pts.maxOf { it.x }, pts.maxOf { it.y })
}

/** Mean point-to-point distance between two equally sampled strokes. */
internal fun meanDist(a: Stroke, b: Stroke): Double {
    var s = 0.0
    for (i in a.indices) s += hypot(a[i].x - b[i].x, a[i].y - b[i].y)
    return s / a.size
}

enum class IssueType { Reversed, WrongOrder, WrongShape, Joined, Broken, Missing, Extra, MissingHook, ExtraHook, Placement }

/**
 * One mistake. [refIndex] is the 0-based reference stroke (stroke order position) and [drawnIndex] the 0-based
 * index in the drawing; either may be null (Missing has no drawn stroke, Extra has no reference stroke).
 * [part] narrows a shape fault to part of the stroke; [component] says which part of a composed reference a
 * [IssueType.Placement] issue is about (voicing marks or a small kana), whose first stroke is [refIndex];
 * [otherRef] and [otherDrawn] name the remaining strokes of such a group, so all of them are highlighted.
 */
data class StrokeIssue(
    val type: IssueType,
    val refIndex: Int?,
    val drawnIndex: Int?,
    val faults: List<ShapeFault> = emptyList(),
    val part: StrokePart? = null,
    val component: ComponentKind? = null,
    val otherRef: List<Int> = emptyList(),
    val otherDrawn: List<Int> = emptyList(),
)

data class MatchResult(
    val issues: List<StrokeIssue>,
    val referenceStrokes: Int,
    val drawnStrokes: Int,
    /** Reference strokes found in the drawing, possibly with order or direction mistakes. */
    val matchedStrokes: Int,
    /** Mean normalised distance of the matched strokes (lower fits better); 1.0 when nothing matched. */
    val fitCost: Double = 1.0,
    /**
     * Maps the raw drawing onto the reference box (one transform for the whole drawing), for an aligned comparison.
     * For a composed kana it is the frame the main glyph's own strokes were graded in, so misplaced marks or a
     * misplaced small kana show up where they were drawn relative to that glyph.
     */
    val fit: FitTransform? = null,
) {
    val clean: Boolean get() = issues.isEmpty()

    /** True when most of the kanji is there; below this the drawing is "not the kanji" as far as the matcher can tell. */
    val recognizable: Boolean get() = referenceStrokes > 0 && matchedStrokes * 10 >= max(referenceStrokes, drawnStrokes) * 6

    /** Reference stroke indexes (0-based) to highlight in the answer overlay. */
    val flaggedRefStrokes: Set<Int> get() = issues.flatMap { listOfNotNull(it.refIndex) + it.otherRef }.toSet()

    /** Drawn stroke indexes (0-based) to highlight in the learner's drawing. */
    val flaggedDrawnStrokes: Set<Int> get() = issues.flatMap { listOfNotNull(it.drawnIndex) + it.otherDrawn }.toSet()
}

/** Tolerances are fractions of the 109-unit KanjiVG box. */
data class MatcherConfig(
    val samples: Int = 24,
    /** Above this mean distance a drawn stroke is not considered to be the reference stroke at all. */
    val matchLimit: Double = 0.17,
    /** Below this a matched stroke is accepted as correctly drawn. */
    val shapeLimit: Double = 0.13,
    /** Accepted drawn/reference length ratio for strokes longer than [shortStroke] units. */
    val minLengthRatio: Double = 0.55,
    val maxLengthRatio: Double = 1.7,
    val shortStroke: Double = 14.0,
    /** Extra cost for explaining one drawn stroke as two reference strokes or vice versa, so plain matches win. */
    val joinPenalty: Double = 0.03,
    /** Wobble below this fraction of the drawing size is ignored. */
    val smoothing: Double = 0.02,
    /** Extra shape tolerance for strokes up to [dotLength] units long, tapering to zero at [relaxedUntil]. */
    val shortStrokeBonus: Double = 0.10,
    val dotLength: Double = 15.0,
    val relaxedUntil: Double = 50.0,
    val box: Double = 109.0,
)

/**
 * Compares a drawing against reference strokes in stroke order. Wrong stroke order, reverse direction,
 * joined or broken strokes and wrong shapes are reported separately so the UI can show what went wrong.
 * Pure Kotlin, no Android dependencies.
 */
class StrokeMatcher(internal val cfg: MatcherConfig = MatcherConfig()) {

    private sealed interface Link {
        val cost: Double
        data class One(val d: Int, val r: Int, override val cost: Double, val reversed: Boolean, val badLength: Boolean, val limit: Double) : Link
        /** One drawn stroke covers reference strokes r and r+1. */
        data class Join(val d: Int, val r: Int, override val cost: Double) : Link
        /** Drawn strokes d and d+1 together make up reference stroke r. */
        data class Split(val d: Int, val r: Int, override val cost: Double) : Link
    }

    /**
     * Like [match], but a drawing that is clean in any of [orderVariants] (permutations of 1-based stroke ids) is accepted.
     * Without a clean variant the canonical order's result is returned, so mistakes are always described against it.
     */
    fun match(reference: List<Stroke>, rawDrawn: List<Stroke>, orderVariants: List<List<Int>>): MatchResult {
        val canonical = match(reference, rawDrawn)
        if (canonical.clean) return canonical
        for (order in orderVariants) {
            if (order.size != reference.size || order.sorted() != reference.indices.map { it + 1 }) continue
            val result = match(order.map { reference[it - 1] }, rawDrawn)
            if (result.clean) return result
        }
        return canonical
    }

    fun match(reference: List<Stroke>, rawDrawn: List<Stroke>): MatchResult = fitted(reference, rawDrawn).result

    /**
     * Like [match] for a composed reference (kana combinations, voiced kana): each glyph is fitted on its own and
     * voicing marks are judged by their position, size and direction relative to their glyph rather than by being
     * linked one by one. Without marks or a second glyph this is exactly [match].
     */
    fun matchComponents(reference: List<Stroke>, rawDrawn: List<Stroke>, components: List<StrokeComponent>): MatchResult =
        if (components.count { it.isGlyph } <= 1 && components.none { !it.isGlyph }) match(reference, rawDrawn)
        else ComponentMatcher(this).match(reference, rawDrawn, components)

    /** [match] plus which reference strokes each drawn stroke was linked to (absent when unexplained). */
    internal class Fitted(val result: MatchResult, val links: Map<Int, List<Int>>)

    internal fun fitted(reference: List<Stroke>, rawDrawn: List<Stroke>): Fitted {
        val drawn = regularize(rawDrawn, cfg.smoothing, cfg.samples)
        if (reference.isEmpty() || drawn.isEmpty()) return Fitted(MatchResult(emptyList(), reference.size, drawn.size, 0), emptyMap())
        var scale = fitScale(boxOf(drawn), boxOf(reference))
        var transform = transform(boxOf(drawn), boxOf(reference))
        var normalized = drawn.map(transform::apply)
        var links = link(reference, normalized)
        // Refit using only what was found, so a missing or extra stroke does not distort the rest.
        repeat(2) {
            val usedD = links.flatMap(::drawnOf)
            val usedR = links.flatMap(::refsOf)
            if (usedD.size >= 2 && usedR.size >= 2) {
                val from = boxOf(usedD.map { drawn[it] })
                val to = boxOf(usedR.map { reference[it] })
                scale = fitScale(from, to)
                transform = transform(from, to)
                normalized = drawn.map(transform::apply)
                links = link(reference, normalized)
            }
        }
        val result = classify(reference.size, drawn.size, links)
            .copy(fitCost = if (links.isEmpty()) 1.0 else links.sumOf { it.cost } / links.size, fit = transform)
            .withFaults(reference, normalized)
        val checked = if (result.issues.isEmpty()) result.withHookChecks(reference, simplifyStrokes(rawDrawn, cfg.smoothing), links, scale) else result
        return Fitted(checked, links.flatMap { l -> drawnOf(l).map { it to refsOf(l) } }.toMap())
    }

    private fun drawnOf(l: Link): List<Int> = when (l) { is Link.One -> listOf(l.d); is Link.Join -> listOf(l.d); is Link.Split -> listOf(l.d, l.d + 1) }
    private fun refsOf(l: Link): List<Int> = when (l) { is Link.One -> listOf(l.r); is Link.Join -> listOf(l.r, l.r + 1); is Link.Split -> listOf(l.r) }

    /** Says how each wrong-shape stroke differs from its reference, using the drawing as fitted to the reference box. */
    private fun MatchResult.withFaults(reference: List<Stroke>, normalized: List<Stroke>): MatchResult = copy(
        issues = issues.map { i ->
            val r = i.refIndex
            val d = i.drawnIndex
            if (i.type == IssueType.WrongShape && r != null && d != null) {
                val diagnosis = ShapeDiagnosis.diagnoseParts(reference[r], normalized[d])
                i.copy(faults = diagnosis.faults, part = diagnosis.part)
            } else i
        },
    )

    private fun fitScale(from: Box, to: Box): Double = max(to.w, to.h).coerceAtLeast(1e-6) / max(from.w, from.h).coerceAtLeast(1e-6)

    /** Strokes drawn without a required hook (or with an unwanted one); only run on otherwise clean drawings. */
    private fun MatchResult.withHookChecks(reference: List<Stroke>, simple: List<Stroke>, links: List<Link>, scale: Double): MatchResult {
        val found = ArrayList<StrokeIssue>()
        for (l in links) {
            if (l !is Link.One) continue
            val scaled = simple[l.d].map { Pt(it.x * scale, it.y * scale) }
            val type = hookIssue(endTurn(reference[l.r]), endHook(scaled), endHook(scaled, HOOK_LONG_WINDOW)) ?: continue
            found += StrokeIssue(type, l.r, l.d)
        }
        return if (found.isEmpty()) this else copy(issues = found.sortedBy { it.refIndex })
    }

    /** Maps [from] onto [to]; scaling is per axis (within 1.4x of uniform) unless an axis is nearly flat. */
    private fun transform(from: Box, to: Box): FitTransform {
        val big = max(from.w, from.h).coerceAtLeast(1e-6)
        val refBig = max(to.w, to.h).coerceAtLeast(1e-6)
        val uniform = refBig / big
        fun axis(srcLen: Double, dstLen: Double): Double =
            if (srcLen < 0.2 * big || dstLen < 0.2 * refBig) uniform else (dstLen / srcLen).coerceIn(uniform / 1.4, uniform * 1.4)
        return FitTransform(from.cx, from.cy, to.cx, to.cy, axis(from.w, to.w), axis(from.h, to.h))
    }

    private fun link(reference: List<Stroke>, drawn: List<Stroke>): List<Link> {
        val n = cfg.samples
        val refR = reference.map { it.resample(n) }
        val drR = drawn.map { it.resample(n) }
        val reverse = drR.map { it.reversed() }
        val joined = reference.zipWithNext { a, b -> (a + b).resample(n) }
        val split = drawn.zipWithNext { a, b -> (a + b).resample(n) }
        val refLen = reference.map { it.length() }
        val drLen = drawn.map { it.length() }
        val cands = ArrayList<Link>()

        for (d in drawn.indices) for (r in reference.indices) {
            val fwd = meanDist(drR[d], refR[r]) / cfg.box
            val rev = meanDist(reverse[d], refR[r]) / cfg.box
            val cost = min(fwd, rev)
            if (cost >= cfg.matchLimit) continue
            val cosine = chordCosine(drawn[d], reference[r])
            val reversed = (rev < fwd * 0.7 && fwd - rev > 0.015) || (cosine < -0.3 && refLen[r] > 10.0)
            val ratio = drLen[d] / max(refLen[r], 1e-6)
            // A dot or stroke leaning the other way is a different stroke, even when it is short and so close in distance.
            val leaning = refLen[r] > 10.0 && abs(cosine) < LEAN_COS
            val badLength = leaning || refLen[r] > cfg.shortStroke && (ratio < cfg.minLengthRatio || ratio > cfg.maxLengthRatio)
            cands += Link.One(d, r, cost, reversed, badLength, shapeLimitFor(refLen[r]))
        }
        for (d in drawn.indices) for (r in 0 until reference.size - 1) {
            val c = meanDist(drR[d], joined[r]) / cfg.box + cfg.joinPenalty
            if (c < cfg.matchLimit) cands += Link.Join(d, r, c)
        }
        for (d in 0 until drawn.size - 1) for (r in reference.indices) {
            val c = meanDist(split[d], refR[r]) / cfg.box + cfg.joinPenalty
            if (c < cfg.matchLimit) cands += Link.Split(d, r, c)
        }

        return assign(cands, drawn.size, reference.size)
    }

    private fun assignmentCost(link: Link): Double = link.cost + when (link) {
        is Link.One -> (if (link.reversed) ASSIGNMENT_FAULT_COST else 0.0) + (if (link.badLength) ASSIGNMENT_FAULT_COST else 0.0)
        else -> 0.0
    }

    /**
     * Exact one-to-one assignment, then best improving Join/Split moves with the residual assignment re-solved.
     * Structural links consume three endpoints and pay 1.5 times their cost (including joinPenalty).
     * This is a local structural optimum, not an exponential globally optimal hyperedge cover.
     */
    private fun assign(candidates: List<Link>, drawnCount: Int, refCount: Int): List<Link> {
        val singles = Array(drawnCount) { arrayOfNulls<Link.One>(refCount) }
        candidates.filterIsInstance<Link.One>().forEach { singles[it.d][it.r] = it }
        val edgeCosts = singles.map { row -> row.map { it?.let(::assignmentCost) } }
        val unmatched = cfg.matchLimit / 2
        fun solve(fixed: List<Link>): List<Link> {
            val usedD = fixed.flatMap(::drawnOf).toSet()
            val usedR = fixed.flatMap(::refsOf).toSet()
            val ds = (0 until drawnCount).filterNot { it in usedD }
            val rs = (0 until refCount).filterNot { it in usedR }
            val costs = ds.map { d -> rs.map { r -> edgeCosts[d][r] } }
            return fixed + strokeAssignment(costs, rs.size, unmatched).map { (d, r) -> requireNotNull(singles[ds[d]][rs[r]]) }
        }
        fun objective(links: List<Link>): Double {
            val used = links.sumOf { drawnOf(it).size + refsOf(it).size }
            return links.sumOf { assignmentCost(it) * (drawnOf(it).size + refsOf(it).size) / 2 } +
                (drawnCount + refCount - used) * unmatched
        }
        val fixed = ArrayList<Link>()
        var chosen = solve(fixed)
        var score = objective(chosen)
        val structural = candidates.filter { it !is Link.One }
        while (true) {
            var best: Link? = null
            var bestLinks = chosen
            var bestScore = score
            val usedD = fixed.flatMap(::drawnOf).toSet()
            val usedR = fixed.flatMap(::refsOf).toSet()
            for (link in structural) {
                if (drawnOf(link).any { it in usedD } || refsOf(link).any { it in usedR }) continue
                // Nonnegative residual costs cannot improve an already better complete solution.
                if (assignmentCost(link) * 1.5 >= bestScore) continue
                val proposed = solve(fixed + link)
                val cost = objective(proposed)
                if (cost < bestScore - 1e-12) {
                    best = link
                    bestLinks = proposed
                    bestScore = cost
                }
            }
            if (best == null) return chosen
            fixed += best
            chosen = bestLinks
            score = bestScore
        }
    }

    /** Short strokes (dots, ticks) vary a lot in real handwriting, so they get a looser shape limit that tapers off with length. */
    private fun shapeLimitFor(refLength: Double): Double {
        val t = ((refLength - cfg.dotLength) / (cfg.relaxedUntil - cfg.dotLength)).coerceIn(0.0, 1.0)
        return cfg.shapeLimit + cfg.shortStrokeBonus * (1 - t)
    }

    private fun chordCosine(a: Stroke, b: Stroke): Double {
        val ax = a.last().x - a.first().x
        val ay = a.last().y - a.first().y
        val bx = b.last().x - b.first().x
        val by = b.last().y - b.first().y
        val na = hypot(ax, ay)
        val nb = hypot(bx, by)
        return if (na < 1e-6 || nb < 1e-6) 1.0 else (ax * bx + ay * by) / (na * nb)
    }

    private fun classify(refCount: Int, drawnCount: Int, links: List<Link>): MatchResult {
        val issues = ArrayList<StrokeIssue>()
        val usedD = BooleanArray(drawnCount)
        val usedR = BooleanArray(refCount)
        // (drawn index, first ref index) for every explained link, to check stroke order.
        val order = ArrayList<Pair<Int, Int>>()

        for (l in links) when (l) {
            is Link.One -> {
                usedD[l.d] = true; usedR[l.r] = true
                order += l.d to l.r
                if (l.reversed) issues += StrokeIssue(IssueType.Reversed, l.r, l.d)
                if (l.cost > l.limit || l.badLength) issues += StrokeIssue(IssueType.WrongShape, l.r, l.d)
            }
            is Link.Join -> {
                usedD[l.d] = true; usedR[l.r] = true; usedR[l.r + 1] = true
                order += l.d to l.r
                issues += StrokeIssue(IssueType.Joined, l.r, l.d)
            }
            is Link.Split -> {
                usedD[l.d] = true; usedD[l.d + 1] = true; usedR[l.r] = true
                order += l.d to l.r
                issues += StrokeIssue(IssueType.Broken, l.r, l.d)
            }
        }

        issues += orderIssues(order)

        val leftD = usedD.indices.filter { !usedD[it] }
        val leftR = usedR.indices.filter { !usedR[it] }
        if (leftD.size == leftR.size) {
            leftD.zip(leftR).forEach { (d, r) -> issues += StrokeIssue(IssueType.WrongShape, r, d) }
        } else {
            leftR.forEach { issues += StrokeIssue(IssueType.Missing, it, null) }
            leftD.forEach { issues += StrokeIssue(IssueType.Extra, null, it) }
        }
        return MatchResult(issues.sortedWith(compareBy({ it.refIndex ?: Int.MAX_VALUE }, { it.type })), refCount, drawnCount, refCount - leftR.size)
    }

    private fun orderIssues(order: List<Pair<Int, Int>>): List<StrokeIssue> {
        val seq = order.sortedBy { it.first }
        val keep = longestIncreasing(seq.map { it.second })
        return seq.mapIndexedNotNull { i, (d, r) ->
            if (i !in keep && d != r) StrokeIssue(IssueType.WrongOrder, r, d) else null
        }
    }

    /** Indexes (into [a]) of one longest strictly increasing subsequence. */
    private fun longestIncreasing(a: List<Int>): Set<Int> {
        if (a.isEmpty()) return emptySet()
        val len = IntArray(a.size) { 1 }
        val prev = IntArray(a.size) { -1 }
        for (i in a.indices) for (j in 0 until i) if (a[j] < a[i] && len[j] + 1 > len[i]) { len[i] = len[j] + 1; prev[i] = j }
        var best = len.indices.maxByOrNull { len[it] } ?: return emptySet()
        val out = HashSet<Int>()
        while (best >= 0) { out += best; best = prev[best] }
        return out
    }
}
