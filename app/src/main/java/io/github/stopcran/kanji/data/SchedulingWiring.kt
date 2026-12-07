package io.github.stopcran.kanji.data

import io.github.stopcran.kanji.core.srs.AllowanceHold
import io.github.stopcran.kanji.core.srs.DayLevel
import io.github.stopcran.kanji.core.srs.NewAllowance
import io.github.stopcran.kanji.core.srs.Pacing
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.telemetry.AllowanceDecisions
import io.github.stopcran.kanji.core.telemetry.AllowanceSnapshot
import io.github.stopcran.kanji.core.telemetry.AnsweredAttemptPayload
import io.github.stopcran.kanji.core.telemetry.AttemptTelemetry
import io.github.stopcran.kanji.core.telemetry.Provenance
import io.github.stopcran.kanji.core.telemetry.QueueMeta
import io.github.stopcran.kanji.core.telemetry.Reservation
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.SchedulingPolicy
import io.github.stopcran.kanji.core.telemetry.SessionDecision
import io.github.stopcran.kanji.core.telemetry.SessionRoute
import io.github.stopcran.kanji.core.telemetry.SessionStartPayload
import io.github.stopcran.kanji.core.telemetry.SessionTelemetry
import io.github.stopcran.kanji.core.concept.ConceptRegistry
import io.github.stopcran.kanji.core.concept.ShadowCaptures
import io.github.stopcran.kanji.core.telemetry.ShadowCapturePayload
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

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

/**
 * [allowance] together with the inputs it was derived from, read by the same queries. [hold] is the P2 hold (#163) of the
 * section an ordinary start belongs to; null for extra practice and for admissions outside the competing sections.
 */
data class AllowanceCapture(
    val allowance: NewAllowance,
    val snapshot: AllowanceSnapshot,
    val reservations: List<Reservation>,
    val hold: AllowanceHold? = null,
) {
    /** The new-item budget of an ordinary start: the section's available share, or everything remaining when not held. */
    val available: Int get() = hold?.available ?: allowance.remaining

    fun held(hold: AllowanceHold): AllowanceCapture =
        copy(hold = hold, snapshot = snapshot.copy(held = hold.held, available = hold.available))

    /** The `allowance_decision` row of an evaluated start; null when no hold was evaluated. */
    fun decision(sourceId: String?, floorApplied: Boolean = false): SessionDecision? = hold?.let {
        SessionDecision(UUID.randomUUID().toString(), AllowanceDecisions.of(it, sourceId, reservations, floorApplied))
    }

    /** [base] plus the allocation policy when a hold was evaluated. */
    fun policies(base: Map<String, String> = SchedulingPolicy.versions()): Map<String, String> =
        if (hold != null) SchedulingPolicy.withAllocation(base) else base
}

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
    telemetry.capture?.let { capture ->
        val key = capture.src?.let { ledgerAttribution(it, capture.dm) }
        write(SchedulingEventDraft(start.id, null, telemetry.decisions.size + 1, capture, atMs = start.atMs, attribution = key))
    }
}

/** One `answered_attempt` row joined to the review log [logId], in the review's transaction. */
suspend fun SchedulingEventWriter.answered(log: ReviewLogEntity, logId: Long?, attempt: AttemptTelemetry?) {
    log.sessionId ?: return
    attempt ?: return
    write(attemptDraft(log, logId, attempt))
}

/** The `answered_attempt` draft of [attempt]; [log] must have a session. */
fun attemptDraft(log: ReviewLogEntity, logId: Long?, attempt: AttemptTelemetry): SchedulingEventDraft {
    val meta = attempt.meta
    return SchedulingEventDraft(
        requireNotNull(log.sessionId), null, attempt.seq,
        AnsweredAttemptPayload(
            log.kanji, log.mode, log.reading, log.grade, attempt.canonical, meta.origin, meta.position, meta.ownerStack,
            meta.chargedToAllowance,
        ),
        reviewLogId = logId, atMs = log.atMs,
    )
}

/**
 * Inserts the `study_sessions` row of a one-item session (Listening, Reading) and its `session_start` row; the caller
 * provides the transaction. Unscored study is the ordinary route with `extra = true` on the session row, as before.
 * A new-item admission ([allowance] non-null) also writes an `allowance_decision` with reason `not-section` for
 * [section]: Reading and Listening compete for the shared allowance but are never held (#163).
 */
@Suppress("LongParameterList")
suspend fun AppDatabase.startSingleItemSession(
    events: SchedulingEventWriter, row: StudySessionEntity, route: SessionRoute, provenance: Provenance? = null,
    allowance: AllowanceCapture? = null, section: String = row.stack,
) {
    reviews().insertSession(row)
    val decisions = allowance?.let {
        val payload = AllowanceDecisions.notSection(section, row.sourceId, it.allowance.total, it.allowance.remaining, it.reservations)
        listOf(SessionDecision(UUID.randomUUID().toString(), payload))
    }.orEmpty()
    val telemetry = SessionTelemetry(
        provenance ?: provenance(row.sourceId), route, allowance = allowance?.snapshot, reservations = allowance?.reservations.orEmpty(),
        decisions = decisions,
        policies = if (allowance != null) SchedulingPolicy.withAllocation(SchedulingPolicy.versions()) else SchedulingPolicy.versions(),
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
@Suppress("LongParameterList")
suspend fun AppDatabase.sessionTelemetry(
    sourceId: String, extra: Boolean, queue: Map<String, QueueMeta>, allowance: AllowanceCapture?, route: SessionRoute? = null,
    floorApplied: Boolean = false,
    shadowDomain: String? = null,
): SessionTelemetry = SessionTelemetry(
    provenance(sourceId), route ?: sessionRoute(extra), queue,
    allowance?.snapshot, allowance?.reservations.orEmpty(),
    listOfNotNull(allowance?.decision(sourceId, floorApplied)),
    allowance?.policies() ?: SchedulingPolicy.versions(),
    capture = shadowDomain?.let { shadowCapture(sourceId, it) },
)

/**
 * The session's shadow_capture (#165 Phase B, docs/C2-POLICIES.md §2.3) for Grammar (g) or Counters (c): the cached
 * revision, selected branch and stored effective-content fingerprint, resolved against [registry]. Null while the registry
 * has no approval (the session is then unverified).
 *
 * The branch is the durable selected branch of [sourceId], not [provenance]'s head-matched one: ordinary sync never records
 * the accepted head, so that is null for a default source. This does not weaken §2.3: the fingerprint hashes the branch the
 * cache was replaced from, so a cache from another branch cannot match an approval for this one.
 */
suspend fun AppDatabase.shadowCapture(
    sourceId: String, domain: String, registry: ConceptRegistry = ConceptRegistry.bundled, zone: ZoneId = ZoneId.systemDefault(),
): ShadowCapturePayload? {
    registry.ar ?: return null
    val meta = content().meta(sourceId)
    val revision = meta?.contentRevision?.takeIf { it.isNotEmpty() }
    val branch = sourceAcceptance().current()?.takeIf { it.sourceId == sourceId }?.branch
    val fp = if (domain == "g") meta?.fpg else meta?.fpc
    return ShadowCaptures.build(registry, sourceId, domain, branch, revision, fp, zone.id, ShadowCaptures.NOT_PROVEN)
}

/**
 * The `allowance_decision` of a user-tapped Start that wrote no session row (blocked or empty), without a session ID.
 * The caller provides the transaction.
 */
suspend fun SchedulingEventWriter.unstartedDecision(sourceId: String?, allowance: AllowanceCapture, atMs: Long) {
    val decision = allowance.decision(sourceId) ?: return
    write(SchedulingEventDraft(null, decision.decisionId, 0, decision.payload, atMs = atMs))
}
