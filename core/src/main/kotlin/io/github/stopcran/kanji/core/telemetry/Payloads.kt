package io.github.stopcran.kanji.core.telemetry

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Typed `scheduling_events` payloads (#165). Each [encode] returns compact JSON within [PayloadEncoder.MAX_PAYLOAD_BYTES].
 * The key tables, mandatory fields and drop order are documented in docs/DESIGN.md ("Scheduling telemetry").
 */
sealed interface SchedulingPayload {
    val kind: String
    fun encode(): String

    companion object {
        /**
         * Global `payloadVersion` of new rows. Version 2 (#165 Phase B) adds the shadow kinds and the exact-or-null
         * `session_start` provenance with `ln`; every other kind keeps its version-1 shape.
         */
        const val VERSION = 2

        const val MAX_RESERVATIONS = 4
        const val MAX_SECTIONS = 12
        const val MAX_EVIDENCE_IDS = 20
        const val MAX_CANDIDATE_ROWS = 50

        // Per-field character limits chosen so maximal ASCII mandatory fields fit the payload limit.
        const val ID_CHARS = 64
        const val BRANCH_CHARS = 48
        const val VERSION_CHARS = 40
        const val STACK_CHARS = 32
        const val MODE_CHARS = 24
        const val CODE_CHARS = 24
        const val SESSION_CHARS = 36
    }
}

/** Content provenance captured with the exercise snapshot; unknown or unverified values are null, never inferred. */
data class Provenance(val sourceId: String?, val branch: String?, val contentVersion: String?, val contentRevision: String?)

data class AllowanceSnapshot(
    val base: Int,
    val weekdayLevel: String,
    val backlogFactor: Double,
    val capacity: Int,
    val due: Int,
    val introducedToday: Int,
    val total: Int,
    val remaining: Int,
    /** P2 hold (#163) for this session's section; null when not evaluated. */
    val held: Int? = null,
    val available: Int? = null,
)

/** New-item reservations by kind, such as Reading or Listening admissions charged against the shared allowance. */
data class Reservation(val kind: String, val amount: Int)

private fun reservations(list: List<Reservation>): JsonArray = buildJsonArray {
    list.take(SchedulingPayload.MAX_RESERVATIONS).forEach {
        add(buildJsonObject { put("k", PayloadEncoder.text(it.kind, SchedulingPayload.CODE_CHARS)); put("n", it.amount) })
    }
}

data class SessionStartPayload(
    val provenance: Provenance,
    val route: SessionRoute,
    val stack: String,
    val mode: String,
    val allowance: AllowanceSnapshot?,
    val reservations: List<Reservation> = emptyList(),
    val policies: Map<String, String> = SchedulingPolicy.versions(),
) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.SESSION_START

    /**
     * Version 2 (#165 Phase B, docs/C2-POLICIES.md §9.5 item 6): each provenance field is exact or JSON `null`, never
     * clamped. A value over its limit is `null` and its bit is set in `ln` (1 src, 2 br, 4 cv, 8 rev); when the payload
     * still exceeds the limit after optional trimming, `cv`, `br`, `rev`, `src` are nulled in that order. `stk`, `md` and the
     * `pol` entries are bounded by encoded bytes, so the all-null payload always fits and mandatory shortening is unreachable.
     */
    override fun encode(): String {
        val src = provenance.sourceId?.takeIf { it.length <= SchedulingPayload.ID_CHARS }
        val br = provenance.branch?.takeIf { it.length <= SchedulingPayload.BRANCH_CHARS }
        val cv = provenance.contentVersion?.takeIf { it.length <= SchedulingPayload.VERSION_CHARS }
        val rev = provenance.contentRevision?.takeIf { REVISION.matches(it) }
        var loss = 0
        if (provenance.sourceId != null && src == null) loss = loss or LOSS_SRC
        if (provenance.branch != null && br == null) loss = loss or LOSS_BR
        if (provenance.contentVersion != null && cv == null) loss = loss or LOSS_CV
        if (provenance.contentRevision != null && rev == null) loss = loss or LOSS_REV
        return PayloadEncoder.encode(
            PayloadDraft().apply {
                put("src", JsonPrimitive(src))
                put("br", JsonPrimitive(br))
                put("cv", JsonPrimitive(cv))
                put("rev", JsonPrimitive(rev))
                put("ln", loss)
                put("rt", route.code)
                put("stk", PayloadEncoder.clampEncoded(stack, SchedulingPayload.STACK_CHARS, SchedulingPayload.STACK_CHARS))
                put("md", PayloadEncoder.clampEncoded(mode, SchedulingPayload.MODE_CHARS, SchedulingPayload.MODE_CHARS))
                put("pol", policyObject(policies))
                optional("rs", 1, reservations(reservations))
                if (allowance != null) optional("al", 2, allowanceObject(allowance))
            },
            listOf("cv" to LOSS_CV, "br" to LOSS_BR, "rev" to LOSS_REV, "src" to LOSS_SRC),
            "ln",
        )
    }

    private fun allowanceObject(allowance: AllowanceSnapshot): JsonObject = buildJsonObject {
        put("b", allowance.base)
        put("wl", PayloadEncoder.clamp(allowance.weekdayLevel, SchedulingPayload.CODE_CHARS))
        put("bf", PayloadEncoder.milli(allowance.backlogFactor))
        put("cap", allowance.capacity)
        put("due", allowance.due)
        put("it", allowance.introducedToday)
        put("tot", allowance.total)
        put("rem", allowance.remaining)
        allowance.held?.let { put("hld", it) }
        allowance.available?.let { put("av", it) }
    }

    private fun policyObject(map: Map<String, String>): JsonObject = buildJsonObject {
        map.entries.take(MAX_POLICIES).forEach { (k, v) ->
            put(PayloadEncoder.clampEncoded(k, 3, 3)!!, PayloadEncoder.clampEncoded(v, POLICY_CHARS, POLICY_CHARS))
        }
    }

    companion object {
        const val LOSS_SRC = 1
        const val LOSS_BR = 2
        const val LOSS_CV = 4
        const val LOSS_REV = 8
        private const val MAX_POLICIES = 6
        private const val POLICY_CHARS = 20
        private val REVISION = Regex("^[0-9a-f]{40}$")

        /** The `ln` bits of an encoded v2 `session_start`; 0 when absent or not an integer. */
        fun loss(payloadJson: String): Int = runCatching {
            (kotlinx.serialization.json.Json.parseToJsonElement(payloadJson) as JsonObject)["ln"]?.let { (it as JsonPrimitive).content.toInt() }
        }.getOrNull() ?: 0
    }
}

/** One answer that advanced a session; prompts shown but never answered are not recorded. */
data class AnsweredAttemptPayload(
    val item: String,
    val mode: String,
    val reading: String,
    val grade: Int,
    val canonical: Boolean,
    val origin: QueueOrigin,
    val position: Int,
    val ownerStack: String?,
    val chargedToAllowance: Boolean,
) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.ANSWERED_ATTEMPT

    override fun encode(): String = PayloadEncoder.encode(
        PayloadDraft().apply {
            put("it", PayloadEncoder.text(item, SchedulingPayload.ID_CHARS))
            put("md", PayloadEncoder.text(mode, SchedulingPayload.MODE_CHARS))
            put("rd", PayloadEncoder.text(reading, SchedulingPayload.ID_CHARS))
            put("g", grade)
            put("can", canonical)
            put("og", origin.code)
            put("pos", position)
            put("own", PayloadEncoder.text(ownerStack, SchedulingPayload.STACK_CHARS))
            put("chg", chargedToAllowance)
        },
    )
}

/** One candidate affected by a deferral rule in a started session's queue build (#164). */
data class QueueDecisionCandidate(
    val policy: String,
    val route: SessionRoute,
    val item: String,
    val mode: String,
    val action: QueueDecisionAction,
    val isNew: Boolean,
    val originalDueMs: Long?,
    val urgency: Double?,
    val daysOverdue: Double?,
    val horizonHours: Double,
    val override: Double,
    val maxLateDays: Int,
    val otherMode: String?,
    val otherAnsweredAtMs: Long?,
) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.QUEUE_DECISION

    override fun encode(): String = PayloadEncoder.encode(
        PayloadDraft().apply {
            put("t", "c")
            put("pol", PayloadEncoder.text(policy, SchedulingPayload.CODE_CHARS))
            put("rt", route.code)
            put("it", PayloadEncoder.text(item, SchedulingPayload.ID_CHARS))
            put("md", PayloadEncoder.text(mode, SchedulingPayload.MODE_CHARS))
            put("act", action.code)
            put("nw", isNew)
            put("du", originalDueMs)
            put("urg", PayloadEncoder.milli(urgency))
            put("od", PayloadEncoder.milli(daysOverdue))
            put("h", PayloadEncoder.milli(horizonHours))
            put("ovr", PayloadEncoder.milli(override))
            put("mld", maxLateDays)
            put("om", PayloadEncoder.text(otherMode, SchedulingPayload.MODE_CHARS))
            put("oa", otherAnsweredAtMs)
        },
    )
}

/** The one summary row written for every started session's queue build, including empty or work-conserving builds. */
data class QueueDecisionSummary(
    val policy: String,
    val route: SessionRoute,
    val mode: String,
    val considered: Int,
    val written: Int,
    val overflow: Int,
    val queueSize: Int,
    val actionCounts: Map<QueueDecisionAction, Int> = emptyMap(),
) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.QUEUE_DECISION

    override fun encode(): String = PayloadEncoder.encode(
        PayloadDraft().apply {
            put("t", "s")
            put("pol", PayloadEncoder.text(policy, SchedulingPayload.CODE_CHARS))
            put("rt", route.code)
            put("md", PayloadEncoder.text(mode, SchedulingPayload.MODE_CHARS))
            put("n", considered)
            put("w", written)
            put("ov", overflow)
            put("q", queueSize)
            optional("ac", 1, buildJsonObject {
                QueueDecisionAction.entries.forEach { a -> actionCounts[a]?.let { put(a.code, it) } }
            })
        },
    )

    companion object {
        /**
         * Caps a build's candidate rows at [SchedulingPayload.MAX_CANDIDATE_ROWS] (in their given order) and returns the
         * summary counting the rest as overflow.
         */
        fun limit(
            policy: String,
            route: SessionRoute,
            mode: String,
            candidates: List<QueueDecisionCandidate>,
            queueSize: Int,
        ): Pair<List<QueueDecisionCandidate>, QueueDecisionSummary> {
            val kept = candidates.take(SchedulingPayload.MAX_CANDIDATE_ROWS)
            val counts = candidates.groupingBy { it.action }.eachCount()
            return kept to QueueDecisionSummary(policy, route, mode, candidates.size, kept.size, candidates.size - kept.size, queueSize, counts)
        }
    }
}

/** A section competing for the shared new-item allowance (#163). */
data class CompetingSection(
    val section: String,
    val active: Boolean,
    val introducedToday: Int,
    val daysSinceLastIntroduction: Int?,
    /** Null when the section was decided without counting its fresh items. */
    val eligibleFresh: Int?,
    val protected: Boolean,
    val held: Int,
)

data class AllowanceDecisionPayload(
    val policy: String,
    val pool: String,
    val sourceId: String?,
    val section: String,
    val d0: Int,
    val share: Double,
    val releaseHour: Int,
    val total: Int,
    val remaining: Int,
    val held: Int,
    val available: Int,
    val reason: String,
    val override: String?,
    val sections: List<CompetingSection> = emptyList(),
    val reservations: List<Reservation> = emptyList(),
    /** The one-item floor rebuilt an otherwise empty held start. */
    val floorApplied: Boolean = false,
) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.ALLOWANCE_DECISION

    override fun encode(): String = PayloadEncoder.encode(
        PayloadDraft().apply {
            put("pol", PayloadEncoder.text(policy, SchedulingPayload.CODE_CHARS))
            put("pl", PayloadEncoder.text(pool, SchedulingPayload.CODE_CHARS))
            put("src", PayloadEncoder.text(sourceId, SchedulingPayload.ID_CHARS))
            put("sec", PayloadEncoder.text(section, SchedulingPayload.CODE_CHARS))
            put("d0", d0)
            put("sh", PayloadEncoder.milli(share))
            put("rh", releaseHour)
            put("tot", total)
            put("rem", remaining)
            put("hld", held)
            put("av", available)
            put("rsn", PayloadEncoder.text(reason, SchedulingPayload.CODE_CHARS))
            put("ovr", PayloadEncoder.text(override, SchedulingPayload.CODE_CHARS))
            put("fl", floorApplied)
            optional("w", 1, buildJsonArray {
                sections.take(SchedulingPayload.MAX_SECTIONS).forEach { s ->
                    add(buildJsonArray {
                        add(PayloadEncoder.text(s.section, SECTION_CHARS))
                        add(JsonPrimitive(s.active))
                        add(JsonPrimitive(s.introducedToday))
                        add(JsonPrimitive(s.daysSinceLastIntroduction))
                        add(JsonPrimitive(s.eligibleFresh))
                        add(JsonPrimitive(s.protected))
                        add(JsonPrimitive(s.held))
                    })
                }
            })
            optional("rs", 2, reservations(reservations))
        },
    )

    private companion object {
        const val SECTION_CHARS = 16
    }
}

/**
 * Counts of rows dropped by the daily rate cap. [byKind] and [total] are exact; [bySession] is ordered by count (largest
 * first, null session = decisions outside a session) and its tail may be truncated to fit the payload limit.
 */
data class OverflowPayload(val total: Int, val byKind: Map<String, Int>, val bySession: Map<String?, Int>) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.OVERFLOW

    fun add(kind: String, sessionId: String?): OverflowPayload = OverflowPayload(
        total + 1,
        byKind + (kind to (byKind[kind] ?: 0) + 1),
        bySession + (sessionId to (bySession[sessionId] ?: 0) + 1),
    )

    override fun encode(): String = PayloadEncoder.encode(
        PayloadDraft().apply {
            put("n", total)
            put("k", JsonObject(byKind.toSortedMap().mapKeys { PayloadEncoder.clamp(it.key, KIND_CHARS)!! }.mapValues { JsonPrimitive(it.value) }))
            optional("s", 1, JsonArray(
                bySession.entries.sortedWith(compareByDescending<Map.Entry<String?, Int>> { it.value }.thenBy { it.key ?: "" })
                    .map { JsonArray(listOf(PayloadEncoder.text(it.key, SchedulingPayload.SESSION_CHARS), JsonPrimitive(it.value))) },
            ))
        },
    )

    companion object {
        private const val KIND_CHARS = 24
        val EMPTY = OverflowPayload(0, emptyMap(), emptyMap())

        /** Reads a stored overflow payload; anything malformed starts from [EMPTY] rather than failing the write. */
        fun decode(json: String?): OverflowPayload {
            val obj = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(json ?: return EMPTY) as JsonObject }
                .getOrNull() ?: return EMPTY
            val total = (obj["n"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return EMPTY
            val kinds = (obj["k"] as? JsonObject)?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.content?.toIntOrNull()?.let { k to it } }
                ?.toMap().orEmpty()
            val sessions = (obj["s"] as? JsonArray)?.mapNotNull { e ->
                val pair = e as? JsonArray ?: return@mapNotNull null
                val id = (pair.getOrNull(0) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
                val n = (pair.getOrNull(1) as? JsonPrimitive)?.content?.toIntOrNull() ?: return@mapNotNull null
                id to n
            }?.toMap().orEmpty()
            return OverflowPayload(total, kinds, sessions)
        }
    }
}

/**
 * A row a caller wants written: its payload plus envelope fields the writer does not derive. [seq] is the per-session
 * enqueue order; rows without a session use 0 (SQLite treats null `sessionId`s as distinct in the unique index).
 * [atMs] defaults to the writer's clock; pass the canonical event time (for example the `review_log` row's) to align them.
 * [attribution] is the queued operation's `source|domain|pv` ledger key (docs/C2-POLICIES.md §10.4), null for `?`;
 * [targetLossy] marks a `shadow_concept` whose target was lossy when encoded (ledger `tl`).
 */
data class SchedulingEventDraft(
    val sessionId: String?,
    val decisionId: String?,
    val seq: Int,
    val payload: SchedulingPayload,
    val reviewLogId: Long? = null,
    val atMs: Long? = null,
    val attribution: String? = null,
    val targetLossy: Boolean = false,
)
