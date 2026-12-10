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
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import io.github.stopcran.kanji.R
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.kana.KanaMode
import io.github.stopcran.kanji.core.kana.KanaScript
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.Settings
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test

class KanaPromptFlowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun englishHiraganaPrompts() = prompts(KanaScript.Hiragana, false)
    @Test fun englishKatakanaPrompts() = prompts(KanaScript.Katakana, false)
    @Test fun russianHiraganaPrompts() = prompts(KanaScript.Hiragana, true)
    @Test fun russianKatakanaPrompts() = prompts(KanaScript.Katakana, true)

    private fun prompts(script: KanaScript, russian: Boolean) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val localized = target.createConfigurationContext(Configuration(target.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(if (russian) "ru" else "en"))
        })
        val preferences = "kana-prompts-${UUID.randomUUID()}"
        val context = object : ContextWrapper(localized) {
            override fun getSharedPreferences(name: String, mode: Int) = target.getSharedPreferences(preferences, mode)
        }
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val settings = Settings(context).also {
            it.setWeekPlan("FFFFFFF")
            it.setDailyNewCards(1)
        }
        val models = ViewModelStore()
        val services = Services(db, settings, context)
        val current = mutableStateOf<Pair<String, KanaStudyViewModel>?>(null)
        val subject = when (script) {
            KanaScript.Hiragana -> if (russian) "хирагану" else "the hiragana"
            KanaScript.Katakana -> if (russian) "катакану" else "the katakana"
        }
        try {
            rule.setContent {
                CompositionLocalProvider(
                    LocalContext provides context,
                    LocalConfiguration provides context.resources.configuration,
                ) {
                    MaterialTheme {
                        current.value?.let { (route, vm) ->
                            key(route) { KanaStudyScreen(route, {}, { _, _ -> }, { _, _ -> }, vm) }
                        }
                    }
                }
            }
            for (mode in listOf(KanaMode.Draw, KanaMode.QuizRomajiToKana, KanaMode.TypeRomajiToKana)) {
                val vm = KanaStudyViewModel(services)
                val route = "kana:${script.id}:${mode.name}:${UUID.randomUUID()}"
                rule.runOnIdle {
                    models.put(route, vm)
                    current.value = route to vm
                }
                rule.waitUntil(30_000) { vm.ui is KanaStudyUi.Study }
                rule.onNodeWithText(context.getString(R.string.got_it_quiz_me)).performScrollTo().performClick()
                rule.waitUntil(30_000) {
                    when (mode) {
                        KanaMode.Draw -> vm.ui is KanaStudyUi.DrawQuestion
                        KanaMode.QuizRomajiToKana -> vm.ui is KanaStudyUi.QuizQuestion
                        else -> vm.ui is KanaStudyUi.TypeQuestion
                    }
                }
                when (mode) {
                    KanaMode.Draw -> {
                        rule.onNodeWithText(if (russian) "Обведите $subject для" else "Trace $subject for")
                            .performScrollTo().assertIsDisplayed()
                        val description = if (russian) {
                            "Область для рисования: $subject. Нарисовано черт: 0. Рисуйте касанием; чтобы пропустить, нажмите «Не помню»."
                        } else {
                            "Drawing area for $subject, 0 strokes drawn. Drawing needs touch input; use “I don’t remember” to skip."
                        }
                        rule.onNodeWithContentDescription(description).performScrollTo().assertIsDisplayed()
                        rule.runOnIdle { vm.checkDrawing(emptyList(), vm.inkSize) }
                        rule.waitUntil(10_000) { vm.ui is KanaStudyUi.DrawAnswer }
                        rule.runOnIdle { vm.next() }
                        rule.waitUntil(10_000) { (vm.ui as? KanaStudyUi.DrawQuestion)?.trace == false }
                        rule.onNodeWithText(if (russian) "Напишите $subject для" else "Draw $subject for")
                            .performScrollTo().assertIsDisplayed()
                        rule.onNodeWithContentDescription(description).performScrollTo().assertIsDisplayed()
                    }
                    KanaMode.QuizRomajiToKana ->
                        rule.onAllNodesWithText(if (russian) "Выберите $subject" else "Choose $subject").assertCountEquals(2)
                    else ->
                        rule.onAllNodesWithText(if (russian) "Введите $subject" else "Type $subject").assertCountEquals(2)
                }
                rule.runOnIdle {
                    current.value = null
                    vm.leaveSession()
                }
            }
        } finally {
            rule.runOnIdle { models.clear() }
            runBlocking {
                withTimeout(10_000) {
                    while (db.reviews().allSessions().any { it.endedAtMs == null }) delay(10)
                }
            }
            db.close()
            target.deleteSharedPreferences(preferences)
        }
    }
}
