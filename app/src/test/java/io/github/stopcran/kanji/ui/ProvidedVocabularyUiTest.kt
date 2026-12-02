package io.github.stopcran.kanji.ui

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.github.stopcran.kanji.data.WordFamiliarity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ProvidedVocabularyUiTest {
    @get:Rule val rule = createComposeRule()

    private val entries = listOf("known" to "Known", "weak" to "Weak", null to "Unlinked")

    private fun mount(familiarity: WordFamiliarity, retry: () -> Unit = {}) {
        rule.setContent {
            var showAll by remember { mutableStateOf(false) }
            MaterialTheme {
                Page("Vocabulary") {
                    ProvidedVocabulary(entries, { it.first }, familiarity, showAll, { showAll = it }, retry) { Text("entry ${it.second}") }
                }
            }
        }
    }

    @Test fun readyFilterHidesOnlyFamiliarLinkedWordsUntilShowAll() {
        mount(WordFamiliarity.Ready(setOf("known")))
        rule.onNodeWithText("Not yet familiar (2)").assertIsDisplayed()
        rule.onNodeWithText("entry Weak").assertIsDisplayed()
        rule.onNodeWithText("entry Unlinked").assertIsDisplayed()
        rule.onNodeWithText("entry Known").assertDoesNotExist()
        rule.onNodeWithText("Hidden entries are words already solid in your Word practice.").assertIsDisplayed()
        rule.onNodeWithText("Show all (3)").performClick()
        rule.onNodeWithText("entry Known").assertIsDisplayed()
    }

    @Test fun unavailableFamiliarityOffersRetryAndAnUnfilteredList() {
        var retries = 0
        mount(WordFamiliarity.Unavailable) { retries++ }
        rule.onNodeWithText("entry Weak").assertDoesNotExist()
        rule.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
        rule.onNodeWithText("Show all without filtering").performClick()
        rule.onNodeWithText("entry Known").assertIsDisplayed()
        rule.onNodeWithText("entry Unlinked").assertIsDisplayed()
    }
}
