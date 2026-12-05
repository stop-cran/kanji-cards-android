package io.github.stopcran.kanji.data

import android.app.Application
import androidx.room.Room
import io.github.stopcran.kanji.core.content.ContentParser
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
            .addMigrations(MIGRATION_26_27)
            .allowMainThreadQueries()
            .build()
        try {
            block(db)
        } finally {
            db.close()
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
                assertEquals(27, db.openHelper.writableDatabase.version)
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
}
