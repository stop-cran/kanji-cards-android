package io.github.stopcran.kanji.core.concept

import io.github.stopcran.kanji.core.srs.Fsrs
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Pure c7d0 shadow policy. No scheduling state, due date or random generator is mutated. */
class C2Evaluator(private val fsrs: Fsrs = Fsrs()) {
    fun decide(input: DecisionInput): Decision {
        if (!representable(input)) {
            return Decision(st = "v", rs = "tr", cid = null, dc = null, da = null)
        }
        val zone = ZoneId.of(input.zone)
        val date = localDate(input.atMs, zone)
        val raw = input.asOf.filter { it.key.stack == input.target.stack && it.id <= input.hw }
        val history = input.targetHistory.filter { it.id == null || it.id <= input.hw }
        val evidence = evidence(input, raw, date, zone)
        val b = input.b.takeIf { input.postPhase == REVIEW }
        require(b == null || b in 1..fsrs.maxIntervalDays.toLong()) { "Invalid base day interval: $b" }
        val seed = Fsrs.seed(input.target.item, input.target.mode, input.vr)
        val base = evidence.copy(b = b, fb = b?.let { fsrs.fuzzed(it, seed) })
        val reason = earlyReason(input, raw, history, base, date, zone)
        if (reason != null) return base.copy(rs = reason)
        if (b == null || b < 3) return base.copy(rs = "si")
        val a = minOf(13 * b / 10, b + 30, 365, fsrs.maxIntervalDays.toLong())
        val adjusted = base.copy(a = a, fa = fsrs.fuzzed(a, seed))
        val fb = checkNotNull(adjusted.fb)
        val fa = checkNotNull(adjusted.fa)
        return when {
            a <= b || fa <= fb -> adjusted.copy(rs = "cg")
            10 * fa > 13 * fb -> adjusted.copy(rs = "fc")
            else -> adjusted.copy(rs = "el", dc = fa - fb, ef = ((2000 * a + b) / (2 * b)).toInt())
        }
    }

    private fun representable(input: DecisionInput): Boolean {
        if (input.atMs !in 0..MAX_T || input.hw < 0 || input.bd !in 0..MAX_TIMESTAMP) return false
        return input.pl == null || input.pl in 0..MAX_TIMESTAMP
    }

    /** G2-only evaluability, not a replay comparison. Implements r2, its erratum, and r3. */
    fun replayEvaluable(input: G2ReplayInput): Boolean {
        require(input.rs in REASONS) { "Unknown c7d0 reason: ${input.rs}" }
        if (REASONS.indexOf(input.rs) < REASONS.indexOf("fr")) return true
        if (input.rs != "fr") return input.verifiedSuccesses >= 2
        val coverage = input.coverageStart?.let(LocalDate::parse) ?: return true
        val zone = ZoneId.of(input.zone)
        val candidates = input.priorSuccesses.filter { it.sessionId != null }
        if (candidates.any { it.startedAtMs == null }) return false
        val anchored = candidates.filter { localDate(checkNotNull(it.startedAtMs), zone) >= coverage.minusDays(2) }
        val start = anchored.minOfOrNull { checkNotNull(it.startedAtMs) } ?: return true
        if (anchored.any { row -> row.retainedLinkTimes.any { it < start } }) return false
        val pruned = input.prunedThrough?.let(LocalDate::parse)
        return (pruned == null || pruned < localDate(start, zone).minusDays(2)) &&
            (!input.eventsTruncated || input.truncatedBeforeAtMs?.let { it < start } == true)
    }

    @Suppress("LongParameterList")
    private fun earlyReason(
        input: DecisionInput,
        raw: List<EvidenceRow>,
        history: List<TargetReview>,
        evidence: Decision,
        date: LocalDate,
        zone: ZoneId,
    ): String? {
        return comparisonReason(input, raw, history) ?: historyReason(input, history, date, zone) ?: statusReason(evidence.st)
    }

    private fun comparisonReason(input: DecisionInput, raw: List<EvidenceRow>, history: List<TargetReview>): String? =
        when {
            input.pm == 2 -> "pm"
            raw.any { it.atMs > input.atMs } || history.any { it.atMs > input.atMs } ||
                input.pl?.let { it > input.atMs } == true -> "ck"
            input.grade != GOOD -> "gr"
            input.pm == 0 || input.ph != REVIEW -> "nr"
            input.priorSameKeyVerifiedSuccesses < 2 -> "fr"
            else -> null
        }

    private fun historyReason(input: DecisionInput, history: List<TargetReview>, date: LocalDate, zone: ZoneId): String? {
        val prior = history.filter { it.atMs <= input.atMs }
        return when {
            input.pl == null || input.atMs - input.pl < DAY_MS || localDate(input.pl, zone) >= date -> "sd"
            prior.any { it.grade == AGAIN && localDate(it.atMs, zone) in date.minusDays(21)..date } -> "if"
            else -> typedReason(input, prior)
        }
    }

    private fun typedReason(input: DecisionInput, prior: List<TargetReview>): String? {
        if (input.target.mode != "Grammar") return null
        if (input.prompt !in PROMPTS || prior.any { !it.detailOk || it.promptType !in PROMPTS }) return "tu"
        val latest = prior.sortedWith(compareBy<TargetReview> { it.atMs }.thenBy { it.id ?: 0L })
            .lastOrNull { it.promptType == "type" }
        return if (latest != null && latest.grade != GOOD) "tw" else null
    }

    private fun statusReason(status: String): String? = when (status) {
        "v" -> "up"
        "u" -> "um"
        "a" -> "am"
        "s" -> "sm"
        "n", "w", "p" -> "ne"
        else -> null
    }

    private fun evidence(input: DecisionInput, raw: List<EvidenceRow>, date: LocalDate, zone: ZoneId): Decision {
        if (!knownProvenance(input, raw)) return Decision("v", "", null)
        if (!input.ambiguous && (input.cid == null || input.targetCx == null)) return Decision("u", "", null)
        if (input.ambiguous) return Decision("a", "", null)
        val rows = raw.filter {
            it.cx != input.targetCx && it.atMs <= input.atMs && localDate(it.atMs, zone) in date.minusDays(21)..date.minusDays(1)
        }
        require(rows.map { it.id }.distinct().size == rows.size) { "Duplicate canonical review IDs" }
        check(rows.size.toLong() <= input.hw) { "Canonical review count exceeds high-water ID" }
        val units = rows.groupBy { it.cx to localDate(it.atMs, zone) }.map { (key, group) ->
            UnitEvidence(key.first, key.second, group.minOf { it.grade }, group.any { it.production }, group.all { it.verified })
        }
        val successes = units.filter { it.grade >= GOOD && it.verified }.groupBy { it.date }.values.flatMap { daily ->
            daily.sortedWith { left, right ->
                val production = right.production.compareTo(left.production)
                if (production != 0) production else compareBytes(left.cx, right.cx)
            }.take(3)
        }
        val counted = Decision(
            st = "", rs = "", cid = input.cid, ne = rows.size.toLong(),
            ni = rows.map { it.key.item }.distinct().size,
            na = units.map { it.date }.distinct().size,
            nm = rows.map { it.mode }.distinct().size,
            ns = successes.size, nh = units.count { it.grade == HARD }, nf = units.count { it.grade == AGAIN },
            nx = units.count { it.grade >= GOOD && !it.verified },
            nc = successes.map { it.cx }.distinct().size,
            np = successes.filter { it.production }.map { it.cx }.distinct().size,
            nd = successes.map { it.date }.distinct().size,
            nk = input.contexts.distinct().count { it != input.targetCx },
        )
        return counted.copy(st = status(input.production, counted, units, date))
    }

    private fun knownProvenance(input: DecisionInput, raw: List<EvidenceRow>): Boolean {
        if (!input.provenanceKnown || input.mv == null || !input.targetLossless) return false
        return raw.none { it.id <= 0 } &&
            input.targetHistory.none { it.id != null && it.id <= input.hw && it.id <= 0 }
    }

    private fun status(production: Boolean, counts: Decision, units: List<UnitEvidence>, date: LocalDate): String {
        val denominator = counts.ns + counts.nh + counts.nf
        return when {
            counts.nk < 3 -> "s"
            denominator == 0 -> "n"
            units.any { it.grade == AGAIN && it.date >= date.minusDays(7) } || 10 * counts.ns < 8 * denominator -> "w"
            10 * counts.ns >= 9 * denominator && counts.nc >= 3 && counts.nd >= 2 && (!production || counts.np >= 2) -> "e"
            else -> "p"
        }
    }

    private data class UnitEvidence(val cx: String, val date: LocalDate, val grade: Int, val production: Boolean, val verified: Boolean)

    companion object {
        const val POLICY_ID = "c7d0"
        const val REQUESTED_FACTOR = 1300
        const val MAX_T = 9_996_846_399_999L
        const val MAX_TIMESTAMP = 9_999_999_999_999L
        private const val DAY_MS = 86_400_000L
        private const val REVIEW = 2
        private const val AGAIN = 1
        private const val HARD = 2
        private const val GOOD = 3
        private val PROMPTS = listOf("choose", "type")
        private val REASONS = listOf("tr", "pm", "ck", "gr", "nr", "fr", "sd", "if", "tu", "tw", "up", "um", "am", "sm", "ne", "si", "cg", "fc", "el")

        private fun localDate(atMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()

        private fun compareBytes(left: String, right: String): Int {
            val a = left.toByteArray(Charsets.UTF_8)
            val b = right.toByteArray(Charsets.UTF_8)
            for (i in 0 until minOf(a.size, b.size)) {
                val comparison = (a[i].toInt() and 255).compareTo(b[i].toInt() and 255)
                if (comparison != 0) return comparison
            }
            return a.size.compareTo(b.size)
        }
    }
}
