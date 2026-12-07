package io.github.stopcran.kanji.core.telemetry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Device-wide daily rate cap for `scheduling_events` (#165), across all sources. At most [DAY_CAP] event rows per local
 * day; `queue_decision` and `allowance_decision` together at most [DECISION_SUBCAP], leaving room for other events.
 * Dropped rows are counted in the day's single upserted `overflow` row, which is not itself an event row.
 */
object SchedulingRateCap {
    const val DAY_CAP = 1_500
    const val DECISION_SUBCAP = 400

    /** Event rows already written for one local day, excluding its `overflow` row. */
    data class DayCounts(val events: Int, val decisions: Int)

    fun admits(kind: String, today: DayCounts): Boolean = when {
        kind == SchedulingEventKind.OVERFLOW -> false
        today.events >= DAY_CAP -> false
        kind in SchedulingEventKind.DECISIONS -> today.decisions < DECISION_SUBCAP
        else -> true
    }
}

/** Retention for `scheduling_events`: whichever bound is smaller wins; pruning deletes in batches. */
object SchedulingRetention {
    const val MAX_AGE_DAYS = 180L
    const val MAX_ROWS = 40_000
    const val BATCH = 500
    const val EXPORT_ROWS = 40_000
    const val EXPORT_PAGE = 1_000
    const val MAX_ZONE_CHARS = 40
}

/** A stored row as exported in `scheduling_events.json`; [payloadJson] is emitted as a parsed object. */
data class SchedulingEventRow(
    val id: Long,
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
    /** Deterministic export object. A payload that is not a JSON object (never written by this app) is kept as a string. */
    fun toExportJson(): JsonObject = JsonObject(
        linkedMapOf(
            "id" to JsonPrimitive(id),
            "sessionId" to JsonPrimitive(sessionId),
            "decisionId" to JsonPrimitive(decisionId),
            "seq" to JsonPrimitive(seq),
            "atMs" to JsonPrimitive(atMs),
            "localDate" to JsonPrimitive(localDate),
            "zone" to JsonPrimitive(zone),
            "kind" to JsonPrimitive(kind),
            "reviewLogId" to JsonPrimitive(reviewLogId),
            "payloadVersion" to JsonPrimitive(payloadVersion),
            "payload" to parsePayload(payloadJson),
        ),
    )

    private fun parsePayload(json: String): JsonElement =
        runCatching { Json.parseToJsonElement(json) }.getOrNull()?.takeIf { it is JsonObject } ?: JsonPrimitive(json).takeIf { json.isNotEmpty() } ?: JsonNull

    companion object {
        const val MAX_EXPORT_ROW_BYTES = 700
    }
}
