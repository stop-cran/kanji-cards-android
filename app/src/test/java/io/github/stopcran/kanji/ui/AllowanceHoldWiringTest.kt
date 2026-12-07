package io.github.stopcran.kanji.ui

import android.app.Application
import androidx.room.Room
import androidx.room.withTransaction
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.CounterExpression
import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.counters.CounterMode
import io.github.stopcran.kanji.core.home.ModeState
import io.github.stopcran.kanji.core.srs.AllowanceHolds
import io.github.stopcran.kanji.core.srs.AllowanceSection
import io.github.stopcran.kanji.core.srs.CardPhase
import io.github.stopcran.kanji.core.srs.SectionActivity
import io.github.stopcran.kanji.core.srs.SrsState
import io.github.stopcran.kanji.core.srs.Stacks
import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.core.telemetry.SchedulingEventKind
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.COUNTER_STACK
import io.github.stopcran.kanji.data.CounterEntity
import io.github.stopcran.kanji.data.KanjiEntity
import io.github.stopcran.kanji.data.ReviewLogEntity
import io.github.stopcran.kanji.data.RoomSchedulingEventWriter
import io.github.stopcran.kanji.data.RoomStudySessionStore
import io.github.stopcran.kanji.data.SchedulingEventEntity
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.StudyStart
import io.github.stopcran.kanji.data.counterIndex
import io.github.stopcran.kanji.data.counterModeStates
import io.github.stopcran.kanji.data.heldAllowance
import io.github.stopcran.kanji.data.toEntity
import io.github.stopcran.kanji.data.unstartedDecision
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone

/** #163: the P2 hold reaches session starts, telemetry and read-only projections. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class AllowanceHoldWiringTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val databases = mutableListOf<AppDatabase>()
    private val sourceId = "stop-cran/learning-japanese"
    private val zone = ZoneOffset.UTC
    private val morning = LocalDateTime.of(2026, 12, 9, 9, 0).atZone(zone).toInstant()
    private val defaultZone = TimeZone.getDefault()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        context.getSharedPreferences("settings", 0).edit().clear().commit()
    }

    @After
    fun tearDown() {
        databases.forEach { it.close() }
        Dispatchers.resetMain()
        TimeZone.setDefault(defaultZone)
    }

    private fun services(): Services {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build().also(databases::add)
        val settings = Settings(context).also {
            it.setStack("jlpt-n5")
            it.setWeekPlan("FFFFFFF")
        }
        return Services(db, settings, context, RoomSchedulingEventWriter(db))
    }

    private fun card(k: String, title: String, pos: Int) =
        KanjiEntity(sourceId, k, title, 5, "jlpt-n5", 4, null, null, "ニチ", "ひ", "", "# $k", null, pos)

    private fun log(stack: String, item: String, mode: String, at: Instant) =
        ReviewLogEntity(0, sourceId, stack, item, mode, 3, at.toEpochMilli())

    /**
     * Counters: active (a session [startedDaysAgo] local dates ago), last introduced 5 days ago, nothing today, and one uncharged
     * Choose sentence left. Kanji: introduced yesterday, so Counters has the longer deficit.
     */
    private fun seedStaleCounters(services: Services, now: Instant, localZone: ZoneId, startedDaysAgo: Long = 1) = runBlocking {
        val db = services.db
        val item = CounterExpression(
            "day-duration-1", "Duration: one day.", "一日", listOf("一日", "1日"), "いちにち", listOf("いちにち"), "Not the first day of a month.",
        )
        val time = CounterFile(2, "days", "日", "にち", "Days", group = "time", article = "articles/counts.md", expressions = listOf(item))
        val other = time.copy(id = "age", group = "everyday", expressions = listOf(item.copy(id = "age-expression-1", cue = "Age.")))
        db.content().insertCounters(listOf(time, other).mapIndexed { i, file ->
            CounterEntity(sourceId, file.id, Json.encodeToString(CounterFile.serializer(), file), i)
        })
        db.reviews().putLog(log(COUNTER_STACK, "day-duration-1", CounterMode.Choose.mode.name, now.minus(Duration.ofDays(5))))
        db.reviews().putLog(log(Stacks.JLPT_STATE, "月", StudyMode.Quiz.name, now.minus(Duration.ofDays(1))))
        val today = now.atZone(localZone).toLocalDate()
        val started = today.minusDays(startedDaysAgo).atTime(0, 30).atZone(localZone).toInstant().toEpochMilli()
        RoomStudySessionStore(db, RoomSchedulingEventWriter(db))
            .start(StudyStart("counter-session", sourceId, COUNTER_STACK, CounterMode.Choose.mode.name, false, started))
    }

    private fun events(db: AppDatabase): List<SchedulingEventEntity> = runBlocking { db.schedulingEvents().pageAfter(-1, 0, 10_000) }
    private fun SchedulingEventEntity.payload(): JsonObject = Json.parseToJsonElement(payloadJson).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private fun waitUntil(condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < end) Thread.sleep(10)
        assertTrue("timed out", condition())
    }

    @Test
    fun projectionsHoldAStaleCounterSectionForKanjiUntilReleaseAndPersistNothing() = runBlocking<Unit> {
        val services = services()
        seedStaleCounters(services, morning, zone)
        val db = services.db
        val before = events(db).size to db.reviews().allSessions().size
        suspend fun held(section: AllowanceSection, at: Instant) = db.heldAllowance(services.settings, sourceId, section, at, zone, 10)

        val kanji = held(AllowanceSection.Kanji, morning)
        val hold = kanji.hold!!
        assertEquals(listOf(AllowanceSection.Counters), hold.protectedSections)
        assertEquals(1, hold.held)
        assertEquals(kanji.allowance.remaining - 1, kanji.available)
        // Words was never introduced (∞): no finite deficit is longer, so its start is not held.
        assertEquals(0, held(AllowanceSection.Words, morning).hold!!.held)
        // Reminders and Counter Home use the section's own share: Counters is not held for itself.
        val counters = held(AllowanceSection.Counters, morning)
        assertEquals(counters.allowance.remaining, counters.available)

        val release = LocalDateTime.of(2026, 12, 9, 18, 0).atZone(zone).toInstant()
        assertEquals(0, held(AllowanceSection.Kanji, release).hold!!.held)
        assertEquals(1, held(AllowanceSection.Kanji, release.minusSeconds(1)).hold!!.held)

        assertEquals(before, events(db).size to db.reviews().allSessions().size)
    }

    @Test
    fun activityWindowIsEightLocalDates() = runBlocking<Unit> {
        val active = services().also { seedStaleCounters(it, morning, zone, startedDaysAgo = 7) }
        assertEquals(1, active.db.heldAllowance(active.settings, sourceId, AllowanceSection.Kanji, morning, zone, 10).hold!!.held)
        val inactive = services().also { seedStaleCounters(it, morning, zone, startedDaysAgo = 8) }
        assertEquals(0, inactive.db.heldAllowance(inactive.settings, sourceId, AllowanceSection.Kanji, morning, zone, 10).hold!!.held)
    }

    @Test
    fun unstartedStartRecordsItsDecisionWithoutASession() = runBlocking<Unit> {
        val services = services()
        seedStaleCounters(services, morning, zone)
        val db = services.db
        val capture = db.heldAllowance(services.settings, sourceId, AllowanceSection.Kanji, morning, zone, 10)
        db.withTransaction { services.schedulingEvents.unstartedDecision(sourceId, capture, morning.toEpochMilli()) }
        val row = events(db).single { it.kind == SchedulingEventKind.ALLOWANCE_DECISION }
        assertNull(row.sessionId)
        assertEquals("kanji", row.payload().text("sec"))
        assertEquals("1", row.payload().text("hld"))
        assertEquals("alloc-p2-v1", row.payload().text("pol"))
    }

    @Test
    fun counterHomeAppliesTheFloorPerModeRow() = runBlocking<Unit> {
        val services = services()
        seedStaleCounters(services, morning, zone)
        val db = services.db
        // Counters held for an active, stale Grammar section: remaining 1, held 1, available 0.
        val today = LocalDate.of(2026, 12, 9)
        val activity = mapOf(
            AllowanceSection.Grammar to SectionActivity(0, today.minusDays(6), today.minusDays(1)),
            AllowanceSection.Counters to SectionActivity(0, today.minusDays(1), today.minusDays(1)),
        )
        val hold = AllowanceHolds.evaluate(
            AllowanceSection.Counters, 10, 1, today.atTime(9, 0), activity, mapOf(AllowanceSection.Grammar to 5),
        )
        assertEquals(0, hold.available)
        val index = db.counterIndex(sourceId)
        val unheld = db.counterModeStates(sourceId, index, 0, morning)
        val floored = db.counterModeStates(sourceId, index, 1, morning, hold)
        assertFalse(unheld.getValue(CounterMode.Expression) is ModeState.Start)
        assertEquals(ModeState.Start(0, 1), floored.getValue(CounterMode.Expression))
    }

    /** Sets the default zone so that the real clock reads 09:xx local, before the release hour. */
    private fun useMorningZone(): ZoneId {
        val hour = Instant.now().atZone(ZoneOffset.UTC).hour
        val offset = ((9 - hour + 36) % 24) - 12
        val zone = ZoneOffset.ofHours(offset)
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
        return zone
    }

    private fun startKanji(services: Services, extra: Boolean = false): QuizViewModel {
        val vm = QuizViewModel(services)
        vm.ensureStarted(extra)
        waitUntil { vm.ui !is QuizUi.Loading }
        runBlocking { services.db.withTransaction {} }
        return vm
    }

    private fun seedKanji(services: Services, due: Boolean) = runBlocking {
        val db = services.db
        db.content().insertKanji(listOf(card("日", "sun", 0), card("月", "moon", 1), card("火", "fire", 2), card("水", "water", 3)))
        if (due) {
            val now = Instant.now()
            val state = SrsState(CardPhase.Review, 3.0, 5.0, now.minus(Duration.ofDays(1)), now.minus(Duration.ofDays(4)), 2, 0)
            db.reviews().putState(state.toEntity(sourceId, Stacks.JLPT_STATE, "日", StudyMode.Quiz))
        }
    }

    @Test
    fun heldKanjiStartWritesItsDecisionInTheSessionStartAndServesDueReviews() {
        val localZone = useMorningZone()
        val services = services()
        seedKanji(services, due = true)
        seedStaleCounters(services, Instant.now(), localZone)
        services.settings.setDailyNewCards(1)
        val vm = startKanji(services)
        assertEquals(listOf(AllowanceSection.Counters), vm.heldNotice?.sections)
        assertFalse(vm.ui is QuizUi.Empty)
        val rows = events(services.db)
        val start = rows.single { it.kind == SchedulingEventKind.SESSION_START && it.sessionId != "counter-session" }
        val decision = rows.single { it.kind == SchedulingEventKind.ALLOWANCE_DECISION }
        assertEquals(start.sessionId, decision.sessionId)
        assertEquals("1", decision.payload().text("hld"))
        assertEquals("0", decision.payload().text("av"))
        // A due review keeps the queue non-empty, so the floor does not add a new card.
        assertEquals("false", decision.payload().text("fl"))
    }

    @Test
    fun heldStartWithOnlyNewCardsGetsTheOneItemFloor() {
        val localZone = useMorningZone()
        val services = services()
        seedKanji(services, due = false)
        seedStaleCounters(services, Instant.now(), localZone)
        services.settings.setDailyNewCards(1)
        val vm = startKanji(services)
        assertTrue(vm.ui is QuizUi.Study || vm.ui is QuizUi.Question)
        val decision = events(services.db).single { it.kind == SchedulingEventKind.ALLOWANCE_DECISION }
        assertEquals("true", decision.payload().text("fl"))
        assertNotNull(decision.sessionId)
    }

    @Test
    fun extraPracticeIsNeverHeldAndRecordsNoDecision() {
        val localZone = useMorningZone()
        val services = services()
        seedKanji(services, due = false)
        seedStaleCounters(services, Instant.now(), localZone)
        services.settings.setDailyNewCards(1)
        val vm = startKanji(services, extra = true)
        assertNull(vm.heldNotice)
        assertFalse(events(services.db).any { it.kind == SchedulingEventKind.ALLOWANCE_DECISION })
    }
}
