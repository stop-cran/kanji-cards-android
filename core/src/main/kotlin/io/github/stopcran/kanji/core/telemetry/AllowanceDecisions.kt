package io.github.stopcran.kanji.core.telemetry

import io.github.stopcran.kanji.core.srs.AllowanceHold
import io.github.stopcran.kanji.core.srs.AllowancePolicy

/** `allowance_decision` payloads (#163); the pool is the selected repository's shared allowance. */
object AllowanceDecisions {
    const val POOL = "content"

    /** Reason of an admission outside the competing sections (Reading, Listening), which is never held. */
    const val NOT_SECTION = "not-section"

    fun of(hold: AllowanceHold, sourceId: String?, reservations: List<Reservation>, floorApplied: Boolean): AllowanceDecisionPayload =
        AllowanceDecisionPayload(
            SchedulingPolicy.ALLOCATION, POOL, sourceId, hold.section.code, hold.policy.d0, hold.policy.share, hold.policy.releaseHour,
            hold.total, hold.remaining, hold.held, hold.available, hold.reason, null,
            hold.others.map {
                CompetingSection(it.section.code, it.active, it.introducedToday, it.daysSinceIntroduction, it.eligibleFresh, it.protected, it.held)
            },
            reservations, floorApplied,
        )

    /** A Reading or Listening admission charged against the allowance [remaining] of [total]. */
    @Suppress("LongParameterList")
    fun notSection(
        section: String, sourceId: String?, total: Int, remaining: Int, reservations: List<Reservation>,
        policy: AllowancePolicy = AllowancePolicy.P2,
    ): AllowanceDecisionPayload = AllowanceDecisionPayload(
        SchedulingPolicy.ALLOCATION, POOL, sourceId, section, policy.d0, policy.share, policy.releaseHour,
        total, remaining, 0, remaining, NOT_SECTION, null, emptyList(), reservations,
    )
}
