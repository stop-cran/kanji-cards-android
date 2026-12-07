package io.github.stopcran.kanji.data

import androidx.room.Dao
import androidx.room.Query
import io.github.stopcran.kanji.core.concept.C2Evaluator
import io.github.stopcran.kanji.core.concept.ConceptIndex
import io.github.stopcran.kanji.core.concept.ConceptRegistry
import io.github.stopcran.kanji.core.concept.DecisionInput
import io.github.stopcran.kanji.core.concept.EvidenceRow
import io.github.stopcran.kanji.core.concept.KeyResolution
import io.github.stopcran.kanji.core.concept.QueuedShadow
import io.github.stopcran.kanji.core.concept.ReviewKey
import io.github.stopcran.kanji.core.concept.ShadowCaptures
import io.github.stopcran.kanji.core.concept.SrsKey
import io.github.stopcran.kanji.core.concept.TargetReview
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.Fsrs
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.telemetry.AnsweredAttemptPayload
import io.github.stopcran.kanji.core.telemetry.AttemptTelemetry
import io.github.stopcran.kanji.core.telemetry.PayloadEncoder
import io.github.stopcran.kanji.core.telemetry.SchedulingPayload
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.ShadowConceptPayload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/** Read-only queries of the #165 Phase B shadow writer (docs/C2-POLICIES.md §8.1). */
@Dao
interface ShadowDao {
    @Query("SELECT * FROM review_state WHERE sourceId = :sourceId AND stack = :stack AND kanji = :item AND mode = :mode AND reading = ''")
    suspend fun state(sourceId: String, stack: String, item: String, mode: String): ReviewStateEntity?

    /** Canonical rows of [items] up to [hw]: rows from [sinceMs] on, plus any nonpositive ID (the §3.1 ID invariant). */
    @Query(
        "SELECT * FROM review_log WHERE sourceId = :sourceId AND stack = :stack AND kanji IN (:items) AND id <= :hw " +
            "AND (atMs >= :sinceMs OR id <= 0) ORDER BY atMs, id",
    )
    suspend fun logs(sourceId: String, stack: String, items: List<String>, hw: Long, sinceMs: Long): List<ReviewLogEntity>

    @Query("SELECT * FROM scheduling_events WHERE kind = 'answered_attempt' AND reviewLogId IN (:ids)")
    suspend fun attempts(ids: List<Long>): List<SchedulingEventEntity>

    @Query("SELECT * FROM scheduling_events WHERE kind = 'shadow_capture' AND sessionId IN (:sessions)")
    suspend fun captures(sessions: List<String>): List<SchedulingEventEntity>

    @Query("SELECT * FROM grammar_responses WHERE reviewLogId IN (:ids)")
    suspend fun details(ids: List<Long>): List<GrammarResponseEntity>
}

/** What the shadow writer decided for one covered answer: its row and the target-lossy flag for the ledger's `tl`. */
data class ShadowOutcome(val payload: ShadowConceptPayload, val targetLossy: Boolean)

/**
 * The c7d0 shadow decision of one covered answer (§8.1 steps 1–5). Read-only: call inside the answer's transaction
 * before the state, log and detail are written. The queued FSRS output in [QueuedShadow.post] is never recomputed and
 * the decision never changes it (shadow only).
 */
class ShadowConceptEvaluator(
    private val db: AppDatabase,
    private val registry: ConceptRegistry = ConceptRegistry.bundled,
    private val fsrs: Fsrs = Fsrs(),
) {
    /** The shadow outcome of a covered answer (queued shadow, canonical, grade >= 2, in a session), else null. */
    suspend fun covered(log: ReviewLogEntity, attempt: AttemptTelemetry?): ShadowOutcome? {
        val shadow = attempt?.shadow ?: return null
        if (!attempt.canonical || log.grade < 2 || log.sessionId == null) return null
        return evaluate(log, attempt, shadow)
    }

    suspend fun evaluate(log: ReviewLogEntity, attempt: AttemptTelemetry, shadow: QueuedShadow): ShadowOutcome {
        val dao = db.shadow()
        val persisted = dao.state(log.sourceId, log.stack, log.kanji, log.mode)
        val hw = db.reviews().latestReviewId()
        val captureOk = captureOk(dao, log, shadow)
        val mv = shadow.capture?.mv?.takeIf { captureOk }
        val index = mv?.let(registry::index)
        val target = SrsKey(log.stack, log.kanji, log.mode)
        val resolution = index?.resolve(target) ?: KeyResolution.Unmapped
        val mapped = resolution as? KeyResolution.Mapped
        val items = (listOf(log.kanji) + mapped?.let { m -> index!!.keys(m.cid).map { it.item } }.orEmpty()).distinct()
        val since = shadow.atMs - LOOKBACK_MS
        val rows = items.chunked(CHUNK).flatMap { dao.logs(log.sourceId, log.stack, it, hw, Long.MIN_VALUE) }
            .sortedWith(compareBy({ it.atMs }, { it.id }))
        val links = Links.read(dao, rows, log.stack)
        val targetRows = rows.filter { it.kanji == log.kanji }
        val conceptRows = if (index == null || mapped == null) emptyList() else rows.filter { r ->
            (r.atMs >= since || r.id <= 0) && index.resolve(SrsKey(r.stack, r.kanji, r.mode)) is KeyResolution.Mapped
        }
        val lossy = lossy(log, attempt)
        val post = shadow.post
        val input = DecisionInput(
            atMs = shadow.atMs, zone = shadow.zone, target = ReviewKey(log.stack, log.kanji, log.mode),
            targetCx = mapped?.cx, cid = mapped?.cid, mv = mv, production = production(shadow, log.mode),
            prompt = shadow.prompt, pm = pm(persisted, shadow.vmPre),
            ph = persisted?.let { p -> CardPhase.entries.firstOrNull { it.name == p.phase }?.let(QueuedShadow::phaseCode) },
            pl = persisted?.lastReviewMs, vr = shadow.vr, grade = log.grade, postPhase = QueuedShadow.phaseCode(post.phase),
            b = if (post.phase == CardPhase.Review) fsrs.intervalDays(post.stability) else null,
            bd = post.due.toEpochMilli(),
            priorSameKeyVerifiedSuccesses = targetRows.count {
                it.mode == log.mode && it.grade >= GOOD && it.atMs <= shadow.atMs && links.verified(it, mv, shadow.domain)
            },
            targetHistory = targetRows.map { TargetReview(it.mode, it.atMs, it.grade, links.prompt(it), links.detailOk(it), it.id) },
            asOf = evidence(conceptRows, index, links, mv, shadow.domain),
            hw = hw,
            contexts = mapped?.contexts.orEmpty(),
            provenanceKnown = captureOk,
            ambiguous = resolution is KeyResolution.Ambiguous,
            targetLossless = !lossy,
        )
        val decision = C2Evaluator(fsrs).decide(input)
        val sd = Fsrs.seed(log.kanji, log.mode, shadow.vr).toInt()
        return ShadowOutcome(
            ShadowConceptPayload(mv, decision, hw, input.pm, input.ph, input.pl, shadow.vr, sd, input.bd),
            targetLossy = lossy,
        )
    }

    private suspend fun captureOk(dao: ShadowDao, log: ReviewLogEntity, shadow: QueuedShadow): Boolean {
        val capture = shadow.capture ?: return false
        val session = log.sessionId ?: return false
        return dao.captures(listOf(session)).map { it.payloadJson } == listOf(capture.encode()) &&
            ShadowCaptures.NOT_PROVEN(shadow.zone) == capture.tz && capture.src == log.sourceId && capture.dm == shadow.domain
    }

    private fun evidence(
        rows: List<ReviewLogEntity>, index: ConceptIndex?, links: Links, mv: String?, domain: String,
    ): List<EvidenceRow> = rows.mapNotNull { r ->
        val cx = index?.cx(SrsKey(r.stack, r.kanji, r.mode)) ?: return@mapNotNull null
        EvidenceRow(
            ReviewKey(r.stack, r.kanji, r.mode), cx, r.atMs, r.id, r.grade, r.mode,
            production = r.mode in QueuedShadow.COUNTER_PRODUCTION || links.prompt(r) == TYPE,
            verified = links.verified(r, mv, domain),
        )
    }

    private fun production(shadow: QueuedShadow, mode: String): Boolean =
        if (shadow.domain == "c") mode in QueuedShadow.COUNTER_PRODUCTION else shadow.prompt == TYPE

    /** §3.4: the pre-encoded attempt is lossy when its item was clamped or the payload trimmed. */
    private fun lossy(log: ReviewLogEntity, attempt: AttemptTelemetry): Boolean {
        val meta = attempt.meta
        val json = AnsweredAttemptPayload(
            log.kanji, log.mode, log.reading, log.grade, attempt.canonical, meta.origin, meta.position, meta.ownerStack,
            meta.chargedToAllowance,
        ).encode()
        return PayloadEncoder.clamp(log.kanji, SchedulingPayload.ID_CHARS) != log.kanji ||
            Json.parseToJsonElement(json).let { it is JsonObject && PayloadEncoder.TRUNCATED_KEY in it }
    }

    /** §3.4 links of the lookback and history rows: attempts, session captures and Grammar detail. */
    private class Links(
        private val attempts: Map<Long, List<SchedulingEventEntity>>,
        private val captures: Map<String, List<SchedulingEventEntity>>,
        private val details: Map<Long, GrammarResponseEntity>,
        private val grammar: Boolean,
    ) {
        fun prompt(row: ReviewLogEntity): String? = details[row.id]?.promptType

        fun detailOk(row: ReviewLogEntity): Boolean {
            if (!grammar) return true
            val d = details[row.id] ?: return false
            return d.sourceId == row.sourceId && d.stack == row.stack && d.exerciseId == row.kanji &&
                d.correct == (row.grade >= 2) && d.promptType in PROMPTS
        }

        fun verified(row: ReviewLogEntity, mv: String?, domain: String): Boolean {
            val session = row.sessionId ?: return false
            mv ?: return false
            val attempt = attempts[row.id]?.singleOrNull() ?: return false
            if (attempt.sessionId != session || !attemptMatches(attempt.payloadJson, row)) return false
            val capture = captures[session]?.singleOrNull()?.let { capture(it.payloadJson) } ?: return false
            if (capture.mv != mv || capture.src != row.sourceId || capture.dm != domain) return false
            return detailOk(row)
        }

        private fun attemptMatches(json: String, row: ReviewLogEntity): Boolean {
            val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return false
            if (PayloadEncoder.TRUNCATED_KEY in o) return false
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val rd = s("rd")
            return o["can"]?.jsonPrimitive?.booleanOrNull == true && s("md") == row.mode &&
                o["g"]?.jsonPrimitive?.intOrNull == row.grade && s("it") == row.kanji && (rd == null || rd.isEmpty()) &&
                (o["rd"] == null || o["rd"]?.jsonPrimitive?.contentOrNull.isNullOrEmpty())
        }

        private data class StoredCapture(val src: String?, val dm: String?, val mv: String?)

        private fun capture(json: String): StoredCapture? {
            val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return StoredCapture(s("src"), s("dm"), s("mv"))
        }

        companion object {
            suspend fun read(dao: ShadowDao, rows: List<ReviewLogEntity>, stack: String): Links {
                val ids = rows.map { it.id }
                val attempts = ids.chunked(CHUNK).flatMap { dao.attempts(it) }.groupBy { it.reviewLogId!! }
                val sessions = rows.mapNotNull { it.sessionId }.distinct()
                val captures = sessions.chunked(CHUNK).flatMap { dao.captures(it) }.groupBy { it.sessionId!! }
                val grammar = stack == GRAMMAR_STACK
                val details = if (grammar) ids.chunked(CHUNK).flatMap { dao.details(it) }.associateBy { it.reviewLogId } else emptyMap()
                return Links(attempts, captures, details, grammar)
            }
        }
    }

    companion object {
        /** 21 local dates plus a day of zone slack either side; the evaluator applies the exact date window. */
        private const val LOOKBACK_MS = 23L * 86_400_000L
        private const val CHUNK = 900
        private const val GOOD = 3
        private const val TYPE = "type"
        private val PROMPTS = setOf("choose", TYPE)

        /** §8.2 pre-state comparison of the persisted row and the VM snapshot. */
        fun pm(persisted: ReviewStateEntity?, vm: SrsState?): Int = when {
            persisted == null && vm == null -> 0
            persisted == null || vm == null -> 2
            persisted.phase == vm.phase.name &&
                persisted.stability.toRawBits() == vm.stability.toRawBits() &&
                persisted.difficulty.toRawBits() == vm.difficulty.toRawBits() &&
                persisted.reps == vm.reps && persisted.lapses == vm.lapses &&
                persisted.lastReviewMs == vm.lastReview?.toEpochMilli() && persisted.dueMs == vm.due.toEpochMilli() -> 1
            else -> 2
        }
    }
}

/** The answered_attempt/shadow_concept pair (§10.2), or the attempt alone for an uncovered answer. */
suspend fun SchedulingEventWriter.answeredWithShadow(
    log: ReviewLogEntity, logId: Long, attempt: AttemptTelemetry?, shadow: ShadowOutcome?,
) {
    val session = log.sessionId
    val domain = attempt?.shadow?.domain
    if (shadow == null || session == null || domain == null) return answered(log, logId, attempt)
    val key = ledgerAttribution(log.sourceId, domain)
    writePair(
        attemptDraft(log, logId, attempt).copy(attribution = key),
        SchedulingEventDraft(
            session, null, attempt.seq + 1, shadow.payload, reviewLogId = logId, atMs = log.atMs,
            attribution = key, targetLossy = shadow.targetLossy,
        ),
    )
}

/** The §10.4 ledger attribution `source|domain|pv` of a queued shadow operation; `pv` is this build's policy. */
fun ledgerAttribution(sourceId: String, domain: String): String = "$sourceId|$domain|${C2Evaluator.POLICY_ID}"
