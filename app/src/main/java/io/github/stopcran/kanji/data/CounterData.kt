package io.github.stopcran.kanji.data

import io.github.stopcran.kanji.core.srs.ReviewRecord

import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.counters.CounterAnswer
import io.github.stopcran.kanji.core.counters.CounterIndex
import io.github.stopcran.kanji.core.counters.CounterMode
import io.github.stopcran.kanji.core.counters.CounterQueueRequest
import io.github.stopcran.kanji.core.counters.CounterQueues
import io.github.stopcran.kanji.core.counters.CounterSpacing
import io.github.stopcran.kanji.core.home.ModeState
import io.github.stopcran.kanji.core.srs.AllowanceHold
import io.github.stopcran.kanji.core.srs.AllowanceHolds
import io.github.stopcran.kanji.core.srs.AllowanceSection
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.telemetry.Provenance
import androidx.room.withTransaction
import java.time.Instant

/** Counter cards share one stack, so their review state is never mixed with kanji or word stacks. */
const val COUNTER_STACK = "counters"

interface CounterRepository {
    val sourceId: String
    fun practiceMinimum(): Int
    suspend fun index(sourceId: String): CounterIndex
    suspend fun states(sourceId: String, mode: CounterMode): Map<String, SrsState>
    suspend fun newBudget(sourceId: String, now: Instant): Int
    suspend fun record(value: ReviewRecord)

    /** Canonical Counter answers in modes other than [mode] since `now - 48 h` (#164); not filtered by level or group. */
    suspend fun crossModeAnswers(sourceId: String, mode: CounterMode, now: Instant): List<CounterAnswer> = emptyList()

    /**
     * Everything a session start reads: the [index], [mode]'s states, the Choose states that gate it, the new-item budget,
     * the recent answers in other modes and the source's provenance. Implementations backed by a database read them in one
     * transaction (#164, #165). An ordinary ([extra] false) snapshot carries the Counters P2 hold (#163) in its allowance.
     */
    suspend fun snapshot(sourceId: String, mode: CounterMode, now: Instant, extra: Boolean = false): CounterSnapshot {
        val states = states(sourceId, mode)
        val choose = if (mode == CounterMode.Choose) states else states(sourceId, CounterMode.Choose)
        return CounterSnapshot(index(sourceId), states, choose, newBudget(sourceId, now), recent = crossModeAnswers(sourceId, mode, now))
    }

    /** Records the `allowance_decision` of a user-tapped Start that wrote no session row (#163). */
    suspend fun unstartedDecision(sourceId: String, allowance: AllowanceCapture) = Unit

    /** The #165 Phase B shadow_capture of a counter session (domain c); null without a registry approval. */
    suspend fun shadowCapture(sourceId: String): io.github.stopcran.kanji.core.telemetry.ShadowCapturePayload? = null
}

/** One consistent read for a counter session; [allowance] and [provenance] feed its session_start row. */
data class CounterSnapshot(
    val index: CounterIndex,
    val states: Map<String, SrsState>,
    val choose: Map<String, SrsState>,
    val budget: Int,
    val provenance: Provenance? = null,
    val allowance: AllowanceCapture? = null,
    val recent: List<CounterAnswer> = emptyList(),
)

class RoomCounterRepository(
    private val db: AppDatabase,
    private val settings: Settings,
    private val reviews: ReviewStore,
    private val events: SchedulingEventWriter = RoomSchedulingEventWriter(db),
) : CounterRepository {
    override val sourceId get() = settings.source.value.id
    override fun practiceMinimum(): Int = settings.practiceMinimum()
    override suspend fun index(sourceId: String): CounterIndex = db.counterIndex(sourceId)
    override suspend fun states(sourceId: String, mode: CounterMode): Map<String, SrsState> = db.counterStates(sourceId, mode)
    override suspend fun newBudget(sourceId: String, now: Instant): Int = db.newAllowance(settings, sourceId, now).remaining
    override suspend fun record(value: ReviewRecord) = reviews.record(value)
    override suspend fun crossModeAnswers(sourceId: String, mode: CounterMode, now: Instant): List<CounterAnswer> =
        db.counterCrossModeAnswers(sourceId, mode, now)

    override suspend fun snapshot(sourceId: String, mode: CounterMode, now: Instant, extra: Boolean): CounterSnapshot = db.withTransaction {
        val states = db.counterStates(sourceId, mode)
        val choose = if (mode == CounterMode.Choose) states else db.counterStates(sourceId, CounterMode.Choose)
        val allowance = db.startAllowance(settings, sourceId, AllowanceSection.Counters, now, extra)
        CounterSnapshot(
            db.counterIndex(sourceId), states, choose, allowance.allowance.remaining, db.provenance(sourceId), allowance,
            db.counterCrossModeAnswers(sourceId, mode, now),
        )
    }

    override suspend fun shadowCapture(sourceId: String) = db.shadowCapture(sourceId, "c")

    override suspend fun unstartedDecision(sourceId: String, allowance: AllowanceCapture) = db.withTransaction {
        events.unstartedDecision(sourceId, allowance, System.currentTimeMillis())
    }
}

/** Decodes the stored counter files; a file that fails to decode is skipped rather than breaking the others. */
suspend fun AppDatabase.counterIndex(sourceId: String): CounterIndex =
    CounterIndex(
        content().counters(sourceId).mapNotNull { e ->
            runCatching { ContentParser.decodeCounterFile(e.json) }.getOrNull()
        },
    )

suspend fun AppDatabase.counterStates(sourceId: String, mode: CounterMode): Map<String, SrsState> =
    reviews().states(sourceId, COUNTER_STACK, mode.mode.name).associate { it.kanji to it.toSrs() }

suspend fun AppDatabase.counterCrossModeAnswers(sourceId: String, mode: CounterMode, now: Instant): List<CounterAnswer> =
    reviews().recentOtherModeAnswers(sourceId, COUNTER_STACK, mode.mode.name, (now - CounterSpacing.HORIZON).toEpochMilli())
        .map { CounterAnswer(it.kanji, it.mode, it.atMs) }

/** Reminder opportunities include due and permitted new cards, under the source's saved level. */
suspend fun AppDatabase.counterWaitingCount(settings: Settings, sourceId: String, now: Instant, newBudget: Int): Int {
    val index = counterIndex(sourceId).inScope(scope = settings.counterScopeFor(sourceId))
    val choose = counterStates(sourceId, CounterMode.Choose)
    return CounterMode.entries.sumOf { mode ->
        val own = if (mode == CounterMode.Choose) choose else counterStates(sourceId, mode)
        CounterQueues.build(index, CounterQueueRequest(mode, own, choose, now, newBudget)).size
    }
}

/**
 * Modes whose ordinary session, built now with cross-mode spacing (#164), would leave out a due review; the Counters page shows
 * the spacing note on their rows. Read-only: Home counts stay non-deferring and nothing is persisted.
 */
suspend fun AppDatabase.counterSpacedModes(sourceId: String, index: CounterIndex, newBudget: Int, now: Instant): Set<CounterMode> {
    val choose = counterStates(sourceId, CounterMode.Choose)
    return CounterMode.entries.filter { mode ->
        val own = if (mode == CounterMode.Choose) choose else counterStates(sourceId, mode)
        val spacing = CounterSpacing(counterCrossModeAnswers(sourceId, mode, now))
        CounterQueues.plan(index, CounterQueueRequest(mode, own, choose, now, newBudget, spacing = spacing)).omittedDue > 0
    }.toSet()
}

/**
 * Home rows of the Counters page, computed from the same queue builder the quiz uses. With a P2 [hold] (#163) each row
 * projects its own ordinary start: the available share, or the one-item floor when that leaves the row empty.
 */
suspend fun AppDatabase.counterModeStates(
    sourceId: String, index: CounterIndex, newBudget: Int, now: Instant, hold: AllowanceHold? = null,
): Map<CounterMode, ModeState> {
    val choose = counterStates(sourceId, CounterMode.Choose)
    return CounterMode.entries.filter { index.ids(it).isNotEmpty() }.associateWith { mode ->
        val own = if (mode == CounterMode.Choose) choose else counterStates(sourceId, mode)
        val queue = AllowanceHolds.build(hold, newBudget) { budget, _ ->
            CounterQueues.build(index, CounterQueueRequest(mode, own, choose, now, budget))
        }.queue
        val extra = CounterQueues.build(index, CounterQueueRequest(mode, own, choose, now, newBudget, extraLimit = 1))
        ModeState.of(
            available = index.ids(mode).isNotEmpty(),
            unavailableReason = "No counter cards yet. Sync the content first (⚙ settings).",
            due = queue.count { !it.isNew },
            new = queue.count { it.isNew },
            extraPossible = extra.isNotEmpty(),
            lockedReason = when (mode) {
                CounterMode.Type -> "Opens for sentences you have answered in “Choose the counter” on two different days."
                CounterMode.Noun -> "Opens for a counter once three of its sentences are solid in “Choose the counter”."
                CounterMode.Choose, CounterMode.Expression, CounterMode.Reading ->
                    "Nothing is due. Come back later or raise the daily new-card limit in ⚙ settings."
            },
        )
    }
}
