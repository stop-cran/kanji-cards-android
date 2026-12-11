package io.github.stopcran.kanji.ui

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.kana.KANA_SOURCE_ID
import io.github.stopcran.kanji.core.kana.KanaCatalog
import io.github.stopcran.kanji.core.kana.KanaMode
import io.github.stopcran.kanji.core.kana.KanaScript
import io.github.stopcran.kanji.core.srs.Grade
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.ArticleEntity
import io.github.stopcran.kanji.data.ContentRows
import io.github.stopcran.kanji.data.KanaNoteEntity
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.SyncMetaEntity
import io.github.stopcran.kanji.data.newAllowance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class KanaStudyViewModelTest {
    private lateinit var services: Services
    private val db get() = services.db
    private val script = KanaScript.Hiragana

    @Before fun setup() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val context: Application = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        services = Services(Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build(), Settings(context), context)
        db.openHelper.writableDatabase
        services.settings.setDailyNewCards(2)
        services.settings.setWeekPlan("FFFFFFF")
    }

    @After fun cleanup() {
        db.close()
        Dispatchers.resetMain()
    }

    private suspend fun start(extra: Boolean = false, script: KanaScript = this.script): KanaStudyViewModel {
        val vm = KanaStudyViewModel(services)
        vm.ensureStarted(script, KanaMode.QuizKanaToRomaji, extra)
        withTimeout(10_000) { while (vm.ui is KanaStudyUi.Loading) delay(10) }
        return vm
    }

    private suspend fun leave(vm: KanaStudyViewModel) {
        vm.leaveSession()
        withTimeout(10_000) { while (db.reviews().allSessions().any { it.endedAtMs == null }) delay(10) }
    }

    @Test fun oIsNotACorrectHiraganaChoiceForWo() = wrongOChoice(KanaScript.Hiragana, "を")
    @Test fun oIsNotACorrectKatakanaChoiceForWo() = wrongOChoice(KanaScript.Katakana, "ヲ")

    private fun wrongOChoice(script: KanaScript, glyph: String) = runBlocking {
        val mode = KanaMode.QuizKanaToRomaji
        db.withTransaction {
            for (card in KanaCatalog.all(script).filterNot { it.kana == glyph }) {
                db.reviews().putState(ReviewStateEntity(KANA_SOURCE_ID, script.id, card.kana, mode.name,
                    "Review", 10.0, 5.0, Instant.now().plusSeconds(86_400).toEpochMilli(), 123, 2, 0))
            }
        }
        val vm = start(script = script)
        val study = vm.ui as KanaStudyUi.Study
        assertEquals(glyph, study.card.kana)
        vm.startQuestion(study)
        vm.pick("o")
        vm.next()
        leave(vm)
        val log = db.reviews().allLog().single()
        assertEquals(glyph, log.kanji)
        assertEquals(Grade.Again.value, log.grade)
        val session = db.reviews().allSessions().single()
        assertEquals(1, session.answered)
        assertEquals(0, session.correct)
    }

    @Test fun introductionAndAcknowledgementPreserveQuestionAndOnlyScoredAnswersSpendAllowance() = runBlocking {
        val vm = start()
        val first = vm.ui as KanaStudyUi.Study
        assertTrue(vm.reference(first.card).isNotEmpty())
        vm.next()
        assertSame(first, vm.ui)
        vm.startQuestion(first)
        val q = vm.ui as KanaStudyUi.QuizQuestion
        assertEquals(first.card, q.card)
        assertEquals(first.remaining, q.remaining)
        db.withTransaction {}
        assertTrue(db.reviews().allLog().isEmpty())
        assertTrue(db.reviews().allStates().isEmpty())
        assertEquals(2, db.newAllowance(services.settings, KANA_SOURCE_ID, Instant.now()).remaining)
        vm.pick("wrong")
        vm.next()
        val second = vm.ui as KanaStudyUi.Study
        vm.startQuestion(first)
        assertSame(second, vm.ui)
        vm.startQuestion(second)
        vm.pick(second.card.romaji)
        vm.next()
        assertEquals(first.card, (vm.ui as KanaStudyUi.QuizQuestion).card)
        leave(vm)
        assertEquals(2, db.reviews().allLog().size)
        assertEquals(0, db.newAllowance(services.settings, KANA_SOURCE_ID, Instant.now()).remaining)
    }

    @Test fun extraStudyCanBeLeftUnansweredAndFamiliarityIsPerScriptNotPerMode() = runBlocking {
        val extra = start(extra = true)
        assertTrue(extra.ui is KanaStudyUi.Study)
        leave(extra)
        val end = db.reviews().allSessions().single()
        assertTrue(end.extra)
        assertEquals("left", end.endReason)
        assertEquals(0, end.answered)
        assertTrue(db.reviews().allLog().isEmpty())
        assertTrue(db.reviews().allStates().isEmpty())
        for (card in KanaCatalog.all(script)) {
            db.reviews().putState(ReviewStateEntity(KANA_SOURCE_ID, script.id, card.kana, KanaMode.Draw.name,
                "Review", 10.0, 5.0, Instant.now().plusSeconds(86_400).toEpochMilli(), 123, 2, 0))
        }
        val familiar = start()
        assertTrue(familiar.ui is KanaStudyUi.QuizQuestion)
        leave(familiar)
        val otherScript = start(script = KanaScript.Katakana)
        assertTrue(otherScript.ui is KanaStudyUi.Study)
        leave(otherScript)
    }

    @Test fun optionalNotesNeverRebindAnActiveKanaQuestionToAnotherSourceRevisionOrLanguage() = runBlocking {
        val source = services.settings.source.value
        val meta = SyncMetaEntity(source.id, "v1", 1, 0, contentRevision = "a".repeat(40), importedBranch = source.branch,
            articleParserEpoch = ContentParser.ARTICLE_PARSER_EPOCH)
        val article = ArticleEntity(source.id, "example", "Fixture", "Body A")
        val rows = ContentRows(emptyList(), emptyList(), listOf(article), kanaNotes = listOf(KanaNoteEntity(source.id, "は", article.slug)))
        db.content().replaceContent(source.id, rows, meta)
        val vm = start()
        assertEquals(article, vm.note(source, "en", "は").first())
        assertNull(vm.note(source, "ru", "は").first())
        services.settings.setSource("https://github.com/fixture/other", source.branch)
        assertNull(vm.note(services.settings.source.value, "en", "は").first())
        db.content().replaceContent(source.id, rows.copy(articles = listOf(article.copy(body = "Body B"))),
            meta.copy(contentRevision = "b".repeat(40)))
        assertNull(vm.note(source, "en", "は").first())
        leave(vm)
        services.settings.setSource("https://github.com/stop-cran/learning-japanese-ru", "main")
        val ru = services.settings.source.value
        db.content().replaceContent(ru.id, rows.copy(articles = listOf(article.copy(sourceId = ru.id)),
            kanaNotes = listOf(KanaNoteEntity(ru.id, "は", article.slug))), meta.copy(sourceId = ru.id, baseLanguage = "ru", importedBranch = ru.branch))
        val gated = start()
        assertTrue(gated.ui is KanaStudyUi.Study)
        assertNull(gated.note(ru, "ru", "は").first())
        leave(gated)
    }

    @Test fun newModeSeesBothGradesQueuedByThePreviousRoute() = runBlocking {
        val forward = KanaMode.QuizKanaToRomaji
        val reverse = KanaMode.QuizRomajiToKana
        suspend fun seed(glyph: String, mode: KanaMode) = db.reviews().putState(
            ReviewStateEntity(KANA_SOURCE_ID, script.id, glyph, mode.name, "Review", 10.0, 5.0,
                Instant.now().plusSeconds(86_400).toEpochMilli(), 123, 2, 0)
        )
        db.withTransaction {
            for (card in KanaCatalog.all(script).filterNot { it.kana in setOf("あ", "い") }) {
                seed(card.kana, forward)
                seed(card.kana, reverse)
            }
        }
        val previous = start()
        val first = previous.ui as KanaStudyUi.Study
        seed(first.card.kana, reverse) // The second glyph will be the only fresh reverse question.
        val locked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val hold = launch { db.withTransaction { locked.complete(Unit); release.await() } }
        locked.await()
        val next = KanaStudyViewModel(services)
        val second = try {
            previous.startQuestion(first)
            previous.pick(first.card.romaji)
            previous.next()
            val study = previous.ui as KanaStudyUi.Study
            previous.startQuestion(study)
            previous.pick(study.card.romaji)
            previous.next()
            previous.leaveSession()
            next.ensureStarted(script, reverse, extra = true)
            study.card
        } finally {
            release.complete(Unit)
            hold.join()
        }
        withTimeout(10_000) { while (next.ui is KanaStudyUi.Loading) delay(10) }
        try {
            assertEquals(second, (next.ui as? KanaStudyUi.QuizQuestion)?.card)
            assertEquals(2, db.reviews().allLog().size)
        } finally {
            leave(next)
        }
    }
}
