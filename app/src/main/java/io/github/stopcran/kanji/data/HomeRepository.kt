package io.github.stopcran.kanji.data

import androidx.room.withTransaction
import io.github.stopcran.kanji.core.content.RepoSource
import io.github.stopcran.kanji.core.srs.AllowanceHold
import io.github.stopcran.kanji.core.srs.AllowanceSection
import io.github.stopcran.kanji.core.srs.NewAllowance
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.srs.Stacks
import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.core.srs.WeekProgress
import io.github.stopcran.kanji.core.unlock.MeaningUnlock
import io.github.stopcran.kanji.core.unlock.UnlockRule
import io.github.stopcran.kanji.core.words.WordDirection
import io.github.stopcran.kanji.core.words.WordStacks
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId

internal data class HomeStudyPreferences(
    val dailyNew: Int, val weekPlan: String, val unlockRule: UnlockRule, val focusEnabled: Boolean, val focusSize: Int,
)

internal data class HomeSelection(
    val source: RepoSource, val stackId: String, val wordStackId: String,
    val n4Unlocked: Boolean, val dismissedMs: Long, val study: HomeStudyPreferences,
    val advancementDismissals: Map<AdvancementKey, Long> = emptyMap(),
)

internal class HomeInventory(val selection: HomeSelection, val kanji: List<KanjiEntity>, val words: List<WordEntity>) {
    val stacks = kanji.stacks()
    val stack = Stacks.find(selection.stackId, stacks)
    val inStack = kanji.inStack(stack.id)
    val levels = kanji.levels()
    val wordStacks = words.offeredStacks(selection.n4Unlocked)
    val wordStack = WordStacks.find(selection.wordStackId, wordStacks)
    val wordsInStack = words.inWordStack(wordStack, levels)
}

internal data class HomeSnapshot(
    val inventory: HomeInventory,
    val states: Map<StudyMode, Map<String, SrsState>>,
    val allowance: NewAllowance,
    val week: WeekProgress,
    val learned: Set<String>,
    val introducedReadings: Int,
    val padModes: Set<StudyMode>,
    val focus: FocusStatus?,
    val statesByStack: Map<String, Map<StudyMode, Map<String, SrsState>>> = emptyMap(),
    val durableStatesByStack: Map<String, Map<StudyMode, Map<String, SrsState>>> = emptyMap(),
    /** The P2 hold (#163) an ordinary Kanji or Words start would see now; projected only, never persisted. */
    val holds: Map<AllowanceSection, AllowanceHold> = emptyMap(),
)

internal interface HomeRepository {
    val currentSource: RepoSource
    val selection: Flow<HomeSelection>
    fun ready(source: RepoSource): Flow<Boolean>
    fun observe(selection: HomeSelection, now: Instant, zone: ZoneId): Flow<HomeSnapshot>
}

internal class RoomHomeRepository(
    private val db: AppDatabase,
    private val settings: Settings,
    private val admission: ContentAdmissionStore? = null,
) : HomeRepository {
    override val currentSource get() = settings.source.value
    private val study = combine(
        settings.dailyNewCards, settings.weekPlan, settings.unlockRule, settings.focusEnabled, settings.focusSize,
    ) { daily, week, unlock, focus, size -> HomeStudyPreferences(daily, week, unlock, focus, size) }
    override val selection = combine(
        settings.source, settings.stack, settings.wordStack,
        combine(settings.n4Unlocked, settings.advanceDismissedMs, settings.advancementDismissals) { unlocked, dismissed, dismissals ->
            Triple(unlocked, dismissed, dismissals)
        },
        study,
    ) { source, stack, words, advancement, preferences ->
        HomeSelection(source, stack, words, advancement.first, advancement.second, preferences, advancement.third)
    }

    override fun ready(source: RepoSource) = admission?.observe(source)?.map { it.ready }
        ?: db.content().observeContentReady(source.id)

    override fun observe(selection: HomeSelection, now: Instant, zone: ZoneId): Flow<HomeSnapshot> =
        db.invalidationTracker.createFlow(
            "kanji", "words", "review_state", "review_log", "listening_encounters", "listening_task_encounters",
            "reading_quizzes", "study_sessions", "counters", "grammar_sets", "sync_meta", "grammar_focus",
            "grammar_readiness", "grammar_readiness_status",
        ).combine(settings.counterScopes) { _, _ -> Unit }
            .combine(settings.grammarPreferences) { _, _ -> Unit }
            .map { load(selection, now, zone) }

    private suspend fun load(selection: HomeSelection, now: Instant, zone: ZoneId): HomeSnapshot = db.withTransaction {
        val source = selection.source.id
        val inventory = HomeInventory(selection, db.content().kanjiLite(source), db.content().wordsLite(source))
        val reviews = db.reviews()
        val kanjiModes = listOf(StudyMode.Quiz, StudyMode.Draw, StudyMode.KanjiOn, StudyMode.KanjiKun)
        val modes = kanjiModes + WordDirection.entries.map { it.mode }
        val rowsByMode = modes.associateWith { mode -> reviews.statesAcrossStacks(source, mode.name) }
        val stackIds = (inventory.stacks.map { Stacks.stateId(it.id) } + inventory.wordStacks.map { it.id }).distinct()
        val statesByStack = stackIds.associateWith { stack ->
            rowsByMode.mapValues { (mode, rows) ->
                val matching = rows.filter { it.stack == stack }
                if (mode == StudyMode.KanjiOn || mode == StudyMode.KanjiKun) matching.toReadingStates()
                else matching.associate { it.kanji to it.toSrs() }
            }
        }
        val durableKeys = reviews.durableReviewKeys(source, now.toEpochMilli()).toSet()
        val durableStatesByStack = stackIds.associateWith { stack ->
            rowsByMode.mapValues { (mode, rows) ->
                val matching = rows.filter { row ->
                    row.stack == stack && DurableReviewKey(stack, row.kanji, mode.name, row.reading) in durableKeys
                }
                if (mode == StudyMode.KanjiOn || mode == StudyMode.KanjiKun) matching.toReadingStates()
                else matching.associate { it.kanji to it.toSrs() }
            }
        }
        val kanjiStates = statesByStack[Stacks.stateId(inventory.stack.id)].orEmpty()
        val wordStates = statesByStack[inventory.wordStack.id].orEmpty()
        val states = modes.associateWith { mode ->
            if (mode in kanjiModes) kanjiStates[mode].orEmpty() else wordStates[mode].orEmpty()
        }
        val pad = padModes(source, inventory, kanjiModes, states)
        val preferences = selection.study
        val focus = if (preferences.focusEnabled) {
            val since = settings.focusSince(source, inventory.stack.id, now.toEpochMilli())
            db.focusStatus(source, inventory.stack.id, inventory.inStack, preferences.focusSize, since)
        } else null
        val capture = db.allowanceCapture(source, now, zone, preferences.dailyNew, preferences.weekPlan)
        val holds = listOf(AllowanceSection.Kanji, AllowanceSection.Words).associateWith { section ->
            db.sectionHold(settings, source, section, capture, now, zone)
        }
        HomeSnapshot(
            inventory, states,
            capture.allowance,
            db.weekProgress(source, now, zone, preferences.weekPlan),
            MeaningUnlock.learned(reviews.unlockLog(source, Stacks.stateId(inventory.stack.id)), preferences.unlockRule, zone),
            reviews.readingCardsIntroducedSince(
                source, Stacks.stateId(inventory.stack.id), now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli(),
            ),
            pad, focus, statesByStack, durableStatesByStack, holds,
        )
    }

    private suspend fun padModes(
        source: String, inventory: HomeInventory, kanjiModes: List<StudyMode>, states: Map<StudyMode, Map<String, *>>,
    ): Set<StudyMode> {
        val pad = kanjiModes.filterTo(HashSet()) { mode ->
            val pool = if (mode == StudyMode.Draw) inventory.kanji.filter { it.strokesJson != null } else inventory.kanji
            db.padCandidates(source, inventory.stack.id, mode, pool, inventory.inStack.mapTo(HashSet()) { it.kanji }).isNotEmpty()
        }
        WordDirection.entries.forEach { direction ->
            val ids = inventory.wordsInStack.forDirection(direction).mapTo(HashSet()) { it.word }
            if (db.padWordCandidates(source, inventory.wordStack.id, direction.mode, ids, states.getValue(direction.mode).keys).isNotEmpty()) {
                pad += direction.mode
            }
        }
        return pad
    }
}
