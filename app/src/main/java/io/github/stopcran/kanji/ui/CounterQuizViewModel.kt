package io.github.stopcran.kanji.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewModelScope
import io.github.stopcran.kanji.core.content.CounterCard
import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.content.CounterExpression
import io.github.stopcran.kanji.core.counters.CounterExpressions
import io.github.stopcran.kanji.core.counters.CounterGroup
import io.github.stopcran.kanji.core.counters.CounterScope
import io.github.stopcran.kanji.core.counters.CounterGrader
import io.github.stopcran.kanji.core.counters.CounterIndex
import io.github.stopcran.kanji.core.counters.CounterMode
import io.github.stopcran.kanji.core.counters.CounterOptions
import io.github.stopcran.kanji.core.counters.CounterQueuePlan
import io.github.stopcran.kanji.core.counters.CounterQueueRequest
import io.github.stopcran.kanji.core.srs.AllowanceHolds
import io.github.stopcran.kanji.core.counters.CounterQueues
import io.github.stopcran.kanji.core.counters.CounterResult
import io.github.stopcran.kanji.core.counters.CounterSpacing
import io.github.stopcran.kanji.core.counters.CounterVerdict
import io.github.stopcran.kanji.core.quiz.QuizSession
import io.github.stopcran.kanji.core.srs.Fsrs
import io.github.stopcran.kanji.core.srs.Grade
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.data.COUNTER_STACK
import io.github.stopcran.kanji.data.CounterRepository
import io.github.stopcran.kanji.core.srs.ReviewRecord
import io.github.stopcran.kanji.data.StudySessionStore
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import io.github.stopcran.kanji.core.telemetry.QueueMeta
import io.github.stopcran.kanji.core.telemetry.SchedulingPolicy
import io.github.stopcran.kanji.core.telemetry.SessionRoute
import io.github.stopcran.kanji.core.telemetry.SessionTelemetry
import io.github.stopcran.kanji.core.srs.CardPhase

/** A noun choice of the reverse question: [id] is the forward card it comes from. */
data class NounOption(val id: String, val label: String)

sealed interface CounterUi {
    data object Loading : CounterUi
    data class Empty(val reason: CounterEmptyReason) : CounterUi
    data class Done(val answered: Int, val correct: Int) : CounterUi

    data class Choose(val card: CounterCard, val file: CounterFile, val options: List<String>, val remaining: Int) : CounterUi
    data class ChooseAnswer(val card: CounterCard, val file: CounterFile, val options: List<String>, val picked: String, val remaining: Int) : CounterUi {
        val correct: Boolean get() = picked == file.counter
    }

    data class TypeQuestion(val card: CounterCard, val file: CounterFile, val remaining: Int) : CounterUi
    data class TypeAnswer(
        val card: CounterCard, val file: CounterFile, val typed: String, val result: CounterResult, val gaveUp: Boolean, val remaining: Int,
    ) : CounterUi

    data class ExpressionQuestion(val item: CounterExpression, val reading: Boolean, val remaining: Int) : CounterUi
    data class ExpressionAnswer(
        val item: CounterExpression, val reading: Boolean, val typed: String, val correct: Boolean, val gaveUp: Boolean,
    ) : CounterUi

    data class NounQuestion(val reverseId: String, val file: CounterFile, val options: List<NounOption>, val remaining: Int) : CounterUi
    data class NounAnswer(
        val reverseId: String, val file: CounterFile, val answer: CounterCard, val options: List<NounOption>, val picked: String, val remaining: Int,
    ) : CounterUi {
        val correct: Boolean get() = picked == answer.id
    }
}

enum class CounterEmptyReason { Selection, Due, TypingPrerequisite, NounPrerequisite }

/** One counter quiz session in a single [CounterMode]; answers are saved under the shared "counters" stack. */
class CounterQuizViewModel(private val data: CounterRepository, sessions: StudySessionStore) : StudyViewModel(sessions) {
    private val fsrs = Fsrs()

    var ui: CounterUi by mutableStateOf(CounterUi.Loading)
        private set

    /** The typed text of the current question; cleared whenever a new question (including a re-ask) is shown. */
    var draft: String by mutableStateOf("")
        private set

    lateinit var index: CounterIndex
        private set
    private var mode = CounterMode.Choose
    var sourceId = ""
        private set
    private val states = mutableMapOf<String, SrsState>()
    private var session = QuizSession<String>(emptyList(), { it })
    private var started = false

    /** Set when the P2 hold (#163) limits this ordinary session's new cards. */
    var heldNotice: HeldAllowanceNotice? by mutableStateOf(null)
        private set

    fun ensureStarted(
        mode: CounterMode, extra: Boolean, group: CounterGroup = CounterGroup.All, scope: CounterScope = CounterScope.All,
    ) {
        if (started) return
        started = true
        this.mode = mode
        viewModelScope.launch { start(extra, group, scope) }
    }

    private suspend fun start(extra: Boolean, group: CounterGroup, scope: CounterScope) {
        sourceId = data.sourceId
        val now = Instant.now()
        val snapshot = data.snapshot(sourceId, mode, now, extra)
        index = snapshot.index.inScope(group, scope)
        if (index.ids(mode).isEmpty()) {
            snapshot.allowance?.let { data.unstartedDecision(sourceId, it) }
            ui = CounterUi.Empty(CounterEmptyReason.Selection)
            return
        }
        heldNotice = if (extra) null else HeldAllowanceNotice.of(snapshot.allowance?.hold)
        states += snapshot.states
        val choose = if (mode == CounterMode.Choose) states else snapshot.choose
        val limit = if (extra) data.practiceMinimum() else null
        val spacing = CounterSpacing(snapshot.recent)
        var plan: CounterQueuePlan? = null
        val built = AllowanceHolds.build(snapshot.allowance?.hold.takeUnless { extra }, snapshot.budget) { budget, rnd ->
            CounterQueues.plan(index, CounterQueueRequest(mode, states, choose, now, budget, limit, rnd = rnd, spacing = spacing))
                .also { plan = it }.queue
        }
        val final = checkNotNull(plan)
        val queue = final.queue
        val allowance = snapshot.allowance
        val telemetry = SessionTelemetry(
            snapshot.provenance, if (extra) SessionRoute.Extra else SessionRoute.Ordinary, QueueMeta.of(queue),
            allowance?.snapshot, allowance?.reservations.orEmpty(),
            listOfNotNull(allowance?.decision(sourceId, built.floorApplied)) +
                final.sessionDecisions(UUID.randomUUID().toString(), spacing),
            allowance?.policies(SchedulingPolicy.counterVersions()) ?: SchedulingPolicy.counterVersions(),
            capture = data.shadowCapture(sourceId),
        )
        session = trackSession(QuizSession(queue.map { it.kanji }, { it }), sourceId, COUNTER_STACK, mode.mode.name, extra, telemetry)
        showNext()
    }

    private fun showNext() {
        val id = session.take()
        if (id == null) {
            finishSession()
            ui = if (session.answered == 0) CounterUi.Empty(emptyReason()) else CounterUi.Done(session.answered, session.correct)
            return
        }
        val remaining = session.pending + 1
        draft = ""
        ui = when (mode) {
            CounterMode.Choose -> {
                val card = index.cards.getValue(id)
                val file = index.fileOf.getValue(id)
                CounterUi.Choose(card, file, CounterOptions.choose(card, file.counter), remaining)
            }
            CounterMode.Type -> CounterUi.TypeQuestion(index.cards.getValue(id), index.fileOf.getValue(id), remaining)
            CounterMode.Expression, CounterMode.Reading ->
                CounterUi.ExpressionQuestion(index.expression(id), mode == CounterMode.Reading, remaining)
            CounterMode.Noun -> {
                val reverse = index.reverse.getValue(id)
                val options = CounterOptions.nouns(reverse).map { NounOption(it, index.nounLabel(index.referenceCard(it))) }
                CounterUi.NounQuestion(id, index.reverseFile(id)!!, options, remaining)
            }
        }
    }

    private fun emptyReason() = when (mode) {
        CounterMode.Choose, CounterMode.Expression, CounterMode.Reading -> CounterEmptyReason.Due
        CounterMode.Type -> CounterEmptyReason.TypingPrerequisite
        CounterMode.Noun -> CounterEmptyReason.NounPrerequisite
    }

    fun pick(value: String) {
        when (val q = ui) {
            is CounterUi.Choose -> ui = CounterUi.ChooseAnswer(q.card, q.file, q.options, value, q.remaining)
            is CounterUi.NounQuestion -> {
                val answer = index.referenceCard(index.reverse.getValue(q.reverseId).answer)
                ui = CounterUi.NounAnswer(q.reverseId, q.file, answer, q.options, value, q.remaining)
            }
            else -> Unit
        }
    }

    fun onDraft(text: String) {
        if (ui is CounterUi.TypeQuestion) draft = text
        if (ui is CounterUi.ExpressionQuestion) draft = text.take(80)
    }

    /** Checks the typed text, or marks the question as not known when [giveUp]. */
    fun submit(giveUp: Boolean = false) {
        val expression = ui as? CounterUi.ExpressionQuestion
        if (expression != null) {
            if (!giveUp && draft.isBlank()) return
            val answer = if (giveUp) "" else draft
            val correct = !giveUp && CounterExpressions.grade(answer, expression.item, expression.reading).ok
            ui = CounterUi.ExpressionAnswer(expression.item, expression.reading, answer, correct, giveUp)
            return
        }
        val q = ui as? CounterUi.TypeQuestion ?: return
        val typed = if (giveUp) "" else draft
        if (!giveUp && typed.isBlank()) return
        val result = CounterGrader.grade(typed, q.card, q.file.reading)
        ui = CounterUi.TypeAnswer(q.card, q.file, typed, result, giveUp, q.remaining)
    }

    /**
     * Wrong answers (and "don't know") are graded Again and relearned in-session. Right ones are Good, or Hard when guessed; a
     * typed yellow answer is Hard and is never re-asked.
     */
    fun next(guessed: Boolean = false) {
        when (val a = ui) {
            is CounterUi.ChooseAnswer -> finish(a.card.id, a.correct, guessed)
            is CounterUi.NounAnswer -> finish(a.reverseId, a.correct, guessed)
            is CounterUi.TypeAnswer -> {
                val verdict = a.result.verdict
                finish(a.card.id, a.result.ok, guessed = verdict == CounterVerdict.Yellow, countsAsCorrect = verdict == CounterVerdict.Good)
            }
            is CounterUi.ExpressionAnswer -> finish(a.item.id, a.correct, guessed = false)
            else -> return
        }
        showNext()
    }

    private fun finish(id: String, ok: Boolean, guessed: Boolean, countsAsCorrect: Boolean = ok) {
        val result = session.answer(id, ok, guessed, countsAsCorrect = countsAsCorrect)
        if (result.record) {
            record(id, result.grade)
        } else {
            recordConfirmation(sourceId, COUNTER_STACK, id, mode.mode.name, result.grade.value)
        }
    }

    private fun record(id: String, grade: Grade) {
        val now = Instant.now()
        val previous = states[id]
        val cap = if (mode in listOf(CounterMode.Type, CounterMode.Expression, CounterMode.Reading)) null
            else Fsrs.GUESSABLE_FIRST_SUCCESS_DAYS
        val updated = fsrs.review(
            states[id] ?: SrsState(), grade, now,
            firstSuccessCapDays = cap, fuzzSeed = Fsrs.seed(id, mode.mode.name, states[id]?.reps ?: 0),
        )
        states[id] = updated
        val attempt = shadowAttempt(id, "c", grade.value, previous, updated, now)
        val record = ReviewRecord(updated, sourceId, COUNTER_STACK, id, mode.mode, grade, now, reviewSessionId, attempt = attempt)
        recordSession { data.record(record) }
    }
}
