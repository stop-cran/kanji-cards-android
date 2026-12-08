package io.github.stopcran.kanji.core.draw

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI

/** A drawn stroke (by its index in the drawing) mapped into its glyph's solo frame. */
internal class DrawnMark(val index: Int, val stroke: Stroke)

/**
 * The glyph a mark belongs to, in its solo frame: [refBase] are the reference strokes, [base] the drawn ones mapped
 * into the same frame (empty when none were drawn) and [size] the larger side of the reference glyph.
 */
internal class MarkFrame(val refBase: List<Stroke>, val base: List<Stroke>, val size: Double)

/** Mark issues plus which reference mark each drawn stroke was taken for. */
internal class MarkVerdict(val issues: List<StrokeIssue>, val assigned: Map<Int, Int>)

/**
 * Judges voicing marks against the reference marks of their glyph, both in the glyph's solo frame. Marks are short,
 * vary a lot in real handwriting and are never confused with each other, so they are matched as a group: the drawn
 * marks are ordered along the reference axis (left to right) instead of being linked one by one by distance, and
 * position is judged for the pair with a tolerance proportional to the glyph size. Without drawn glyph strokes the frame
 * has nothing to place or scale the marks by, so no placement is judged; the glyph is reported missing.
 */
internal object MarkJudge {
    /*
     * Allowed shift of the drawn marks from the reference ones, as fractions of the glyph size, split into the part
     * along the direction from the glyph centre to the reference marks and the part across it. Marks sit at the
     * outside edge of their glyph (usually top-right; ぐ and で are exceptions), and handwriting varies most outward:
     * a mark pushed further out still reads as voicing, a mark pushed into the glyph collides with it.
     */
    private const val OUTWARD = 0.45
    private const val INWARD = 0.3
    private const val ACROSS = 0.3
    /** Allowed growth of the gap between the marks and the nearest glyph ink, as a fraction of the glyph size. */
    private const val DETACHED = 0.35
    /** A mark longer than this many reference marks is no longer a mark. */
    private const val MAX_LENGTH = 2.6
    private const val MIN_SEPARATION = 0.35
    private const val MAX_SEPARATION = 2.6
    private const val REVERSED_COS = -0.3
    private const val ANGLE_COS = 0.34
    /** Strokes shorter than this (solo units) are dots: their direction is not judged. */
    private const val DOT = 3.0
    private const val CIRCLE_MAX = 2.8
    private const val CIRCLE_MIN = 0.45

    fun dakuten(ref: List<Stroke>, refFirst: Int, drawn: List<DrawnMark>, frame: MarkFrame): MarkVerdict {
        if (drawn.isEmpty()) return MarkVerdict(ref.indices.map { StrokeIssue(IssueType.Missing, refFirst + it, null) }, emptyMap())
        if (drawn.size == 1) return singleDakuten(ref, refFirst, drawn.single(), frame)
        val pair = bestPair(ref, drawn).toList()
        val extras = drawn.filter { it !in pair }.map { StrokeIssue(IssueType.Extra, null, it.index) }
        val (left, right) = pair
        val issues = ArrayList<StrokeIssue>(extras)
        issues += single(ref[0], refFirst, left) + single(ref[1], refFirst + 1, right)
        if (right.index < left.index) issues += StrokeIssue(IssueType.WrongOrder, refFirst + 1, right.index)
        val faults = ArrayList<ShapeFault>()
        faults += offset(centre(ref[0] + ref[1]), centre(left.stroke + right.stroke), frame)
        val separation = dist(centre(left.stroke), centre(right.stroke)) / dist(centre(ref[0]), centre(ref[1])).coerceAtLeast(1e-6)
        if (separation < MIN_SEPARATION) faults += ShapeFault.TooClose
        if (separation > MAX_SEPARATION) faults += ShapeFault.TooFarApart
        if (pair.any { it.stroke.length() > MAX_LENGTH * ref.meanLength() }) faults += ShapeFault.TooBig
        if (faults.isNotEmpty() && frame.base.isNotEmpty()) {
            issues += placement(ComponentKind.Dakuten, refFirst, min(left.index, right.index), faults)
                .copy(otherRef = listOf(refFirst + 1), otherDrawn = listOf(max(left.index, right.index)))
        }
        return MarkVerdict(issues, mapOf(left.index to refFirst, right.index to refFirst + 1))
    }

    /** One drawn stroke for two marks: both joined into one, or one of them left out. */
    private fun singleDakuten(ref: List<Stroke>, refFirst: Int, m: DrawnMark, frame: MarkFrame): MarkVerdict {
        val span = hypot(boxOf(ref).w, boxOf(ref).h)
        val b = boxOf(listOf(m.stroke))
        val joined = !closed(m.stroke) && m.stroke.length() >= 1.4 * ref.meanLength() && hypot(b.w, b.h) >= 0.6 * span
        if (joined) {
            val faults = offset(centre(ref[0] + ref[1]), centre(m.stroke), frame)
            val issues = listOf(StrokeIssue(IssueType.Joined, refFirst, m.index)) +
                listOfNotNull(
                    faults.takeIf { it.isNotEmpty() && frame.base.isNotEmpty() }
                        ?.let { placement(ComponentKind.Dakuten, refFirst, m.index, it).copy(otherRef = listOf(refFirst + 1)) },
                )
            return MarkVerdict(issues, mapOf(m.index to refFirst))
        }
        val which = if (dist(centre(m.stroke), centre(ref[0])) <= dist(centre(m.stroke), centre(ref[1]))) 0 else 1
        val issues = ArrayList<StrokeIssue>()
        issues += StrokeIssue(IssueType.Missing, refFirst + 1 - which, null)
        issues += single(ref[which], refFirst + which, m)
        val faults = offset(centre(ref[which]), centre(m.stroke), frame)
        if (faults.isNotEmpty() && frame.base.isNotEmpty()) {
            issues += placement(ComponentKind.Dakuten, refFirst + which, m.index, faults)
        }
        return MarkVerdict(issues, mapOf(m.index to refFirst + which))
    }

    /** The two drawn strokes that best explain the marks, ordered left mark first (along the reference axis). */
    private fun bestPair(ref: List<Stroke>, drawn: List<DrawnMark>): Pair<DrawnMark, DrawnMark> {
        val c0 = centre(ref[0])
        val c1 = centre(ref[1])
        val ax = c1.x - c0.x
        val ay = c1.y - c0.y
        fun along(m: DrawnMark): Double = centre(m.stroke).let { (it.x - c0.x) * ax + (it.y - c0.y) * ay }
        var best: Pair<DrawnMark, DrawnMark>? = null
        var bestCost = Double.MAX_VALUE
        for (i in drawn.indices) for (j in i + 1 until drawn.size) {
            val (a, b) = if (along(drawn[i]) <= along(drawn[j])) drawn[i] to drawn[j] else drawn[j] to drawn[i]
            val cost = dist(centre(a.stroke), c0) + dist(centre(b.stroke), c1) +
                abs(a.stroke.length() - ref[0].length()) + abs(b.stroke.length() - ref[1].length())
            if (cost < bestCost) { bestCost = cost; best = a to b }
        }
        return best!!
    }

    /** Direction and shape of one mark; its position is judged with the pair. */
    private fun single(ref: Stroke, refIndex: Int, m: DrawnMark): List<StrokeIssue> {
        val s = m.stroke
        if (closed(s)) return listOf(StrokeIssue(IssueType.WrongShape, refIndex, m.index, listOf(ShapeFault.TooCurved)))
        if (chord(s) < DOT) return emptyList()
        val cos = cosine(s, ref)
        val rdy = ref.last().y - ref.first().y
        val dy = s.last().y - s.first().y
        val upward = rdy > 0.3 * chord(ref) && dy < -0.3 * chord(s)
        if (cos < REVERSED_COS || upward) return listOf(StrokeIssue(IssueType.Reversed, refIndex, m.index))
        if (cos < ANGLE_COS) {
            val turn = fold(s) - fold(ref)
            val faults = when {
                turn > 20 -> listOf(ShapeFault.TooSteep)
                turn < -20 -> listOf(ShapeFault.TooFlat)
                else -> emptyList()
            }
            return listOf(StrokeIssue(IssueType.WrongShape, refIndex, m.index, faults))
        }
        return emptyList()
    }

    fun handakuten(ref: Stroke, refIndex: Int, drawn: List<DrawnMark>, frame: MarkFrame): MarkVerdict {
        if (drawn.isEmpty()) return MarkVerdict(listOf(StrokeIssue(IssueType.Missing, refIndex, null)), emptyMap())
        val target = centre(ref)
        val m = drawn.minBy { dist(centre(it.stroke), target) }
        val issues = ArrayList<StrokeIssue>()
        drawn.filter { it !== m }.forEach { issues += StrokeIssue(IssueType.Extra, null, it.index) }
        val b = boxOf(listOf(m.stroke))
        val rb = boxOf(listOf(ref))
        val ratio = max(b.w, b.h) / max(rb.w, rb.h).coerceAtLeast(1e-6)
        if (!closed(m.stroke)) {
            issues += StrokeIssue(IssueType.WrongShape, refIndex, m.index, listOf(ShapeFault.NotClosed))
        } else if (area(m.stroke) * area(ref) < 0) {
            issues += StrokeIssue(IssueType.Reversed, refIndex, m.index)
        }
        val faults = ArrayList(offset(target, centre(m.stroke), frame))
        if (ratio > CIRCLE_MAX) faults += ShapeFault.TooBig
        if (ratio < CIRCLE_MIN) faults += ShapeFault.TooSmall
        if (faults.isNotEmpty() && frame.base.isNotEmpty()) issues += placement(ComponentKind.Handakuten, refIndex, m.index, faults)
        return MarkVerdict(issues, mapOf(m.index to refIndex))
    }

    private fun placement(kind: ComponentKind, refIndex: Int, drawnIndex: Int, faults: List<ShapeFault>) =
        StrokeIssue(IssueType.Placement, refIndex, drawnIndex, faults.distinct(), component = kind)

    /** Position faults of drawn marks centred at [actual] whose reference marks are centred at [expected]. */
    private fun offset(expected: Pt, actual: Pt, frame: MarkFrame): List<ShapeFault> {
        if (frame.base.isEmpty()) return emptyList()
        val dx = actual.x - expected.x
        val dy = actual.y - expected.y
        val home = centre(frame.refBase.flatten())
        val ox = expected.x - home.x
        val oy = expected.y - home.y
        val n = hypot(ox, oy).coerceAtLeast(1e-6)
        val along = (dx * ox + dy * oy) / n / frame.size
        val across = abs(dy * ox - dx * oy) / n / frame.size
        val faults = ArrayList<ShapeFault>()
        if (along > OUTWARD || along < -INWARD || across > ACROSS) faults += ShapeDiagnosis.directions(dx, dy)
        if (near(actual, frame.base) - near(expected, frame.refBase) > DETACHED * frame.size) {
            faults += ShapeFault.TooFarFromKana
        }
        return faults
    }

    private fun near(p: Pt, strokes: List<Stroke>): Double = strokes.flatten().minOf { dist(it, p) }

    /** A loop: long for its size and ending near where it started (a circle, or a mark scribbled into one). */
    fun closed(s: Stroke): Boolean {
        val b = boxOf(listOf(s))
        val d = max(b.w, b.h)
        if (d < DOT) return false
        return dist(s.first(), s.last()) <= 0.5 * d && s.length() >= 2.2 * d
    }

    private fun List<Stroke>.meanLength(): Double = sumOf { it.length() } / size.coerceAtLeast(1)
    private fun chord(s: Stroke): Double = dist(s.first(), s.last())
    private fun dist(a: Pt, b: Pt): Double = hypot(a.x - b.x, a.y - b.y)
    fun centre(s: List<Pt>): Pt = boxOf(listOf(s)).let { Pt(it.cx, it.cy) }

    private fun cosine(a: Stroke, b: Stroke): Double {
        val ax = a.last().x - a.first().x
        val ay = a.last().y - a.first().y
        val bx = b.last().x - b.first().x
        val by = b.last().y - b.first().y
        val n = hypot(ax, ay) * hypot(bx, by)
        return if (n < 1e-9) 1.0 else (ax * bx + ay * by) / n
    }

    /** Angle of the chord from the horizontal, ignoring direction: 0 = level, 90 = upright. */
    private fun fold(s: Stroke): Double {
        val a = abs(atan2(s.last().y - s.first().y, s.last().x - s.first().x) * 180 / PI) % 180
        return min(a, 180 - a)
    }

    /** Signed area of the closed outline (positive is clockwise on a y-down screen). */
    private fun area(s: Stroke): Double {
        var sum = 0.0
        for (i in s.indices) {
            val p = s[i]
            val q = s[(i + 1) % s.size]
            sum += p.x * q.y - q.x * p.y
        }
        return sum / 2
    }
}
