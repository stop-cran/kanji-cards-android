package io.github.stopcran.kanji.ui

import android.app.Application
import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.Room
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.core.content.CounterExpression
import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.counters.CounterGroup
import io.github.stopcran.kanji.core.counters.CounterMode
import io.github.stopcran.kanji.core.counters.CounterRoutes
import io.github.stopcran.kanji.core.counters.CounterScope
import io.github.stopcran.kanji.core.home.ModeState
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.CounterEntity
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.ReviewLogEntity
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.COUNTER_STACK
import io.github.stopcran.kanji.data.counterWaitingCount
import io.github.stopcran.kanji.data.newAllowance
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.time.Instant
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CounterHomeTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun durableEvidenceRequiresTwoSuccessfulSameKeyReviewsSeparatedByTwentyFourHours() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val now = Instant.parse("2026-11-15T12:00:00Z").toEpochMilli()
        try {
            fun log(source: String, item: String, mode: String, reading: String, grade: Int, at: Long) =
                ReviewLogEntity(sourceId = source, stack = COUNTER_STACK, kanji = item, mode = mode,
                    reading = reading, grade = grade, atMs = at)
            val day = 86_400_000L
            listOf(
                log("a", "yes", "mode", "", 3, now - day),
                log("a", "yes", "mode", "", 2, now),
                log("a", "short", "mode", "", 3, now - day + 1),
                log("a", "short", "mode", "", 3, now),
                log("a", "failure", "mode", "", 1, now - day),
                log("a", "failure", "mode", "", 3, now),
                log("a", "reading", "mode", "a", 3, now - day),
                log("a", "reading", "mode", "b", 3, now),
                log("a", "future", "mode", "", 3, now - day),
                log("a", "future", "mode", "", 3, now + 1),
                log("b", "foreign", "mode", "", 3, now - day),
                log("b", "foreign", "mode", "", 3, now),
            ).forEach { db.reviews().putLog(it) }
            assertEquals(listOf("yes"), db.reviews().durableReviewKeys("a", now).map { it.kanji })
        } finally {
            db.close()
        }
    }

    @Test
    fun advancementNeedsSeparateDayEvidenceAndStartOrLaterPreservesReviews() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val settings = Settings(context)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val services = Services(db, settings, context)
        val source = settings.source.value.id
        val now = Instant.now()
        val visible = mutableStateOf(true)
        try {
            runBlocking {
                val files = (0..10).map { i ->
                    val id = "recommend-$i"
                    CounterFile(2, id, "日", "にち", "Days", level = if (i == 10) 4 else 5,
                        expressions = listOf(CounterExpression("$id-expression", "One day.", "一日",
                            listOf("一日"), "いちにち", listOf("いちにち"), "A duration.")))
                }
                db.content().insertCounters(files.mapIndexed { i, file ->
                    CounterEntity(source, file.id, Json.encodeToString(CounterFile.serializer(), file), i)
                })
                for (i in 0 until 10) for (mode in listOf(CounterMode.Expression, CounterMode.Reading)) {
                    val id = "recommend-$i-expression"
                    db.reviews().putState(ReviewStateEntity(source, COUNTER_STACK, id, mode.mode.name,
                        "Review", 30.0, 5.0, now.plusSeconds(86400).toEpochMilli(), now.toEpochMilli(), 3, 0))
                    db.reviews().putLog(ReviewLogEntity(sourceId = source, stack = COUNTER_STACK, kanji = id,
                        mode = mode.mode.name, grade = 3, atMs = now.minusSeconds(3600).toEpochMilli()))
                }
            }
            rule.setContent { MaterialTheme { if (visible.value) CountersPage(services, {}, { _, _, _, _ -> }, {}) } }
            awaitCount(10)
            rule.onNodeWithText("Start N4").assertDoesNotExist()
            runBlocking {
                for (i in 0 until 10) for (mode in listOf(CounterMode.Expression, CounterMode.Reading)) {
                    db.reviews().putLog(ReviewLogEntity(sourceId = source, stack = COUNTER_STACK,
                        kanji = "recommend-$i-expression", mode = mode.mode.name, grade = 3,
                        atMs = now.minusSeconds(2 * 86400).toEpochMilli()))
                }
            }
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Start N4").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Start N4").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Not yet").performScrollTo().performClick()
            rule.onNodeWithText("Start N4").assertDoesNotExist()
            assertEquals(CounterScope.N5, settings.counterScopeFor(source))
            val saved = settings.advancementDismissals.value.keys.single()
            rule.runOnIdle { settings.dismissAdvancement(saved, now.minusSeconds(8 * 86400).toEpochMilli()) }
            rule.waitUntil(10_000) { rule.onAllNodesWithText("Start N4").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Start N4").performScrollTo().performClick()
            assertEquals(CounterScope.N4, settings.counterScopeFor(source))
            assertEquals(20, runBlocking { db.reviews().allStates().size })
            assertEquals(40, runBlocking { db.reviews().allLog().size })
        } finally {
            rule.runOnIdle { visible.value = false }
            rule.waitForIdle()
            db.close()
        }
    }

    @Test
    fun summaryShowsEligibleNewOpportunitiesCappedByTheSharedAllowance() {
        val home = mutableStateOf(CounterHome(10, emptyMap()))
        rule.setContent { MaterialTheme { Text(home.value.summary()) } }
        val cases = listOf(
            CounterHome(10, mapOf(
                CounterMode.Choose to ModeState.Start(2, 1),
                CounterMode.Type to ModeState.Locked("Not ready"),
            ), 10) to "2 due, 1 new",
            CounterHome(10, mapOf(
                CounterMode.Expression to ModeState.Start(6, 4),
                CounterMode.Reading to ModeState.Start(2, 6),
            ), 5) to "8 due, 5 new",
            CounterHome(10, mapOf(CounterMode.Choose to ModeState.Start(7, 0)), 10) to "7 due, 0 new",
            CounterHome(10, mapOf(CounterMode.Choose to ModeState.Start(7, 0)), 0) to "7 due, 0 new",
        )
        for ((snapshot, expected) in cases) {
            rule.runOnIdle { home.value = snapshot }
            rule.onNodeWithText(expected).assertIsDisplayed()
        }
    }

    @Test
    fun unusedAllowanceDoesNotTurnUnavailableOrFinishedModesIntoNewWork() {
        val modes = mapOf(CounterMode.Expression to ModeState.PracticeMore)
        assertEquals("All caught up", CounterHome(10, modes, 10).summary())
        assertEquals("Nothing to study yet",
            CounterHome(10, mapOf(CounterMode.Type to ModeState.Locked("Not ready")), 10).summary())
        assertEquals("No cards yet", CounterHome(0, modes, 10).summary())
        assertEquals("Loading…", CounterHome(null, modes, 10).summary())
    }

    @Test
    fun preferenceOnlyRefreshKeepsGroupAllowanceAndCapturedN3Route() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val settings = Settings(context).apply { setDailyNewCards(2); setWeekPlan("FFFFFFF") }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val services = Services(db, settings, context)
        val source = settings.source.value.id
        var route: String? = null
        val visible = mutableStateOf(true)
        val restoration = StateRestorationTester(rule)
        try {
            insertCounters(db, source)
            val now = Instant.now()
            val allowance = runBlocking { db.newAllowance(settings, source, now) }
            restoration.setContent {
                MaterialTheme {
                    if (visible.value) {
                        CountersPage(services, {}, { mode, extra, group, scope ->
                            route = CounterRoutes.create(mode, group, scope, extra)
                        }, {})
                    }
                }
            }
            awaitCount(2)
            rule.onNodeWithText("N5").assertIsSelected()
            rule.onNodeWithText("Includes easier levels.").assertDoesNotExist()
            rule.onNodeWithText(CounterGroup.Time.label).performScrollTo().performClick()
            awaitCount(1)
            for ((scope, count) in listOf(CounterScope.N4 to 2, CounterScope.N3 to 3, CounterScope.All to 5)) {
                rule.runOnIdle { settings.setCounterScope(source, scope) }
                awaitCount(count)
                rule.onNodeWithText(CounterGroup.Time.label).assertIsSelected()
            }
            rule.onNodeWithText("N3").performScrollTo().performClick()
            awaitCount(3)
            rule.onNodeWithText("Includes easier levels.").assertExists()
            restoration.emulateSavedInstanceStateRestore()
            awaitCount(3)
            rule.onNodeWithText("N3").assertIsSelected()
            rule.onNodeWithText(CounterGroup.Time.label).assertIsSelected()
            rule.onNode(hasText("Start") and hasAnyAncestor(hasText(CounterMode.Expression.label)))
                .performScrollTo().performClick()
            val captured = requireNotNull(route)
            assertEquals(CounterScope.N3, CounterScope.fromRoute(captured))
            assertEquals(CounterGroup.Time, CounterGroup.fromRoute(captured))
            rule.runOnIdle { settings.setCounterScope(source, CounterScope.N5) }
            awaitCount(1)
            assertEquals(CounterScope.N3, CounterScope.fromRoute(CounterRoutes.extra(captured)))
            runBlocking {
                assertEquals(allowance, db.newAllowance(settings, source, now))
                assertTrue(db.reviews().allStates().isEmpty())
                assertTrue(db.reviews().allLog().isEmpty())
            }
        } finally {
            rule.runOnIdle { visible.value = false }
            rule.waitForIdle()
            db.close()
        }
    }

    @Test
    fun articleReferenceFollowsUiLocaleWithoutChangingSourceOrContent() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val settings = Settings(context)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val services = Services(db, settings, context)
        val source = settings.source.value
        fun localized(language: String) =
            context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocales(LocaleList(Locale.forLanguageTag(language)))
            })
        val uiContext = mutableStateOf(localized("en"))
        val visible = mutableStateOf(true)
        try {
            val file = CounterFile(2, "native", "つ", "つ", "Native counters",
                article = "articles/numbers-and-counters.md",
                expressions = listOf(CounterExpression("ten", "Ten objects.", "十",
                    listOf("十", "10"), "とお", listOf("とお"), "No final つ.")))
            runBlocking {
                db.content().insertCounters(listOf(CounterEntity(source.id, file.id,
                    Json.encodeToString(CounterFile.serializer(), file), 0)))
            }
            rule.setContent {
                CompositionLocalProvider(
                    LocalContext provides uiContext.value,
                    LocalConfiguration provides uiContext.value.resources.configuration,
                ) {
                    MaterialTheme {
                        if (visible.value) rememberCounterHome(services).articles.values.forEach { Text(it) }
                    }
                }
            }
            for ((language, expected) in listOf(
                "en" to "Counting expressions: reference",
                "ru" to "Счётные выражения: справка",
                "en" to "Counting expressions: reference",
            )) {
                rule.runOnIdle { uiContext.value = localized(language) }
                rule.waitUntil(10_000) {
                    rule.onAllNodesWithText(expected).fetchSemanticsNodes().size == 1
                }
                assertEquals(source, settings.source.value)
            }
        } finally {
            rule.runOnIdle { visible.value = false }
            rule.waitForIdle()
            db.close()
        }
    }

    @Test
    fun spacingNoteAppearsOnlyWhenTheOrdinaryBuildLeavesOutADueReview() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val settings = Settings(context)
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val services = Services(db, settings, context)
        val source = settings.source.value.id
        val now = Instant.now()
        fun localized(language: String) =
            context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocales(LocaleList(Locale.forLanguageTag(language)))
            })
        val uiContext = mutableStateOf(localized("en"))
        val visible = mutableStateOf(true)
        val en = localized("en").getString(R.string.counter_spacing_note)
        val ru = localized("ru").getString(R.string.counter_spacing_note)
        val expression = localized("en").getString(R.string.counter_mode_expression)
        val reading = localized("en").getString(R.string.counter_mode_reading)
        val dueRow = localized("en").getString(R.string.study_due_new, 2, 0)
        // Reading answers 30 h ago: inside the 48 h horizon, but before today, so they spend no allowance.
        fun readingAnswer(id: String) = ReviewLogEntity(sourceId = source, stack = COUNTER_STACK, kanji = id,
            mode = CounterMode.Reading.mode.name, grade = 3, atMs = now.minusSeconds(30 * 3600).toEpochMilli())
        try {
            runBlocking {
                val file = CounterFile(2, "days", "日", "にち", "Days", expressions = listOf("one", "two").map {
                    CounterExpression("day-$it", "One day.", "一日", listOf("一日"), "いちにち", listOf("いちにち"), "A duration.")
                })
                db.content().insertCounters(listOf(CounterEntity(source, file.id, Json.encodeToString(CounterFile.serializer(), file), 0)))
                // Both due an hour ago after a ten-day interval: urgency well below 0.5 and far from the two-day cap.
                for (id in listOf("day-one", "day-two")) {
                    db.reviews().putState(ReviewStateEntity(source, COUNTER_STACK, id, CounterMode.Expression.mode.name, "Review", 10.0,
                        5.0, now.minusSeconds(3600).toEpochMilli(), now.minusSeconds(3600 + 10 * 86400).toEpochMilli(), 3, 0))
                }
            }
            val waiting = runBlocking { db.counterWaitingCount(settings, source, now, 5) }
            rule.setContent {
                CompositionLocalProvider(
                    LocalContext provides uiContext.value,
                    LocalConfiguration provides uiContext.value.resources.configuration,
                ) {
                    MaterialTheme { if (visible.value) CountersPage(services, {}, { _, _, _, _ -> }, {}) }
                }
            }
            awaitCount(2)
            rule.onNode(hasText(expression) and hasText(dueRow)).assertExists()
            rule.onNodeWithText(en, substring = true).assertDoesNotExist()

            runBlocking { db.reviews().putLog(readingAnswer("day-one")) }
            rule.waitUntil(10_000) { rule.onAllNodes(hasText(expression) and hasText(en)).fetchSemanticsNodes().size == 1 }
            // Counts stay FSRS counts: Home still says two due, and reminders count the same opportunities.
            rule.onNode(hasText(expression) and hasText(dueRow) and hasText(en)).assertExists()
            rule.onNode(hasText(reading) and hasText(en)).assertDoesNotExist()
            assertEquals(waiting, runBlocking { db.counterWaitingCount(settings, source, now, 5) })

            rule.runOnIdle { uiContext.value = localized("ru") }
            rule.waitUntil(10_000) { rule.onAllNodesWithText(ru).fetchSemanticsNodes().size == 1 }
            rule.runOnIdle { uiContext.value = localized("en") }
            rule.waitUntil(10_000) { rule.onAllNodesWithText(en).fetchSemanticsNodes().size == 1 }

            // Both sentences held and nothing else to study: work conservation serves them, so no note.
            runBlocking { db.reviews().putLog(readingAnswer("day-two")) }
            rule.waitUntil(10_000) { rule.onAllNodesWithText(en).fetchSemanticsNodes().isEmpty() }
            rule.onNode(hasText(expression) and hasText(dueRow)).assertExists()
            runBlocking { assertEquals(2, db.reviews().allStates().size) }
        } finally {
            rule.runOnIdle { visible.value = false }
            rule.waitForIdle()
            db.close()
        }
    }

    private fun insertCounters(db: AppDatabase, source: String) = runBlocking {
        val files = (1..5).flatMap { level ->
            listOf("time", "everyday").map { group ->
                val id = "level-$level-$group"
                CounterFile(2, id, "日", "にち", "Days", level = level, group = group,
                    expressions = listOf(CounterExpression("$id-expression", "One day.", "一日",
                        listOf("一日"), "いちにち", listOf("いちにち"), "A duration.")))
            }
        }
        db.content().insertCounters(files.mapIndexed { i, file ->
            CounterEntity(source, file.id, Json.encodeToString(CounterFile.serializer(), file), i)
        })
    }

    private fun awaitCount(count: Int) {
        val label = RuntimeEnvironment.getApplication().resources.getQuantityString(R.plurals.counter_prompts, count, count)
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText(label).fetchSemanticsNodes().size == 1
        }
    }
}
