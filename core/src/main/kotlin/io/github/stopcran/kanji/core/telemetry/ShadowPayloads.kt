package io.github.stopcran.kanji.core.telemetry

import io.github.stopcran.kanji.core.concept.C2Evaluator
import io.github.stopcran.kanji.core.concept.Decision
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Strict encoding shared by both #165 Phase B shadow kinds (docs/C2-POLICIES.md §9.3): every key is always present,
 * nothing is clamped, dropped or shortened, and `truncated` is never emitted. Any range violation or an encoding over
 * [PayloadEncoder.MAX_PAYLOAD_BYTES] throws, which rolls back the answer transaction.
 */
internal object StrictPayload {
    fun encode(fields: List<Pair<String, JsonElement>>): String {
        val json = JsonObject(fields.toMap(LinkedHashMap())).toString()
        check(PayloadEncoder.bytes(json) <= PayloadEncoder.MAX_PAYLOAD_BYTES) { "strict payload exceeds limit" }
        return json
    }

    fun requireRange(name: String, value: Long?, range: LongRange, nullable: Boolean = true) {
        require(value == null && nullable || value != null && value in range) { "$name out of range" }
    }

    fun requireCode(name: String, value: String?, pattern: Regex, nullable: Boolean = true) {
        require(value == null && nullable || value != null && pattern.matches(value)) { "$name not representable" }
    }
}

/**
 * One c7d0 shadow decision (§9.1). Built by [of] from the evaluator's [Decision] and the writer's gate inputs; the
 * applied due offset `da` is 0 by construction (the shadow never changes the FSRS due date) and null only on row 0.
 */
data class ShadowConceptPayload(
    val mv: String?,
    val decision: Decision,
    val hw: Long?,
    val pm: Int,
    val ph: Int?,
    val pl: Long?,
    val vr: Int,
    val sd: Int,
    val bd: Long?,
) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.SHADOW_CONCEPT

    private val row0 get() = decision.da == null

    override fun encode(): String {
        validate()
        val d = decision
        val p = { v: Any? ->
            when (v) {
                null -> JsonPrimitive(null as String?)
                is String -> JsonPrimitive(v)
                is Number -> JsonPrimitive(v)
                else -> error("unsupported")
            }
        }
        return StrictPayload.encode(
            listOf(
                "sv" to p(SV), "pv" to p(C2Evaluator.POLICY_ID), "mv" to p(mv), "cid" to p(d.cid), "st" to p(d.st), "rs" to p(d.rs),
                "hw" to p(hw), "pm" to p(pm), "ph" to p(ph), "pl" to p(pl), "vr" to p(vr), "sd" to p(sd),
                "bd" to p(bd.takeUnless { row0 }), "dc" to p(d.dc), "da" to p(d.da),
                "b" to p(d.b), "fb" to p(d.fb), "a" to p(d.a), "fa" to p(d.fa),
                "rf" to p(C2Evaluator.REQUESTED_FACTOR), "ef" to p(d.ef),
                "ne" to p(d.ne), "ni" to p(d.ni), "na" to p(d.na), "nm" to p(d.nm),
                "ns" to p(d.ns), "nh" to p(d.nh), "nf" to p(d.nf), "nx" to p(d.nx),
                "nc" to p(d.nc), "np" to p(d.np), "nk" to p(d.nk), "nd" to p(d.nd),
            ),
        )
    }

    private fun validate() {
        val d = decision
        StrictPayload.requireCode("mv", mv, ID6)
        StrictPayload.requireCode("st", d.st, STATUS, nullable = false)
        require(d.rs in REASONS) { "rs not a §6 reason" }
        if (d.st in UNBOUND) require(d.cid == null) { "cid must be null for ${d.st}" }
        StrictPayload.requireCode("cid", d.cid, ID6)
        StrictPayload.requireRange("hw", hw, 0..MAX_HW, nullable = row0)
        StrictPayload.requireRange("pm", pm.toLong(), 0L..2L, nullable = false)
        StrictPayload.requireRange("ph", ph?.toLong(), 0L..2L)
        StrictPayload.requireRange("pl", pl, 0..C2Evaluator.MAX_TIMESTAMP)
        StrictPayload.requireRange("da", d.da, 0L..0L, nullable = row0)
        StrictPayload.requireRange("dc", d.dc, 0..MAX_DC, nullable = row0)
        StrictPayload.requireRange("bd", bd.takeUnless { row0 }, 0..C2Evaluator.MAX_TIMESTAMP, nullable = row0)
        listOf("b" to d.b, "fb" to d.fb, "a" to d.a, "fa" to d.fa).forEach { (k, v) -> StrictPayload.requireRange(k, v, 1..MAX_DAYS) }
        if (row0) require(listOf(d.dc, d.b, d.fb, d.a, d.fa).all { it == null }) { "row 0 time fields must be null" }
        StrictPayload.requireRange("ef", d.ef.toLong(), 1000L..1400L, nullable = false)
        StrictPayload.requireRange("ne", d.ne, 0..MAX_HW + 1, nullable = false)
        StrictPayload.requireRange("ni", d.ni.toLong(), 0..MAX_CONTEXTS, nullable = false)
        StrictPayload.requireRange("na", d.na.toLong(), 0..MAX_DATES, nullable = false)
        StrictPayload.requireRange("nm", d.nm.toLong(), 0..MAX_MODES, nullable = false)
        listOf(d.ns, d.nh, d.nf, d.nx).forEach { StrictPayload.requireRange("units", it.toLong(), 0..MAX_UNITS, nullable = false) }
        listOf(d.nc, d.np, d.nk).forEach { StrictPayload.requireRange("contexts", it.toLong(), 0..MAX_CONTEXTS, nullable = false) }
        StrictPayload.requireRange("nd", d.nd.toLong(), 0..MAX_DATES, nullable = false)
    }

    companion object {
        const val SV = 1
        const val MAX_HW = 9_007_199_254_740_990L
        private const val MAX_DC = 36_499L
        private const val MAX_DAYS = 36_500L
        private const val MAX_UNITS = 4_200L
        private const val MAX_CONTEXTS = 200L
        private const val MAX_DATES = 21L
        private const val MAX_MODES = 5L
        private val ID6 = Regex("^[a-z0-9]{1,6}$")
        private val STATUS = Regex("^[vuasnwep]$")
        /** The §6 precedence reasons, rows 0–15. */
        private val REASONS = setOf("tr", "pm", "ck", "gr", "nr", "fr", "sd", "if", "tu", "tw", "up", "um", "am", "sm", "ne", "si", "cg", "fc", "el")
        private val UNBOUND = setOf("v", "u", "a")
    }
}

/** The session's snapshot capture (§9.2), written once per session only when the build has a genuine approval revision. */
data class ShadowCapturePayload(
    val src: String?,
    val rev: String?,
    val dm: String,
    val fp: String?,
    val mv: String?,
    val tz: String?,
    val ar: Int,
    val br: String?,
) : SchedulingPayload {
    override val kind get() = SchedulingEventKind.SHADOW_CAPTURE

    /** `br` as stored: longer than [BRANCH_CHARS] is an explicit null counted in the ledger's `lb`. */
    val storedBranch: String? get() = br?.takeIf { it.length <= BRANCH_CHARS }

    val branchLost: Boolean get() = br != null && storedBranch == null

    override fun encode(): String {
        StrictPayload.requireCode("src", src, SOURCE)
        StrictPayload.requireCode("rev", rev, HEX40)
        require(dm == "g" || dm == "c") { "dm not representable" }
        StrictPayload.requireCode("fp", fp, HEX64)
        StrictPayload.requireCode("mv", mv, Regex("^[a-z0-9]{1,6}$"))
        StrictPayload.requireCode("tz", tz, TZ)
        StrictPayload.requireRange("ar", ar.toLong(), 1..MAX_AR, nullable = false)
        StrictPayload.requireCode("br", storedBranch, BRANCH)
        val p = { v: String? -> JsonPrimitive(v) }
        return StrictPayload.encode(
            listOf(
                "sv" to JsonPrimitive(SV), "src" to p(src), "rev" to p(rev), "dm" to p(dm),
                "fv" to p(fp?.let { FV }), "fp" to p(fp), "mv" to p(mv),
                "fz" to p(io.github.stopcran.kanji.core.srs.Fsrs.FUZZ_ALGORITHM_ID),
                "fc" to p(io.github.stopcran.kanji.core.srs.Fsrs.CONFIG_ID),
                "tz" to p(tz), "ar" to JsonPrimitive(ar), "br" to p(storedBranch),
            ),
        )
    }

    companion object {
        const val SV = 1
        const val FV = "f1"
        const val BRANCH_CHARS = 17
        private const val MAX_AR = 999_999L
        val SOURCE = Regex("^[a-z0-9._-]{1,39}/[a-z0-9._-]{1,100}$")
        private val HEX40 = Regex("^[0-9a-f]{40}$")
        private val HEX64 = Regex("^[0-9a-f]{64}$")
        private val TZ = Regex("^[0-9a-z]{1,8}$")
        private val BRANCH = Regex("^[A-Za-z0-9._][A-Za-z0-9._/-]{0,16}$")
    }
}
