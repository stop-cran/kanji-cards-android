package io.github.stopcran.kanji.core.kana

import io.github.stopcran.kanji.core.draw.ComponentKind
import io.github.stopcran.kanji.core.draw.FitTransform
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.core.draw.StrokeComponent

/** A kana card's reference strokes in the 109-unit box, plus which strokes form which glyph or voicing mark. */
data class KanaReference(val strokes: List<Stroke>, val components: List<StrokeComponent>) {
    companion object {
        private const val SMALL_YOON = "ゃゅょャュョ"
        private const val BOX = 109.0
        private const val CENTRE = 54.5

        private class Cell(val scale: Double, val x: Double, val y: Double)

        /**
         * Lays out [kana] from per-glyph source strokes: a single glyph fills a 90-unit square, a combination puts the
         * main glyph on the left and a small や/ゆ/よ in the lower right. Voicing marks are a glyph's last strokes.
         * Returns null when a glyph has no source strokes.
         */
        fun compose(kana: String, glyphStrokes: Map<String, List<Stroke>>): KanaReference? {
            val glyphs = kana.map(Char::toString)
            val strokes = ArrayList<Stroke>()
            val components = ArrayList<StrokeComponent>()
            glyphs.forEachIndexed { index, glyph ->
                val source = glyphStrokes[glyph]?.takeIf { it.isNotEmpty() } ?: return null
                val small = glyphs.size == 2 && index == 1 && glyph in SMALL_YOON
                val cell = cell(source, glyphs.size, small)
                val solo = cell(source, 1, false)
                val first = strokes.size
                source.forEach { s -> strokes += s.map { Pt(it.x * cell.scale + cell.x, it.y * cell.scale + cell.y) } }
                val toSolo = FitTransform(cell.x, cell.y, solo.x, solo.y, solo.scale / cell.scale, solo.scale / cell.scale)
                val mark = KanaCatalog.voicingMark(glyph[0])
                val marks = when (mark) { ComponentKind.Dakuten -> 2; ComponentKind.Handakuten -> 1; else -> 0 }.coerceAtMost(source.size - 1)
                val glyphIndex = components.size
                components += StrokeComponent(if (small) ComponentKind.SmallGlyph else ComponentKind.Glyph, first until strokes.size - marks, toSolo = toSolo)
                if (mark != null && marks > 0) components += StrokeComponent(mark, strokes.size - marks until strokes.size, glyphIndex, toSolo)
            }
            return KanaReference(strokes, components)
        }

        private fun cell(source: List<Stroke>, count: Int, small: Boolean): Cell {
            val points = source.flatten()
            val minX = points.minOf { it.x }
            val maxX = points.maxOf { it.x }
            val minY = points.minOf { it.y }
            val maxY = points.maxOf { it.y }
            val width = if (count == 1) 90.0 else if (small) 37.0 else 67.0
            val height = if (count == 1) 90.0 else if (small) 42.0 else 79.0
            val scale = minOf(width / (maxX - minX).coerceAtLeast(1.0), height / (maxY - minY).coerceAtLeast(1.0))
            val x = when {
                count == 1 -> CENTRE - (minX + maxX) * scale / 2
                small -> BOX - maxX * scale - 3.0
                else -> 2.0 - minX * scale
            }
            val y = if (small) BOX - maxY * scale - 5.0 else CENTRE - (minY + maxY) * scale / 2
            return Cell(scale, x, y)
        }
    }
}
