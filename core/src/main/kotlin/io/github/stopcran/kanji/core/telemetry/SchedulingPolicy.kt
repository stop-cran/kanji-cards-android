package io.github.stopcran.kanji.core.telemetry

/**
 * The single place naming the scheduling policies whose decisions are logged in `scheduling_events` (#165).
 * A version string changes whenever the behaviour it names changes, so exported rows can be grouped by the policy that
 * produced them. Telemetry only records these strings; nothing reads them back to make scheduling decisions.
 */
object SchedulingPolicy {
    /** `QueueBuilder.build`/`extra` ordering and new-card intake. */
    const val QUEUE = "queue-v1"

    /** `Pacing.allowance`: weekday level, backlog factor and capacity. */
    const val PACING = "pacing-v1"

    /** Counter cross-mode spacing: 48 h horizon, urgency override 0.5, deferral cap 2 days (#164). */
    const val COUNTER_CROSS_MODE = "counter-xmode-v1"

    /** Shared new-item allocation P2: protected sections hold a share until 18:00 (#163). Key `a`, recorded when evaluated. */
    const val ALLOCATION = "alloc-p2-v1"

    /** Compact policy map recorded in `session_start` (`pol`); keys are listed in docs/DESIGN.md. */
    fun versions(): Map<String, String> = linkedMapOf("q" to QUEUE, "p" to PACING)

    /** [versions] plus `cx` for Counter sessions, whose queue builds apply [COUNTER_CROSS_MODE]. */
    fun counterVersions(): Map<String, String> = versions() + ("cx" to COUNTER_CROSS_MODE)

    /** [map] plus `a` for a session whose new-item budget was evaluated under [ALLOCATION]. */
    fun withAllocation(map: Map<String, String>): Map<String, String> = map + ("a" to ALLOCATION)
}

/** Values of the `kind` column. */
object SchedulingEventKind {
    const val SESSION_START = "session_start"
    const val ANSWERED_ATTEMPT = "answered_attempt"
    const val QUEUE_DECISION = "queue_decision"
    const val ALLOWANCE_DECISION = "allowance_decision"

    /** One upserted row per local day counting rows dropped by the rate cap ([SchedulingRateCap]). */
    const val OVERFLOW = "overflow"

    /** Phase B (#165, docs/C2-POLICIES.md §9.1): the c7d0 shadow decision of one covered answer. Never read by scheduling. */
    const val SHADOW_CONCEPT = "shadow_concept"

    /** Phase B (§9.2): the session's snapshot capture, written once when the approval registry has a genuine revision. */
    const val SHADOW_CAPTURE = "shadow_capture"

    val DECISIONS: Set<String> = setOf(QUEUE_DECISION, ALLOWANCE_DECISION)
}

/** Where an answered item came from in its session queue. [code] is the wire value; it never changes. */
enum class QueueOrigin(val code: String) {
    Due("due"),
    New("new"),
    Relearn("relearn"),
    Padding("padding"),
    Borrowed("borrowed"),
    ExtraOverdue("extra-overdue"),
    ExtraFresh("extra-fresh"),
    ExtraUpcoming("extra-upcoming"),
    ;

    companion object {
        fun ofCode(code: String): QueueOrigin? = entries.firstOrNull { it.code == code }
    }
}

/** How a session was started (`rt`). */
enum class SessionRoute(val code: String) {
    Ordinary("ordinary"), Extra("extra"), Targeted("targeted"), Guided("guided"),
}

/** Queue-decision actions (#164); [code] is the wire value. */
enum class QueueDecisionAction(val code: String) {
    Deferred("deferred"),
    OverrideUrgency("override-urgency"),
    OverrideOverdue("override-overdue"),
    ServedWorkConservation("served-work-conservation"),
    ExtraOrderedLast("extra-ordered-last"),
    NewOrderedLast("new-ordered-last"),
}
