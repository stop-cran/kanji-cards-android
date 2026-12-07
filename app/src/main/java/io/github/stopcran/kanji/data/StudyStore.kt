package io.github.stopcran.kanji.data

import androidx.room.withTransaction
import io.github.stopcran.kanji.core.srs.ReviewRecord
import io.github.stopcran.kanji.core.srs.Stacks
import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.core.telemetry.AttemptTelemetry
import io.github.stopcran.kanji.core.telemetry.SessionTelemetry

/** [telemetry] is written as `session_start` (plus its decision rows) in the session row's transaction (#165). */
data class StudyStart(
    val id: String, val sourceId: String, val stack: String, val mode: String, val extra: Boolean, val atMs: Long,
    val telemetry: SessionTelemetry? = null,
)
data class StudyEnd(val id: String, val atMs: Long, val reason: String, val answered: Int, val correct: Int)

/** A practice-only confirmation that advanced a session without a review log (`canonical = false`). */
data class StudyAttempt(val log: ReviewLogEntity, val attempt: AttemptTelemetry)

interface StudySessionStore {
    suspend fun start(value: StudyStart)
    suspend fun end(value: StudyEnd)
    suspend fun attempt(value: StudyAttempt) = Unit
}

class RoomStudySessionStore(
    private val db: AppDatabase,
    private val events: SchedulingEventWriter = NoOpSchedulingEventWriter,
) : StudySessionStore {
    override suspend fun start(value: StudyStart) = db.withTransaction {
        db.reviews().insertSession(StudySessionEntity(value.id, value.sourceId, value.stack, value.mode, value.extra, value.atMs))
        events.sessionStart(value)
    }

    override suspend fun end(value: StudyEnd) {
        check(db.reviews().endSession(value.id, value.atMs, value.reason, value.answered, value.correct) == 1) {
            "Could not close study session"
        }
    }

    override suspend fun attempt(value: StudyAttempt) = db.withTransaction {
        events.answered(value.log, null, value.attempt)
    }
}

fun interface ReviewStore {
    suspend fun record(value: ReviewRecord)
}

class RoomReviewStore(
    private val db: AppDatabase,
    private val events: SchedulingEventWriter = NoOpSchedulingEventWriter,
    private val shadows: ShadowConceptEvaluator? = null,
) : ReviewStore {
    override suspend fun record(value: ReviewRecord) {
        val state = value.state.toEntity(value.sourceId, value.stack, value.itemId, value.mode)
        val log = ReviewLogEntity(
            0, value.sourceId, value.stack, value.itemId, value.mode.name, value.grade.value,
            value.at.toEpochMilli(), sessionId = value.sessionId,
        )
        if (value.stack == Stacks.JLPT_STATE && value.mode == StudyMode.Quiz) db.recordKanjiReview(state, log, events, value.attempt)
        else db.withTransaction {
            val shadow = shadows?.covered(log, value.attempt)
            events.answeredWithShadow(log, db.reviews().record(state, log), value.attempt, shadow?.payload)
        }
    }
}
