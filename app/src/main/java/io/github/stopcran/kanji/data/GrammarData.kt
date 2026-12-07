package io.github.stopcran.kanji.data

import io.github.stopcran.kanji.core.content.GrammarSet
import io.github.stopcran.kanji.core.content.GrammarCurriculum
import io.github.stopcran.kanji.core.content.GrammarCurriculumState
import io.github.stopcran.kanji.core.content.GrammarRequirements
import io.github.stopcran.kanji.core.grammar.GrammarAvailability
import io.github.stopcran.kanji.core.grammar.GrammarGroupAvailability
import androidx.room.withTransaction
import io.github.stopcran.kanji.core.grammar.GrammarCursor
import io.github.stopcran.kanji.core.grammar.GrammarEvidence
import io.github.stopcran.kanji.core.grammar.GrammarExposure
import io.github.stopcran.kanji.core.grammar.GrammarFocus
import io.github.stopcran.kanji.core.grammar.GrammarFocusDecision
import io.github.stopcran.kanji.core.grammar.GrammarFocusInput
import io.github.stopcran.kanji.core.grammar.GrammarPool
import io.github.stopcran.kanji.core.grammar.GrammarScope
import io.github.stopcran.kanji.core.grammar.GRAMMAR_NOT_DUE
import io.github.stopcran.kanji.core.grammar.GrammarEligibility
import io.github.stopcran.kanji.core.home.ModeState
import io.github.stopcran.kanji.core.srs.AllowanceSection
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.QueueBuilder
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.srs.StudyMode
import kotlinx.serialization.json.Json
import java.time.Instant
import io.github.stopcran.kanji.core.telemetry.AttemptTelemetry

const val GRAMMAR_STACK = "grammar"
const val GRAMMAR_LEVEL_EPOCH = 1
const val GRAMMAR_GROUP_EPOCH = 2

private val grammarJson = Json { ignoreUnknownKeys = true }

suspend fun AppDatabase.grammarSets(sourceId: String): List<GrammarSet> =
    content().grammar(sourceId).map {
        grammarJson.decodeFromString(GrammarSet.serializer(), it.json)
    }

suspend fun AppDatabase.grammarStates(sourceId: String): Map<String, SrsState> =
    reviews().states(sourceId, GRAMMAR_STACK, StudyMode.Grammar.name).associate { it.kanji to it.toSrs() }

/** Read navigation and its group references from the same accepted snapshot, without touching progress or focus. */
suspend fun AppDatabase.grammarCurriculum(settings: Settings, sourceId: String): GrammarCurriculumState = withTransaction {
    if (settings.grammarFor(sourceId).parserEpoch < GrammarCurriculum.PARSER_EPOCH) {
        return@withTransaction GrammarCurriculumState.PendingRefresh
    }
    val meta = content().meta(sourceId) ?: return@withTransaction GrammarCurriculumState.PendingRefresh
    meta.grammarCurriculumProblem?.let { return@withTransaction GrammarCurriculumState.Invalid(it) }
    val text = meta.grammarCurriculumJson ?: return@withTransaction GrammarCurriculumState.Absent
    try {
        GrammarCurriculum.decode(text, grammarSets(sourceId))
    } catch (e: IllegalArgumentException) {
        GrammarCurriculumState.Invalid("Stored Grammar roadmap is invalid: ${e.message}")
    }
}

data class GrammarFocusTicket(
    val revision: Long,
    val scope: GrammarScope,
    val groupId: String,
    val selected: List<GrammarExposure>,
)

data class GrammarStudy(
    val sets: List<GrammarSet>,
    val states: Map<String, SrsState>,
    val preferences: GrammarPreferences,
    val ordinaryIds: List<String>,
    val extraIds: List<String>,
    val budget: Int,
    val now: Instant,
    val notice: String?,
    val focus: GrammarFocusDecision? = null,
    val ticket: GrammarFocusTicket? = null,
    val readiness: GrammarReadinessSnapshot = GrammarReadinessSnapshot(emptySet(), emptySet(), true, null),
    val availability: Map<String, GrammarGroupAvailability> = emptyMap(),
    val learnerMessages: List<GrammarMessage> = emptyList(),
    /** The allowance [budget] came from, with its P2 hold for an ordinary start (#163), kept for the session's telemetry. */
    val allowance: AllowanceCapture? = null,
    /** The held budget left this start empty, so it was rebuilt with the one-item floor (#163). */
    val floorApplied: Boolean = false,
) {
    val mode: ModeState get() {
        val queue = QueueBuilder.build(ordinaryIds, states, now, budget, noise = 0.0)
        val extra = QueueBuilder.extra(extraIds, states, now, limit = 1, noise = 0.0)
        return ModeState.of(
            sets.any { it.exercises.isNotEmpty() }, "No grammar exercises yet. Sync the content first (settings).",
            queue.count { !it.isNew }, queue.count { it.isNew }, extra.isNotEmpty(), GRAMMAR_NOT_DUE,
        )
    }
}

private data class GrammarStudyPreparation(val base: GrammarStudy, val metadataError: String?)

private data class GrammarFocusReservation(
    val row: GrammarFocusEntity?,
    val cursor: GrammarCursor,
    val decision: GrammarFocusDecision,
    val scope: GrammarScope,
)

private data class CursorRead(val cursor: GrammarCursor?, val error: String?)

private fun readCursor(row: GrammarFocusEntity?): CursorRead = try {
    require(row == null || row.revision >= 0) { "Invalid focus revision" }
    val cursor = row?.let { Json.decodeFromString(GrammarCursor.serializer(), it.json) } ?: GrammarCursor()
    cursor.validate()
    CursorRead(cursor, null)
} catch (e: IllegalArgumentException) {
    CursorRead(null, "Stored Grammar focus is invalid: ${e.message}")
}

private suspend fun AppDatabase.storeCursor(sourceId: String, old: GrammarFocusEntity?, cursor: GrammarCursor): Long {
    cursor.validate()
    val revision = Math.addExact(old?.revision ?: 0, 1)
    reviews().putGrammarFocus(GrammarFocusEntity(sourceId, revision, Json.encodeToString(GrammarCursor.serializer(), cursor)))
    return revision
}

private fun grammarReadinessNotice(readiness: GrammarReadinessSnapshot, sets: List<GrammarSet>): String? = when {
    readiness.problem != null -> readiness.problem
    readiness.rebuilding && sets.any { it.introductionGroups.isNotEmpty() } ->
        "Rebuilding prerequisite readiness from retained history. Existing readiness and started reviews remain available."
    else -> null
}

private fun grammarReadinessMessage(readiness: GrammarReadinessSnapshot, sets: List<GrammarSet>): GrammarMessage? = when {
    readiness.problem != null -> GrammarMessage(GrammarMessageId.ReadinessProblem)
    readiness.rebuilding && sets.any { it.introductionGroups.isNotEmpty() } ->
        GrammarMessage(GrammarMessageId.ReadinessRebuilding)
    else -> null
}

private fun grammarBaseMessages(
    preferences: GrammarPreferences,
    pool: GrammarPool,
    metadataError: String?,
    readiness: GrammarReadinessSnapshot,
    sets: List<GrammarSet>,
): List<GrammarMessage> = buildList {
    if (!preferences.levelsReady && preferences.newScope != GrammarScope.All) {
        add(GrammarMessage(GrammarMessageId.SyncNeeded))
    }
    if (preferences.newScope != GrammarScope.All && pool.newItemMessage != null) {
        add(GrammarMessage(GrammarMessageId.NoUnseenForScope, scope = preferences.newScope))
    }
    when {
        preferences.parserEpoch < GrammarRequirements.PARSER_EPOCH -> add(GrammarMessage(GrammarMessageId.SyncNeeded))
        metadataError != null -> add(GrammarMessage(GrammarMessageId.ContentProblem))
    }
    grammarReadinessMessage(readiness, sets)?.let(::add)
}.distinctBy { it.id }

private suspend fun AppDatabase.prepareGrammarStudy(
    settings: Settings,
    sourceId: String,
    now: Instant,
    allowance: AllowanceCapture,
    budget: Int,
): GrammarStudyPreparation {
    val preferences = settings.grammarFor(sourceId)
    val sets = grammarSets(sourceId)
    val states = grammarStates(sourceId)
    val pool = GrammarEligibility.pool(sets.flatMap { it.exercises }, states, preferences.newScope, preferences.levelsReady)
    val readiness = grammarReadiness(sourceId, sets)
    val metadataError = when {
        preferences.parserEpoch < GrammarRequirements.PARSER_EPOCH -> "Sync needed for prerequisite-aware introductions (settings)."
        else -> content().meta(sourceId)?.grammarProblem?.let { "Guided introductions blocked by content errors: ${it.take(600)}" }
    }
    val baseMessages = grammarBaseMessages(preferences, pool, metadataError, readiness, sets)
    val availability = GrammarAvailability.evaluate(
        GrammarFocus.groups(sets), sets.flatMap { it.exercises }.associateBy { it.id }, states, preferences.newScope,
        preferences.levelsReady, readiness.readyGroups, budget, now, newMetadataProblem = metadataError,
    )
    val readinessNotice = grammarReadinessNotice(readiness, sets)
    val base = GrammarStudy(
        sets, states, preferences, pool.ids, pool.ids, budget, now,
        listOfNotNull(pool.newItemMessage, readinessNotice).takeIf { it.isNotEmpty() }?.joinToString("\n"),
        readiness = readiness, availability = availability, learnerMessages = baseMessages, allowance = allowance,
    )
    return GrammarStudyPreparation(base, metadataError)
}

private fun grammarFocusMessages(decision: GrammarFocusDecision): List<GrammarMessage> = buildList {
    decision.resetReason?.let { add(GrammarMessage(GrammarMessageId.FocusReset)) }
    when {
        decision.current == null -> add(GrammarMessage(GrammarMessageId.FocusNoEligible))
        decision.selected.isEmpty() && decision.newItemAllowanceExhausted ->
            add(GrammarMessage(GrammarMessageId.FocusNoAllowance))
        decision.continuing && decision.selected.isEmpty() ->
            add(GrammarMessage(GrammarMessageId.FocusReviewOrChange))
        decision.continuing && decision.selected.isNotEmpty() ->
            add(GrammarMessage(GrammarMessageId.FocusContinue, decision.current?.group?.label))
    }
}

private suspend fun AppDatabase.reserveGrammarFocus(
    sourceId: String,
    reservation: GrammarFocusReservation,
    reserve: Boolean,
): GrammarFocusTicket? {
    if (!reserve) return null
    if (reservation.decision.selected.isNotEmpty()) {
        val reserved = reservation.cursor.copy(
            selectionNonce = Math.addExact(reservation.cursor.selectionNonce, 1),
            active = reservation.decision.activation,
        )
        val revision = storeCursor(sourceId, reservation.row, reserved)
        return GrammarFocusTicket(
            revision, reservation.scope,
            requireNotNull(reservation.decision.activation).groupId,
            reservation.decision.selected,
        )
    }
    if (reservation.cursor.active != null && reservation.decision.activation != reservation.cursor.active) {
        storeCursor(sourceId, reservation.row, reservation.cursor.copy(active = null))
    }
    return null
}

private suspend fun AppDatabase.guidedGrammarStudy(
    sourceId: String,
    preparation: GrammarStudyPreparation,
    reserve: Boolean,
): GrammarStudy {
    val base = preparation.base
    val started = base.ordinaryIds.filter {
        base.states[it]?.phase?.let { phase -> phase != io.github.stopcran.kanji.core.srs.CardPhase.New } == true
    }
    if (preparation.metadataError != null) {
        return base.copy(ordinaryIds = started, notice = preparation.metadataError)
    }
    val row = reviews().grammarFocus(sourceId)
    val loaded = readCursor(row)
    val cursor = loaded.cursor ?: return base.copy(
        ordinaryIds = started, notice = loaded.error,
        learnerMessages = base.learnerMessages + GrammarMessage(GrammarMessageId.ReadinessProblem),
    )
    val input = focusInput(sourceId, base, cursor)
    val decision = GrammarFocus.decide(input)
    val ticket = reserveGrammarFocus(
        sourceId,
        GrammarFocusReservation(row, cursor, decision, base.preferences.newScope),
        reserve,
    )
    return base.copy(
        ordinaryIds = started + decision.selected.map { it.exerciseId },
        notice = listOfNotNull(
            grammarReadinessNotice(base.readiness, base.sets),
            decision.resetReason,
            decision.reason.takeIf { decision.selected.isEmpty() },
        )
            .takeIf { it.isNotEmpty() }?.joinToString("\n"),
        focus = decision, ticket = ticket,
        learnerMessages = (base.learnerMessages + grammarFocusMessages(decision)).distinctBy { it.id },
        availability = GrammarAvailability.evaluate(
            GrammarFocus.groups(base.sets), base.sets.flatMap { it.exercises }.associateBy { it.id }, base.states,
            base.preferences.newScope, base.preferences.levelsReady, base.readiness.readyGroups, base.budget, base.now,
            decision.activation, preparation.metadataError,
        ),
    )
}

/**
 * A consistent read-only preview, or the same calculation with an explicit session reservation. An ordinary (non-extra)
 * study applies the P2 hold (#163) here once, so preview, Home and start agree: its new-item budget is the available share,
 * and an otherwise empty queue is rebuilt with the one-item floor. Extra practice is never held.
 */
suspend fun AppDatabase.grammarStudy(
    settings: Settings,
    sourceId: String,
    now: Instant,
    reserve: Boolean = false,
    extra: Boolean = false,
): GrammarStudy = withTransaction {
    val capture = allowanceCapture(settings, sourceId, now)
    suspend fun study(allowance: AllowanceCapture, budget: Int, reserve: Boolean): GrammarStudy {
        val preparation = prepareGrammarStudy(settings, sourceId, now, allowance, budget)
        if (!preparation.base.preferences.guided || extra) return preparation.base
        return guidedGrammarStudy(sourceId, preparation, reserve)
    }
    if (extra) return@withTransaction study(capture, capture.allowance.remaining, reserve)
    val held = capture.held(sectionHold(settings, sourceId, AllowanceSection.Grammar, capture, now))
    val hold = requireNotNull(held.hold)
    if (hold.held == 0) return@withTransaction study(held, capture.allowance.remaining, reserve)
    val first = study(held, hold.available, reserve = false)
    val floor = hold.floorBudget
    val empty = QueueBuilder.build(first.ordinaryIds, first.states, now, first.budget, noise = 0.0).isEmpty()
    if (floor == null || !empty) return@withTransaction if (reserve) study(held, hold.available, true) else first
    val floored = study(held, floor, reserve)
    val applied = QueueBuilder.build(floored.ordinaryIds, floored.states, now, floored.budget, noise = 0.0).isNotEmpty()
    floored.copy(floorApplied = applied)
}

/**
 * Distinct not-yet-charged Grammar exercises an ordinary start could introduce now (#163 `eligibleFresh`), under the saved
 * scope, levels, readiness and guided lock. Never applies a hold itself.
 */
internal suspend fun AppDatabase.grammarFresh(settings: Settings, sourceId: String, now: Instant): Int {
    val capture = allowanceCapture(settings, sourceId, now)
    val preparation = prepareGrammarStudy(settings, sourceId, now, capture, FRESH_PROBE_BUDGET)
    val study = if (preparation.base.preferences.guided) guidedGrammarStudy(sourceId, preparation, reserve = false) else preparation.base
    val charged = reviews().chargedItems(sourceId, GRAMMAR_STACK).toHashSet()
    return study.ordinaryIds.distinct().count { id ->
        (study.states[id]?.phase ?: CardPhase.New) == CardPhase.New && id !in charged
    }
}

/** A budget large enough that it never limits what [grammarFresh] counts. */
private const val FRESH_PROBE_BUDGET = 10_000

private suspend fun AppDatabase.focusInput(sourceId: String, study: GrammarStudy, cursor: GrammarCursor) = GrammarFocusInput(
    sourceId, study.sets, study.states, reviews().grammarEvidence(sourceId, study.now.minus(GrammarEvidence.WINDOW).toEpochMilli()),
    study.preferences.newScope, study.budget, study.now, cursor, study.readiness.readyGroups,
)

suspend fun AppDatabase.changeGrammarScope(settings: Settings, sourceId: String, scope: GrammarScope) = withTransaction {
    content().invalidateGrammarFocus(sourceId)
    settings.setGrammarNewScope(sourceId, scope)
}

suspend fun AppDatabase.changeGrammarGuided(settings: Settings, sourceId: String, guided: Boolean) = withTransaction {
    val row = reviews().grammarFocus(sourceId)
    val loaded = readCursor(row)
    if (loaded.cursor != null) {
        if (row != null) storeCursor(sourceId, row, loaded.cursor.copy(active = null))
    } else {
        content().invalidateGrammarFocus(sourceId)
        android.util.Log.e("GrammarFocus", requireNotNull(loaded.error))
    }
    settings.setGrammarGuided(sourceId, guided)
}

suspend fun AppDatabase.changeGrammarFocus(settings: Settings, sourceId: String, groupId: String, now: Instant) = withTransaction {
    val study = grammarStudy(settings, sourceId, now)
    require(study.preferences.guided && study.focus != null) { study.notice ?: "Enable focused introductions first." }
    val row = reviews().grammarFocus(sourceId)
    val loaded = readCursor(row)
    val cursor = requireNotNull(loaded.cursor) { requireNotNull(loaded.error) }
    storeCursor(sourceId, row, GrammarFocus.manual(focusInput(sourceId, study, cursor), groupId))
}

/** The event and its first-introduction quota/ordinal update commit together. */
@Suppress("LongParameterList")
suspend fun AppDatabase.recordGrammarAnswer(
    settings: Settings,
    state: ReviewStateEntity,
    log: ReviewLogEntity,
    response: GrammarResponseEntity,
    ticket: GrammarFocusTicket?,
    now: Instant = Instant.now(),
    events: SchedulingEventWriter = NoOpSchedulingEventWriter,
    attempt: AttemptTelemetry? = null,
    shadows: ShadowConceptEvaluator? = null,
): String? = withTransaction {
    val first = !reviews().grammarStarted(state.sourceId, state.kanji)
    val shadow = shadows?.covered(log, attempt)
    val logId = reviews().recordGrammar(state, log, response)
    events.answeredWithShadow(log, logId, attempt, shadow?.payload)
    attainGrammarReadiness(state.sourceId, now, log.atMs)
    if (!first || ticket == null) return@withTransaction null
    val preferences = settings.grammarFor(state.sourceId)
    if (!preferences.guided || preferences.newScope != ticket.scope) return@withTransaction null
    val row = reviews().grammarFocus(state.sourceId)
    if (row == null || row.revision != ticket.revision) return@withTransaction null
    val loaded = readCursor(row)
    val cursor = loaded.cursor ?: return@withTransaction loaded.error.also { android.util.Log.e("GrammarFocus", requireNotNull(it)) }
    if (cursor.active?.groupId != ticket.groupId) return@withTransaction null
    val exposure = ticket.selected.singleOrNull { it.exerciseId == state.kanji } ?: return@withTransaction null
    val updated = GrammarFocus.recorded(cursor, exposure)
    // Keep the reservation revision: other questions from this same session still own its token.
    reviews().putGrammarFocus(row.copy(json = Json.encodeToString(GrammarCursor.serializer(), updated)))
    null
}
