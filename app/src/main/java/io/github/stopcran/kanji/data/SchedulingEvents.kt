package io.github.stopcran.kanji.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import io.github.stopcran.kanji.core.telemetry.OverflowPayload
import io.github.stopcran.kanji.core.telemetry.PayloadEncoder
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.SchedulingEventKind
import io.github.stopcran.kanji.core.telemetry.SchedulingEventRow
import io.github.stopcran.kanji.core.telemetry.SchedulingPayload
import io.github.stopcran.kanji.core.telemetry.SchedulingRateCap
import io.github.stopcran.kanji.core.telemetry.SchedulingRetention
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Local-only scheduling telemetry (#165). Rows are written inside the caller's Room transaction and exported in
 * `scheduling_events.json`; the scheduler, admission, grading and recovery never read them.
 */
@Entity(
    tableName = "scheduling_events",
    indices = [Index(value = ["sessionId", "seq"], unique = true), Index(value = ["atMs"]), Index(value = ["reviewLogId"])],
)
data class SchedulingEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String?,
    val decisionId: String?,
    val seq: Int,
    val atMs: Long,
    val localDate: String,
    val zone: String,
    val kind: String,
    val reviewLogId: Long?,
    val payloadVersion: Int,
    val payloadJson: String,
) {
    fun toRow() = SchedulingEventRow(id, sessionId, decisionId, seq, atMs, localDate, zone, kind, reviewLogId, payloadVersion, payloadJson)
}

@Dao
interface SchedulingEventDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(event: SchedulingEventEntity): Long

    @Update
    suspend fun update(event: SchedulingEventEntity)

    /** Event rows (not the overflow marker) of one local day; [sinceMs] narrows the scan through the `atMs` index. */
    @Query("SELECT COUNT(*) FROM scheduling_events WHERE atMs >= :sinceMs AND localDate = :localDate AND kind != 'overflow'")
    suspend fun eventsOn(localDate: String, sinceMs: Long): Int

    @Query(
        "SELECT COUNT(*) FROM scheduling_events WHERE atMs >= :sinceMs AND localDate = :localDate " +
            "AND kind IN ('queue_decision', 'allowance_decision')",
    )
    suspend fun decisionsOn(localDate: String, sinceMs: Long): Int

    @Query("SELECT * FROM scheduling_events WHERE kind = 'overflow' AND localDate = :localDate ORDER BY id LIMIT 1")
    suspend fun overflowOn(localDate: String): SchedulingEventEntity?

    @Query("SELECT MAX(seq) FROM scheduling_events WHERE sessionId = :sessionId")
    suspend fun maxSeq(sessionId: String): Int?

    @Query("SELECT COUNT(*) FROM scheduling_events")
    suspend fun count(): Int

    /** The oldest row of the newest [newest] rows in (atMs, id) order, or null when there are no more rows than that. */
    @Query("SELECT * FROM scheduling_events ORDER BY atMs DESC, id DESC LIMIT 1 OFFSET :offset")
    suspend fun atNewestOffset(offset: Int): SchedulingEventEntity?

    /** One export page in (atMs, id) order strictly after the cursor. */
    @Query(
        "SELECT * FROM scheduling_events WHERE atMs > :afterAtMs OR (atMs = :afterAtMs AND id > :afterId) " +
            "ORDER BY atMs, id LIMIT :limit",
    )
    suspend fun pageAfter(afterAtMs: Long, afterId: Long, limit: Int): List<SchedulingEventEntity>

    @Query(
        "DELETE FROM scheduling_events WHERE id IN " +
            "(SELECT id FROM scheduling_events WHERE atMs < :beforeMs ORDER BY atMs, id LIMIT :limit)",
    )
    suspend fun deleteOlderThan(beforeMs: Long, limit: Int): Int

    @Query("DELETE FROM scheduling_events WHERE id IN (SELECT id FROM scheduling_events ORDER BY atMs, id LIMIT :limit)")
    suspend fun deleteOldest(limit: Int): Int
}

/**
 * Writes `scheduling_events` rows. Call only inside the Room transaction that commits the event's subject
 * (the `study_sessions` insert for session/decision rows, the `review_log` insert for answered attempts, or the
 * reservation transaction for Reading/Listening admissions). There is no catch: an insert failure propagates and rolls
 * back the enclosing transaction, so telemetry and the canonical write commit or fail together.
 */
interface SchedulingEventWriter {
    /** Returns the new row id, or null when the daily rate cap dropped the row (it is then counted in `overflow`). */
    suspend fun write(event: SchedulingEventDraft): Long?

    /** Writes [events] in order; equivalent to calling [write] for each. */
    suspend fun writeAll(events: List<SchedulingEventDraft>): List<Long?> = events.map { write(it) }

    /** Writes two rows that are admitted or dropped together (the attempt and its shadow row, §10.2). */
    suspend fun writePair(first: SchedulingEventDraft, second: SchedulingEventDraft): Pair<Long?, Long?> =
        write(first) to write(second)
}

/** Telemetry off: used by non-interference tests comparing scheduling with and without the Room writer. */
object NoOpSchedulingEventWriter : SchedulingEventWriter {
    override suspend fun write(event: SchedulingEventDraft): Long? = null
}

class RoomSchedulingEventWriter(
    private val db: AppDatabase,
    private val clock: Clock = Clock.systemDefaultZone(),
) : SchedulingEventWriter {
    override suspend fun write(event: SchedulingEventDraft): Long? {
        val day = day(event)
        if (!SchedulingRateCap.admits(event.payload.kind, day.counts)) {
            overflow(day, listOf(event))
            return null
        }
        return insert(day, event)
    }

    /** §10.2: the pair is admitted only if both rows fit under the day cap; otherwise both are counted in `overflow`. */
    override suspend fun writePair(first: SchedulingEventDraft, second: SchedulingEventDraft): Pair<Long?, Long?> {
        val day = day(first)
        if (day.counts.events + 2 > SchedulingRateCap.DAY_CAP) {
            overflow(day, listOf(first, second))
            return null to null
        }
        return insert(day, first) to insert(day(second), second)
    }

    private class Day(val atMs: Long, val localDate: String, val zone: String, val counts: SchedulingRateCap.DayCounts)

    private suspend fun day(event: SchedulingEventDraft): Day {
        check(db.inTransaction()) { "scheduling events must be written inside the subject's Room transaction" }
        val dao = db.schedulingEvents()
        val zone: ZoneId = clock.zone
        val atMs = event.atMs ?: clock.millis()
        val localDate = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate().toString()
        val since = atMs - DAY_WINDOW_MS
        val counts = SchedulingRateCap.DayCounts(dao.eventsOn(localDate, since), dao.decisionsOn(localDate, since))
        return Day(atMs, localDate, PayloadEncoder.clamp(zone.id, SchedulingRetention.MAX_ZONE_CHARS)!!, counts)
    }

    private suspend fun overflow(day: Day, events: List<SchedulingEventDraft>) {
        val dao = db.schedulingEvents()
        val existing = dao.overflowOn(day.localDate)
        val counts = events.fold(OverflowPayload.decode(existing?.payloadJson)) { c, e -> c.add(e.payload.kind, e.sessionId) }
        if (existing == null) {
            dao.insert(
                SchedulingEventEntity(
                    sessionId = null, decisionId = null, seq = 0, atMs = day.atMs, localDate = day.localDate, zone = day.zone,
                    kind = SchedulingEventKind.OVERFLOW, reviewLogId = null, payloadVersion = SchedulingPayload.VERSION,
                    payloadJson = counts.encode(),
                ),
            )
        } else {
            dao.update(existing.copy(payloadJson = counts.encode()))
        }
    }

    private suspend fun insert(day: Day, event: SchedulingEventDraft): Long = db.schedulingEvents().insert(
        SchedulingEventEntity(
            sessionId = event.sessionId, decisionId = event.decisionId, seq = seq(event), atMs = day.atMs,
            localDate = day.localDate, zone = day.zone, kind = event.payload.kind, reviewLogId = event.reviewLogId,
            payloadVersion = SchedulingPayload.VERSION, payloadJson = event.payload.encode(),
        ),
    )

    /**
     * Callers number rows in their own order; a session resumed after process death restarts its counter, so a row never
     * takes a sequence number at or below one already stored for its session.
     */
    private suspend fun seq(event: SchedulingEventDraft): Int {
        val session = event.sessionId ?: return event.seq
        val stored = db.schedulingEvents().maxSeq(session) ?: return event.seq
        return maxOf(event.seq, stored + 1)
    }

    private companion object {
        /** A local day spans at most 25 hours; rows of the same date written under another zone can lie up to a day apart. */
        val DAY_WINDOW_MS = TimeUnit.HOURS.toMillis(50)
    }
}

/** Retention (#165): 180 days and at most 40,000 rows, deleted oldest first in batches, then a passive WAL checkpoint. */
class SchedulingEventPruner(private val db: AppDatabase, private val clock: Clock = Clock.systemUTC()) {
    /** Returns the number of deleted rows. Each batch commits on its own so pruning never holds a long write lock. */
    suspend fun prune(): Int {
        val dao = db.schedulingEvents()
        val cutoff = clock.millis() - TimeUnit.DAYS.toMillis(SchedulingRetention.MAX_AGE_DAYS)
        var deleted = 0
        while (true) {
            val n = dao.deleteOlderThan(cutoff, SchedulingRetention.BATCH)
            deleted += n
            if (n < SchedulingRetention.BATCH) break
        }
        while (true) {
            val excess = dao.count() - SchedulingRetention.MAX_ROWS
            if (excess <= 0) break
            deleted += dao.deleteOldest(minOf(excess, SchedulingRetention.BATCH))
        }
        if (deleted > 0) checkpoint()
        return deleted
    }

    private fun checkpoint() {
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(PASSIVE)").use { it.moveToFirst() }
    }
}
