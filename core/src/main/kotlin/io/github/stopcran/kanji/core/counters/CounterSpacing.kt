package io.github.stopcran.kanji.core.counters

import io.github.stopcran.kanji.core.srs.QueueBuilder
import io.github.stopcran.kanji.core.srs.QueueItem
import io.github.stopcran.kanji.core.srs.QueuePlan
import io.github.stopcran.kanji.core.telemetry.QueueDecisionAction
import io.github.stopcran.kanji.core.telemetry.QueueDecisionCandidate
import io.github.stopcran.kanji.core.telemetry.QueueDecisionSummary
import io.github.stopcran.kanji.core.telemetry.SchedulingPolicy
import io.github.stopcran.kanji.core.telemetry.SessionDecision
import io.github.stopcran.kanji.core.telemetry.SessionRoute
import java.time.Duration
import java.time.Instant

/** A canonical (review-log) answer to the Counter item [item] in [mode], a `StudyMode` name, at [atMs]. */
data class CounterAnswer(val item: String, val mode: String, val atMs: Long)

/**
 * Cross-mode spacing of the same Counter sentence (#164, policy [SchedulingPolicy.COUNTER_CROSS_MODE]). A candidate of mode M is
 * recent when [answers] hold an answer to the same item key in another mode at or after `now - horizon`. A recent new item is
 * held; a recent due review is held unless its urgency is at least [override] or it is at least [maxLateDays] days overdue.
 * The decision reads no randomness.
 */
class CounterSpacing(
    answers: List<CounterAnswer>,
    val horizon: Duration = HORIZON,
    val override: Double = OVERRIDE,
    val maxLateDays: Int = MAX_LATE_DAYS,
) {
    private val byItem = answers.groupBy { it.item }

    /** The latest answer to [id] in a mode other than [mode] within the horizon before [now]; exactly `now - horizon` counts. */
    fun recent(id: String, mode: CounterMode, now: Instant): CounterAnswer? {
        val since = now.toEpochMilli() - horizon.toMillis()
        return byItem[id]?.filter { it.mode != mode.mode.name && it.atMs >= since }?.maxByOrNull { it.atMs }
    }

    /** Null when [item] is not cross-mode recent; otherwise whether it is held or which override serves it. */
    fun verdict(item: QueueItem, mode: CounterMode, now: Instant): CounterSpacingVerdict? {
        val other = recent(item.kanji, mode, now) ?: return null
        if (item.isNew) return CounterSpacingVerdict(item, true, null, null, null, other)
        val urgency = QueueBuilder.urgency(item.state, now)
        val late = Duration.between(item.state.due, now)
        val days = late.toMillis().toDouble() / Duration.ofDays(1).toMillis()
        val override = when {
            urgency >= override -> QueueDecisionAction.OverrideUrgency
            late >= Duration.ofDays(maxLateDays.toLong()) -> QueueDecisionAction.OverrideOverdue
            else -> null
        }
        return CounterSpacingVerdict(item, override == null, override, urgency, days, other)
    }

    companion object {
        val HORIZON: Duration = Duration.ofHours(48)
        const val OVERRIDE = 0.5
        const val MAX_LATE_DAYS = 2
    }
}

/** How the spacing rule saw one cross-mode-recent candidate: [held], or served by [override]. */
data class CounterSpacingVerdict(
    val item: QueueItem,
    val held: Boolean,
    val override: QueueDecisionAction?,
    val urgency: Double?,
    val daysOverdue: Double?,
    val other: CounterAnswer,
)

/** One affected candidate of a Counter queue build and what happened to it. */
data class CounterDecision(val verdict: CounterSpacingVerdict, val action: QueueDecisionAction)

/** A Counter queue together with the spacing decisions behind it; [decisions] is empty without a [CounterSpacing]. */
class CounterQueuePlan(val plan: QueuePlan, val mode: CounterMode, val extra: Boolean, val decisions: List<CounterDecision> = emptyList()) {
    val queue: List<QueueItem> get() = plan.queue

    /** Due reviews this build held back and left out; Home shows the spacing note when an ordinary build has any. */
    val omittedDue: Int get() = decisions.count { !it.verdict.item.isNew && it.action == QueueDecisionAction.Deferred }

    /**
     * The `queue_decision` rows of a started session: up to 50 candidate rows plus the summary, all under [decisionId]. Written
     * for every started build, including ones with nothing deferred.
     */
    fun sessionDecisions(decisionId: String, spacing: CounterSpacing?): List<SessionDecision> {
        val route = if (extra) SessionRoute.Extra else SessionRoute.Ordinary
        val policy = SchedulingPolicy.COUNTER_CROSS_MODE
        val horizon = (spacing?.horizon ?: CounterSpacing.HORIZON).toMillis().toDouble() / Duration.ofHours(1).toMillis()
        val override = spacing?.override ?: CounterSpacing.OVERRIDE
        val maxLate = spacing?.maxLateDays ?: CounterSpacing.MAX_LATE_DAYS
        val candidates = decisions.map { d ->
            val v = d.verdict
            QueueDecisionCandidate(
                policy, route, v.item.kanji, mode.mode.name, d.action, v.item.isNew,
                if (v.item.isNew) null else v.item.state.due.toEpochMilli(), v.urgency, v.daysOverdue,
                horizon, override, maxLate, v.other.mode, v.other.atMs,
            )
        }
        val (kept, summary) = QueueDecisionSummary.limit(policy, route, mode.mode.name, candidates, queue.size)
        return kept.map { SessionDecision(decisionId, it) } + SessionDecision(decisionId, summary)
    }

    companion object {
        /** Classifies the [verdicts] the rule returned while [plan] was built. */
        fun of(plan: QueuePlan, mode: CounterMode, extra: Boolean, verdicts: List<CounterSpacingVerdict>): CounterQueuePlan {
            val decisions = verdicts.mapNotNull { v ->
                val id = v.item.kanji
                val action = when {
                    v.override != null -> v.override
                    plan.isServed(id) -> when {
                        v.item.isNew -> QueueDecisionAction.NewOrderedLast
                        plan.conserved -> QueueDecisionAction.ServedWorkConservation
                        else -> QueueDecisionAction.ExtraOrderedLast
                    }
                    plan.omitted(v.item) -> QueueDecisionAction.Deferred
                    else -> null
                }
                action?.let { CounterDecision(v, it) }
            }
            return CounterQueuePlan(plan, mode, extra, decisions)
        }
    }
}
