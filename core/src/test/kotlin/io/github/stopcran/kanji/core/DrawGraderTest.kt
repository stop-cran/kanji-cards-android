package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.draw.DrawGrader
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.IssueType
import io.github.stopcran.kanji.core.draw.ShapeFault
import io.github.stopcran.kanji.core.draw.MatchResult
import io.github.stopcran.kanji.core.draw.StrokeIssue
import io.github.stopcran.kanji.core.draw.describe
import io.github.stopcran.kanji.core.draw.lookalikeFromCandidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawGraderTest {
    private val clean = MatchResult(emptyList(), 4, 4, 4)
    private val mistakes = MatchResult(listOf(StrokeIssue(IssueType.Reversed, 1, 1)), 4, 4, 4)
    private val unrecognizable = MatchResult(listOf(StrokeIssue(IssueType.Missing, 0, null), StrokeIssue(IssueType.Missing, 1, null), StrokeIssue(IssueType.Missing, 2, null)), 4, 1, 1)

    @Test
    fun cleanMatchWinsOverRecogniser() {
        assertEquals(DrawOutcome.Clean, DrawGrader.outcome(listOf("x"), "日", clean))
        assertEquals(DrawOutcome.Clean, DrawGrader.outcome(null, "日", clean))
    }

    @Test
    fun recognisedWithIssuesIsMistakes() {
        assertEquals(DrawOutcome.Mistakes, DrawGrader.outcome(listOf("目", "日"), "日", mistakes))
        assertEquals(DrawOutcome.Mistakes, DrawGrader.outcome(listOf("日"), "日", unrecognizable))
    }

    @Test
    fun notRecognisedIsRejectedEvenIfStrokesLookClose() {
        assertEquals(DrawOutcome.NotRecognized, DrawGrader.outcome(listOf("目", "自", "白", "百", "貝", "日"), "日", mistakes))
    }

    @Test
    fun withoutRecogniserMatcherDecides() {
        assertEquals(DrawOutcome.Mistakes, DrawGrader.outcome(null, "日", mistakes))
        assertEquals(DrawOutcome.NotRecognized, DrawGrader.outcome(null, "日", unrecognizable))
    }

    @Test
    fun strokeLookalikeRejectsAnOtherwiseCleanDrawing() {
        assertEquals(DrawOutcome.NotRecognized, DrawGrader.outcome(listOf("目", "日"), "日", clean, strokeLookalike = "目"))
        assertEquals(DrawOutcome.NotRecognized, DrawGrader.outcome(null, "日", clean, strokeLookalike = "目"))
        assertEquals(DrawOutcome.Clean, DrawGrader.outcome(listOf("日", "目"), "日", clean, strokeLookalike = "目"))
        assertEquals(DrawOutcome.Mistakes, DrawGrader.outcome(listOf("日", "目"), "日", mistakes, strokeLookalike = "目"))
    }

    @Test
    fun lookalikeFromCandidatesTakesOnlyASingleOtherHanTopGuess() {
        assertEquals("風", lookalikeFromCandidates(listOf("風", "気"), "気"))
        assertEquals(null, lookalikeFromCandidates(listOf("気", "風"), "気"))
        assertEquals(null, lookalikeFromCandidates(listOf("風気"), "気"))
        assertEquals(null, lookalikeFromCandidates(listOf("a"), "気"))
        assertEquals(null, lookalikeFromCandidates(listOf(""), "気"))
        assertEquals(null, lookalikeFromCandidates(listOf("あ"), "気"))
        assertEquals(null, lookalikeFromCandidates(null, "気"))
        assertEquals(null, lookalikeFromCandidates(emptyList(), "気"))
    }

    @Test
    fun emptyDrawingIsNotRecognised() {
        assertEquals(DrawOutcome.NotRecognized, DrawGrader.outcome(listOf("日"), "日", MatchResult(emptyList(), 4, 0, 0)))
    }

    @Test
    fun describesIssuesWithOneBasedNumbers() {
        assertTrue(StrokeIssue(IssueType.Joined, 0, 0).describe().contains("1 and 2"))
        assertTrue(StrokeIssue(IssueType.Reversed, 2, 2).describe().contains("Stroke 3"))
        assertEquals(
            "Stroke 3 was drawn out of sequence with the other strokes",
            StrokeIssue(IssueType.WrongOrder, 2, 2).describe(),
        )
    }

    @Test
    fun wrongShapeNamesTheFaults() {
        val generic = StrokeIssue(IssueType.WrongShape, 4, 5).describe()
        assertTrue(generic, generic.startsWith("Stroke 5 has the wrong shape"))
        assertEquals("Stroke 5 is drawn too low", StrokeIssue(IssueType.WrongShape, 4, 5, listOf(ShapeFault.TooLow)).describe())
        assertEquals(
            "Stroke 2 is drawn too high, too short and too curved",
            StrokeIssue(IssueType.WrongShape, 1, 1, listOf(ShapeFault.TooHigh, ShapeFault.TooShort, ShapeFault.TooCurved)).describe(),
        )
    }
}
