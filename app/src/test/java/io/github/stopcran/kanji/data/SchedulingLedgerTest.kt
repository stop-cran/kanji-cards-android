package io.github.stopcran.kanji.data

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import io.github.stopcran.kanji.core.telemetry.AnsweredAttemptPayload
import io.github.stopcran.kanji.core.telemetry.QueueOrigin
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.SchedulingEventKind
import io.github.stopcran.kanji.core.telemetry.SchedulingRateCap
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchedulingLedgerTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.schedulingLedger()
    private val ledger = SchedulingLedger(dao)
    private val one = LedgerDelta(ev = 1)

    @After
    fun close() = db.close()

    private suspend fun row(date: String) = dao.dateRow(date)!!

    @Test
    fun firstWriteStartsCoverageAndSkippedDatesBecomeIdleRowsOrOneGap() = runBlocking<Unit> {
        ledger.record("2026-12-01", "Asia/Tokyo", one)
        assertEquals("2026-12-01", dao.state()!!.coverageStart)
        ledger.record("2026-12-04", "Asia/Tokyo", one)
        listOf("2026-12-02", "2026-12-03").forEach {
            assertTrue(row(it).idle)
            assertEquals(0, row(it).ev)
        }
        // 60 skipped dates still get idle rows; 61 collapse into one gap row.
        ledger.record("2027-02-03", "Asia/Tokyo", one)
        assertEquals(0, dao.gapsFrom("2027-12-31").size)
        ledger.record("2027-04-06", "Asia/Tokyo", one)
        val gap = dao.gapsFrom("2027-12-31").single()
        assertEquals("2027-02-04" to "2027-04-05", gap.date to gap.gapTo)
        assertEquals("2026-12-01", dao.state()!!.coverageStart)
    }

    @Test
    fun zoneChangesCompareWithTheLastNonNullZoneAcrossIdleRows() = runBlocking<Unit> {
        ledger.record("2026-12-01", "Asia/Tokyo", one)
        ledger.record("2026-12-03", "Europe/Moscow", one)
        assertNull(row("2026-12-02").zone)
        assertTrue(row("2026-12-03").zc)
        ledger.record("2026-12-04", "Europe/Moscow", one)
        assertFalse(row("2026-12-04").zc)
        ledger.record("2026-12-04", "UTC", one)
        assertTrue(row("2026-12-04").zc)
        assertEquals("Europe/Moscow", row("2026-12-04").zone)
    }

    @Test
    fun lateWritesCountOnBothRowsAndUnownedDatesAreMisdatedOntoTheLatest() = runBlocking<Unit> {
        ledger.record("2026-12-01", "UTC", one)
        ledger.record("2026-12-05", "UTC", one)
        ledger.record("2026-12-01", "UTC", one)
        assertEquals(2 to 1, row("2026-12-01").ev to row("2026-12-01").late)
        assertEquals(1 to 1, row("2026-12-05").ev to row("2026-12-05").late)
        // An idle row receiving a late write stops being idle.
        ledger.record("2026-12-03", "UTC", one)
        assertFalse(row("2026-12-03").idle)
        assertEquals(1 to 1, row("2026-12-03").ev to row("2026-12-03").late)
        // A pruned date has no row: its write lands on the latest row as late.
        ledger.pruneThrough("2026-12-02")
        ledger.record("2026-11-20", "UTC", one)
        assertNull(dao.dateRow("2026-11-20"))
        assertEquals(2 to 3, row("2026-12-05").ev to row("2026-12-05").late)
    }

    @Test
    fun anyNinthAttributionKeyFoldsIntoQuestionMark() = runBlocking<Unit> {
        (1..10).forEach { ledger.record("2026-12-01", "UTC", LedgerDelta(tl = mapOf("src$it|g|c7d0" to 1))) }
        ledger.record("2026-12-01", "UTC", LedgerDelta(of = mapOf("shadow_concept" to mapOf("src1|g|c7d0" to 2, "new|c|c7d0" to 1))))
        val tl = SchedulingLedger.parseCounts(row("2026-12-01").tlJson)
        assertEquals(9, tl.size)
        assertEquals(2, tl["?"])
        val of = SchedulingLedger.parseOf(row("2026-12-01").ofJson).getValue("shadow_concept")
        assertEquals(mapOf("src1|g|c7d0" to 2, "?" to 1), of)
    }

    @Test
    fun pruningDeletesCoveredRowsRaisesStraddlingRangesAndNeverLowersTheWatermark() = runBlocking<Unit> {
        ledger.record("2026-01-01", "UTC", one)
        ledger.record("2026-05-01", "UTC", one)
        ledger.record("2026-05-03", "UTC", one)
        ledger.pruneThrough("2026-03-01")
        val gap = dao.gapsFrom("2026-12-31").single()
        assertEquals("2026-03-02" to "2026-04-30", gap.date to gap.gapTo)
        assertNull(dao.dateRow("2026-01-01"))
        ledger.pruneThrough("2026-05-01")
        assertTrue(dao.gapsFrom("2026-12-31").isEmpty())
        assertTrue(row("2026-05-02").idle)
        ledger.pruneThrough("2026-04-01")
        assertEquals("2026-05-01", dao.state()!!.prunedThrough)
        val export = SchedulingLedger.export(dao.all())
        assertEquals("2026-05-01", export.getValue("state").jsonObject.getValue("prunedThrough").jsonPrimitive.content)
        assertEquals(
            listOf("2026-05-02", "2026-05-03"),
            export.getValue("rows").jsonArray.map { it.jsonObject.getValue("date").jsonPrimitive.content },
        )
    }

    private val now = Instant.parse("2026-11-20T10:00:00Z")
    private val writer = RoomSchedulingEventWriter(db, Clock.fixed(now, ZoneId.of("Asia/Tokyo")))

    private fun attempt(seq: Int, attribution: String? = null) = SchedulingEventDraft(
        "s", null, seq, AnsweredAttemptPayload("日", "Quiz", "", 3, true, QueueOrigin.Due, seq, null, false),
        attribution = attribution,
    )

    @Test
    fun writerCountsAdmittedAndDroppedEventsAndRollsBackWithItsTransaction() = runBlocking<Unit> {
        runCatching {
            db.withTransaction {
                writer.write(attempt(1))
                error("subject failed")
            }
        }
        assertTrue(dao.all().isEmpty())
        db.withTransaction {
            repeat(SchedulingRateCap.DAY_CAP + 3) { writer.write(attempt(it + 1, if (it % 2 == 0) "o/r|g|c7d0" else null)) }
        }
        val day = row("2026-11-20")
        assertEquals("Asia/Tokyo", day.zone)
        assertEquals(SchedulingRateCap.DAY_CAP, day.ev)
        val of = SchedulingLedger.parseOf(day.ofJson).getValue(SchedulingEventKind.ANSWERED_ATTEMPT)
        assertEquals(3, of.values.sum())
        assertEquals("2026-11-20", dao.state()!!.coverageStart)
    }

    @Test
    fun pruneBatchRaisesTheWatermarkToItsNewestEnvelopeDate() = runBlocking<Unit> {
        val events = db.schedulingEvents()
        val day = java.util.concurrent.TimeUnit.DAYS.toMillis(1)
        fun event(seq: Int, atMs: Long, date: String) = SchedulingEventEntity(
            sessionId = "s", decisionId = null, seq = seq, atMs = atMs, localDate = date, zone = "UTC",
            kind = SchedulingEventKind.ANSWERED_ATTEMPT, reviewLogId = null, payloadVersion = 1, payloadJson = "{}",
        )
        db.withTransaction {
            events.insert(event(1, now.toEpochMilli() - 200 * day, "2026-05-04"))
            events.insert(event(2, now.toEpochMilli() - 190 * day, "2026-05-14"))
            events.insert(event(3, now.toEpochMilli(), "2026-11-20"))
            ledger.record("2026-05-04", "UTC", one)
            ledger.record("2026-11-20", "UTC", one)
        }
        assertEquals(2, SchedulingEventPruner(db, Clock.fixed(now, ZoneOffset.UTC)).prune())
        assertEquals("2026-05-14", dao.state()!!.prunedThrough)
        val gap = dao.gapsFrom("2026-12-31").single()
        assertEquals("2026-05-15", gap.date)
        val export = SchedulingLedger.export(dao.all())
        assertEquals(1, export.getValue("rows").jsonArray.first().jsonObject.size)
        assertEquals(1, export.getValue("rows").jsonArray.last().jsonObject.getValue("ev").jsonPrimitive.int)
    }

    @Test
    fun formatTenExportCarriesTheLedgerAndAMandatoryUntruncatedMarker() = runBlocking<Unit> {
        ledger.record("2026-12-01", "Asia/Tokyo", one)
        val out = java.io.ByteArrayOutputStream()
        ProgressExport.write(db, Settings(context), out)
        val entries = mutableMapOf<String, String>()
        java.util.zip.ZipInputStream(out.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = String(zip.readBytes(), Charsets.UTF_8)
            }
        }
        val manifest = kotlinx.serialization.json.Json.parseToJsonElement(entries.getValue("export_manifest.json")).jsonObject
        assertEquals(10, manifest.getValue("formatVersion").jsonPrimitive.int)
        assertEquals("false", manifest.getValue("eventsTruncated").jsonPrimitive.content)
        assertFalse(manifest.containsKey("truncatedBeforeId"))
        val exported = kotlinx.serialization.json.Json.parseToJsonElement(entries.getValue("scheduling_ledger.json")).jsonObject
        assertEquals("2026-12-01", exported.getValue("state").jsonObject.getValue("coverageStart").jsonPrimitive.content)
        assertEquals(1, exported.getValue("rows").jsonArray.single().jsonObject.getValue("ev").jsonPrimitive.int)
    }
}
