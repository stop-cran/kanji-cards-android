package io.github.stopcran.kanji.ui

import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.IssueType
import io.github.stopcran.kanji.core.draw.StrokeIssue
import io.github.stopcran.kanji.core.srs.Stacks
import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.KanjiEntity
import io.github.stopcran.kanji.data.ReviewLogEntity
import io.github.stopcran.kanji.data.Settings
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Real drawing touches and production Mistakes renderer; recognition alone is a disclosed deterministic fake. */
class KanjiMistakesFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun englishMistakesAfterSwappedStrokes() = mistakes("en")
    @Test fun russianMistakesAfterSwappedStrokes() = mistakes("ru")
    @Test fun englishIdentityOrderUsesSequenceCopy() = sequenceCopy("en")
    @Test fun russianIdentityOrderUsesSequenceCopy() = sequenceCopy("ru")

    private fun sequenceCopy(language: String) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val context = target.createConfigurationContext(Configuration(target.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        })
        rule.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
                MaterialTheme { StrokeIssueText(StrokeIssue(IssueType.WrongOrder, 2, 2)) }
            }
        }
        rule.onNodeWithText(
            context.getString(io.github.stopcran.kanji.R.string.draw_stroke_wrong_sequence, 3), substring = true,
        ).assertIsDisplayed()
        capture("kanji-sequence-copy-$language.png")
    }

    private fun mistakes(language: String) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val localized = target.createConfigurationContext(Configuration(target.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(language))
        })
        val preferences = "kanji-mistakes-${UUID.randomUUID()}"
        val context = object : ContextWrapper(localized) {
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(preferences, mode)
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val settings = Settings(context).also {
            it.setSource("https://github.com/fixture/drawing", "main")
            it.setStack(Stacks.ALL)
            it.setWeekPlan("FFFFFFF")
            it.setDailyNewCards(1)
            it.setTraceNew(false)
        }
        val recognizer = object : InkRecognition {
            override suspend fun prepare() = ModelState.Ready
            override suspend fun candidates(strokes: List<List<TimedPt>>) = listOf("二")
            override fun close() = Unit
        }
        val vm = DrawViewModel(Services(db, settings, context), recognizer)
        val models = ViewModelStore().apply { put("drawing", vm) }
        val destination = AppDestination.parse("draw:${UUID.randomUUID()}") as AppDestination.Draw
        try {
            runBlocking {
                val source = settings.source.value.id
                db.content().insertKanji(listOf(KanjiEntity(
                    source, "二", "two", 5, "", 2, null, null, "ニ", "ふた", "", "Synthetic native fixture",
                    """{"schemaVersion":1,"kanji":"二","viewBox":[0,0,109,109],"strokeCount":2,"strokes":[{"id":1,"points":[[25,35],[75,35]]},{"id":2,"points":[[15,70],[85,70]]}]}""", 0,
                )))
                for (days in 1..2) db.reviews().putLog(ReviewLogEntity(
                    0, source, Stacks.ALL, "二", StudyMode.Quiz.name, 3, System.currentTimeMillis() - days * 86_400_000L,
                ))
            }
            rule.setContent {
                CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides context.resources.configuration) {
                    MaterialTheme { DrawScreen(destination, {}, {}, {}, vm) }
                }
            }
            rule.waitUntil(15_000) { vm.ui != DrawUi.Loading }
            assertTrue("Expected a drawing question, got ${vm.ui}", vm.ui is DrawUi.Question)
            rule.onNode(hasContentDescription(if (language == "ru") "Область для рисования" else "Drawing area", substring = true))
                .performScrollTo().performTouchInput {
                    swipe(Offset(width * 0.15f, height * 0.70f), Offset(width * 0.85f, height * 0.70f), 400)
                    swipe(Offset(width * 0.25f, height * 0.35f), Offset(width * 0.75f, height * 0.35f), 400)
                }
            rule.onNodeWithText(context.getString(io.github.stopcran.kanji.R.string.check)).performScrollTo().performClick()
            rule.waitUntil(15_000) { vm.ui is DrawUi.Answer }
            val answer = vm.ui as DrawUi.Answer
            assertEquals(DrawOutcome.Mistakes, answer.outcome)
            val order = answer.match.issues.filter { it.type == IssueType.WrongOrder }
            assertTrue(order.toString(), order.isNotEmpty())
            assertTrue(order.toString(), order.all { it.refIndex != it.drawnIndex })
            rule.onNodeWithText(context.getString(io.github.stopcran.kanji.R.string.draw_outcome_mistakes))
                .performScrollTo().assertIsDisplayed()
            capture("kanji-mistakes-$language-panels.png")
            val issue = order.first()
            rule.onNodeWithText(context.getString(
                io.github.stopcran.kanji.R.string.draw_stroke_wrong_order, issue.refIndex!! + 1, issue.drawnIndex!! + 1,
            ), substring = true).performScrollTo().assertIsDisplayed()
            capture("kanji-mistakes-$language-order.png")
            rule.onNodeWithText(context.getString(io.github.stopcran.kanji.R.string.next)).performScrollTo().assertIsDisplayed()
        } finally {
            rule.runOnIdle { models.clear() }
            runBlocking {
                withTimeout(10_000) {
                    while (db.reviews().allSessions().any { it.endedAtMs == null }) delay(10)
                }
            }
            db.close()
            target.deleteSharedPreferences(preferences)
        }
    }

    private fun capture(name: String) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        rule.waitForIdle()
        File(context.getExternalFilesDir(null), name).outputStream().use {
            rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
