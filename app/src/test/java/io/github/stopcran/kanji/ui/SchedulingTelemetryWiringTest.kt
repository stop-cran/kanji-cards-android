package io.github.stopcran.kanji.ui

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.CounterExpression
import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.counters.CounterMode
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.srs.Stacks
import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.core.telemetry.SchedulingEventDraft
import io.github.stopcran.kanji.core.telemetry.SchedulingEventKind
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.CounterEntity
import io.github.stopcran.kanji.data.KanjiEntity
import io.github.stopcran.kanji.data.NoOpSchedulingEventWriter
import io.github.stopcran.kanji.data.RoomSchedulingEventWriter
import io.github.stopcran.kanji.data.RoomStudySessionStore
import io.github.stopcran.kanji.data.SchedulingEventEntity
import io.github.stopcran.kanji.data.SchedulingEventWriter
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.StudyStart
import io.github.stopcran.kanji.data.toEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Duration
import java.time.Instant

/** #165: telemetry rows are written with their subjects and never change what is queued, graded or stored. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SchedulingTelemetryWiringTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val databases = mutableListOf<AppDatabase>()
    private val sourceId = "stop-cran/learning-japanese"
    private val seededAt = Instant.now()
    private val originalZone = java.util.TimeZone.getDefault()

    @Before
    fun setUp() {
        // P2 releases held items at 18:00 local (#163): pin a zone where it is 10:00 now, so results do not depend on the run's hour.
        val utcHour = seededAt.atZone(java.time.ZoneOffset.UTC).hour
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(java.time.ZoneOffset.ofHours(Math.floorMod(10 - utcHour + 12, 24) - 12)))
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context.getSharedPreferences("settings", 0).edit().clear().commit()
    }

    @After
    fun tearDown() {
        databases.forEach { it.close() }
        Dispatchers.resetMain()
        java.util.TimeZone.setDefault(originalZone)
    }

    private fun services(real: Boolean): Services {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build().also(databases::add)
        val settings = Settings(context).also { it.setStack("jlpt-n5") }
        return Services(db, settings, context, if (real) RoomSchedulingEventWriter(db) else NoOpSchedulingEventWriter)
    }

    private fun card(k: String, title: String, pos: Int) =
        KanjiEntity(sourceId, k, title, 5, "jlpt-n5", 4, null, null, "ニチ", "ひ", "", "# $k", null, pos)

    private fun seedKanji(services: Services) = runBlocking {
        val db = services.db
        db.content().insertKanji(listOf(card("日", "sun", 0), card("月", "moon", 1), card("火", "fire", 2), card("水", "water", 3)))
        // One reviewed card is overdue so the session holds both due and new items.
        val due = SrsState(CardPhase.Review, 3.0, 5.0, seededAt.minus(Duration.ofDays(1)), seededAt.minus(Duration.ofDays(4)), 2, 0)
        db.reviews().putState(due.toEntity(sourceId, Stacks.JLPT_STATE, "日", StudyMode.Quiz))
    }

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", condition())
    }

    private fun awaitEnded(db: AppDatabase) {
        waitUntil { runBlocking { db.reviews().allSessions().singleOrNull()?.endedAtMs != null } }
        runBlocking { db.withTransaction {} }
    }

    private fun events(db: AppDatabase): List<SchedulingEventEntity> = runBlocking { db.schedulingEvents().pageAfter(-1, 0, 10_000) }

    private fun SchedulingEventEntity.payload(): JsonObject = Json.parseToJsonElement(payloadJson).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    /** Answers every kanji question correctly; returns the done screen, the stored outcome and the items asked. */
    private fun runKanji(services: Services): Triple<QuizUi, List<Any>, List<String>> {
        seedKanji(services)
        val vm = QuizViewModel(services)
        vm.ensureStarted(false)
        val asked = mutableListOf<String>()
        waitUntil { vm.ui !is QuizUi.Loading }
        repeat(40) {
            when (val ui = vm.ui) {
                is QuizUi.Study -> vm.startQuestion()
                is QuizUi.Question -> {
                    asked += ui.card.kanji
                    vm.pick(ui.card.kanji)
                    vm.next()
                }
                else -> Unit
            }
        }
        assertTrue(vm.ui is QuizUi.Done)
        awaitEnded(services.db)
        return Triple(vm.ui, outcome(services.db), asked.sorted())
    }

    private fun outcome(db: AppDatabase): List<Any> = runBlocking {
        val states = db.reviews().allStates().map {
            listOf(it.kanji, it.mode, it.phase, it.reps, it.lapses, "%.3f".format(it.stability), "%.3f".format(it.difficulty),
                // Actual FSRS interval: the c7d0 shadow must never move a due date (docs/C2-POLICIES.md §1).
                it.dueMs - (it.lastReviewMs ?: it.dueMs))
        }
        val logs = db.reviews().allLog().map { listOf(it.kanji, it.mode, it.stack, it.grade, it.reading) }
        listOf(states.sortedBy { it.toString() }, logs.sortedBy { it.toString() })
    }

    @Test
    fun kanjiQuizOutcomeIsIdenticalWithAndWithoutTelemetryAndRowsJoinTheirLogs() {
        val plain = services(real = false)
        val (plainUi, plainOutcome, plainAsked) = runKanji(plain)
        assertTrue(events(plain.db).isEmpty())
        val logged = services(real = true)
        val (loggedUi, loggedOutcome, loggedAsked) = runKanji(logged)
        assertEquals(plainUi, loggedUi)
        assertEquals(plainOutcome, loggedOutcome)
        assertEquals(plainAsked, loggedAsked)

        val session = runBlocking { logged.db.reviews().allSessions().single() }
        val rows = events(logged.db)
        val start = rows.single { it.kind == SchedulingEventKind.SESSION_START }
        assertEquals(session.id, start.sessionId)
        assertEquals(0, start.seq)
        assertEquals("ordinary", start.payload().text("rt"))
        assertEquals(sourceId, start.payload().text("src"))
        val answers = rows.filter { it.kind == SchedulingEventKind.ANSWERED_ATTEMPT }
        assertTrue(answers.all { it.sessionId == session.id })
        assertEquals(rows.size, rows.map { it.seq }.toSet().size)
        val logs = runBlocking { logged.db.reviews().allLog() }.associateBy { it.id }
        val canonical = answers.filter { it.payload().text("can") == "true" }
        assertEquals(logs.size, canonical.size)
        for (row in canonical) {
            val log = logs.getValue(requireNotNull(row.reviewLogId))
            assertEquals(log.kanji, row.payload().text("it"))
            assertEquals(log.grade.toString(), row.payload().text("g"))
            val expected = if (log.kanji == "日") "due" else "new"
            assertEquals(log.kanji, expected, row.payload().text("og"))
            assertEquals(expected == "new", row.payload().text("chg").toBoolean())
        }
        answers.filter { it.payload().text("can") == "false" }.forEach { assertNull(it.reviewLogId) }
    }

    private fun seedCounters(services: Services) = runBlocking {
        val item = CounterExpression(
            "day-duration-1", "Duration: one day.", "一日", listOf("一日", "1日"), "いちにち", listOf("いちにち"), "Not the first day of a month.",
        )
        val time = CounterFile(2, "days", "日", "にち", "Days", group = "time", article = "articles/counts.md", expressions = listOf(item))
        val other = time.copy(id = "age", group = "everyday", expressions = listOf(item.copy(id = "age-expression-1", cue = "Age.")))
        services.db.content().insertCounters(listOf(time, other).mapIndexed { i, file ->
            CounterEntity(services.settings.source.value.id, file.id, Json.encodeToString(CounterFile.serializer(), file), i)
        })
    }

    private fun runCounters(services: Services): Triple<CounterUi, List<Any>, List<String>> {
        services.settings.setWeekPlan("FFFFFFF")
        seedCounters(services)
        val vm = CounterQuizViewModel(services.counters, services.sessionStore)
        vm.ensureStarted(CounterMode.Expression, false)
        val asked = mutableListOf<String>()
        waitUntil { vm.ui !is CounterUi.Loading }
        repeat(20) {
            val ui = vm.ui
            if (ui is CounterUi.ExpressionQuestion) {
                asked += ui.item.id
                vm.onDraft(ui.item.written)
                vm.submit()
                vm.next()
            }
        }
        assertTrue(vm.ui is CounterUi.Done)
        awaitEnded(services.db)
        return Triple(vm.ui, outcome(services.db), asked.sorted())
    }

    @Test
    fun counterOutcomeIsIdenticalWithAndWithoutTelemetry() {
        val plain = runCounters(services(real = false))
        val loggedServices = services(real = true)
        val logged = runCounters(loggedServices)
        assertEquals(plain, logged)
        val rows = events(loggedServices.db)
        val start = rows.single { it.kind == SchedulingEventKind.SESSION_START }
        assertEquals("ordinary", start.payload().text("rt"))
        assertTrue("allowance snapshot", start.payload().containsKey("al"))
        val logs = runBlocking { loggedServices.db.reviews().allLog() }
        assertEquals(logs.map { it.id }.toSet(), rows.filter { it.kind == SchedulingEventKind.ANSWERED_ATTEMPT }.map { it.reviewLogId }.toSet())
        // The approved registry (ar = 1) yields a capture, but the seeded content has no approved fingerprint: no mapping version, so `v`.
        val capture = rows.single { it.kind == SchedulingEventKind.SHADOW_CAPTURE }.payload()
        assertEquals("1", capture.text("ar"))
        assertTrue(capture["mv"] == null || capture["mv"] is kotlinx.serialization.json.JsonNull)
        val shadow = rows.filter { it.kind == SchedulingEventKind.SHADOW_CONCEPT }
        assertEquals(logs.filter { it.grade >= 2 }.map { it.id }.toSet(), shadow.map { it.reviewLogId }.toSet())
        assertTrue(shadow.all { it.payload().text("st") == "v" })
    }

    @Test
    fun counterSessionRecordsTheCrossModePolicyAndItsDeferral() {
        val services = services(real = true)
        services.settings.setWeekPlan("FFFFFFF")
        seedCounters(services)
        val source = services.settings.source.value.id
        val now = Instant.now()
        runBlocking {
            for (id in listOf("day-duration-1", "age-expression-1")) {
                val due = SrsState(CardPhase.Review, 10.0, 5.0, now.minus(Duration.ofHours(1)), now.minus(Duration.ofDays(10)), 3, 0)
                services.db.reviews().putState(due.toEntity(source, "counters", id, CounterMode.Expression.mode))
            }
            services.db.reviews().putLog(io.github.stopcran.kanji.data.ReviewLogEntity(sourceId = source, stack = "counters",
                kanji = "day-duration-1", mode = CounterMode.Reading.mode.name, grade = 3, atMs = now.minus(Duration.ofHours(30)).toEpochMilli()))
        }
        val vm = CounterQuizViewModel(services.counters, services.sessionStore)
        vm.ensureStarted(CounterMode.Expression, false)
        waitUntil { vm.ui !is CounterUi.Loading }
        val asked = (vm.ui as CounterUi.ExpressionQuestion).item.id
        assertEquals("age-expression-1", asked)

        val rows = events(services.db).sortedBy { it.seq }
        val start = rows.single { it.kind == SchedulingEventKind.SESSION_START }
        assertEquals("counter-xmode-v1", start.payload().getValue("pol").jsonObject.text("cx"))
        val decisions = rows.filter { it.kind == SchedulingEventKind.QUEUE_DECISION }
        val allowance = rows.single { it.kind == SchedulingEventKind.ALLOWANCE_DECISION }
        assertEquals("none", allowance.payload().text("rsn"))
        assertEquals(listOf(allowance.seq + 1, allowance.seq + 2), decisions.map { it.seq })
        val candidate = decisions.first().payload()
        assertEquals("c", candidate.text("t"))
        assertEquals("day-duration-1", candidate.text("it"))
        assertEquals("deferred", candidate.text("act"))
        assertEquals(CounterMode.Reading.mode.name, candidate.text("om"))
        val summary = decisions.last().payload()
        assertEquals("s", summary.text("t"))
        assertEquals("1", summary.text("q"))
    }

    @Test
    fun sessionStartFailureRollsBackTheSessionRow() = runBlocking<Unit> {
        val db = services(real = false).db
        val failing = object : SchedulingEventWriter {
            override suspend fun write(event: SchedulingEventDraft): Long? = error("telemetry failed")
        }
        val store = RoomStudySessionStore(db, failing)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.start(StudyStart("s1", sourceId, Stacks.JLPT_STATE, StudyMode.Quiz.name, false, 1L)) }
        }
        assertTrue(db.reviews().allSessions().isEmpty())
    }

    @Test
    fun answersAfterProcessRecreationContinueTheStoredSequence() = runBlocking<Unit> {
        val db = services(real = true).db
        val writer = RoomSchedulingEventWriter(db)
        val store = RoomStudySessionStore(db, writer)
        store.start(StudyStart("s1", sourceId, Stacks.JLPT_STATE, StudyMode.Quiz.name, false, System.currentTimeMillis()))
        val attempt = io.github.stopcran.kanji.core.telemetry.AttemptTelemetry(
            1, io.github.stopcran.kanji.core.telemetry.QueueMeta.unplanned(false),
        )
        val log = io.github.stopcran.kanji.data.ReviewLogEntity(
            0, sourceId, Stacks.JLPT_STATE, "日", StudyMode.Quiz.name, 3, System.currentTimeMillis(), sessionId = "s1",
        )
        // A recreated ViewModel restarts its counter at 1; the writer still places each row after the stored ones.
        repeat(2) { store.attempt(io.github.stopcran.kanji.data.StudyAttempt(log, attempt)) }
        assertEquals(listOf(0, 1, 2), events(db).map { it.seq }.sorted())
    }
}
