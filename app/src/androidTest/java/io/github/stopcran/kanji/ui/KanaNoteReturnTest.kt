package io.github.stopcran.kanji.ui

import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.kana.KANA_SOURCE_ID
import io.github.stopcran.kanji.core.kana.KanaCatalog
import io.github.stopcran.kanji.core.kana.KanaMode
import io.github.stopcran.kanji.core.kana.KanaScript
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.ArticleEntity
import io.github.stopcran.kanji.data.ContentRows
import io.github.stopcran.kanji.data.KanaNoteEntity
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.SyncMetaEntity
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class KanaNoteReturnTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val scroll = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
    private val glyph = "ん"
    private val mode = KanaMode.QuizKanaToRomaji

    @Test fun delayedNoteRestoresStudyAndExpandedFeedbackAfterDocumentBack() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = "kana-note-return-${UUID.randomUUID()}"
        val english = Configuration(target.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        val context = object : ContextWrapper(target.createConfigurationContext(english)) {
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(prefs, mode)
        }
        val queries = Executors.newSingleThreadExecutor()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).setQueryExecutor(queries).build()
        val settings = Settings(context).also {
            it.setWeekPlan("FFFFFFF")
            it.setDailyNewCards(1)
            check(it.setSource("https://github.com/fixture/kana", "notes"))
        }
        val services = Services(db, settings, context)
        val vm = KanaStudyViewModel(services)
        val source = settings.source.value
        val doc = mutableStateOf<String?>(null)
        var exits = 0
        try {
            runBlocking {
                val body = "# Long note\n\n" + (1..30).joinToString("\n\n") { "Note paragraph $it" } + "\n\n[Read more](guide.md)"
                val articles = listOf(ArticleEntity(source.id, "note", "Long note", body), ArticleEntity(source.id, "guide", "Guide", "Linked destination"))
                db.content().replaceContent(source.id, ContentRows(emptyList(), emptyList(), articles,
                    kanaNotes = listOf(KanaNoteEntity(source.id, glyph, "note"))), SyncMetaEntity(source.id, "test", 0, 0,
                    importedBranch = source.branch, contentRevision = "a".repeat(40), articleParserEpoch = ContentParser.ARTICLE_PARSER_EPOCH))
                for (card in KanaCatalog.all(KanaScript.Hiragana).filterNot { it.kana == glyph }) {
                    db.reviews().putState(ReviewStateEntity(KANA_SOURCE_ID, "hiragana", card.kana, mode.name,
                        "Review", 10.0, 4.0, System.currentTimeMillis() + 86_400_000, 1, 2, 0))
                }
            }
            rule.setContent {
                val path = doc.value
                val holder = rememberSaveableStateHolder()
                BackHandler { if (path == null) exits++ else doc.value = null }
                CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides english) {
                    MaterialTheme {
                        holder.SaveableStateProvider(path ?: "study") {
                            if (path == null) KanaStudyScreen("kana-study:hiragana:${mode.name}:fixture", { exits++ }, { _, _ -> },
                                { id, link -> assertEquals(source.id, id); doc.value = link }, vm)
                            else DocRoute(services.documents, source.id, path, { doc.value = null }, { doc.value = it })
                        }
                    }
                }
            }
            awaitText("Long note")
            rule.onNodeWithText("Read more").performScrollTo()
            assertTrue(offset() > 0f)
            back()
            assertEquals(0f, offset())
            rule.onNodeWithText(glyph).assertIsDisplayed()
            rule.runOnIdle { assertEquals(0, exits) }
            returnThroughDelayedLookup(queries, backWhileLoading = false)
            returnThroughDelayedLookup(queries, backWhileLoading = true)
            rule.onNodeWithText(context.getString(R.string.got_it_quiz_me)).performScrollTo().performClick()
            rule.onNodeWithText(context.getString(R.string.kana_dont_know)).performScrollTo().assertIsDisplayed().performClick()
            val reveal = context.getString(R.string.read_the_article)
            awaitText(reveal)
            rule.onNodeWithText(reveal).performScrollTo().performClick()
            returnThroughDelayedLookup(queries, backWhileLoading = false)
            back()
            assertEquals(0f, offset())
            rule.runOnIdle { assertEquals(0, exits) }
            back()
            rule.runOnIdle { assertEquals(1, exits) }
        } finally {
            rule.runOnIdle { vm.leaveSession() }
            runBlocking { withTimeout(10_000) { while (db.reviews().allSessions().any { it.endedAtMs == null }) delay(10) } }
            db.close()
            queries.shutdownNow()
            target.deleteSharedPreferences(prefs)
        }
    }

    private fun returnThroughDelayedLookup(queries: ExecutorService, backWhileLoading: Boolean) {
        val link = rule.onNodeWithText("Read more")
        link.performScrollTo()
        val before = offset()
        assertTrue(before > 0f)
        link.performClick()
        awaitText("Linked destination")
        val release = CountDownLatch(1)
        queries.execute { check(release.await(30, TimeUnit.SECONDS)) }
        try {
            back()
            rule.onNodeWithText(glyph).assertIsDisplayed()
            rule.onNodeWithText("Long note").assertDoesNotExist()
            if (backWhileLoading) back()
        } finally {
            release.countDown()
        }
        awaitText("Long note")
        assertEquals(if (backWhileLoading) 0f else before, offset())
        if (!backWhileLoading) link.assertIsDisplayed()
    }

    private fun offset() = rule.onNode(scroll).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value()
    private fun awaitText(text: String) = rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }
}
