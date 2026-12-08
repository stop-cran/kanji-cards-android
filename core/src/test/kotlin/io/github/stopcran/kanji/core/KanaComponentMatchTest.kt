package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.StrokeData
import io.github.stopcran.kanji.core.draw.ComponentKind
import io.github.stopcran.kanji.core.draw.IssueType
import io.github.stopcran.kanji.core.draw.MatchResult
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.ShapeFault
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.core.draw.StrokeIssue
import io.github.stopcran.kanji.core.draw.StrokeMatcher
import io.github.stopcran.kanji.core.draw.boxOf
import io.github.stopcran.kanji.core.draw.length
import io.github.stopcran.kanji.core.kana.KanaCatalog
import io.github.stopcran.kanji.core.kana.KanaReference
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kana drawings graded against the app's kana stroke asset with voicing marks and small kana judged as components (#174).
 * The drawings are synthetic (see `kana-synthetic/README.md`); real learner drawings stay private.
 */
class KanaComponentMatchTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val matcher = StrokeMatcher()

    private val glyphs: Map<String, List<Stroke>> by lazy {
        json.decodeFromString(MapSerializer(String.serializer(), StrokeData.serializer()), File(ASSET).readText())
            .mapValues { (_, v) -> v.strokes.map { s -> s.points.map { Pt(it[0], it[1]) } } }
    }

    private class Entry(val id: String, val target: String, val expect: String?, val mistake: String?, val strokes: List<Stroke>)

    private val entries: List<Entry> by lazy {
        json.parseToJsonElement(File(SYNTHETIC).readText()).jsonArray.map { e ->
            val o = e.jsonObject
            Entry(o.text("id")!!, o.text("target")!!, o.text("expect"), o.text("mistake"), o.getValue("strokes").jsonArray.map { s ->
                s.jsonArray.map { p -> Pt(p.jsonArray[0].jsonPrimitive.double, p.jsonArray[1].jsonPrimitive.double) }
            })
        }
    }

    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull

    private fun grade(target: String, drawn: List<Stroke>): MatchResult {
        val ref = KanaReference.compose(target, glyphs)!!
        return matcher.matchComponents(ref.strokes, drawn, ref.components)
    }

    @Test
    fun syntheticVerdictsAgreeWithTheirLabelsExceptKnownGaps() {
        val disagreeing = entries.filter { e -> grade(e.target, e.strokes).clean != (e.mistake == null) }.map { it.id }.toSet()
        assertEquals(KNOWN_GAPS, disagreeing)
    }

    @Test
    fun syntheticMistakesAreNamed() {
        val misnamed = entries.filter { it.mistake != null && it.id !in KNOWN_GAPS }.mapNotNull { e ->
            val issues = grade(e.target, e.strokes).issues
            if (named(e.mistake!!, issues)) null else e.id.also { println("$it (${e.mistake}): $issues") }
        }.toSet()
        assertEquals(MISNAMED, misnamed)
    }

    private fun named(tag: String, issues: List<StrokeIssue>): Boolean {
        val (type, fault) = EXPECTED.getValue(tag)
        return issues.any { it.type == type && (fault == null || fault in it.faults) }
    }

    @Test
    fun everyMistakeTagHasAnExpectedIssue() {
        assertEquals(entries.mapNotNull { it.mistake }.toSet() - EXPECTED.keys, emptySet<String>())
        assertEquals(emptyList<String>(), entries.filter { it.expect !in setOf("acceptable", "mistake") }.map { it.id })
        assertEquals(emptyList<String>(), entries.filter { (it.expect == "mistake") != (it.mistake != null) }.map { it.id })
    }

    private fun entry(id: String) = entries.single { it.id == id }

    @Test
    fun voicedKanaDrawnWithoutMarksReportsOnlyTheMarksMissing() {
        val e = entry("が-ok-1")
        val ref = KanaReference.compose(e.target, glyphs)!!
        val marks = ref.components.single { it.kind == ComponentKind.Dakuten }.strokes
        val issues = grade(e.target, e.strokes.dropLast(2)).issues
        assertEquals(marks.map { StrokeIssue(IssueType.Missing, it, null) }, issues)
    }

    @Test
    fun marksDrawnWithoutTheirKanaAreNotJudgedForPlacement() {
        val e = entry("が-ok-1")
        val issues = grade(e.target, e.strokes.takeLast(2)).issues
        assertTrue(issues.toString(), issues.none { it.type == IssueType.Placement })
        assertTrue(issues.toString(), issues.any { it.type == IssueType.Missing })
    }

    @Test
    fun exactMarksScaledWithoutTheirKanaAreNotJudgedForSizeOrSpacing() {
        // ぎ: one mark must not be taken for き's short stroke (a tie that once flipped to a joined, misplaced ゛).
        for (target in listOf("ぱ", "が", "ぎ", "ポ", "ガ")) for (scale in listOf(1f, 3f)) {
            val ref = KanaReference.compose(target, glyphs)!!
            val markComponent = ref.components.single { it.kind == ComponentKind.Dakuten || it.kind == ComponentKind.Handakuten }
            val marks = markComponent.strokes.map { ref.strokes[it] }
            val drawn = marks.map { s -> s.map { Pt(it.x * scale + 20, it.y * scale + 10) } }
            val issues = matcher.matchComponents(ref.strokes, drawn, ref.components).issues
            assertTrue("$target x$scale: $issues", issues.none { it.type == IssueType.Placement || it.type == IssueType.Joined })
            assertTrue("$target x$scale: $issues", issues.filter { it.type == IssueType.Missing }.none { it.refIndex in markComponent.strokes })
        }
    }

    @Test
    fun aSingleMisplacedVoicingMarkIsFlaggedAsTheMarkItWasTakenFor() {
        val e = entry("が-ok-1")
        val n = e.strokes.size
        val drawn = e.strokes.dropLast(2) + listOf(e.strokes[n - 1].map { Pt(it.x + 120, it.y - 120) })
        val m = grade(e.target, drawn)
        val ref = KanaReference.compose(e.target, glyphs)!!
        val marks = ref.components.single { it.kind == ComponentKind.Dakuten }.strokes
        val missing = m.issues.single { it.type == IssueType.Missing }.refIndex
        val placed = m.issues.single { it.type == IssueType.Placement }
        assertTrue(m.issues.toString(), placed.refIndex in marks && placed.refIndex != missing)
        assertTrue(m.flaggedRefStrokes.toString(), placed.refIndex in m.flaggedRefStrokes)
    }

    @Test
    fun groupPlacementFlagsEveryStrokeOfTheGroup() {
        val e = entry("が-ok-1")
        val n = e.strokes.size
        val first = e.strokes[n - 2]
        val second = e.strokes[n - 1]
        val dx = first.first().x - second.first().x + 2
        val dy = first.first().y - second.first().y + 2
        val drawn = e.strokes.dropLast(1) + listOf(second.map { Pt(it.x + dx, it.y + dy) })
        val m = grade(e.target, drawn)
        assertTrue(m.issues.toString(), m.issues.any { it.type == IssueType.Placement && ShapeFault.TooClose in it.faults })
        val ref = KanaReference.compose(e.target, glyphs)!!
        val marks = ref.components.single { it.kind == ComponentKind.Dakuten }.strokes.toSet()
        assertTrue(m.flaggedRefStrokes.toString(), m.flaggedRefStrokes.containsAll(marks))
        assertTrue(m.flaggedDrawnStrokes.toString(), m.flaggedDrawnStrokes.containsAll(setOf(n - 2, n - 1)))
    }

    @Test
    fun overlayShowsAMisplacedCircleWhereItWasDrawnRelativeToTheKana() {
        val e = entry("ぱ-ok-1")
        val width = boxOf(e.strokes).w
        val circle = e.strokes.last()
        val drawn = e.strokes.dropLast(1) + listOf(circle.map { Pt(it.x + 0.5 * width, it.y) })
        val m = grade(e.target, drawn)
        assertTrue(m.issues.toString(), m.issues.any { it.type == IssueType.Placement && it.component == ComponentKind.Handakuten })
        val ref = KanaReference.compose(e.target, glyphs)!!
        val refCircle = boxOf(listOf(ref.strokes.last()))
        val shown = boxOf(listOf(m.fit!!.apply(drawn.last())))
        assertTrue("circle shown at ${shown.cx}, reference ${refCircle.cx}", shown.cx - refCircle.cx > OVERLAY_SHIFT)
    }

    @Test
    fun plainKanaKeepTheOrdinaryMatcher() {
        for (e in entries.filter { it.target.length == 1 && KanaCatalog.voicingMark(it.target[0]) == null }) {
            val ref = KanaReference.compose(e.target, glyphs)!!
            assertEquals(e.id, matcher.match(ref.strokes, e.strokes), matcher.matchComponents(ref.strokes, e.strokes, ref.components))
        }
    }

    @Test
    fun voicingMarksAreTheLastShortStrokesOfEveryVoicedKanaInTheAsset() {
        val voiced = glyphs.keys.filter { it.length == 1 && KanaCatalog.voicingMark(it[0]) != null }
        assertTrue("asset has voiced kana", voiced.size >= 50)
        for (kana in voiced) {
            val ref = KanaReference.compose(kana, glyphs)!!
            val glyph = ref.components.single { it.isGlyph }
            val mark = ref.components.single { !it.isGlyph }
            val size = boxOf(glyph.strokes.map { ref.strokes[it] }).let { maxOf(it.w, it.h) }
            assertEquals(kana, ref.strokes.size, mark.strokes.last + 1)
            if (mark.kind == ComponentKind.Dakuten) {
                assertEquals(kana, 2, mark.strokes.count())
                mark.strokes.forEach { assertTrue("$kana stroke ${it + 1} is not a short mark", ref.strokes[it].length() < MARK_SHARE * size) }
            } else {
                val circle = ref.strokes[mark.strokes.single()]
                val gap = Math.hypot(circle.first().x - circle.last().x, circle.first().y - circle.last().y)
                assertTrue("$kana circle is open", gap < CLOSED_SHARE * circle.length())
            }
        }
    }

    private companion object {
        const val ASSET = "../app/src/main/assets/kana-strokes.json"
        const val SYNTHETIC = "src/test/resources/kana-synthetic/drawings.json"
        const val MARK_SHARE = 0.4
        const val CLOSED_SHARE = 0.25

        /**
         * Flagged mistakes whose issue is not the one [EXPECTED] names (wrong attribution, not a verdict gap; #174).
         * A raised or full-size small kana is given to the wrong glyph by stroke ownership, so the learner sees missing and
         * extra strokes (キュ-bad-1 even loses the whole キ) or a raised instead of a too-big ョ (ギョ-bad-1) rather than a
         * Placement fault on the small kana. Fixing ownership for small kana is a follow-up (#174); this set must only shrink.
         */
        val MISNAMED = setOf("ギョ-bad-1", "キュ-bad-1", "じゅ-bad-1", "ギュ-bad-1", "ぎゃ-bad-2")
        /** Reference units: half a glyph width to the right must show clearly in the overlay. */
        const val OVERLAY_SHIFT = 15.0

        /** The issue (and fault, when one is required) that names each mistake tag of the generator. */
        val EXPECTED: Map<String, Pair<IssueType, ShapeFault?>> = mapOf(
            "marks_wrong_order" to (IssueType.WrongOrder to null),
            "marks_before_base" to (IssueType.WrongOrder to null),
            "base_wrong_order" to (IssueType.WrongOrder to null),
            "mark_reversed" to (IssueType.Reversed to null),
            "base_reversed" to (IssueType.Reversed to null),
            "marks_far_away" to (IssueType.Placement to ShapeFault.TooFarFromKana),
            "marks_wrong_place" to (IssueType.Placement to null),
            "marks_inside_base" to (IssueType.Placement to null),
            "marks_too_big" to (IssueType.Placement to ShapeFault.TooBig),
            "marks_joined" to (IssueType.Joined to null),
            "mark_missing" to (IssueType.Missing to null),
            "extra_mark" to (IssueType.Extra to null),
            "circle_instead_of_marks" to (IssueType.WrongShape to ShapeFault.TooCurved),
            "marks_instead_of_circle" to (IssueType.WrongShape to ShapeFault.NotClosed),
            "base_wrong_shape" to (IssueType.WrongShape to null),
            "small_kana_full_size" to (IssueType.Placement to ShapeFault.TooBig),
            "small_kana_raised" to (IssueType.Placement to ShapeFault.TooHigh),
        )

        /**
         * Disagreements with the generator's labels, adjudicated in #174:
         * - き/さ/は hooks are omitted by the generator, and the matcher rightly asks for them.
         * - The generator's ふ and ゃ skeletons are crude.
         * - む stroke 2 is drawn further right than the reference.
         * - キ-bad-1's flaw is within the ordinary shape tolerance.
         */
        val KNOWN_GAPS = setOf(
            "ぎ-ok-1", "ぎ-ok-2", "ざ-ok-1", "ば-ok-1", "ば-ok-2", "ぱ-ok-1", "ぱ-ok-2",
            "ぶ-ok-1", "ぷ-ok-1", "ぷ-ok-2", "ぎゃ-ok-1", "ぎゃ-ok-2",
            "む-ok-1", "む-ok-2",
            "キ-bad-1",
        )
    }
}
