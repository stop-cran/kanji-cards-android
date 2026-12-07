package io.github.stopcran.kanji.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * `scheduling_ledger` (#165 Phase B, docs/C2-POLICIES.md §9.5 item 7 and §10.4): one row per writer local date, `gap`
 * range rows and one state row. It is written in the same transaction as the event (or the dropped event's overflow), so
 * rows and counts commit or roll back together. Only exported and analyzed; nothing in scheduling reads it.
 */
@Entity(tableName = "scheduling_ledger", indices = [Index(value = ["kind", "date"])])
data class SchedulingLedgerEntity(
    @PrimaryKey val key: String,
    val kind: String,
    val date: String?,
    val gapTo: String? = null,
    val zone: String? = null,
    val zc: Boolean = false,
    val ev: Int = 0,
    val ofJson: String = "{}",
    val late: Int = 0,
    val idle: Boolean = false,
    val ls: Int = 0,
    val lb: Int = 0,
    val tlJson: String = "{}",
    val coverageStart: String? = null,
    val prunedThrough: String? = null,
) {
    companion object {
        const val STATE = "state"
        const val DATE = "date"
        const val GAP = "gap"

        fun state() = SchedulingLedgerEntity(STATE, STATE, null)
        fun date(date: String, zone: String? = null, idle: Boolean = false) =
            SchedulingLedgerEntity("d:$date", DATE, date, zone = zone, idle = idle)
        fun gap(from: String, to: String) = SchedulingLedgerEntity("g:$from", GAP, from, gapTo = to)
    }
}

@Dao
interface SchedulingLedgerDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(row: SchedulingLedgerEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(rows: List<SchedulingLedgerEntity>)

    @Update
    suspend fun update(row: SchedulingLedgerEntity)

    @Query("SELECT * FROM scheduling_ledger WHERE `key` = 'state'")
    suspend fun state(): SchedulingLedgerEntity?

    @Query("SELECT * FROM scheduling_ledger WHERE kind = 'date' AND date = :date")
    suspend fun dateRow(date: String): SchedulingLedgerEntity?

    @Query("SELECT * FROM scheduling_ledger WHERE kind = 'date' ORDER BY date DESC LIMIT 1")
    suspend fun latest(): SchedulingLedgerEntity?

    /** The last non-null zone of a date row before [date], carried across idle and range rows (§10.4 `zc`). */
    @Query("SELECT zone FROM scheduling_ledger WHERE kind = 'date' AND zone IS NOT NULL AND date < :date ORDER BY date DESC LIMIT 1")
    suspend fun zoneBefore(date: String): String?

    @Query("SELECT COUNT(*) FROM scheduling_ledger WHERE kind = 'gap' AND date <= :date AND gapTo >= :date")
    suspend fun inGap(date: String): Int

    @Query("SELECT * FROM scheduling_ledger WHERE kind = 'gap' AND date <= :through")
    suspend fun gapsFrom(through: String): List<SchedulingLedgerEntity>

    @Query("DELETE FROM scheduling_ledger WHERE `key` = :key")
    suspend fun delete(key: String)

    @Query("DELETE FROM scheduling_ledger WHERE kind = 'date' AND date <= :through")
    suspend fun deleteDatesThrough(through: String): Int

    @Query("SELECT * FROM scheduling_ledger ORDER BY kind = 'state' DESC, date, kind")
    suspend fun all(): List<SchedulingLedgerEntity>
}

/** What one write (or dropped write) adds to its receiving date row. Attribution keys are `source|domain|pv` or `?`. */
data class LedgerDelta(
    val ev: Int = 0,
    val of: Map<String, Map<String, Int>> = emptyMap(),
    val ls: Int = 0,
    val lb: Int = 0,
    val tl: Map<String, Int> = emptyMap(),
)

/** Ledger maintenance inside the caller's transaction (§10.4): gap-filling, late writes, misdating and pruning. */
class SchedulingLedger(private val dao: SchedulingLedgerDao) {
    suspend fun record(localDate: String, zone: String, delta: LedgerDelta) {
        val state = dao.state() ?: SchedulingLedgerEntity.state().also { dao.insert(it) }
        if (state.coverageStart == null) dao.update(state.copy(coverageStart = localDate))
        val latest = dao.latest()
        val own = when {
            latest == null -> dao.date(localDate)
            localDate > latest.date!! -> {
                fill(latest.date, localDate)
                dao.date(localDate)
            }
            localDate == latest.date -> latest
            else -> return lateWrite(state, latest, localDate, zone, delta)
        }
        dao.update(apply(own, zone, delta, late = false))
    }

    /** §10.4 late writes: own date row (if any) and the latest row both count `late`; no own row means misdating. */
    private suspend fun lateWrite(
        state: SchedulingLedgerEntity, latest: SchedulingLedgerEntity, localDate: String, zone: String, delta: LedgerDelta,
    ) {
        val pruned = state.prunedThrough?.let { localDate <= it } == true
        val own = if (pruned || dao.inGap(localDate) > 0) null else dao.dateRow(localDate)
        if (own == null) {
            dao.update(apply(latest, zone, delta, late = true))
        } else {
            dao.update(apply(own, zone, delta, late = true))
            dao.update(latest.copy(late = latest.late + 1))
        }
    }

    /** Inserts the writer's own date row with no zone yet, so [apply] compares its zone with the last non-null one. */
    private suspend fun SchedulingLedgerDao.date(date: String): SchedulingLedgerEntity {
        val row = SchedulingLedgerEntity.date(date)
        insert(row)
        return row
    }

    private suspend fun fill(latest: String, next: String) {
        val from = LocalDate.parse(latest).plusDays(1)
        val to = LocalDate.parse(next).minusDays(1)
        val skipped = ChronoUnit.DAYS.between(from, to) + 1
        when {
            skipped <= 0 -> Unit
            skipped <= MAX_IDLE_ROWS ->
                dao.insertAll((0 until skipped).map { SchedulingLedgerEntity.date(from.plusDays(it).toString(), idle = true) })
            else -> dao.insert(SchedulingLedgerEntity.gap(from.toString(), to.toString()))
        }
    }

    private suspend fun apply(row: SchedulingLedgerEntity, zone: String, delta: LedgerDelta, late: Boolean): SchedulingLedgerEntity {
        val firstZone = row.zone ?: zone
        val changed = zone != firstZone || (row.zone == null && dao.zoneBefore(row.date!!)?.let { it != zone } == true)
        val keys = attributionKeys(row)
        return row.copy(
            zone = firstZone,
            zc = row.zc || changed,
            idle = false,
            ev = row.ev + delta.ev,
            ofJson = mergeOf(row.ofJson, delta.of, keys),
            late = row.late + if (late || row.idle) 1 else 0,
            ls = row.ls + delta.ls,
            lb = row.lb + delta.lb,
            tlJson = mergeCounts(parseCounts(row.tlJson), delta.tl, keys).toJson().toString(),
        )
    }

    /** Applies the §9.5 item 7e watermark: date rows at or before [through] go; ranges are deleted or raised. */
    suspend fun pruneThrough(through: String) {
        val state = dao.state() ?: SchedulingLedgerEntity.state().also { dao.insert(it) }
        val watermark = maxOf(state.prunedThrough ?: through, through)
        dao.update(state.copy(prunedThrough = watermark))
        dao.deleteDatesThrough(watermark)
        dao.gapsFrom(watermark).forEach { gap ->
            if (gap.gapTo!! <= watermark) {
                dao.delete(gap.key)
            } else {
                dao.update(gap.copy(date = LocalDate.parse(watermark).plusDays(1).toString()))
            }
        }
    }

    companion object {
        const val MAX_IDLE_ROWS = 60
        const val MAX_KEYS = 8
        const val FOLDED = "?"

        private val json = Json

        /** Attribution keys already used on [row]; a ninth distinct key folds into `?` (§10.4). */
        fun attributionKeys(row: SchedulingLedgerEntity): MutableSet<String> {
            val keys = LinkedHashSet<String>()
            parseOf(row.ofJson).values.forEach { keys += it.keys }
            keys += parseCounts(row.tlJson).keys
            return keys
        }

        private fun fold(key: String, keys: MutableSet<String>): String = when {
            key in keys -> key
            keys.count { it != FOLDED } < MAX_KEYS && key != FOLDED -> key.also { keys += it }
            else -> FOLDED.also { keys += it }
        }

        fun mergeCounts(base: Map<String, Int>, add: Map<String, Int>, keys: MutableSet<String>): Map<String, Int> {
            val out = LinkedHashMap(base)
            add.forEach { (k, n) -> if (n != 0) fold(k, keys).let { out[it] = (out[it] ?: 0) + n } }
            return out
        }

        private fun mergeOf(base: String, add: Map<String, Map<String, Int>>, keys: MutableSet<String>): String {
            val out = LinkedHashMap(parseOf(base))
            add.forEach { (kind, counts) -> out[kind] = mergeCounts(out[kind] ?: emptyMap(), counts, keys) }
            return JsonObject(out.mapValues { it.value.toJson() }).toString()
        }

        fun parseCounts(text: String): Map<String, Int> =
            json.parseToJsonElement(text).jsonObject.mapValues { it.value.jsonPrimitive.int }

        fun parseOf(text: String): Map<String, Map<String, Int>> =
            json.parseToJsonElement(text).jsonObject.mapValues { (_, v) -> v.jsonObject.mapValues { it.value.jsonPrimitive.int } }

        private fun Map<String, Int>.toJson(): JsonObject = JsonObject(mapValues { JsonPrimitive(it.value) })

        /**
         * Export layout of `scheduling_ledger.json`:
         * `{"state":{"coverageStart","prunedThrough"},"rows":[{date,zone,zc,ev,of,late,idle,ls,lb,tl} | {"gap":{from,to}}]}`.
         */
        fun export(rows: List<SchedulingLedgerEntity>): JsonObject {
            val state = rows.firstOrNull { it.kind == SchedulingLedgerEntity.STATE }
            fun s(v: String?): JsonElement = v?.let(::JsonPrimitive) ?: JsonNull
            return buildJsonObject {
                val st = state?.let { buildJsonObject { put("coverageStart", s(it.coverageStart)); put("prunedThrough", s(it.prunedThrough)) } }
                put("state", st ?: JsonNull)
                put(
                    "rows",
                    buildJsonArray {
                        rows.filter { it.kind != SchedulingLedgerEntity.STATE }.sortedBy { it.date }.forEach { r ->
                            add(
                                if (r.kind == SchedulingLedgerEntity.GAP) {
                                    buildJsonObject { put("gap", buildJsonObject { put("from", r.date); put("to", r.gapTo) }) }
                                } else {
                                    buildJsonObject {
                                        put("date", r.date); put("zone", s(r.zone)); put("zc", r.zc); put("ev", r.ev)
                                        put("of", json.parseToJsonElement(r.ofJson)); put("late", r.late); put("idle", r.idle)
                                        put("ls", r.ls); put("lb", r.lb); put("tl", json.parseToJsonElement(r.tlJson))
                                    }
                                },
                            )
                        }
                    },
                )
            }
        }
    }
}
