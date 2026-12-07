package io.github.stopcran.kanji.data

import android.app.Application
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.withTransaction
import io.github.stopcran.kanji.core.telemetry.AnsweredAttemptPayload
import io.github.stopcran.kanji.core.telemetry.OverflowPayload
import io.github.stopcran.kanji.core.telemetry.Provenance
import io.github.stopcran.kanji.core.telemetry.QueueDecisionAction
import io.github.stopcran.kanji.core.telemetry.QueueDecisionCandidate
import io.github.stopcran.kanji.core.telemetry.QueueOrigin
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.SchedulingEventKind
import io.github.stopcran.kanji.core.telemetry.SchedulingPolicy
import io.github.stopcran.kanji.core.telemetry.SchedulingRateCap
import io.github.stopcran.kanji.core.telemetry.SchedulingRetention
import io.github.stopcran.kanji.core.telemetry.SessionRoute
import io.github.stopcran.kanji.core.telemetry.SessionStartPayload
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchedulingEventsTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val now = Instant.parse("2026-11-20T10:00:00Z")
    private val clock = Clock.fixed(now, ZoneId.of("Asia/Tokyo"))
    private val writer = RoomSchedulingEventWriter(db, clock)

    @After
    fun close() = db.close()

    private fun start(session: String) = SchedulingEventDraft(
        session, null, 0,
        SessionStartPayload(Provenance("owner/repo", "main", "v1", "abc"), SessionRoute.Ordinary, "kanji-jlpt", "Quiz", null, emptyList()),
    )

    private fun attempt(session: String?, seq: Int) = SchedulingEventDraft(
        session, null, seq, AnsweredAttemptPayload("日", "Quiz", "", 3, true, QueueOrigin.Due, seq, null, false),
    )

    private fun decision(session: String, seq: Int) = SchedulingEventDraft(
        session, "d-$session", seq,
        QueueDecisionCandidate(
            SchedulingPolicy.QUEUE, SessionRoute.Ordinary, "日", "Quiz", QueueDecisionAction.Deferred, false,
            null, null, null, 48.0, 0.5, 3, null, null,
        ),
    )

    @Test
    fun writerRefusesToWriteOutsideTheSubjectTransaction() = runBlocking<Unit> {
        assertThrows(IllegalStateException::class.java) { runBlocking { writer.write(start("s")) } }
        assertEquals(0, db.schedulingEvents().count())
    }

    @Test
    fun eventsCommitWithTheSessionAndAnInsertFailureRollsBackTheSession() = runBlocking<Unit> {
        db.withTransaction {
            db.reviews().insertSession(StudySessionEntity("s1", "owner/repo", "kanji-jlpt", "Quiz", false, now.toEpochMilli()))
            assertNotNull(writer.write(start("s1")))
        }
        val row = db.schedulingEvents().pageAfter(Long.MIN_VALUE, Long.MIN_VALUE, 10).single()
        assertEquals("2026-11-20", row.localDate)
        assertEquals("Asia/Tokyo", row.zone)
        assertEquals(SchedulingEventKind.SESSION_START, row.kind)

        assertThrows(SQLiteConstraintException::class.java) {
            runBlocking {
                db.withTransaction {
                    db.reviews().insertSession(StudySessionEntity("s2", "owner/repo", "kanji-jlpt", "Quiz", false, now.toEpochMilli()))
                    val id = writer.write(start("s2"))
                    // The writer resolves its own seq collisions; a raw duplicate still violates (sessionId, seq).
                    val row = db.schedulingEvents().pageAfter(Long.MIN_VALUE, Long.MIN_VALUE, 10).single { it.id == id }
                    db.schedulingEvents().insert(row.copy(id = 0))
                }
            }
        }
        assertEquals(1, db.schedulingEvents().count())
        assertNull(db.reviews().allSessions().firstOrNull { it.id == "s2" })
    }

    @Test
    fun answeredAttemptLinksTheGeneratedReviewLogId() = runBlocking<Unit> {
        val state = ReviewStateEntity("owner/repo", "kanji-jlpt", "日", "Quiz", "Review", 2.0, 5.0, 0, 0, 1, 0)
        val (logId, eventId) = db.withTransaction {
            val id = db.recordKanjiReview(state, ReviewLogEntity(0, "owner/repo", "kanji-jlpt", "日", "Quiz", 3, now.toEpochMilli()))
            id to writer.write(attempt("s", 1).copy(reviewLogId = id))
        }
        assertEquals(db.reviews().allLog().single().id, logId)
        assertEquals(logId, db.schedulingEvents().pageAfter(Long.MIN_VALUE, Long.MIN_VALUE, 10).single { it.id == eventId }.reviewLogId)
    }

    @Test
    fun dailyCapsDropRowsIntoOneOverflowRowPerDay() = runBlocking<Unit> {
        val dao = db.schedulingEvents()
        // Ten sessions build 60 queue decisions each: only 400 decision rows are admitted.
        db.withTransaction {
            repeat(10) { s -> repeat(60) { writer.write(decision("q$s", it + 1)) } }
        }
        val since = now.toEpochMilli() - TimeUnit.DAYS.toMillis(2)
        assertEquals(SchedulingRateCap.DECISION_SUBCAP, dao.decisionsOn("2026-11-20", since))
        // Attempts across sources keep filling the shared day cap of 1,500 event rows.
        db.withTransaction {
            repeat(5_000) { writer.write(attempt("a${it % 3}", it + 1)) }
        }
        assertEquals(SchedulingRateCap.DAY_CAP, dao.eventsOn("2026-11-20", since))
        val overflow = dao.overflowOn("2026-11-20")!!
        val counts = OverflowPayload.decode(overflow.payloadJson)
        assertEquals(200 + 3_900, counts.total)
        assertEquals(200, counts.byKind[SchedulingEventKind.QUEUE_DECISION])
        assertEquals(3_900, counts.byKind[SchedulingEventKind.ANSWERED_ATTEMPT])
        assertEquals(SchedulingRateCap.DAY_CAP + 1, dao.count())

        val tomorrow = RoomSchedulingEventWriter(db, Clock.offset(clock, java.time.Duration.ofDays(1)))
        db.withTransaction { assertNotNull(tomorrow.write(decision("next", 1))) }
    }

    @Test
    fun answerPairIsAdmittedOnlyWhenBothRowsFitTheDailyCap() = runBlocking<Unit> {
        val since = now.minusSeconds(86_400).toEpochMilli()
        listOf(SchedulingRateCap.DAY_CAP - 2 to true, SchedulingRateCap.DAY_CAP - 1 to false, SchedulingRateCap.DAY_CAP to false)
            .forEach { (filled, admitted) ->
                val fresh = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
                val freshWriter = RoomSchedulingEventWriter(fresh, clock)
                fresh.withTransaction {
                    repeat(filled) { freshWriter.write(attempt("f", it + 1)) }
                    val (a, b) = freshWriter.writePair(attempt("p", 1), attempt("p", 2))
                    assertEquals("filled $filled", admitted, a != null && b != null)
                    assertEquals("filled $filled", admitted, a != null || b != null)
                }
                val dao = fresh.schedulingEvents()
                assertEquals("filled $filled", if (admitted) SchedulingRateCap.DAY_CAP else filled, dao.eventsOn("2026-11-20", since))
                val overflow = dao.overflowOn("2026-11-20")?.let { OverflowPayload.decode(it.payloadJson).total } ?: 0
                assertEquals("filled $filled", if (admitted) 0 else 2, overflow)
                fresh.close()
            }
    }

    @Test
    fun exportAtCapStreamsTheNewestRowsWithinTheAnalyzerLimits() = runBlocking<Unit> {
        val dao = db.schedulingEvents()
        val payload = io.github.stopcran.kanji.core.telemetry.AllowanceDecisionPayload(
            "x".repeat(100), "x".repeat(100), "x".repeat(100), "x".repeat(100), 99999, 0.1, 23, 99999, 99999, 99999, 99999,
            "x".repeat(100), "x".repeat(100),
            List(20) { io.github.stopcran.kanji.core.telemetry.CompetingSection("s".repeat(30), true, 999, 9999, 99999, true, 999) },
            List(9) { io.github.stopcran.kanji.core.telemetry.Reservation("r".repeat(40), 99999) },
        ).encode()
        val session = "123e4567-e89b-12d3-a456-426614174000"
        val extra = 25
        val total = SchedulingRetention.EXPORT_ROWS + extra
        db.withTransaction {
            repeat(total) {
                dao.insert(
                    SchedulingEventEntity(
                        id = 100_000_000_000 + it, sessionId = session, decisionId = session, seq = 1_000_000 + it,
                        atMs = 1_790_000_000_000 + it, localDate = "2026-11-20", zone = "America/Argentina/ComodRivadavia-xxxxxxx",
                        kind = SchedulingEventKind.ALLOWANCE_DECISION, reviewLogId = 100_000_000_000 + it, payloadVersion = 1,
                        payloadJson = payload,
                    ),
                )
            }
        }
        val out = java.io.ByteArrayOutputStream()
        ProgressExport.write(db, Settings(context), out)
        val sizes = mutableMapOf<String, Long>()
        var events = ""
        var manifest = ""
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val bytes = zip.readBytes()
                sizes[entry.name] = bytes.size.toLong()
                if (entry.name == "scheduling_events.json") events = String(bytes, Charsets.UTF_8)
                if (entry.name == "export_manifest.json") manifest = String(bytes, Charsets.UTF_8)
            }
        }
        val member = sizes.getValue("scheduling_events.json")
        assertTrue("member $member bytes", member <= SCHEDULING_MEMBER_LIMIT)
        assertTrue("member exceeds ${SchedulingRetention.EXPORT_ROWS} * 700 bytes", member <= SchedulingRetention.EXPORT_ROWS * 701L)
        assertTrue("total ${sizes.values.sum()} bytes", sizes.values.sum() <= TOTAL_LIMIT)
        assertEquals(SchedulingRetention.EXPORT_ROWS, Regex("\\{\"id\":").findAll(events).count())
        val firstId = 100_000_000_000 + extra
        assertTrue(events.startsWith("[{\"id\":$firstId,"))
        assertTrue(events.endsWith("}]") && events.contains("{\"id\":${100_000_000_000 + total - 1},"))
        assertTrue(manifest, manifest.contains("\"truncatedBeforeId\":$firstId"))
        assertTrue(manifest.contains("\"formatVersion\":10") && manifest.contains("\"eventsTruncated\":true"))
        assertTrue(sizes.containsKey("scheduling_ledger.json"))
    }

    private companion object {
        /** `tools/analyze_grammar_progress.py`: MAX_SCHEDULING_BYTES and MAX_TOTAL_BYTES. */
        const val SCHEDULING_MEMBER_LIMIT = 32L * 1024 * 1024
        const val TOTAL_LIMIT = 64L * 1024 * 1024
    }

    @Test
    fun pruningRemovesOldRowsThenTheOldestExcessAndKeepsTheNewest() = runBlocking<Unit> {
        val dao = db.schedulingEvents()
        val day = TimeUnit.DAYS.toMillis(1)
        val t = now.toEpochMilli()
        fun row(seq: Int, atMs: Long) = SchedulingEventEntity(
            sessionId = "s", decisionId = null, seq = seq, atMs = atMs, localDate = "d", zone = "UTC",
            kind = SchedulingEventKind.ANSWERED_ATTEMPT, reviewLogId = null, payloadVersion = 1, payloadJson = "{}",
        )
        db.withTransaction {
            repeat(3) { dao.insert(row(it, t - 181 * day + it)) }
            dao.insert(row(3, t - 179 * day))
            repeat(SchedulingRetention.MAX_ROWS + 700) { dao.insert(row(10 + it, t - 100 * day + it)) }
        }
        val pruner = SchedulingEventPruner(db, Clock.fixed(now, ZoneOffset.UTC))
        assertEquals(3 + 1 + 700, pruner.prune())
        assertEquals(SchedulingRetention.MAX_ROWS, dao.count())
        val oldest = dao.pageAfter(Long.MIN_VALUE, Long.MIN_VALUE, 1).single()
        assertEquals(10 + 700, oldest.seq)
        assertEquals(0, pruner.prune())
        assertTrue(dao.atNewestOffset(SchedulingRetention.MAX_ROWS - 1) != null)
    }
}
