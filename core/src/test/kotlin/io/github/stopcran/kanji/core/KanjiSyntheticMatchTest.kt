package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.StrokeData
import io.github.stopcran.kanji.core.draw.DrawGrader
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.IssueType
import io.github.stopcran.kanji.core.draw.LookalikeGate
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.StrokeMatcher
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KanjiSyntheticMatchTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val root = File("src/test/resources/kanji-synthetic")
    private val matcher = StrokeMatcher()
    private val references by lazy {
        root.resolve("references").listFiles()!!.associate { file ->
            val data = json.decodeFromString(StrokeData.serializer(), file.readText())
            data.kanji to data.strokes.map { stroke -> stroke.points.map { Pt(it[0], it[1]) } }
        }
    }

    @Test
    fun syntheticVerdictsAndAttributionHaveNoGaps() {
        val expected = mapOf(
            "wrong_order" to IssueType.WrongOrder, "missing" to IssueType.Missing, "extra" to IssueType.Extra,
            "reversed" to IssueType.Reversed, "joined" to IssueType.Joined, "broken" to IssueType.Broken,
        )
        val failures = ArrayList<String>()
        val entries = json.parseToJsonElement(root.resolve("synthetic.json").readText()).jsonArray
        assertEquals(22, entries.size)
        for (entry in entries) {
            val e = entry.jsonObject
            val id = e.getValue("id").jsonPrimitive.content
            val target = e.getValue("target").jsonPrimitive.content
            val drawn = e.getValue("strokes").jsonArray.map { s ->
                s.jsonArray.map { p -> Pt(p.jsonArray[0].jsonPrimitive.double, p.jsonArray[1].jsonPrimitive.double) }
            }
            val match = matcher.match(references.getValue(target), drawn)
            val tag = e["mistake"]?.jsonPrimitive?.content
            if (tag == null) {
                if (!match.clean) failures += "$id: ${match.issues}"
            } else if (tag == "lookalike") {
                val other = e.getValue("drawnAs").jsonPrimitive.content
                val gate = LookalikeGate(matcher).find(target, match, drawn, references.toList(), listOf(other))
                val outcome = DrawGrader.outcome(listOf(other), target, match, strokeLookalike = gate)
                if (outcome != DrawOutcome.NotRecognized) failures += "$id: $outcome, gate=$gate, ${match.issues}"
            } else if (match.issues.none { it.type == expected.getValue(tag) }) {
                failures += "$id: expected $tag, ${match.issues}"
            }
            if (match.issues.any { it.type == IssueType.WrongOrder && it.refIndex == it.drawnIndex }) {
                failures += "$id: identity WrongOrder"
            }
            assertEquals(tag == null, e.getValue("expect").jsonPrimitive.content == "acceptable")
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun targetTopOneWinsWithoutDisablingOtherLookalikeChecks() {
        val target = "午"
        val drawn = references.getValue("牛")
        val match = matcher.match(references.getValue(target), drawn)
        assertTrue(match.issues.toString(), match.clean)
        val gate = LookalikeGate(matcher)
        assertEquals("牛", gate.find(target, match, drawn, references.toList(), listOf("牛", target)))
        assertEquals("牛", gate.find(target, match, drawn, references.toList(), null))
        assertEquals("牛", gate.find(target, match, drawn, references.toList(), emptyList()))
        assertEquals(null, gate.find(target, match, drawn, references.toList(), listOf(target, "牛")))
    }

    @Test
    fun orderPermutationKeepsFixedStrokeOutOfFeedback() {
        val reference = references.getValue("書")
        val order = listOf(4, 3, 2, 1, 0) + (5 until reference.size)
        val match = matcher.match(reference, order.map { reference[it] })
        assertTrue(match.issues.toString(), match.issues.any { it.type == IssueType.WrongOrder })
        assertTrue(match.issues.toString(), match.issues.none { it.type == IssueType.WrongOrder && it.refIndex == it.drawnIndex })
    }

    @Test
    fun multipleStructuralLinksKeepTheirAttribution() {
        val man = references.getValue("男")
        val joined = listOf(man[0] + man[1], man[2], man[3] + man[4], man[5], man[6])
        val two = matcher.match(man, joined)
        assertEquals(two.issues.toString(), setOf(0, 3), two.issues.filter { it.type == IssueType.Joined }.map { it.refIndex }.toSet())
        val he = references.getValue("何")
        val last = he.last()
        val mixed = listOf(he[0] + he[1]) + he.drop(2).dropLast(1) +
            listOf(last.take(last.size / 2 + 1), last.drop(last.size / 2))
        val result = matcher.match(he, mixed)
        assertTrue(result.issues.toString(), result.issues.any { it.type == IssueType.Joined && it.refIndex == 0 })
        assertTrue(result.issues.toString(), result.issues.any { it.type == IssueType.Broken && it.refIndex == 6 })
    }

    @Test(timeout = 15_000)
    fun denseHighStrokeAssignmentAndLookalikePoolStayBounded() {
        val reference = references.getValue("題")
        val drawn = reference.map { s -> s.map { Pt(it.x + 0.4, it.y - 0.3) } }
        repeat(30) {
            val result = matcher.match(reference, drawn)
            assertTrue(result.issues.toString(), result.clean)
            assertEquals(null, LookalikeGate(matcher).find("題", result, drawn, references.toList()))
        }
    }
}
