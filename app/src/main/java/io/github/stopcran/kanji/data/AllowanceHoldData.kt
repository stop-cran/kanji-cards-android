package io.github.stopcran.kanji.data

import androidx.room.withTransaction
import io.github.stopcran.kanji.core.counters.CounterMode
import io.github.stopcran.kanji.core.counters.CounterQueues
import io.github.stopcran.kanji.core.srs.AllowanceHold
import io.github.stopcran.kanji.core.srs.AllowanceHolds
import io.github.stopcran.kanji.core.srs.AllowancePolicy
import io.github.stopcran.kanji.core.srs.AllowanceSection
import io.github.stopcran.kanji.core.srs.CardPhase
import java.time.Instant
import java.time.ZoneId

/**
 * The allowance of an ordinary start in [section] with its P2 hold (#163), read in one transaction with one instant and
 * zone. Read-only: Home and reminders call it too; only a started session persists the decision.
 */
@Suppress("LongParameterList")
internal suspend fun AppDatabase.heldAllowance(
    settings: Settings,
    sourceId: String,
    section: AllowanceSection,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
    dailyNew: Int = settings.dailyNewCards.value,
    weekPlan: String = settings.weekPlan.value,
): AllowanceCapture = withTransaction {
    val capture = allowanceCapture(sourceId, now, zone, dailyNew, weekPlan)
    capture.held(sectionHold(settings, sourceId, section, capture, now, zone))
}

/** A session start's allowance: extra practice and Practice more are never held (#163), ordinary starts are. */
internal suspend fun AppDatabase.startAllowance(
    settings: Settings,
    sourceId: String,
    section: AllowanceSection,
    now: Instant,
    extra: Boolean,
): AllowanceCapture = if (extra) allowanceCapture(settings, sourceId, now) else heldAllowance(settings, sourceId, section, now)

/** [section]'s hold against [capture]; the caller provides the transaction. */
@Suppress("LongParameterList")
internal suspend fun AppDatabase.sectionHold(
    settings: Settings,
    sourceId: String,
    section: AllowanceSection,
    capture: AllowanceCapture,
    now: Instant,
    zone: ZoneId = ZoneId.systemDefault(),
    policy: AllowancePolicy = AllowancePolicy.P2,
): AllowanceHold {
    val today = now.atZone(zone).toLocalDate()
    val reviews = reviews()
    val introductions = reviews.introductionsByMode(sourceId, today.atStartOfDay(zone).toInstant().toEpochMilli())
        .associate { it.mode to (it.lastAtMs to it.today) }
    val since = today.minusDays(AllowanceHolds.ACTIVE_DAYS).atStartOfDay(zone).toInstant().toEpochMilli()
    val starts = reviews.sessionStartsByMode(sourceId, since).associate { it.mode to it.lastAtMs }
    val activity = AllowanceHolds.activity(introductions, starts, zone)
    val at = AllowanceHolds.localAt(now, zone)
    val fresh = AllowanceHolds.candidates(section, at, activity, policy).associateWith { eligibleFresh(settings, sourceId, it, now) }
    return AllowanceHolds.evaluate(section, capture.allowance.total, capture.allowance.remaining, at, activity, fresh, policy)
}

/** Distinct not-yet-charged items [section]'s ordinary queues could introduce now, under saved scope and gates. */
private suspend fun AppDatabase.eligibleFresh(settings: Settings, sourceId: String, section: AllowanceSection, now: Instant): Int =
    when (section) {
        AllowanceSection.Counters -> counterFresh(settings, sourceId)
        AllowanceSection.Grammar -> grammarFresh(settings, sourceId, now)
        // Not in the approved protect set, so never counted.
        AllowanceSection.Kanji, AllowanceSection.Words -> 0
    }

internal suspend fun AppDatabase.counterFresh(settings: Settings, sourceId: String): Int {
    val index = counterIndex(sourceId).inScope(scope = settings.counterScopeFor(sourceId))
    val choose = counterStates(sourceId, CounterMode.Choose)
    val charged = reviews().chargedItems(sourceId, COUNTER_STACK).toHashSet()
    val fresh = HashSet<String>()
    CounterMode.entries.forEach { mode ->
        val own = if (mode == CounterMode.Choose) choose else counterStates(sourceId, mode)
        CounterQueues.eligible(mode, index, own, choose).filterTo(fresh) { id ->
            (own[id]?.phase ?: CardPhase.New) == CardPhase.New && id !in charged
        }
    }
    return fresh.size
}
