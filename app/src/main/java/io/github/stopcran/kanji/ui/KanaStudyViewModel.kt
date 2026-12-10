package io.github.stopcran.kanji.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.StrokeData
import io.github.stopcran.kanji.core.content.RepoSource
import io.github.stopcran.kanji.core.draw.DrawGrader
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.DrawGate
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.core.draw.StrokeMatcher
import io.github.stopcran.kanji.core.kana.KANA_SOURCE_ID
import io.github.stopcran.kanji.core.kana.KanaCard
import io.github.stopcran.kanji.core.kana.KanaCatalog
import io.github.stopcran.kanji.core.kana.KanaMode
import io.github.stopcran.kanji.core.kana.KanaReference
import io.github.stopcran.kanji.core.kana.KanaScript
import io.github.stopcran.kanji.core.quiz.QuizSession
import io.github.stopcran.kanji.core.srs.Fsrs
import io.github.stopcran.kanji.core.srs.QueueBuilder
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.data.ReviewLogEntity
import io.github.stopcran.kanji.data.DrawingLog
import io.github.stopcran.kanji.data.savedDrawing
import io.github.stopcran.kanji.data.SavedKana
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.allowanceCapture
import io.github.stopcran.kanji.data.answered
import io.github.stopcran.kanji.data.sessionTelemetry
import io.github.stopcran.kanji.core.telemetry.QueueMeta
import io.github.stopcran.kanji.core.srs.CardPhase
import androidx.room.withTransaction
import io.github.stopcran.kanji.data.practiceMinimum
import io.github.stopcran.kanji.data.isOrdinaryEntryAllowed
import io.github.stopcran.kanji.data.toSrs
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.Instant

sealed interface KanaStudyUi {
    data object Loading : KanaStudyUi
    data class Empty(val reason: KanaEmptyReason) : KanaStudyUi
    data class Done(val answered: Int, val correct: Int) : KanaStudyUi
    data class Study(val card: KanaCard, val remaining: Int) : KanaStudyUi
    data class QuizQuestion(val card: KanaCard, val options: List<String>, val remaining: Int) : KanaStudyUi
    data class QuizAnswer(val card: KanaCard, val options: List<String>, val picked: String, val remaining: Int) : KanaStudyUi
    data class TypeQuestion(val card: KanaCard, val remaining: Int) : KanaStudyUi
    data class TypeAnswer(val card: KanaCard, val typed: String, val correct: Boolean, val remaining: Int) : KanaStudyUi
    data class DrawQuestion(val card: KanaCard, val remaining: Int, val trace: Boolean) : KanaStudyUi
    data class DrawChecking(val card: KanaCard) : KanaStudyUi
    data class DrawAnswer(
        val card: KanaCard,
        val reference: List<Stroke>,
        val drawn: List<List<TimedPt>>,
        val canvasPx: Float,
        val outcome: DrawOutcome,
        val match: io.github.stopcran.kanji.core.draw.MatchResult,
        val recognizerUsed: Boolean,
        val remaining: Int,
        val trace: Boolean,
    ) : KanaStudyUi
}

enum class KanaEmptyReason { NoPractice, PracticeMore, NothingDue }

class KanaStudyViewModel(private val app: Services) : StudyViewModel(app.sessionStore, app.kanaWrites) {
    private val fsrs = Fsrs()
    private val matcher = StrokeMatcher()
    private val recognition = lazy { InkRecognizer() }
    private val recognizer by recognition
    private val references = mutableMapOf<String, List<Stroke>>()
    private val states = mutableMapOf<String, SrsState>()
    private var open: Set<String> = emptySet()
    private val traced = mutableSetOf<String>()
    private val familiar = mutableSetOf<String>()
    private lateinit var cardsById: Map<String, KanaCard>
    val selectedSource get() = app.settings.source
    private lateinit var noteSource: RepoSource
    private var noteRevision: String? = null
    private var script = KanaScript.Hiragana
    private var mode = KanaMode.QuizKanaToRomaji
    private var session = QuizSession<String>(emptyList(), { it }, confirm = false)
    private var started = false

    var ui: KanaStudyUi by mutableStateOf(KanaStudyUi.Loading)
        private set
    var draft: String by mutableStateOf("")
        private set
    var modelState: ModelState by mutableStateOf(ModelState.Unknown)
        private set
    var look: BrushLook by mutableStateOf(BrushLook.random())
        private set
    val ink = androidx.compose.runtime.mutableStateListOf<List<TimedPt>>()
    var inkSize = 1f
        private set

    fun ensureStarted(script: KanaScript, mode: KanaMode, extra: Boolean) {
        if (started) return
        started = true
        this.script = script
        this.mode = mode
        noteSource = selectedSource.value
        if (mode == KanaMode.Draw) {
            modelState = ModelState.Downloading
            viewModelScope.launch { modelState = recognizer.prepare() }
        }
        viewModelScope.launch { start(extra) }
    }

    private suspend fun start(extra: Boolean) {
        app.kanaWrites.awaitPending()
        val cards = KanaCatalog.all(script)
        cardsById = cards.associateBy { it.kana }
        val now = Instant.now()
        app.db.withTransaction {
            app.db.reviews().states(KANA_SOURCE_ID, script.id, mode.name).forEach { states[it.kanji] = it.toSrs() }
            familiar += app.db.reviews().startedItems(KANA_SOURCE_ID, script.id)
            noteRevision = app.db.content().meta(noteSource.id)?.takeIf { it.importedBranch == noteSource.branch }?.contentRevision
        }
        val capture = app.db.allowanceCapture(app.settings, KANA_SOURCE_ID, now)
        val allowance = capture.allowance.remaining
        open = KanaCatalog.unlocked(script, states).mapTo(HashSet()) { it.kana }
        val candidates = cards.map { it.kana }.filter { it in open }
        val queued = if (extra) {
            QueueBuilder.extra(candidates, states, now, app.settings.practiceMinimum())
        } else {
            QueueBuilder.build(candidates, states, now, allowance)
        }
        val ids = queued.map { it.kanji }
        if (ids.isEmpty()) {
            ui = KanaStudyUi.Empty(if (extra) KanaEmptyReason.NoPractice else KanaEmptyReason.PracticeMore)
            return
        }
        if (mode == KanaMode.Draw || ids.any { it !in familiar }) loadReferences(cards)
        val telemetry = app.db.sessionTelemetry(KANA_SOURCE_ID, extra, QueueMeta.of(queued), capture)
        session = trackSession(QuizSession(ids, { it }, confirm = false), KANA_SOURCE_ID, script.id, mode.name, extra, telemetry)
        showNext()
    }

    internal fun note(source: RepoSource, language: String, kana: String) = noteRevision?.takeIf {
        source == noteSource && isOrdinaryEntryAllowed(source)
    }?.let { app.db.content().observeKanaNote(source.id, source.branch, it, language, kana) } ?: flowOf(null)

    private suspend fun loadReferences(cards: List<KanaCard>) {
        val data = withContext(Dispatchers.IO) {
            app.context.assets.open("kana-strokes.json").bufferedReader().use {
                Json { ignoreUnknownKeys = true }.decodeFromString<Map<String, StrokeData>>(it.readText())
            }
        }
        val chars = cards.flatMap { it.kana.map(Char::toString) }.distinct()
        chars.forEach { char ->
            val raw = data[char]?.strokes.orEmpty().map { stroke -> stroke.points.map { Pt(it[0], it[1]) } }
            if (raw.isNotEmpty()) references[char] = raw
        }
    }

    fun reference(card: KanaCard): List<Stroke> = composed(card).strokes

    private fun composed(card: KanaCard): KanaReference =
        KanaReference.compose(card.kana, references) ?: KanaReference(emptyList(), emptyList())

    private fun showNext() {
        ink.clear()
        draft = ""
        val id = session.take()
        if (id == null) {
            finishSession()
            ui = if (session.answered == 0) KanaStudyUi.Empty(KanaEmptyReason.NothingDue) else KanaStudyUi.Done(session.answered, session.correct)
            return
        }
        val card = cardsById.getValue(id)
        val remaining = session.pending + 1
        ui = if (familiar.add(id)) KanaStudyUi.Study(card, remaining) else question(card, remaining)
    }

    fun startQuestion(study: KanaStudyUi.Study) {
        if (ui === study) ui = question(study.card, study.remaining)
    }

    private fun question(card: KanaCard, remaining: Int): KanaStudyUi = when (mode) {
        KanaMode.QuizKanaToRomaji, KanaMode.QuizRomajiToKana -> KanaStudyUi.QuizQuestion(card, options(card, cardsById.values, mode), remaining)
        KanaMode.Draw -> {
            val trace = DrawGate.shouldTrace(true, states[card.kana], traced, card.kana)
            if (trace) traced += card.kana
            KanaStudyUi.DrawQuestion(card, remaining, trace)
        }
        KanaMode.TypeKanaToRomaji, KanaMode.TypeRomajiToKana -> KanaStudyUi.TypeQuestion(card, remaining)
    }

    private fun options(card: KanaCard, all: Collection<KanaCard>, mode: KanaMode): List<String> {
        val answer = if (mode == KanaMode.QuizKanaToRomaji) card.romaji else card.kana
        val distractors = all.filter { it.kana in open }.map { if (mode == KanaMode.QuizKanaToRomaji) it.romaji else it.kana }
            .filter { it != answer }.distinct().shuffled().take(3)
        return (distractors + answer).shuffled()
    }

    fun pick(value: String) {
        val question = ui as? KanaStudyUi.QuizQuestion ?: return
        ui = KanaStudyUi.QuizAnswer(question.card, question.options, value, question.remaining)
    }

    fun onDraft(text: String) {
        if (ui is KanaStudyUi.TypeQuestion) draft = text
    }

    fun submit(giveUp: Boolean = false) {
        val question = ui as? KanaStudyUi.TypeQuestion ?: return
        val typed = if (giveUp) "" else draft.trim()
        if (!giveUp && typed.isBlank()) return
        val expected = when (mode) {
            KanaMode.TypeKanaToRomaji -> question.card.romaji
            KanaMode.TypeRomajiToKana -> question.card.kana
            else -> return
        }
        val acceptsAlternate = mode == KanaMode.TypeKanaToRomaji &&
            question.card.alternateRomaji.any { typed.equals(it, ignoreCase = true) }
        val matches = typed.equals(expected, ignoreCase = true) ||
            acceptsAlternate
        ui = KanaStudyUi.TypeAnswer(question.card, typed, matches, question.remaining)
    }

    fun padSized(px: Float) {
        if (px <= 0f) return
        if (ink.isNotEmpty() && inkSize > 1f && kotlin.math.abs(px - inkSize) > 0.5f) {
            val ratio = px / inkSize
            for (index in ink.indices) ink[index] = ink[index].map { TimedPt(it.x * ratio, it.y * ratio, it.t) }
        }
        inkSize = px
    }

    fun checkDrawing(strokes: List<List<TimedPt>>, canvasPx: Float) {
        val question = ui as? KanaStudyUi.DrawQuestion ?: return
        ui = KanaStudyUi.DrawChecking(question.card)
        viewModelScope.launch {
            val composed = composed(question.card)
            val reference = composed.strokes
            val points = strokes.map { stroke -> stroke.map { Pt(it.x.toDouble(), it.y.toDouble()) } }
            val match = withContext(Dispatchers.Default) { matcher.matchComponents(reference, points, composed.components) }
            val candidates = if (strokes.isEmpty()) emptyList() else recognizer.candidates(strokes)
            val outcome = DrawGrader.outcome(candidates, question.card.kana, match)
            if (app.settings.saveDrawings.value) {
                val recording = match.savedDrawing(question.card.kana, canvasPx, strokes, outcome, candidates)
                    .withReference(reference)
                    .copy(kana = SavedKana(script.id, question.card.kana, mode.name, question.trace))
                withContext(Dispatchers.IO) { DrawingLog.save(app.context, recording) }
            }
            ui = KanaStudyUi.DrawAnswer(
                question.card,
                reference,
                strokes,
                canvasPx,
                outcome,
                match,
                candidates != null,
                question.remaining,
                question.trace,
            )
        }
    }

    fun next(guessed: Boolean = false) {
        val correct: Boolean
        val weak: Boolean
        val id: String
        when (val current = ui) {
            is KanaStudyUi.QuizAnswer -> {
                id = current.card.kana
                correct = current.picked == if (mode == KanaMode.QuizKanaToRomaji) current.card.romaji else current.card.kana
                weak = guessed
            }
            is KanaStudyUi.TypeAnswer -> {
                id = current.card.kana
                correct = current.correct
                weak = false
            }
            is KanaStudyUi.DrawAnswer -> {
                id = current.card.kana
                if (current.trace) {
                    session.defer(id, 3)
                    showNext()
                    return
                }
                correct = current.outcome != DrawOutcome.NotRecognized
                weak = current.outcome == DrawOutcome.Mistakes
            }
            else -> return
        }
        record(id, correct, weak, countsAsCorrect = correct && !weak)
        showNext()
    }

    private fun record(id: String, correct: Boolean, weak: Boolean, countsAsCorrect: Boolean) {
        val result = session.answer(id, correct, weak = weak, countsAsCorrect = countsAsCorrect)
        if (!result.record) return
        val now = Instant.now()
        val attempt = attempt(id, states[id]?.phase.let { it == null || it == CardPhase.New })
        val state = fsrs.review(
            states[id] ?: SrsState(),
            result.grade,
            now,
            fuzzSeed = Fsrs.seed(id, mode.name, states[id]?.reps ?: 0),
        )
        states[id] = state
        val entry = ReviewStateEntity(
            KANA_SOURCE_ID,
            script.id,
            id,
            mode.name,
            state.phase.name,
            state.stability,
            state.difficulty,
            state.due.toEpochMilli(),
            state.lastReview?.toEpochMilli(),
            state.reps,
            state.lapses,
        )
        recordSession {
            val log = ReviewLogEntity(0, KANA_SOURCE_ID, script.id, id, mode.name, result.grade.value, now.toEpochMilli(), sessionId = reviewSessionId)
            app.db.withTransaction {
                val logId = app.db.reviews().record(entry, log)
                app.schedulingEvents.answered(log, logId, attempt)
            }
        }
    }

    override fun onCleared() {
        if (recognition.isInitialized()) recognizer.close()
        super.onCleared()
    }
}
