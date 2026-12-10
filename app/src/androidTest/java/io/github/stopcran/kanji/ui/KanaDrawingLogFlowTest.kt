package io.github.stopcran.kanji.ui

import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.content.StrokeData
import io.github.stopcran.kanji.core.kana.KANA_SOURCE_ID
import io.github.stopcran.kanji.core.kana.KanaCatalog
import io.github.stopcran.kanji.core.kana.KanaMode
import io.github.stopcran.kanji.core.kana.KanaScript
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.DrawingLog
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.SavedDrawing
import io.github.stopcran.kanji.data.Settings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.Locale
import java.util.zip.ZipInputStream

/** Disposable Room/preferences/files only; never seeds or answers the learner's real database. */
class KanaDrawingLogFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun voicedKanaChecksRespectOptInAndExportExactMarkReferences() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "kana-drawing-log-${UUID.randomUUID()}"
        val root = File(target.cacheDir, id).apply { mkdirs() }
        val english = target.createConfigurationContext(Configuration(target.resources.configuration).apply {
            setLocale(Locale.ENGLISH)
        })
        val context = object : ContextWrapper(english) {
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(id, mode)
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val settings = Settings(context).also { it.setWeekPlan("FFFFFFF"); it.setDailyNewCards(1) }
        val services = Services(db, settings, context)
        val models = ViewModelStore()
        val active = mutableStateOf<Pair<String, KanaStudyViewModel>?>(null)
        val json = Json { ignoreUnknownKeys = true }
        val assets = target.assets.open("kana-strokes.json").bufferedReader().use {
            json.decodeFromString<Map<String, StrokeData>>(it.readText())
        }
        try {
            rule.setContent {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalConfiguration provides context.resources.configuration,
                ) { MaterialTheme {
                    active.value?.let { (route, vm) ->
                        key(route) { KanaStudyScreen(route, {}, { _, _ -> }, { _, _ -> }, vm) }
                    }
                } }
            }
            fun start(script: KanaScript, kana: String): KanaStudyViewModel {
                val now = System.currentTimeMillis()
                runBlocking {
                    for (card in KanaCatalog.all(script)) db.reviews().putState(ReviewStateEntity(
                        KANA_SOURCE_ID, script.id, card.kana, KanaMode.Draw.name,
                        "Review", 10.0, 5.0, if (card.kana == kana) now - 86_400_000 else now + 86_400_000,
                        now - 2 * 86_400_000, 3, 0,
                    ))
                }
                val route = "kana:${script.id}:Draw:${UUID.randomUUID()}"
                val vm = KanaStudyViewModel(services)
                rule.runOnIdle {
                    models.put(route, vm)
                    active.value = route to vm
                }
                rule.waitUntil(30_000) { (vm.ui as? KanaStudyUi.DrawQuestion)?.card?.kana == kana }
                return vm
            }
            fun check(vm: KanaStudyViewModel) {
                rule.onNode(hasContentDescription("Drawing area for the", substring = true))
                    .performScrollTo().performTouchInput { swipeLeft() }
                rule.onNodeWithText("Check").performScrollTo().performClick()
                rule.waitUntil(30_000) { vm.ui is KanaStudyUi.DrawAnswer }
            }
            check(start(KanaScript.Hiragana, "が"))
            assertEquals(0, DrawingLog.count(context))
            settings.setSaveDrawings(true)
            for ((script, kana) in listOf(
                KanaScript.Hiragana to "が", KanaScript.Hiragana to "ぱ", KanaScript.Katakana to "ガ",
            )) {
                val vm = start(script, kana)
                check(vm)
                val answer = vm.ui as KanaStudyUi.DrawAnswer
                val saved = DrawingLog.dir(context).listFiles()!!.map { json.decodeFromString<SavedDrawing>(it.readText()) }
                    .single { it.kanji == kana }
                assertEquals(script.id, saved.kana?.script)
                assertEquals(false, saved.kana?.trace)
                assertEquals(assets.getValue(kana).strokes.size, saved.reference!!.size)
                val base = requireNotNull(KanaCatalog.voicedBase(answer.card))
                assertTrue(saved.reference.size > assets.getValue(base).strokes.size)
                assertEquals(answer.reference.map { stroke -> stroke.map { listOf(it.x, it.y) } }, saved.reference)
                assertEquals(answer.outcome.name, saved.outcome)
                assertEquals(answer.match.matchedStrokes, saved.matcher?.matchedStrokes)
                assertTrue(saved.strokes.flatten().isNotEmpty())
            }
            val empty = start(KanaScript.Hiragana, "が")
            rule.runOnIdle { empty.checkDrawing(emptyList(), empty.inkSize) }
            rule.waitUntil(10_000) { empty.ui is KanaStudyUi.DrawAnswer }
            assertEquals(3, DrawingLog.count(context))
            val output = ByteArrayOutputStream()
            assertEquals(3, DrawingLog.exportZip(context, output))
            var entries = 0
            ZipInputStream(output.toByteArray().inputStream()).use { zip ->
                while (zip.nextEntry != null) {
                    assertNotNull(json.decodeFromString<SavedDrawing>(zip.readBytes().decodeToString()).kana)
                    entries++
                }
            }
            assertEquals(3, entries)
            assertEquals(0, runBlocking { db.reviews().allLog().size })
        } finally {
            rule.runOnIdle { models.clear() }
            runBlocking {
                withTimeout(10_000) {
                    while (db.reviews().allSessions().any { it.endedAtMs == null }) delay(10)
                }
            }
            db.close()
            target.deleteSharedPreferences(id)
            root.deleteRecursively()
        }
    }
}
