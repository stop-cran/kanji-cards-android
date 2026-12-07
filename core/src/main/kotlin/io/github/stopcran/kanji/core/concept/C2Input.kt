package io.github.stopcran.kanji.core.concept

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ReviewKey(val stack: String, val item: String, val mode: String)

@Serializable
data class EvidenceRow(
    val key: ReviewKey,
    val cx: String,
    val atMs: Long,
    val id: Long,
    val grade: Int,
    val mode: String = key.mode,
    val production: Boolean,
    val verified: Boolean,
)

@Serializable
data class TargetReview(
    val mode: String,
    val atMs: Long,
    val grade: Int,
    val promptType: String? = null,
    val detailOk: Boolean = true,
    val id: Long? = null,
)

/**
 * c7d0 shadow inputs. The caller supplies source/stack/concept-scoped canonical rows, including raw
 * future/nonpositive-ID rows for the pre-filter checks. [contexts] is the entire mapped inventory,
 * not just observed contexts. [priorSameKeyVerifiedSuccesses] already applies same-key/same-mv link verification.
 * [targetHistory] is full item history across modes; optional IDs allow the driver to accept prefiltered history.
 * Grades are 1..4; phases [ph]/[postPhase] are 0 New, 1 Learning, 2 Review. [prompt] is queued choose/type.
 * [targetLossless] describes the pre-encoded attempt, not a guess from the item's character count.
 *
 * JSON uses T for [atMs] and these property names for all other fields. All dates are UTC dates of instants
 * (docs/C2-POLICIES.md §8.3): the optional [zone] records the session's zone for diagnostics and is never read.
 * Additional mapping inputs are contexts, provenanceKnown, ambiguous and targetLossless.
 * Replay is separate: [G2ReplayInput] carries coverageStart/prunedThrough ISO dates, export truncation
 * instant, and prior successes with nullable sessionId/startedAtMs and retainedLinkTimes (ms).
 * The driver's optional [replay] block checks G2 evaluability before writing a decision. An inconclusive
 * row fails the driver rather than emitting a mismatch; [C2Evaluator.decide] itself uses only live inputs.
 */
@Serializable
data class DecisionInput(
    @SerialName("T") val atMs: Long,
    val zone: String? = null,
    val target: ReviewKey,
    val targetCx: String?,
    val cid: String?,
    val mv: String?,
    val production: Boolean,
    val prompt: String? = null,
    val pm: Int,
    val ph: Int?,
    val pl: Long?,
    val vr: Int,
    val grade: Int,
    val postPhase: Int,
    val b: Long?,
    val bd: Long,
    val priorSameKeyVerifiedSuccesses: Int,
    val targetHistory: List<TargetReview>,
    val asOf: List<EvidenceRow>,
    val hw: Long,
    val contexts: List<String>,
    val provenanceKnown: Boolean = true,
    val ambiguous: Boolean = false,
    val targetLossless: Boolean = true,
    val replay: G2ReplayInput? = null,
)

@Serializable
data class Decision(
    val st: String,
    val rs: String,
    val cid: String?,
    val ne: Long = 0,
    val ni: Int = 0,
    val na: Int = 0,
    val nm: Int = 0,
    val ns: Int = 0,
    val nh: Int = 0,
    val nf: Int = 0,
    val nx: Int = 0,
    val nc: Int = 0,
    val np: Int = 0,
    val nd: Int = 0,
    val nk: Int = 0,
    val b: Long? = null,
    val fb: Long? = null,
    val a: Long? = null,
    val fa: Long? = null,
    val dc: Long? = 0,
    val ef: Int = 1000,
    val da: Long? = 0,
)

@Serializable
data class ReplaySuccess(
    val sessionId: String?,
    val startedAtMs: Long?,
    val retainedLinkTimes: List<Long> = emptyList(),
)

/**
 * [priorSuccesses] contains all prior same-key grade >= 3 canonical rows at id <= HW, atMs <= T,
 * including unverified ones. Null startedAtMs with non-null sessionId means an unresolved session.
 * [truncatedBeforeAtMs] is the first retained event's instant; null while truncated fails closed.
 * Target verification and artifacts must be checked by the replay caller separately; [coverageStart]/[prunedThrough] are
 * ledger (writer-local) dates compared with UTC dates through the ±2-date margin, so no zone rules are needed.
 */
@Serializable
data class G2ReplayInput(
    val rs: String,
    val zone: String? = null,
    val verifiedSuccesses: Int,
    val priorSuccesses: List<ReplaySuccess>,
    val coverageStart: String?,
    val prunedThrough: String?,
    val eventsTruncated: Boolean,
    val truncatedBeforeAtMs: Long? = null,
)
