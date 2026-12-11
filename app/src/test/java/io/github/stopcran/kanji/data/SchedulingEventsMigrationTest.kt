package io.github.stopcran.kanji.data

import android.app.Application
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchedulingEventsMigrationTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val name = "scheduling-events-migration.db"
    private val owner = "owner/repo"

    @After
    fun cleanUp() {
        context.deleteDatabase(name)
    }

    private suspend fun withDatabase(block: suspend (AppDatabase) -> Unit) {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33)
            .allowMainThreadQueries()
            .build()
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    @Test
    fun version28UpgradeAddsAnEmptySchedulingEventsTableWithoutTouchingHistory() = runBlocking {
        createMigrationSchema(context, name, 28) { sqlite ->
            sqlite.execSQL(
                "INSERT INTO study_sessions (id, sourceId, stack, mode, extra, startedAtMs) VALUES ('s', ?, 'kanji-jlpt', 'Quiz', 0, 400)",
                arrayOf(owner),
            )
            sqlite.execSQL(
                "INSERT INTO review_log (id, sourceId, stack, kanji, mode, grade, atMs, reading, sessionId) " +
                    "VALUES (7, ?, 'kanji-jlpt', '日', 'Quiz', 3, 500, '', 's')",
                arrayOf(owner),
            )
        }
        withDatabase { db ->
            assertEquals(33, db.openHelper.writableDatabase.version)
            assertEquals(0, db.schedulingEvents().count())
            assertEquals(listOf(7L), db.reviews().allLog().map { it.id })
            assertEquals(listOf("s"), db.reviews().allSessions().map { it.id })
            db.schedulingEvents().insert(
                SchedulingEventEntity(
                    sessionId = "s", decisionId = null, seq = 1, atMs = 500, localDate = "1970-01-01", zone = "UTC",
                    kind = "answered_attempt", reviewLogId = 7, payloadVersion = 1, payloadJson = "{}",
                ),
            )
        }
        withDatabase { db ->
            assertEquals(33, db.openHelper.writableDatabase.version)
            assertEquals(7L, db.schedulingEvents().pageAfter(Long.MIN_VALUE, Long.MIN_VALUE, 10).single().reviewLogId)
            assertEquals(listOf(7L), db.reviews().allLog().map { it.id })
        }
    }

    @Test
    fun version30UpgradeAddsEmptyLedgerStateAndKeepsTelemetry() = runBlocking {
        createMigrationSchema(context, name, 30) { sqlite ->
            sqlite.execSQL(
                "INSERT INTO scheduling_events (sessionId, decisionId, seq, atMs, localDate, zone, kind, reviewLogId, " +
                    "payloadVersion, payloadJson) VALUES ('s', NULL, 0, 1, '2026-12-01', 'UTC', 'session_start', NULL, 1, '{}')",
            )
        }
        repeat(2) {
            withDatabase { db ->
                assertEquals(33, db.openHelper.writableDatabase.version)
                assertEquals(1, db.schedulingEvents().count())
                assertEquals(listOf(SchedulingLedgerEntity.state()), db.schedulingLedger().all())
            }
        }
    }
}
