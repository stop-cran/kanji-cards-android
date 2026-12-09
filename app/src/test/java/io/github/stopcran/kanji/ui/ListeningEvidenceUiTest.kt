package io.github.stopcran.kanji.ui

import android.app.Application
import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.stopcran.kanji.core.listening.ListeningTurn
import io.github.stopcran.kanji.core.listening.TaskChoiceMode
import io.github.stopcran.kanji.core.taskFixture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ListeningEvidenceUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun evidenceShowsOnlyReferencedCapturedTurnsAndHandlesMissingIds() {
        val turns = listOf(
            ListeningTurn("t1", "a", "Captured quotation.", "Captured translation."),
            ListeningTurn("t2", "b", "Unreferenced quotation.", "Unreferenced translation."),
        )
        rule.setContent { MaterialTheme {
            Page("Feedback") { ListeningPassageEvidence(turns, listOf("t1", "t1", "missing")) }
        } }
        rule.onNodeWithText("Evidence: t1").assertIsDisplayed()
        rule.onNodeWithText("Captured quotation.").assertIsDisplayed()
        rule.onNodeWithText("Captured translation.").assertIsDisplayed()
        rule.onNodeWithText("Unreferenced quotation.").assertDoesNotExist()
        rule.onNodeWithText("Evidence: missing").assertIsDisplayed()
        rule.onNodeWithText("This transcript reference is unavailable.").assertIsDisplayed()
    }

    @Test fun unnumberedChoicesKeepNumericAnswerTextAndLocalizedFeedback() {
        val original = taskFixture().task
        val task = original.copy(options = original.options.mapIndexed { index, option ->
            option.copy(label = listOf("3 people", "2.5 hours", "Room 4", "5 minutes")[index])
        })
        val selected = mutableStateOf<String?>(null)
        val reveal = mutableStateOf(false)
        val feedback = mutableStateOf(false)
        val language = mutableStateOf("en")
        val app = RuntimeEnvironment.getApplication()
        rule.setContent {
            val configuration = Configuration(app.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(language.value))
            }
            val context = app.createConfigurationContext(configuration)
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration) {
                MaterialTheme { Page("Choice labels") {
                    if (feedback.value) ListeningTaskFeedbackBody(task, selected.value, Modifier, emptyMap(), {}, {}, true,
                        task.options.reversed(), numbered = false)
                    else ListeningTaskChoices(task, selected.value, true, reveal.value, { selected.value = it }, Modifier,
                        task.options.reversed(), numbered = false)
                } }
            }
        }
        task.options.forEach {
            rule.onNodeWithText(it.label).performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("${it.number}. ${it.label}").assertDoesNotExist()
        }
        val wrong = task.options[1]
        rule.onNodeWithText(wrong.label).performClick().assertIsSelected()
        rule.runOnIdle {
            assertEquals(wrong.id, selected.value)
            reveal.value = true
        }
        rule.onNodeWithText(wrong.label).assertIsSelected()
        rule.runOnIdle { feedback.value = true }
        for (locale in listOf("en", "ru", "en")) {
            rule.runOnIdle { language.value = locale }
            val correctPrefix = if (locale == "ru") "Правильно: " else "Correct: "
            val selectedPrefix = if (locale == "ru") "Ваш ответ: " else "Your answer: "
            rule.onNodeWithText("${correctPrefix}3 people").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("${selectedPrefix}2.5 hours").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("${correctPrefix}1. 3 people").assertDoesNotExist()
            rule.onNodeWithText("${selectedPrefix}2. 2.5 hours").assertDoesNotExist()
            rule.onNodeWithText("Room 4").assertExists()
        }
    }

    @Test fun sharedFixedOrderPresentationKeepsNumbersBeforeAndAfterReveal() {
        val original = taskFixture().task
        val mode = mutableStateOf(TaskChoiceMode.Text)
        val reveal = mutableStateOf(false)
        val feedback = mutableStateOf(false)
        rule.setContent { MaterialTheme { Page("Fixed choices") {
            val task = original.copy(choiceMode = mode.value)
            if (feedback.value) ListeningTaskFeedbackBody(task, task.options[1].id, Modifier, emptyMap(), {}, {}, true)
            else ListeningTaskChoices(task, null, true, reveal.value, {}, Modifier)
        } } }
        for (choiceMode in TaskChoiceMode.entries) {
            rule.runOnIdle { mode.value = choiceMode; reveal.value = false; feedback.value = false }
            original.options.forEach {
                val label = if (choiceMode == TaskChoiceMode.Text) "${it.number}. ${it.label}" else it.number.toString()
                rule.onNodeWithText(label).performScrollTo().assertIsDisplayed()
                rule.onNodeWithText(it.label).assertDoesNotExist()
            }
            rule.runOnIdle { reveal.value = true }
            original.options.forEach {
                rule.onNodeWithText("${it.number}. ${it.label}").performScrollTo().assertIsDisplayed()
            }
            rule.runOnIdle { feedback.value = true }
            rule.onNodeWithText("Correct: 1. ${original.options[0].label}").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Your answer: 2. ${original.options[1].label}").performScrollTo().assertIsDisplayed()
        }
    }
}
