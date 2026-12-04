package io.github.stopcran.kanji.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.stopcran.kanji.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class PageChromeTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun pageFooterRemainsVisibleWhileLongDetailsScroll() {
        var advances = 0
        rule.setContent {
            MaterialTheme {
                Page("Feedback", footer = {
                    androidx.compose.material3.Button(onClick = { advances++ }) { Text("Continue") }
                }) {
                    repeat(40) { Text("Detailed explanation $it") }
                }
            }
        }
        val action = rule.onNodeWithText("Continue").assertIsDisplayed()
        val position = action.fetchSemanticsNode().boundsInRoot
        rule.onNodeWithText("Detailed explanation 39").performScrollTo().assertIsDisplayed()
        assertEquals(position, action.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        action.performClick()
        rule.runOnIdle { assertEquals(1, advances) }
    }

    @Test
    fun answerFeedbackIsNotColourOnly() {
        rule.setContent {
            AnswerOption("wind", Verdict.Correct)
            AnswerOption("air", Verdict.Wrong)
            AnswerOption("spirit", Verdict.Neutral)
        }
        rule.onNodeWithText("✓ wind").assertIsDisplayed()
        rule.onNodeWithText("✗ air").assertIsDisplayed()
        rule.onNodeWithText("spirit").assertIsDisplayed()
        val context = ApplicationProvider.getApplicationContext<Application>()
        rule.onNodeWithContentDescription(context.getString(R.string.answer_correct_accessibility, "wind")).assertIsDisplayed()
        rule.onNodeWithContentDescription(context.getString(R.string.answer_wrong_accessibility, "air")).assertIsDisplayed()
        rule.onNodeWithContentDescription("spirit").assertIsDisplayed()
    }

    @Test
    fun sessionCounterExplainsQueuedRepeatsOnDemand() {
        rule.setContent {
            MaterialTheme {
                SessionRemaining(3)
            }
        }
        rule.onNodeWithText("Questions left: 3").assertIsDisplayed()
        rule.onNodeWithText("This count includes queued repeats.", substring = true).assertDoesNotExist()
        rule.onNodeWithContentDescription("Why can questions repeat?").performClick()
        rule.onNodeWithText("About questions left").assertIsDisplayed()
        rule.onNodeWithText(
            "This count includes queued repeats. A missed question may return after other questions when available, " +
                "so the count can stay the same after you answer.",
        ).assertIsDisplayed()
        rule.onNodeWithText("Close").performClick()
        rule.onNodeWithText("About questions left").assertDoesNotExist()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun answerOptionOccupiesTheSameHeightAsTheQuestionButton() {
        val long = "a rather long meaning that wraps onto a second line on a narrow screen"
        val cases = listOf("wind" to TextUnit.Unspecified, "か" to 24.sp, long to TextUnit.Unspecified)
        val fontScale = mutableFloatStateOf(1f)
        val current = mutableStateOf(cases.first())
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.floatValue)) {
                MaterialTheme {
                    val (text, fontSize) = current.value
                    Column(Modifier.width(240.dp)) {
                        Box(Modifier.testTag("button")) {
                            OutlinedButton(onClick = {}, modifier = Modifier.fillMaxWidth()) { Text(text, fontSize = fontSize) }
                        }
                        Box(Modifier.testTag("answer")) { AnswerOption(text, Verdict.Neutral, fontSize) }
                    }
                }
            }
        }
        for (scale in listOf(1f, 2f)) for (case in cases) {
            fontScale.floatValue = scale
            current.value = case
            rule.waitForIdle()
            val button = rule.onNodeWithTag("button").getUnclippedBoundsInRoot().height
            val answer = rule.onNodeWithTag("answer").getUnclippedBoundsInRoot().height
            assertEquals("${case.first} at ${scale}x", button.value, answer.value, 0.5f)
        }
    }

    /**
     * Question (phase 0), answer (1) and intro card (2) in a fixed-height Page below a session counter; the answer adds a result
     * line and [inserted] above the options, while [hint] precedes only the question's.
     */
    private fun anchoredQuiz(prompt: Int, inserted: Int, tail: Int, hint: Int = 0): androidx.compose.runtime.MutableIntState {
        val phase = androidx.compose.runtime.mutableIntStateOf(0)
        rule.setContent {
            MaterialTheme {
                Box(Modifier.height(480.dp)) {
                    val anchor = rememberOptionAnchor()
                    Page("Quiz", scroll = anchor.scroll) {
                        SessionRemaining(3)
                        if (phase.intValue == 2) {
                            repeat(40) { Text("Intro $it") }
                        } else if (phase.intValue == 0) {
                            Box(Modifier.height((prompt + hint).dp))
                            AnchoredOptions(anchor.question()) {
                                repeat(4) { Box(Modifier.testTag("option$it")) { OutlinedButton({}, Modifier.fillMaxWidth()) { Text("q$it") } } }
                            }
                        } else {
                            Text("Not quite", Modifier.fillMaxWidth().testTag("result").then(anchor.feedback()))
                            Box(Modifier.height(prompt.dp))
                            Box(Modifier.height(inserted.dp))
                            AnchoredOptions(anchor.answer()) {
                                repeat(4) { Box(Modifier.testTag("option$it")) { AnswerOption("a$it", Verdict.Neutral) } }
                            }
                            repeat(tail) { Text("Detail $it") }
                            anchor.Reserve()
                        }
                    }
                }
            }
        }
        return phase
    }

    private fun counterTop() = rule.onNodeWithText("Questions left: 3").getUnclippedBoundsInRoot().top

    private fun optionTop(index: Int) = rule.onNodeWithTag("option$index").getUnclippedBoundsInRoot().top

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun answerKeepsOptionsWhereTheyWereOnALongPage() {
        val phase = anchoredQuiz(prompt = 200, inserted = 0, tail = 30)
        val before = optionTop(3)
        val counter = counterTop()
        phase.intValue = 1
        rule.waitForIdle()
        assertEquals(before.value, optionTop(3).value, 1f)
        rule.onNodeWithTag("result").assertIsDisplayed()
        assert(counterTop() < counter) { "anchoring was expected to scroll the counter up" }
        phase.intValue = 2
        rule.waitForIdle()
        assertEquals(counter.value, counterTop().value, 1f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun shortAnswerPageReservesRoomToKeepOptionsInPlace() {
        val phase = anchoredQuiz(prompt = 80, inserted = 0, tail = 0)
        val before = optionTop(0)
        phase.intValue = 1
        rule.waitForIdle()
        assertEquals(before.value, optionTop(0).value, 1f)
        rule.onNodeWithTag("result").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun resultLineStaysVisibleWhenOptionsCannotStayInPlace() {
        val phase = anchoredQuiz(prompt = 300, inserted = 200, tail = 10)
        rule.onNodeWithTag("option3").performScrollTo()
        val before = optionTop(0)
        phase.intValue = 1
        rule.waitForIdle()
        val result = rule.onNodeWithTag("result").assertIsDisplayed().getUnclippedBoundsInRoot()
        val page = rule.onNodeWithText("Quiz").getUnclippedBoundsInRoot()
        assert(result.top >= page.bottom) { "result at ${result.top} hidden under title ending at ${page.bottom}" }
        assert(optionTop(0) > before) { "options were expected to move down when the result line limits scrolling" }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun answerWithLessTextAboveKeepsOptionsInPlace() {
        val phase = anchoredQuiz(prompt = 100, inserted = 0, tail = 0, hint = 120)
        val before = optionTop(0)
        phase.intValue = 1
        rule.waitForIdle()
        assertEquals(before.value, optionTop(0).value, 1f)
        phase.intValue = 0
        rule.waitForIdle()
        assertEquals(before.value, optionTop(0).value, 1f)
    }

    @Test
    fun dontKnowButtonClicks() {
        var clicks = 0
        rule.setContent { DontKnowButton { clicks++ } }
        rule.onNodeWithText("I don't know").performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun pageShowsTitleAndBackNavigates() {
        var backs = 0
        rule.setContent { Page("Cards (3)", onBack = { backs++ }) { androidx.compose.material3.Text("content") } }
        rule.onNodeWithText("Cards (3)").assertIsDisplayed()
        rule.onNodeWithText("content").assertIsDisplayed()
        rule.onNode(hasContentDescription("Back")).performClick()
        assertEquals(1, backs)
    }

    @Test
    fun pageWithoutBackHasNoBackButton() {
        rule.setContent { Page("Home") { androidx.compose.material3.Text("x") } }
        rule.onNode(hasContentDescription("Back")).assertDoesNotExist()
    }
}
