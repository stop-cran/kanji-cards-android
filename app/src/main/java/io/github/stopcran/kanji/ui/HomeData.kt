package io.github.stopcran.kanji.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.core.home.ModeState
import io.github.stopcran.kanji.core.draw.DrawGate
import io.github.stopcran.kanji.core.reading.KanjiReadingQueue
import io.github.stopcran.kanji.core.reading.ReadingId
import io.github.stopcran.kanji.core.reading.ReadingKind
import io.github.stopcran.kanji.core.srs.AllowanceHold
import io.github.stopcran.kanji.core.srs.AllowanceHolds
import io.github.stopcran.kanji.core.srs.AllowanceSection
import io.github.stopcran.kanji.core.srs.NewAllowance
import io.github.stopcran.kanji.core.srs.QueueBuilder
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.srs.WeekProgress
import io.github.stopcran.kanji.core.srs.Stack
import io.github.stopcran.kanji.core.srs.Stacks
import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.core.srs.StudyProgress
import io.github.stopcran.kanji.core.words.Advancement
import io.github.stopcran.kanji.core.words.WordDirection
import io.github.stopcran.kanji.core.words.WordQueues
import io.github.stopcran.kanji.core.words.WordStack
import io.github.stopcran.kanji.core.words.WordStacks
import io.github.stopcran.kanji.core.words.wordLevel
import io.github.stopcran.kanji.data.KanjiEntity
import io.github.stopcran.kanji.data.HomeSnapshot
import io.github.stopcran.kanji.data.AdvancementKey
import io.github.stopcran.kanji.data.AdvancementSection
import io.github.stopcran.kanji.data.forDirection
import io.github.stopcran.kanji.data.inWordStack
import io.github.stopcran.kanji.data.inStack
import io.github.stopcran.kanji.data.newKanjiInStack
import io.github.stopcran.kanji.data.toReadingCard
import io.github.stopcran.kanji.data.splitSep
import java.time.Instant

enum class HomeMode { Meaning, Drawing, Readings, WordJp, WordEn, WordReading, WordType, WordPicture, WordToPicture }

/** The stack pickers' contents: kanji and word stacks with their current selection, and how many words (and how many with a picture) the selected one holds. */
class StackChoices(
    val stacks: List<Stack>,
    val stack: Stack,
    val wordStacks: List<WordStack>,
    val wordStack: WordStack,
    val wordCount: Int,
    val pictureWordCount: Int = 0,
)

/** What the home screen says besides the mode counts: the N4 offer, the new-item allowance, week progress and the focus batch. */
data class HomeProgress(
    val kanji: Map<String, StudyProgress> = emptyMap(),
    val words: Map<String, StudyProgress> = emptyMap(),
    val kanjiOffer: String? = null,
)

@Suppress("LongParameterList") // Home's guidance slice; the P2 holds (#163) cap the section summaries.
class HomeGuidance(
    val wordOffer: Boolean,
    val pacing: NewAllowance? = null,
    val week: WeekProgress? = null,
    val focus: io.github.stopcran.kanji.data.FocusStatus? = null,
    val wordReadiness: Map<WordDirection, WordReadiness> = emptyMap(),
    val progress: HomeProgress = HomeProgress(),
    val holds: Map<AllowanceSection, AllowanceHold> = emptyMap(),
)

data class WordReadiness(val candidates: Int, val unlocked: Int)

private class HomeModes(
    val states: Map<HomeMode, ModeState> = emptyMap(),
    val wordReadiness: Map<WordDirection, WordReadiness> = emptyMap(),
)

/** Canonical state of the main screen and the Kanji / Words pages; computed once and consumed as slices so counts never drift. */
class HomeData(
    val loading: Boolean,
    val sourceId: String,
    val kanji: List<KanjiEntity>,
    private val choices: StackChoices,
    val modes: Map<HomeMode, ModeState>,
    private val guidance: HomeGuidance,
) {
    companion object {
        fun loading(sourceId: String) = HomeData(
            true, sourceId, emptyList(),
            StackChoices(emptyList(), Stacks.everything, emptyList(), WordStacks.n5, 0),
            emptyMap(), HomeGuidance(false),
        )
    }
    val stacks get() = choices.stacks
    val stack get() = choices.stack
    val wordStacks get() = choices.wordStacks
    val wordStack get() = choices.wordStack
    val wordCount get() = choices.wordCount
    val pictureWordCount get() = choices.pictureWordCount
    val n4Offer get() = guidance.wordOffer
    val kanjiOffer get() = guidance.progress.kanjiOffer
    val pacing get() = guidance.pacing
    val week get() = guidance.week
    val focus get() = guidance.focus
    val wordReadiness get() = guidance.wordReadiness
    val kanjiProgress get() = guidance.progress.kanji
    val wordProgress get() = guidance.progress.words

    fun mode(m: HomeMode): ModeState = if (loading) ModeState.Loading else modes[m] ?: ModeState.Loading

    /** "3 due, 5 new" over the given modes, or null while loading / when nothing is offered. */
    @Composable
    fun summary(vararg ms: HomeMode): String? {
        if (loading) return null
        val starts = ms.mapNotNull { mode(it) as? ModeState.Start }
        if (starts.isEmpty()) return if (ms.any { mode(it) == ModeState.PracticeMore }) {
            stringResource(R.string.grammar_all_caught_up)
        } else {
            stringResource(R.string.grammar_nothing_to_study)
        }
        val new = starts.sumOf { it.new }.let { n -> newCap(ms)?.let { minOf(n, it) } ?: n }
        return stringResource(R.string.study_due_new, starts.sumOf { it.due }, new)
    }

    /**
     * The shared allowance, reduced to the section's P2 share (#163) when a hold applies; a floored row may still offer one item,
     * as an ordinary start of that mode would.
     */
    private fun newCap(ms: Array<out HomeMode>): Int? {
        val remaining = pacing?.remaining ?: return null
        val kanji = setOf(HomeMode.Meaning, HomeMode.Drawing, HomeMode.Readings)
        val section = if (ms.all { it in kanji }) AllowanceSection.Kanji else AllowanceSection.Words
        val hold = guidance.holds[section] ?: return remaining
        return minOf(remaining, maxOf(hold.available, hold.floorBudget ?: 0))
    }
}

/** Which kanji have Draw and the readings open, under which rule, how many reading cards started today, and which modes other stacks could pad. */
private class Unlocks(
    val learned: Set<String>, val rule: io.github.stopcran.kanji.core.unlock.UnlockRule, val introducedReadings: Int,
    val padModes: Set<StudyMode>, val wordStates: Map<StudyMode, Map<String, SrsState>>,
)

private class Extras(
    val allowance: NewAllowance, val unlocks: Unlocks,
    val focus: io.github.stopcran.kanji.data.FocusStatus?, val newEligible: Set<String>?,
    val holds: Map<AllowanceSection, AllowanceHold> = emptyMap(),
) {
    /**
     * [section]'s mode row queue as an ordinary start would build it under the P2 hold (#163): the available share, or the
     * one-item floor when that leaves the row empty. Evaluated per mode row, like the session start.
     */
    fun <T> held(section: AllowanceSection, build: (Int) -> List<T>): List<T> =
        AllowanceHolds.build(holds[section], allowance.remaining) { budget, _ -> build(budget) }.queue
}

/** All seven scheduling-state maps, each non-null; exists so loading is decided once instead of with !! at each use. */
internal data class StateSet(
    val quiz: Map<String, SrsState>, val draw: Map<String, SrsState>, val on: Map<String, SrsState>, val kun: Map<String, SrsState>,
    val jp: Map<String, SrsState>, val en: Map<String, SrsState>, val rd: Map<String, SrsState>,
) {
    companion object {
        fun of(
            quiz: Map<String, SrsState>?, draw: Map<String, SrsState>?, on: Map<String, SrsState>?, kun: Map<String, SrsState>?,
            jp: Map<String, SrsState>?, en: Map<String, SrsState>?, rd: Map<String, SrsState>?,
        ): StateSet? = if (quiz == null || draw == null || on == null || kun == null || jp == null || en == null || rd == null) null else StateSet(quiz, draw, on, kun, jp, en, rd)
    }
}

internal fun offerNextLevel(current: StudyProgress?, target: StudyProgress?, dismissedMs: Long, now: Instant): Boolean =
    current != null && target != null && target.total.total > 0 &&
        Advancement.shouldOffer(Advancement.ready(current), false, dismissedMs, now.toEpochMilli())

internal fun projectHome(snapshot: HomeSnapshot, now: Instant): HomeData {
    val inventory = snapshot.inventory
    val selection = inventory.selection
    val states = snapshot.states
    val stateSet = StateSet(
        states.getValue(StudyMode.Quiz), states.getValue(StudyMode.Draw),
        states.getValue(StudyMode.KanjiOn), states.getValue(StudyMode.KanjiKun),
        states.getValue(StudyMode.WordJpEn), states.getValue(StudyMode.WordEnJp), states.getValue(StudyMode.WordReading),
    )
    val extras = Extras(
        snapshot.allowance,
        Unlocks(snapshot.learned, selection.study.unlockRule, snapshot.introducedReadings, snapshot.padModes, states), snapshot.focus,
        inventory.inStack.newKanjiInStack(inventory.stack.id), snapshot.holds,
    )
    val projection = computeModes(inventory.inStack, inventory.wordsInStack, extras, now, stateSet)
    val progress = homeProgress(snapshot, stateSet, now)
    val noStates = StateSet(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap())
    val recommendationProgress = homeProgress(snapshot.copy(statesByStack = snapshot.durableStatesByStack), noStates, now)
    val level = Stacks.jlptLevel(inventory.stack.id)
    val nextKanji = level?.takeIf { it > 1 }?.let { "jlpt-n${it - 1}" }
    val kanjiDismissed = level?.let { selection.advancementDismissals[AdvancementKey(selection.source.id, AdvancementSection.Kanji, it)] } ?: 0L
    val kanjiOffer = nextKanji?.takeIf {
        offerNextLevel(recommendationProgress.kanji[inventory.stack.id], progress.kanji[it], kanjiDismissed, now)
    }
    val wordDismissed = maxOf(
        selection.dismissedMs, selection.advancementDismissals[AdvancementKey(selection.source.id, AdvancementSection.Words, 5)] ?: 0L,
    )
    val nextWordExists = inventory.words.any { word ->
        wordLevel(word.kanji.splitSep(), inventory.levels, word.jlpt) == 4
    }
    val wordOffer = inventory.wordStack.id == WordStacks.n5.id && !selection.n4Unlocked && nextWordExists &&
        Advancement.shouldOffer(Advancement.ready(recommendationProgress.words.getValue(WordStacks.n5.id)), false, wordDismissed, now.toEpochMilli())
    return HomeData(
        false, selection.source.id, inventory.kanji,
        StackChoices(
            inventory.stacks, inventory.stack, inventory.wordStacks, inventory.wordStack,
            inventory.wordsInStack.size, inventory.wordsInStack.count { it.quizImage != null },
        ), projection.states,
        HomeGuidance(
            wordOffer, snapshot.allowance, snapshot.week, snapshot.focus, projection.wordReadiness,
            progress.copy(kanjiOffer = kanjiOffer), snapshot.holds,
        ),
    )
}

private fun homeProgress(snapshot: HomeSnapshot, states: StateSet, now: Instant): HomeProgress {
    val inventory = snapshot.inventory
    val stateMap = states.asMap()
    val kanjiProgress = inventory.stacks.associate { stack ->
        val stateId = Stacks.stateId(stack.id)
        val kanjiStates = snapshot.statesByStack[stateId]
            ?: if (stateId == Stacks.stateId(inventory.stack.id)) stateMap.filterKeys { it in KANJI_MODES } else emptyMap()
        val level = Stacks.jlptLevel(stack.id)
        val cards = if (level != null) {
            inventory.kanji.filter { Stacks.jlptLevel(it.tags.splitSep()) == level }
        } else {
            inventory.kanji.inStack(stack.id)
        }
        val skills = buildMap {
            put("meaning", cards.map { kanjiStates[StudyMode.Quiz]?.get(it.kanji) })
            put("drawing", cards.filter { it.strokesJson != null }.map { kanjiStates[StudyMode.Draw]?.get(it.kanji) })
            ReadingKind.entries.forEach { kind ->
                val ids = cards.flatMap { card ->
                    card.toReadingCard().quizKeys(kind).map { ReadingId.of(card.kanji, it) }
                }
                val skill = if (kind == ReadingKind.On) "onReading" else "kunReading"
                put(skill, ids.map { kanjiStates[kind.mode]?.get(it) })
            }
        }
        stack.id to Advancement.progress(skills, now)
    }
    val wordProgress = inventory.wordStacks.associate { stack ->
        val candidates = inventory.words.inWordStack(stack, inventory.levels)
        val words = if (stack.tag == null && stack.minLevel != null) {
            candidates.filter { word ->
                wordLevel(word.kanji.splitSep(), inventory.levels, word.jlpt) == stack.minLevel
            }
        } else candidates
        val wordStates = snapshot.statesByStack[stack.id]
            ?: if (inventory.wordStack.id == stack.id) stateMap.filterKeys { it !in KANJI_MODES } else emptyMap()
        val skills = WordDirection.entries.mapNotNull { direction ->
            val ids = words.forDirection(direction).map { it.word }
            if (ids.isEmpty()) null else direction.name to ids.map { wordStates[direction.mode]?.get(it) }
        }.toMap()
        stack.id to Advancement.progress(skills, now)
    }
    return HomeProgress(kanjiProgress, wordProgress)
}

private val KANJI_MODES = setOf(StudyMode.Quiz, StudyMode.Draw, StudyMode.KanjiOn, StudyMode.KanjiKun)

private fun StateSet.asMap(): Map<StudyMode, Map<String, SrsState>> = mapOf(
    StudyMode.Quiz to quiz,
    StudyMode.Draw to draw,
    StudyMode.KanjiOn to on,
    StudyMode.KanjiKun to kun,
    StudyMode.WordJpEn to jp,
    StudyMode.WordEnJp to en,
    StudyMode.WordReading to rd,
)

private fun meaningMode(inStack: List<KanjiEntity>, quiz: Map<String, SrsState>, ex: Extras, now: Instant): ModeState {
    val ids = inStack.map { it.kanji }
    val q = ex.held(AllowanceSection.Kanji) { newLeft ->
        val meaningNew = ex.focus?.let { minOf(newLeft, it.capacity) } ?: newLeft
        QueueBuilder.build(ids, quiz, now, meaningNew, noise = 0.0, newEligible = ex.newEligible)
    }
    val extra = QueueBuilder.extra(
        ids, quiz, now, limit = 1, noise = 0.0, newEligible = ex.newEligible,
        newCardsLimit = ex.focus?.capacity ?: Int.MAX_VALUE,
    )
    val reason = if (ex.focus?.capacity == 0) "Kanji focus full"
        else "Nothing is due. Come back later or raise the daily new-card limit in ⚙ settings."
    return ModeState.of(
        inStack.size >= 2, "Needs at least 2 kanji in this stack", q.count { !it.isNew }, q.count { it.isNew },
        extra.isNotEmpty() || StudyMode.Quiz in ex.unlocks.padModes, reason,
    )
}

/** Counts use strict (noise-free) queues so the numbers are stable; sessions build their own randomised queues. */
private fun computeModes(
    inStack: List<KanjiEntity>, words: List<io.github.stopcran.kanji.data.WordEntity>, ex: Extras, now: Instant, states: StateSet,
): HomeModes {
    val (quiz, draw, on, kun, jp, en, rd) = states
    val newEligible = ex.newEligible
    val readiness = mutableMapOf<WordDirection, WordReadiness>()
    fun plain(
        ids: List<String>, states: Map<String, SrsState>, min: Int, what: String, locked: String = "", pool: Int = ids.size, pad: Boolean = false,
    ): ModeState {
        val q = ex.held(AllowanceSection.Kanji) { QueueBuilder.build(ids, states, now, it, noise = 0.0, newEligible = newEligible) }
        val extra = QueueBuilder.extra(ids, states, now, limit = 1, noise = 0.0, newEligible = newEligible)
        return ModeState.of(pool >= min, "Needs at least $min $what", q.count { !it.isNew }, q.count { it.isNew }, extra.isNotEmpty() || pad, locked)
    }
    fun word(d: WordDirection, own: Map<String, SrsState>, other: Map<String, SrsState>, locked: String): ModeState {
        val ids = words.forDirection(d).map { it.word }
        readiness[d] = WordReadiness(ids.size, WordQueues.eligible(d, ids, own, other).size)
        val q = ex.held(AllowanceSection.Words) { WordQueues.build(d, ids, own, other, now, it, noise = 0.0) }
        val extra = WordQueues.build(d, ids, own, other, now, 0, extra = true, noise = 0.0)
        val offerExtra = extra.isNotEmpty() || d.mode in ex.unlocks.padModes
        val unavailable = if (d == WordDirection.Reading) "Needs at least two words with kanji" else "Needs at least 2 words"
        return ModeState.of(ids.size >= 2, unavailable, q.count { !it.isNew }, q.count { it.isNew }, offerExtra, locked)
    }
    val cards = inStack.map { it.toReadingCard() }
    val readingStates = mapOf(ReadingKind.On to on, ReadingKind.Kun to kun)
    fun readings(extra: Boolean, newLeft: Int = ex.allowance.remaining) = KanjiReadingQueue.build(
        cards, readingStates, ex.unlocks.learned, ex.unlocks.introducedReadings,
        newLeft + ex.unlocks.introducedReadings, now, extra, noise = 0.0, newEligible = newEligible,
    )
    val rq = ex.held(AllowanceSection.Kanji) { readings(false, it) }
    val locked = ex.unlocks.rule.hint
    val modes = mapOf(
        HomeMode.Meaning to meaningMode(inStack, quiz, ex, now),
        HomeMode.Drawing to inStack.filter { it.strokesJson != null }.map { it.kanji }.let { strokeIds ->
            plain(
                DrawGate.eligible(strokeIds, draw, ex.unlocks.learned), draw, 1, "kanji with stroke data", locked,
                pool = strokeIds.size, pad = StudyMode.Draw in ex.unlocks.padModes,
            )
        },
        HomeMode.Readings to ModeState.of(
            cards.size >= 2, "Needs at least 2 kanji in this stack", rq.count { !it.isNew }, rq.count { it.isNew },
            readings(true).isNotEmpty() || StudyMode.KanjiOn in ex.unlocks.padModes || StudyMode.KanjiKun in ex.unlocks.padModes, locked,
        ),
        HomeMode.WordJp to word(WordDirection.JpToEn, jp, en, ""),
        HomeMode.WordEn to word(WordDirection.EnToJp, en, jp, "Unlocks as you learn words"),
        HomeMode.WordReading to word(WordDirection.Reading, rd, jp, "Unlocks as you learn words"),
        HomeMode.WordType to word(WordDirection.Type, ex.unlocks.wordStates.getValue(StudyMode.WordType), en, "Unlocks as you learn English → Japanese"),
        HomeMode.WordPicture to word(WordDirection.Picture, ex.unlocks.wordStates.getValue(StudyMode.WordPicture), jp, "Unlocks as you learn words"),
        HomeMode.WordToPicture to word(WordDirection.WordToPicture, ex.unlocks.wordStates.getValue(StudyMode.WordToPicture), jp, "Unlocks as you learn words"),
    )
    return HomeModes(modes, readiness)
}
