package io.github.stopcran.kanji.data

import io.github.stopcran.kanji.core.srs.DayLevel
import io.github.stopcran.kanji.core.srs.NewAllowance
import io.github.stopcran.kanji.core.srs.Pacing
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.telemetry.AllowanceSnapshot
import io.github.stopcran.kanji.core.telemetry.AnsweredAttemptPayload
import io.github.stopcran.kanji.core.telemetry.AttemptTelemetry
import io.github.stopcran.kanji.core.telemetry.Provenance
import io.github.stopcran.kanji.core.telemetry.QueueMeta
import io.github.stopcran.kanji.core.telemetry.Reservation
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.SessionRoute
import io.github.stopcran.kanji.core.telemetry.SessionStartPayload
import io.github.stopcran.kanji.core.telemetry.SessionTelemetry
import java.time.Instant

/**
 * Content provenance of [sourceId]'s cache as stored now. The branch is reported only when the durable accepted source
 * names the same source and head as the cached revision; anything unknown or unverified stays null.
 */
suspend fun AppDatabase.provenance(sourceId: String): Provenance {
    val meta = content().meta(sourceId)
    val revision = meta?.contentRevision?.takeIf { it.isNotEmpty() }
    val accepted = sourceAcceptance().current()
    val branch = accepted?.branch?.takeIf {
        revision != null && accepted.sourceId == sourceId && accepted.head.isNotEmpty() && accepted.head == revision
    }
    return Provenance(sourceId, branch, meta?.contentVersion, revision)
}

/** [allowance] together with the inputs it was derived from, read by the same queries. */
data class AllowanceCapture(val allowance: NewAllowance, val snapshot: AllowanceSnapshot, val reservations: List<Reservation>)

internal fun allowanceCapture(
    base: Int, level: DayLevel, introducedToday: Int, raw: NewAllowance, reservations: List<Reservation>,
): AllowanceCapture {
    val reserved = reservations.sumOf { it.amount }
    val allowance = raw.copy(remaining = (raw.remaining - reserved).coerceAtLeast(0))
    val snapshot = AllowanceSnapshot(
        base = base, weekdayLevel = level.name, backlogFactor = Pacing.backlogFactor(raw.due, raw.capacity), capacity = raw.capacity,
        due = raw.due, introducedToday = introducedToday, total = raw.total, remaining = allowance.remaining,
    )
    return AllowanceCapture(allowance, snapshot, reservations.filter { it.amount > 0 })
}

/** The ordinary route, or extra practice. */
fun sessionRoute(extra: Boolean): SessionRoute = if (extra) SessionRoute.Extra else SessionRoute.Ordinary

/** The `session_start` row and any decision rows of [telemetry], in the caller's (session row's) transaction. */
suspend fun SchedulingEventWriter.sessionStart(start: StudyStart) {
    val telemetry = start.telemetry ?: SessionTelemetry(
        Provenance(start.sourceId, null, null, null), sessionRoute(start.extra),
    )
    val provenance = telemetry.provenance ?: Provenance(start.sourceId, null, null, null)
    write(
        SchedulingEventDraft(
            start.id, null, 0,
            SessionStartPayload(
                provenance, telemetry.route, start.stack, start.mode, telemetry.allowance, telemetry.reservations, telemetry.policies,
            ),
            atMs = start.atMs,
        ),
    )
    telemetry.decisions.forEachIndexed { i, decision ->
        write(SchedulingEventDraft(start.id, decision.decisionId, i + 1, decision.payload, atMs = start.atMs))
    }
}

/** One `answered_attempt` row joined to the review log [logId], in the review's transaction. */
suspend fun SchedulingEventWriter.answered(log: ReviewLogEntity, logId: Long?, attempt: AttemptTelemetry?) {
    val sessionId = log.sessionId ?: return
    attempt ?: return
    val meta = attempt.meta
    write(
        SchedulingEventDraft(
            sessionId, null, attempt.seq,
            AnsweredAttemptPayload(
                log.kanji, log.mode, log.reading, log.grade, attempt.canonical, meta.origin, meta.position, meta.ownerStack,
                meta.chargedToAllowance,
            ),
            reviewLogId = logId, atMs = log.atMs,
        ),
    )
}

/**
 * Inserts the `study_sessions` row of a one-item session (Listening, Reading) and its `session_start` row; the caller
 * provides the transaction. Unscored study is the ordinary route with `extra = true` on the session row, as before.
 */
suspend fun AppDatabase.startSingleItemSession(
    events: SchedulingEventWriter, row: StudySessionEntity, route: SessionRoute, provenance: Provenance? = null,
    allowance: AllowanceCapture? = null,
) {
    reviews().insertSession(row)
    val telemetry = SessionTelemetry(
        provenance ?: provenance(row.sourceId), route, allowance = allowance?.snapshot, reservations = allowance?.reservations.orEmpty(),
    )
    events.sessionStart(StudyStart(row.id, row.sourceId, row.stack, row.mode, row.extra, row.startedAtMs, telemetry))
}

/**
 * The `answered_attempt` row of a one-item session's scored submission, classified from the item's [previous] state and
 * the session row; the writer places it after the rows already stored for the session.
 */
suspend fun AppDatabase.answeredSingleItem(
    events: SchedulingEventWriter, log: ReviewLogEntity, logId: Long, previous: SrsState, extra: Boolean? = null,
) {
    val session = reviews().session(log.sessionId ?: return) ?: return
    val meta = QueueMeta.single(previous, extra ?: session.extra, Instant.ofEpochMilli(session.startedAtMs))
    events.answered(log, logId, AttemptTelemetry(1, meta))
}

/** Telemetry for a queued session: provenance read now, [queue] meta and the [allowance] the queue was built with. */
suspend fun AppDatabase.sessionTelemetry(
    sourceId: String, extra: Boolean, queue: Map<String, QueueMeta>, allowance: AllowanceCapture?, route: SessionRoute? = null,
): SessionTelemetry = SessionTelemetry(
    provenance(sourceId), route ?: sessionRoute(extra), queue,
    allowance?.snapshot, allowance?.reservations.orEmpty(),
)
