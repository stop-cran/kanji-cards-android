package io.github.stopcran.kanji.data

import android.app.Application
import androidx.room.Room
import io.github.stopcran.kanji.core.content.ContentParser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TypingHintMigrationTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val name = "typing-hint-test.db"
    private val source = "owner/repo"

    @After
    fun cleanUp() {
        context.deleteDatabase(name)
    }

    private suspend fun withDatabase(block: suspend (AppDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33)
            .allowMainThreadQueries()
            .build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    @Test
    fun version31UpgradePreservesArticleAndLeavesMappingUnclaimed() = runBlocking {
        createMigrationSchema(context, name, 31) { sqlite ->
            sqlite.execSQL("INSERT INTO articles VALUES (?, 'kana-example', 'Title', 'Body')", arrayOf(source))
            sqlite.execSQL("INSERT INTO sync_meta (sourceId, contentVersion, syncedAtMs, problems) VALUES (?, 'v1', 42, 0)", arrayOf(source))
        }
        repeat(2) {
            withDatabase { db ->
                assertEquals("Body", db.content().article(source, "kana-example")?.body)
                val meta = requireNotNull(db.content().meta(source))
                assertEquals(0, meta.articleParserEpoch)
                assertNull(meta.importedBranch)
            }
        }
    }

    /** #194: the v33 upgrade keeps an epoch-1 #193 note visible offline; only the new entry waits for a reimport. */
    @Test
    fun version32UpgradeKeepsEpochOneKanaNotesVisibleAndTheEntryHidden() = runBlocking {
        val revision = "a".repeat(40)
        createMigrationSchema(context, name, 32) { sqlite ->
            sqlite.execSQL("INSERT INTO articles VALUES (?, 'kana-particles', 'Particles', 'Note body')", arrayOf(source))
            sqlite.execSQL("INSERT INTO articles VALUES (?, 'overview', 'Overview', 'Overview body')", arrayOf(source))
            sqlite.execSQL("INSERT INTO kana_notes VALUES (?, 'は', 'kana-particles')", arrayOf(source))
            sqlite.execSQL(
                "INSERT INTO sync_meta (sourceId, contentVersion, syncedAtMs, problems, contentRevision, articleParserEpoch, " +
                    "importedBranch) VALUES (?, 'v1', 42, 0, ?, 1, 'main')",
                arrayOf(source, revision),
            )
            sqlite.execSQL(
                "INSERT INTO review_log (sourceId, stack, kanji, mode, grade, atMs) VALUES ('kana', 'hiragana', 'は', 'Draw', 3, 500)",
            )
        }
        repeat(2) {
            withDatabase { db ->
                assertEquals(33, db.openHelper.writableDatabase.version)
                assertEquals("Note body", db.content().observeKanaNote(source, "main", revision, "en", "は").first()?.body)
                assertNull(db.content().observeArticleEntry(source, "main", "en", "writing-system").first())
                val meta = requireNotNull(db.content().meta(source))
                assertEquals(1, meta.articleParserEpoch)
                assertEquals(revision, meta.contentRevision)
                assertEquals(1, db.reviews().allLog().size)
            }
        }
        withDatabase { db ->
            db.content().insertArticleEntries(listOf(ArticleEntryEntity(source, "writing-system", "overview")))
            assertNull(db.content().observeArticleEntry(source, "main", "en", "writing-system").first())
            db.content().putMeta(requireNotNull(db.content().meta(source)).copy(articleParserEpoch = ContentParser.ARTICLE_PARSER_EPOCH))
            assertEquals("overview", db.content().observeArticleEntry(source, "main", "en", "writing-system").first()?.slug)
            assertEquals("kana-particles", db.content().observeKanaNote(source, "main", revision, "en", "は").first()?.slug)
        }
    }

    @Test
    fun version26UpgradeKeepsWordsAndMarksTheWordParserEpochStale() = runBlocking {
        createMigrationSchema(context, name, 26) { sqlite ->
            sqlite.execSQL(
                "INSERT INTO words (sourceId, word, reading, title, type, kanji, tags, body, jlpt) " +
                    "VALUES (?, '搾る', 'しぼる', 'squeeze', 'verb', '搾', '', 'body', 1)",
                arrayOf(source),
            )
            sqlite.execSQL(
                "INSERT INTO sync_meta (sourceId, contentVersion, syncedAtMs, problems, kanjiReadingParserEpoch, " +
                    "kanjiMeaningParserEpoch, readingParserEpoch) VALUES (?, 'before-hint', 500, 0, 1, 1, 1)",
                arrayOf(source),
            )
        }
        repeat(2) {
            withDatabase { db ->
                assertEquals(33, db.openHelper.writableDatabase.version)
                val word = db.content().word(source, "搾る")!!
                assertEquals("squeeze", word.title)
                assertNull(word.typingHint)
                val meta = db.content().meta(source)!!
                assertEquals("before-hint", meta.contentVersion)
                assertEquals(0, meta.wordParserEpoch)
                assertTrue(meta.wordParserEpoch < ContentParser.WORD_PARSER_EPOCH)
            }
        }
        withDatabase { db ->
            db.content().insertWords(listOf(db.content().word(source, "搾る")!!.copy(typingHint = "扌")))
        }
        withDatabase { db -> assertEquals("扌", db.content().word(source, "搾る")!!.typingHint) }
    }

    @Test
    fun version27UpgradeAddsEmptyAlternativesAndPreservesContentAndReviews() = runBlocking {
        createMigrationSchema(context, name, 27) { sqlite ->
            sqlite.execSQL(
                "INSERT INTO words (sourceId, word, reading, title, type, kanji, tags, body, jlpt, typingHint) " +
                    "VALUES (?, 'ちょっと', 'ちょっと', 'a little', 'adverb', '', '', 'body', 5, '扌')",
                arrayOf(source),
            )
            sqlite.execSQL(
                "INSERT INTO sync_meta (sourceId, contentVersion, syncedAtMs, problems, wordParserEpoch) " +
                    "VALUES (?, 'accepted', 500, 0, 1)",
                arrayOf(source),
            )
            sqlite.execSQL(
                "INSERT INTO review_state (sourceId, stack, kanji, mode, phase, stability, difficulty, dueMs, lastReviewMs, reps, lapses) " +
                    "VALUES (?, 'words-n5', 'ちょっと', 'WordType', 'Review', 5.0, 4.0, 900, 500, 2, 0)",
                arrayOf(source),
            )
            sqlite.execSQL(
                "INSERT INTO review_log (sourceId, stack, kanji, mode, grade, atMs) " +
                    "VALUES (?, 'words-n5', 'ちょっと', 'WordType', 3, 500)",
                arrayOf(source),
            )
        }
        withDatabase { db ->
            assertEquals(33, db.openHelper.writableDatabase.version)
            val word = db.content().word(source, "ちょっと")!!
            assertEquals("扌", word.typingHint)
            assertEquals("", word.typingAlternatives)
            val meta = db.content().meta(source)!!
            assertEquals("accepted", meta.contentVersion)
            assertEquals(1, meta.wordParserEpoch)
            assertTrue(meta.wordParserEpoch < ContentParser.WORD_PARSER_EPOCH)
            assertEquals(2, db.reviews().states(source, "words-n5", "WordType").single().reps)
            assertEquals(listOf("ちょっと"), db.reviews().allLog().map { it.kanji })
            db.content().insertWords(listOf(word.copy(typingAlternatives = "少し")))
            assertEquals(listOf("少し"), db.content().word(source, "ちょっと")!!.toCard().typingAlternatives)
        }
    }
}
