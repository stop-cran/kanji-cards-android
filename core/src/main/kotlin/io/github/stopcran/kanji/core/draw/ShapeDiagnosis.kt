package io.github.stopcran.kanji.core.draw

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.PI

/** How a drawn stroke that was matched to a reference stroke differs from it; shown in place of a generic "wrong shape". */
enum class ShapeFault(val phrase: String) {
    TooLow("too low"),
    TooHigh("too high"),
    TooFarLeft("too far left"),
    TooFarRight("too far right"),
    TooShort("too short"),
    TooLong("too long"),
    SlopesDown("sloping down too much"),
    SlopesUp("sloping up too much"),
    LeansRight("with its top too far right"),
    LeansLeft("with its top too far left"),
    TooSteep("too steep"),
    TooFlat("too flat"),
    TooCurved("too curved"),
    TooStraight("too straight"),
    TooBig("too big"),
    TooSmall("too small"),
    TooClose("too close together"),
    TooFarApart("too far apart"),
    NotClosed("as an open curve instead of a circle"),
    TooFarFromKana("too far from the kana"),
}

/** Faults of a stroke, optionally about one [part] of it only. */
internal data class Diagnosis(val faults: List<ShapeFault>, val part: StrokePart? = null)

/** Tolerances are in the 109-unit KanjiVG box, like [MatcherConfig]. */
internal object ShapeDiagnosis {
    private const val OFFSET = 6.0
    private const val SHORT_RATIO = 0.75
    private const val LONG_RATIO = 1.35
    private const val MIN_LENGTH = 14.0
    private const val ANGLE = 15.0
    private const val BEND = 0.08
    private const val MAX_FAULTS = 3
    /** Strokes at least this long are long enough to say which part of them is off. */
    private const val PART_LENGTH = 40.0
    private const val PART_SAMPLES = 30
    private val POSITION = setOf(ShapeFault.TooLow, ShapeFault.TooHigh, ShapeFault.TooFarLeft, ShapeFault.TooFarRight)

    /**
     * Like [diagnose], but when one part of a long stroke is clearly displaced and another part lies where it should,
     * the position is reported for that part only ("the end of stroke 2 is too far right"). Strokes whose whole
     * diagnosis names their angle or curvature keep it: a part offset would hide what is actually wrong with them.
     */
    fun diagnoseParts(ref: Stroke, drawn: Stroke): Diagnosis {
        val whole = diagnose(ref, drawn)
        if (ref.size < 2 || drawn.size < 2 || ref.length() < PART_LENGTH) return Diagnosis(whole)
        if (whole.any { it !in POSITION }) return Diagnosis(whole)
        val r = ref.resample(PART_SAMPLES)
        val d = drawn.resample(PART_SAMPLES)
        val third = PART_SAMPLES / 3
        val offsets = (0 until 3).map { k ->
            val rc = boxCentre(r.subList(k * third, (k + 1) * third))
            val dc = boxCentre(d.subList(k * third, (k + 1) * third))
            Pt(dc.x - rc.x, dc.y - rc.y)
        }
        val off = offsets.map { hypot(it.x, it.y) }
        if (off.min() >= OFFSET || off.max() < OFFSET * 1.5) return Diagnosis(whole)
        val displaced = off.indices.filter { off[it] >= OFFSET }
        val part = partOf(displaced) ?: return Diagnosis(whole)
        val dx = displaced.sumOf { offsets[it].x } / displaced.size
        val dy = displaced.sumOf { offsets[it].y } / displaced.size
        val faults = directions(dx, dy)
        return if (faults.isEmpty()) Diagnosis(whole) else Diagnosis(faults, part)
    }

    /** The part made of the displaced thirds of a stroke, or null when they are not one contiguous part. */
    private fun partOf(displaced: List<Int>): StrokePart? = when (displaced) {
        listOf(0) -> StrokePart.Start
        listOf(1) -> StrokePart.Middle
        listOf(2) -> StrokePart.End
        listOf(0, 1) -> StrokePart.FirstHalf
        listOf(1, 2) -> StrokePart.SecondHalf
        else -> null
    }

    /** Position faults for an offset of ([dx], [dy]); an axis is named when it carries a fair share of the offset. */
    fun directions(dx: Double, dy: Double): List<ShapeFault> {
        val size = hypot(dx, dy)
        val out = ArrayList<ShapeFault>()
        if (abs(dy) >= 0.4 * size) out += if (dy > 0) ShapeFault.TooLow else ShapeFault.TooHigh
        if (abs(dx) >= 0.4 * size) out += if (dx > 0) ShapeFault.TooFarRight else ShapeFault.TooFarLeft
        return out
    }

    private fun boxCentre(s: List<Pt>): Pt = Pt(s.sumOf { it.x } / s.size, s.sumOf { it.y } / s.size)

    /** Compares [drawn] (already normalized into the reference box) to [ref]; empty when no single cause stands out. */
    fun diagnose(ref: Stroke, drawn: Stroke): List<ShapeFault> {
        if (ref.size < 2 || drawn.size < 2) return emptyList()
        val refLen = ref.length()
        if (refLen < MIN_LENGTH) return emptyList()
        val ratio = drawn.length() / refLen
        val refAngle = lineAngle(ref)
        val axis = when {
            fold(refAngle) < 25.0 -> Axis.Horizontal
            fold(refAngle) > 65.0 -> Axis.Vertical
            else -> Axis.Diagonal
        }
        val lengthOff = ratio < SHORT_RATIO || ratio > LONG_RATIO
        return (position(boxOf(listOf(ref)), boxOf(listOf(drawn)), axis, lengthOff) + length(ratio) + angle(ref, drawn, axis) + curvature(ref, drawn))
            .take(MAX_FAULTS)
    }

    private enum class Axis { Horizontal, Vertical, Diagonal }

    /** A stroke that is too short or long also moves its centre along its own axis, so that axis is not reported. */
    private fun position(ref: Box, drawn: Box, axis: Axis, lengthOff: Boolean): List<ShapeFault> {
        val dx = drawn.cx - ref.cx
        val dy = drawn.cy - ref.cy
        val faults = ArrayList<ShapeFault>()
        if (abs(dy) >= OFFSET && !(lengthOff && axis != Axis.Horizontal)) faults += if (dy > 0) ShapeFault.TooLow else ShapeFault.TooHigh
        if (abs(dx) >= OFFSET && !(lengthOff && axis != Axis.Vertical)) faults += if (dx > 0) ShapeFault.TooFarRight else ShapeFault.TooFarLeft
        return faults
    }

    private fun length(ratio: Double): List<ShapeFault> = when {
        ratio < SHORT_RATIO -> listOf(ShapeFault.TooShort)
        ratio > LONG_RATIO -> listOf(ShapeFault.TooLong)
        else -> emptyList()
    }

    private fun angle(ref: Stroke, drawn: Stroke, axis: Axis): List<ShapeFault> {
        val turn = signedTurn(lineAngle(drawn) - lineAngle(ref))
        if (abs(turn) < ANGLE) return emptyList()
        val clockwise = turn > 0
        return listOf(
            when (axis) {
                Axis.Horizontal -> if (clockwise) ShapeFault.SlopesDown else ShapeFault.SlopesUp
                Axis.Vertical -> if (clockwise) ShapeFault.LeansRight else ShapeFault.LeansLeft
                Axis.Diagonal -> if (fold(lineAngle(drawn)) > fold(lineAngle(ref))) ShapeFault.TooSteep else ShapeFault.TooFlat
            },
        )
    }

    private fun curvature(ref: Stroke, drawn: Stroke): List<ShapeFault> {
        val diff = bend(drawn) - bend(ref)
        return when {
            diff >= BEND -> listOf(ShapeFault.TooCurved)
            diff <= -BEND -> listOf(ShapeFault.TooStraight)
            else -> emptyList()
        }
    }
    /** Direction of the first-to-last chord in degrees on screen (y grows downwards, so positive turns are clockwise). */
    private fun lineAngle(s: Stroke): Double = atan2(s.last().y - s.first().y, s.last().x - s.first().x) * 180 / PI

    /** Angle of the line, ignoring direction, from the nearest horizontal: 0 = level, 90 = upright. */
    private fun fold(angle: Double): Double {
        val a = ((angle % 180) + 180) % 180
        return min(a, 180 - a)
    }

    /** Turn between two chord angles ignoring direction (a reversed stroke has its own message), in -90..90. */
    private fun signedTurn(diff: Double): Double {
        var a = ((diff % 180) + 180) % 180
        if (a > 90) a -= 180
        return a
    }

    /** Largest distance of the stroke from its chord as a fraction of the chord length. */
    private fun bend(s: Stroke): Double {
        val a = s.first()
        val b = s.last()
        val chord = hypot(b.x - a.x, b.y - a.y)
        if (chord < 1e-6) return 0.0
        val worst = s.maxOf { abs((b.x - a.x) * (a.y - it.y) - (a.x - it.x) * (b.y - a.y)) / chord }
        return worst / max(chord, 1e-6)
    }
}
