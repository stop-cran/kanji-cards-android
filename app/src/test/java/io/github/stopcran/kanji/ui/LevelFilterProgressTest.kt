package io.github.stopcran.kanji.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import io.github.stopcran.kanji.core.kana.KanaScript
import io.github.stopcran.kanji.core.srs.ProgressCount
import io.github.stopcran.kanji.core.srs.StudyProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LevelFilterProgressTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun chipsExposeExactProgressAndSelectedSkillBreakdown() {
        val selected = mutableStateOf("N5")
        val progress = mapOf(
            "N5" to StudyProgress(
                mapOf("Meaning" to ProgressCount(1, 2), "Drawing" to ProgressCount(0, 2)),
            ),
            "N4" to StudyProgress(emptyMap()),
        )
        rule.setContent {
            MaterialTheme {
                LevelFilter(
                    choices = listOf("N5", "N4"),
                    selected = selected.value,
                    onSelect = { selected.value = it },
                    label = { it },
                    progress = { progress.getValue(it) },
                )
            }
        }

        rule.onNodeWithContentDescription("N5, 25% solid progress, 1 of 4 skill-item entries", useUnmergedTree = true)
            .assertExists()
        rule.onNodeWithText("Solid progress: 25% (1 of 4 skill-item entries)").assertExists()
        rule.onNodeWithText("Meaning: 50% (1 of 2)").assertExists()
        rule.onNodeWithText("Drawing: 0% (0 of 2)").assertExists()

        rule.onNodeWithText("N4").performClick().assertIsSelected()
        rule.onNodeWithText("N4, no level-specific progress available", useUnmergedTree = true).assertExists()
        rule.runOnIdle { assertEquals("N4", selected.value) }
    }

    @Test
    fun kanaScriptSelectorShowsProgressAndAccessibleSelection() {
        val overview = KanaOverview(emptyMap(), null, Instant.parse("2026-01-01T00:00:00Z"))
        val hiragana = overview.progress(KanaScript.Hiragana).total
        val description = "Hiragana, ${hiragana.percent}% solid progress, ${hiragana.solid} of ${hiragana.total} skill-item entries"
        rule.setContent {
            MaterialTheme {
                KanaPage(overview, {}, { _, _, _ -> })
            }
        }

        rule.onNodeWithContentDescription(description).assertIsSelected()
        rule.onNodeWithText(
            "Solid progress: ${hiragana.percent}% (${hiragana.solid} of ${hiragana.total} skill-item entries)",
        ).assertExists()
        rule.onNodeWithText("Katakana").performClick().assertIsSelected()
    }

    @Test
    fun recommendationExposesSeparateStartAndLaterActions() {
        var started = false
        var deferred = false
        rule.setContent {
            MaterialTheme { AdvancementOffer("N5", "N4", { started = true }, { deferred = true }) }
        }
        rule.onNodeWithText("Try N4?").assertExists()
        rule.onNodeWithText("Start N4").performClick()
        rule.onNodeWithText("Not yet").performClick()
        rule.runOnIdle {
            assertEquals(true, started)
            assertEquals(true, deferred)
        }
    }

    @Test
    fun kanaPageShowsWritingEntryOnlyWhenProvided() {
        val overview = KanaOverview(emptyMap(), null, Instant.parse("2026-01-01T00:00:00Z"))
        var opened: WritingSystemEntry? = null
        val entry = WritingSystemEntry("owner/repo", "articles/japanese-writing-system-overview.md")
        val writing = mutableStateOf(WritingSystemLookup(true, entry))
        rule.setContent {
            MaterialTheme {
                KanaPage(
                    overview = overview,
                    onBack = {},
                    onStudy = { _, _, _ -> },
                    writing = writing.value,
                    onOpenWriting = { opened = it },
                )
            }
        }
        rule.onNodeWithText("Reading and writing Japanese").performClick()
        rule.runOnIdle { assertEquals(entry, opened) }

        rule.runOnIdle { writing.value = WritingSystemLookup.Absent }
        rule.onNodeWithText("Reading and writing Japanese").assertDoesNotExist()
    }

    /** A restored Kana page must not let the entry's first, still-empty lookup frame clamp its saved scroll. */
    @Test
    fun kanaPageHoldsRestoredScrollUntilWritingEntryLoads() {
        val overview = KanaOverview(emptyMap(), null, Instant.parse("2026-01-01T00:00:00Z"))
        val loaded = WritingSystemLookup(true, WritingSystemEntry("owner/repo", "articles/japanese-writing-system-overview.md"))
        val writing = mutableStateOf(loaded)
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            MaterialTheme {
                Box(Modifier.size(360.dp, 400.dp)) {
                    KanaPage(overview, {}, { _, _, _ -> }, writing.value, {})
                }
            }
        }
        val vertical = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        fun range() = rule.onNode(vertical).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        rule.onNode(vertical).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        val bottom = range().value()
        assertTrue(bottom > 0f)
        assertEquals(range().maxValue(), bottom)
        rule.runOnIdle { writing.value = WritingSystemLookup.Loading }
        restoration.emulateSavedInstanceStateRestore()
        rule.runOnIdle { writing.value = loaded }
        assertEquals(bottom, range().value())
    }
}
