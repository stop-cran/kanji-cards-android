package io.github.stopcran.kanji.core.draw

/** What a group of reference strokes is within a composed reference (a kana combination or a voiced kana). */
enum class ComponentKind { Glyph, SmallGlyph, Dakuten, Handakuten }

/**
 * A contiguous run of reference strokes. Glyph components hold a character's own strokes (without voicing marks);
 * [toSolo] maps them from the composed reference into the frame the glyph has when it is drawn on its own, so a small
 * kana is graded with the same tolerances as a full-size one. Mark components ([ComponentKind.Dakuten],
 * [ComponentKind.Handakuten]) name their glyph by [owner], an index into the component list.
 */
data class StrokeComponent(
    val kind: ComponentKind,
    val strokes: IntRange,
    val owner: Int? = null,
    val toSolo: FitTransform = FitTransform.Identity,
) {
    val isGlyph: Boolean get() = kind == ComponentKind.Glyph || kind == ComponentKind.SmallGlyph
}

/** Linear map used to fit a drawing onto the reference: centre [from] goes to centre [to], scaled per axis. */
data class FitTransform(val fromX: Double, val fromY: Double, val toX: Double, val toY: Double, val sx: Double, val sy: Double) {
    fun apply(p: Pt): Pt = Pt(toX + (p.x - fromX) * sx, toY + (p.y - fromY) * sy)
    fun apply(s: Stroke): Stroke = s.map(::apply)

    companion object {
        val Identity = FitTransform(0.0, 0.0, 0.0, 0.0, 1.0, 1.0)
    }
}

/** Which part of a long stroke a fault is about (arc-length thirds or halves). */
enum class StrokePart(val phrase: String, val from: Double, val to: Double) {
    Start("start", 0.0, 1.0 / 3),
    Middle("middle", 1.0 / 3, 2.0 / 3),
    End("end", 2.0 / 3, 1.0),
    FirstHalf("first half", 0.0, 2.0 / 3),
    SecondHalf("second half", 1.0 / 3, 1.0),
}
