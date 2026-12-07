package io.github.stopcran.kanji.data

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import io.github.stopcran.kanji.core.concept.ApprovalEntry
import io.github.stopcran.kanji.core.concept.ConceptArtifact
import io.github.stopcran.kanji.core.concept.ConceptRegistry
import io.github.stopcran.kanji.core.concept.MappedConcept
import io.github.stopcran.kanji.core.concept.MappedContext
import io.github.stopcran.kanji.core.concept.MappedItem
import io.github.stopcran.kanji.core.concept.QueuedShadow
import io.github.stopcran.kanji.core.concept.RegisteredArtifact
import io.github.stopcran.kanji.core.concept.RegistryFile
import io.github.stopcran.kanji.core.concept.ShadowCaptures
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.Fsrs
import io.github.stopcran.kanji.core.srs.Grade
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.telemetry.AttemptTelemetry
import io.github.stopcran.kanji.core.telemetry.QueueMeta
import io.github.stopcran.kanji.core.telemetry.QueueOrigin
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.ShadowCapturePayload
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** #165 Phase B shadow writer (docs/C2-POLICIES.md §8): test-only registry, never the bundled production one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ShadowConceptsTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    private val now = Instant.parse("2026-11-20T10:00:00Z")
    private val zone = "Asia/Tokyo"
    private val writer = RoomSchedulingEventWriter(db, Clock.fixed(now, ZoneId.of(zone)))
    private val source = "owner/repo"
    private val fp = "a".repeat(64)
    private val revision = "b".repeat(40)
    private val mode = "Grammar"

    @After
    fun close() = db.close()

    private fun testRegistry(): ConceptRegistry {
        val artifact = ConceptArtifact(
            "m1", source, "g",
            listOf(MappedConcept("c1", "concept", items = listOf(item("e1", "x1"), item("e2", "x2")))),
            listOf(MappedContext("x1", "one"), MappedContext("x2", "two")), emptyList(),
        )
        val bytes = Json.encodeToString(ConceptArtifact.serializer(), artifact).encodeToByteArray()
        return ConceptRegistry(
            RegistryFile(
                listOf(RegisteredArtifact("m1", source, "g", "concept/m1.json", ConceptRegistry.sha256(bytes))),
                listOf(ApprovalEntry(1, "m1", source, "g", "main", fp)),
            ),
        ) { bytes }
    }

    private fun item(id: String, cx: String) = MappedItem(GRAMMAR_STACK, id, listOf(mode), cx)

    /** Starts session [session] with [capture] at seq 1 and returns the answer's queued shadow. */
    private suspend fun start(session: String, capture: ShadowCapturePayload?, grade: Int): Pair<ReviewLogEntity, AttemptTelemetry> {
        db.withTransaction {
            db.reviews().insertSession(StudySessionEntity(session, source, GRAMMAR_STACK, mode, false, now.toEpochMilli()))
            capture?.let { writer.write(SchedulingEventDraft(session, null, 1, it)) }
        }
        val post = Fsrs().review(SrsState(), Grade.entries.first { it.value == grade }, now)
        val shadow = QueuedShadow("g", capture, now.toEpochMilli(), zone, null, post, 0, false, "choose")
        val log = ReviewLogEntity(0, source, GRAMMAR_STACK, "e1", mode, grade, now.toEpochMilli(), sessionId = session)
        return log to AttemptTelemetry(2, QueueMeta(QueueOrigin.New, 1), shadow = shadow)
    }

    private suspend fun answer(evaluator: ShadowConceptEvaluator, log: ReviewLogEntity, attempt: AttemptTelemetry) =
        db.withTransaction {
            val outcome = evaluator.covered(log, attempt)
            val id = db.reviews().insertLog(log)
            writer.answeredWithShadow(log, id, attempt, outcome)
            outcome
        }

    private suspend fun rows(session: String) =
        db.schedulingEvents().pageAfter(Long.MIN_VALUE, Long.MIN_VALUE, 100).filter { it.sessionId == session }.sortedBy { it.seq }

    @Test
    fun emptyRegistryRecordsEveryCoveredAnswerUnverified() = runBlocking<Unit> {
        val empty = ConceptRegistry(RegistryFile(emptyList(), emptyList())) { error("no artifacts") }
        val capture = ShadowCaptures.build(empty, source, "g", "main", revision, fp, zone, ShadowCaptures.NOT_PROVEN)
        assertNull("an empty registry has no approval revision, so no capture", capture)
        val bundled = ShadowCaptures.build(ConceptRegistry.bundled, source, "g", "main", revision, fp, zone, ShadowCaptures.NOT_PROVEN)!!
        assertEquals("an unapproved source records the approval revision but no mapping version", 1, bundled.ar)
        assertNull(bundled.mv)
        val (log, attempt) = start("s", capture, 3)
        val outcome = answer(ShadowConceptEvaluator(db, empty), log, attempt)!!
        assertEquals("v", outcome.payload.decision.st)
        assertNull(outcome.payload.mv)
        val rows = rows("s")
        assertEquals(listOf("answered_attempt", "shadow_concept"), rows.map { it.kind })
        assertEquals(listOf(2, 3), rows.map { it.seq })
        assertEquals(rows[0].reviewLogId, rows[1].reviewLogId)
    }

    @Test
    fun approvedCaptureBindsTheMappingVersion() = runBlocking<Unit> {
        val registry = testRegistry()
        val capture = ShadowCaptures.build(registry, source, "g", "main", revision, fp, zone, ShadowCaptures.NOT_PROVEN)!!
        assertEquals("m1", capture.mv)
        val (log, attempt) = start("s", capture, 3)
        val outcome = answer(ShadowConceptEvaluator(db, registry), log, attempt)!!
        assertEquals("m1", outcome.payload.mv)
        assertEquals("c1", outcome.payload.decision.cid)
        assertNotEquals("v", outcome.payload.decision.st)
        val stored = Json.parseToJsonElement(rows("s").last().payloadJson) as JsonObject
        assertEquals("m1", stored["mv"]!!.jsonPrimitive.content)
        assertEquals(0, stored["pm"]!!.jsonPrimitive.content.toInt())
    }

    /** Emulator finding: an intentional default selection stores no accepted head, so the head-matched provenance branch is null. */
    @Test
    fun captureResolvesWithTheSelectedBranchWhenNoHeadWasAccepted() = runBlocking<Unit> {
        val registry = testRegistry()
        db.content().putMeta(SyncMetaEntity(source, "1", 0, 0, contentRevision = revision, fv = "f1", fpg = fp))
        suspend fun accept(branch: String) = db.sourceAcceptance().put(
            AcceptedSourceEntity(
                token = "t", sourceId = source, url = "https://github.com/$source", branch = branch, baseLanguage = "en",
                head = "", grammarParserEpoch = 0, counterParserEpoch = 0, sceneParserEpoch = 0, listeningParserEpoch = 0,
                acceptedAtMs = 1,
            ),
        )
        accept("main")
        assertNull("session_start provenance still requires a matching head", db.provenance(source).branch)
        val capture = db.shadowCapture(source, "g", registry, ZoneId.of(zone))!!
        assertEquals("m1", capture.mv)
        assertEquals("main", capture.br)
        accept("other")
        assertNull("an approval for main never binds another selected branch", db.shadowCapture(source, "g", registry)!!.mv)
    }

    @Test
    fun tamperedStoredCaptureIsNotTrusted() = runBlocking<Unit> {
        val registry = testRegistry()
        val capture = ShadowCaptures.build(registry, source, "g", "main", revision, fp, zone, ShadowCaptures.NOT_PROVEN)!!
        val (log, attempt) = start("s", capture.copy(fp = "c".repeat(64), mv = null), 3)
        val trusted = attempt.copy(shadow = QueuedShadow("g", capture, now.toEpochMilli(), zone, null, attempt.shadow!!.post, 0, false))
        val outcome = answer(ShadowConceptEvaluator(db, registry), log, trusted)!!
        assertNull(outcome.payload.mv)
        assertEquals("v", outcome.payload.decision.st)
    }

    @Test
    fun againAndPracticeOnlyAnswersWriteNoShadowRow() = runBlocking<Unit> {
        val (log, attempt) = start("s", null, 1)
        assertNull(answer(ShadowConceptEvaluator(db), log, attempt))
        val (log2, attempt2) = start("t", null, 3)
        assertNull(answer(ShadowConceptEvaluator(db), log2, attempt2.copy(canonical = false)))
        assertEquals(listOf("answered_attempt"), rows("s").map { it.kind })
        assertEquals(listOf("answered_attempt"), rows("t").map { it.kind })
    }

    @Test
    fun preStateMatchComparesEveryPersistedField() {
        val state = SrsState(CardPhase.Review, 3.5, 5.0, now.plusSeconds(86_400), now, 2, 0)
        val row = ReviewStateEntity(
            source, GRAMMAR_STACK, "e1", mode, "Review", 3.5, 5.0, state.due.toEpochMilli(), now.toEpochMilli(), 2, 0,
        )
        assertEquals(0, ShadowConceptEvaluator.pm(null, null))
        assertEquals(2, ShadowConceptEvaluator.pm(row, null))
        assertEquals(2, ShadowConceptEvaluator.pm(null, state))
        assertEquals(1, ShadowConceptEvaluator.pm(row, state))
        assertEquals(2, ShadowConceptEvaluator.pm(row.copy(stability = 3.5000001), state))
        assertEquals(2, ShadowConceptEvaluator.pm(row.copy(lapses = 1), state))
    }
}
