package io.github.stopcran.kanji.core.telemetry

import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.QueueItem
import io.github.stopcran.kanji.core.srs.SrsState
import java.time.Instant

/** Where a queued item came from and what it cost; carried from queue construction to its `answered_attempt` row. */
data class QueueMeta(
    val origin: QueueOrigin,
    val position: Int,
    val ownerStack: String? = null,
    val chargedToAllowance: Boolean = charges(origin),
) {
    companion object {
        /** Extra practice keeps charging the shared allowance for unseen items, like an ordinary new item. */
        fun charges(origin: QueueOrigin) = origin == QueueOrigin.New || origin == QueueOrigin.ExtraFresh

        /** Meta by item ID in queue order, starting at [offset]; the first occurrence of an ID wins. */
        fun of(items: List<QueueItem>, offset: Int = 0, id: (QueueItem) -> String = { it.kanji }): Map<String, QueueMeta> {
            val out = LinkedHashMap<String, QueueMeta>()
            items.forEachIndexed { i, item -> out.putIfAbsent(id(item), QueueMeta(item.origin, offset + i)) }
            return out
        }

        /** Padding borrowed from other stacks by `PracticePadding`; answers are recorded in [owners]' stacks. */
        fun padding(ids: List<String>, owners: Map<String, String>, offset: Int): Map<String, QueueMeta> {
            val out = LinkedHashMap<String, QueueMeta>()
            ids.forEachIndexed { i, id -> out.putIfAbsent(id, QueueMeta(QueueOrigin.Padding, offset + i, owners[id], false)) }
            return out
        }

        /** An item that entered the session after its start, such as a replacement or a resumed capture. */
        fun unplanned(isNew: Boolean) = QueueMeta(if (isNew) QueueOrigin.New else QueueOrigin.Due, -1, null, isNew)

        /**
         * A one-item session (Listening passage/task, Reading text) classified from its [state] when it was admitted:
         * unseen items are new, extra practice splits reviewed items into overdue and upcoming at [now].
         */
        fun single(state: SrsState, extra: Boolean, now: Instant): QueueMeta {
            val origin = when {
                state.phase == CardPhase.New -> if (extra) QueueOrigin.ExtraFresh else QueueOrigin.New
                extra -> if (state.due.isAfter(now)) QueueOrigin.ExtraUpcoming else QueueOrigin.ExtraOverdue
                state.phase == CardPhase.Learning -> QueueOrigin.Relearn
                else -> QueueOrigin.Due
            }
            return QueueMeta(origin, 0)
        }
    }
}

/** An additional decision row (#164 `queue_decision`, #163 `allowance_decision`) written in the `session_start` transaction. */
data class SessionDecision(val decisionId: String?, val payload: SchedulingPayload)

/**
 * Telemetry captured with a session's queue snapshot. [decisions] is the hook for later phases: each becomes one row
 * after `session_start` (seq 1..n), in the same transaction as the `study_sessions` row.
 */
data class SessionTelemetry(
    val provenance: Provenance?,
    val route: SessionRoute,
    val queue: Map<String, QueueMeta> = emptyMap(),
    val allowance: AllowanceSnapshot? = null,
    val reservations: List<Reservation> = emptyList(),
    val decisions: List<SessionDecision> = emptyList(),
    /** The `pol` map of the `session_start` row. */
    val policies: Map<String, String> = SchedulingPolicy.versions(),
    /** The #165 Phase B shadow_capture, written after the decisions; null for an empty registry or uncovered section. */
    val capture: ShadowCapturePayload? = null,
) {
    /** The seq of the first answer: after session_start, its decisions and the capture. */
    val firstAnswerSeq: Int get() = 1 + decisions.size + (if (capture != null) 1 else 0)
}

/** Per-answer telemetry: [seq] is unique within the session; the writer raises it past rows already stored. */
data class AttemptTelemetry(
    val seq: Int,
    val meta: QueueMeta,
    val canonical: Boolean = true,
    /** The queued c7d0 shadow inputs of a covered Grammar/Counter answer; its row takes [seq] + 1. */
    val shadow: io.github.stopcran.kanji.core.concept.QueuedShadow? = null,
)
