package io.github.stopcran.kanji.core.concept

import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.telemetry.ShadowCapturePayload
import java.time.zone.ZoneRulesProvider

/** The snapshot capture of one session (docs/C2-POLICIES.md §2.3) and the tzdb label it records (§8.3). */
object ShadowCaptures {
    /**
     * The session's `shadow_capture`, or null when [registry] is empty (no genuine `ar`: the session is unverified).
     * An invalid source or revision is recorded as null; `mv` is bound only when the registry approves the capture.
     */
    @Suppress("LongParameterList")
    fun build(
        registry: ConceptRegistry, sourceId: String?, domain: String, branch: String?, revision: String?, fp: String?, zone: String,
    ): ShadowCapturePayload? {
        val ar = registry.ar ?: return null
        val src = sourceId?.takeIf { ConceptIds.SOURCE.matches(it) }
        val rev = revision?.takeIf { ConceptIds.REVISION.matches(it) }
        val validFp = fp?.takeIf { ConceptIds.FP.matches(it) }
        val mv = if (src != null && rev != null) registry.resolve(src, domain, branch, validFp).mv else null
        val br = branch?.takeIf { it.length > ShadowCapturePayload.BRANCH_CHARS || BRANCH.matches(it) }
        return ShadowCapturePayload(src, rev, domain, validFp, mv, tzdb(zone), ar, br)
    }

    /** The java.time rules version used for [zone], or null when it is not provable (offsets, empty maps, errors). */
    fun tzdb(zone: String): String? = runCatching { ZoneRulesProvider.getVersions(zone).lastKey() }.getOrNull()
        ?.lowercase()?.takeIf { TZ.matches(it) }

    private val TZ = Regex("^[0-9a-z]{1,8}$")
    private val BRANCH = Regex("^[A-Za-z0-9._][A-Za-z0-9._/-]{0,16}$")
}

/**
 * The queued shadow inputs of one covered answer (§8.1): the VM's pre-FSRS snapshot ([vmPre], null for none), the
 * precomputed FSRS output [post] (never recomputed), the frozen instant/zone, seed reps [vr] and the session's in-memory
 * [capture] (null for an unverified session). [domain] is `g` or `c`; [prompt] is Grammar's queued promptType.
 */
@Suppress("LongParameterList")
class QueuedShadow(
    val domain: String,
    val capture: ShadowCapturePayload?,
    val atMs: Long,
    val zone: String,
    val vmPre: SrsState?,
    val post: SrsState,
    val vr: Int,
    val production: Boolean,
    val prompt: String? = null,
) {
    init {
        require(domain == "g" || domain == "c") { "Unknown shadow domain $domain" }
    }

    companion object {
        /** Counter production modes (§3.2): typed answers and spoken readings. */
        val COUNTER_PRODUCTION = setOf("CounterType", "CounterExpression", "CounterReading")

        fun phaseCode(phase: CardPhase): Int = when (phase) {
            CardPhase.New -> 0
            CardPhase.Learning -> 1
            CardPhase.Review -> 2
        }
    }
}
