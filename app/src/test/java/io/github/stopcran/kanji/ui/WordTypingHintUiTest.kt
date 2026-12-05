package io.github.stopcran.kanji.ui

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import io.github.stopcran.kanji.Services
import io.github.stopcran.kanji.core.words.WordDirection
import io.github.stopcran.kanji.core.words.WordStacks
import io.github.stopcran.kanji.data.AppDatabase
import io.github.stopcran.kanji.data.ReviewStateEntity
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.WordEntity
import io.github.stopcran.kanji.data.joinSep
import java.util.Locale
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import android.os.Looper

/**
 * #153: a content-supplied spelling hint appears only under the typed-answer prompt. English-to-Japanese choices share
 * the prompt's title and tags, so the hint there would point at one of two same-reading options (搾る/絞る).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class WordTypingHintUiTest {
    @get:Rule val rule = createComposeRule()

    private lateinit var db: AppDatabase
    private lateinit var services: Services
    private lateinit var viewModel: WordQuizViewModel
    private val source get() = services.settings.source.value.id
    private val stack = WordStacks.n5.id

    private val english: Context by lazy {
        val application = RuntimeEnvironment.getApplication()
        application.createConfigurationContext(Configuration(application.resources.configuration).apply { setLocale(Locale.ENGLISH) })
    }
    private val russian: Context by lazy {
        english.createConfigurationContext(Configuration(english.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ru"))
        })
    }

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        services = Services(db, Settings(context), context)
        services.settings.setWeekPlan("FFFFFFF")
        services.settings.setN4Unlocked(true)
        services.settings.setWordStack(stack)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val readings = mapOf(
        "搾る" to "しぼる", "絞る" to "しぼる", "締める" to "しめる", "閉める" to "しめる", "猫" to "ねこ",
        "ちょっと" to "ちょっと", "少し" to "すこし",
    )

    /** Installs [words] due now; [later] words complete the deck but are not due in this session. */
    private fun install(
        vararg words: Pair<String, String?>,
        direction: WordDirection,
        later: List<String> = emptyList(),
        alternatives: Map<String, List<String>> = emptyMap(),
    ) =
        runBlocking {
            (words.toList() + later.map { it to null }).forEachIndexed { index, (word, hint) ->
                db.content().insertWords(listOf(
                    WordEntity(source, word, readings.getValue(word), "Meaning $index", "verb", "", "", "Body", 5,
                        typingHint = hint, typingAlternatives = alternatives[word].orEmpty().joinSep()),
                ))
                val due = if (word in later) Long.MAX_VALUE / 2 else 999L
                for (mode in setOf(WordDirection.JpToEn.mode, direction.gate.mode, direction.mode)) {
                    val modeDue = if (mode == direction.mode) due else 999L
                    db.reviews().putState(ReviewStateEntity(source, stack, word, mode.name, "Review", 3.0, 5.0, modeDue, 500, 2, 0))
                }
            }
        }

    private fun mount(direction: WordDirection): androidx.compose.runtime.MutableState<Context> {
        val context = mutableStateOf(english)
        val vm = WordQuizViewModel(services)
        viewModel = vm
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides context.value,
                LocalConfiguration provides context.value.resources.configuration,
            ) {
                MaterialTheme { WordQuizScreen("wquiz:1:${direction.code}", {}, {}, {}, vm) }
            }
        }
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.waitForIdle()
            val ready = when (direction) {
                WordDirection.Type -> vm.ui is WordQuizUi.TypeQuestion
                else -> vm.ui is WordQuizUi.Question
            }
            if (ready) return context
            Thread.sleep(10)
        }
        throw AssertionError("No $direction question appeared: ${vm.ui}")
    }

    private fun assertNoHint() {
        rule.onNodeWithText("Spelling hint", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Подсказка к написанию", substring = true).assertDoesNotExist()
    }

    private fun assertTypedHint(word: String, hint: String) {
        install(word to hint, direction = WordDirection.Type, later = listOf("猫"))
        val context = mount(WordDirection.Type)
        for (locale in listOf(english, russian, english)) {
            rule.runOnIdle { context.value = locale }
            val ru = locale === russian
            rule.onNodeWithText(if (ru) "Подсказка к написанию: $hint" else "Spelling hint: $hint").assertIsDisplayed()
            rule.onNodeWithText(if (ru) "Spelling hint: $hint" else "Подсказка к написанию: $hint").assertDoesNotExist()
        }
    }

    @Test
    fun typedQuestionShowsTheContentHintInEnglishAndRussian() = assertTypedHint("搾る", "扌")

    @Test
    fun typedQuestionShowsTheOtherSpellingsHintInEnglishAndRussian() = assertTypedHint("絞る", "糸")

    @Test
    fun typedQuestionWithoutAHintShowsNoCaption() {
        install("搾る" to null, direction = WordDirection.Type, later = listOf("猫"))
        val context = mount(WordDirection.Type)
        for (locale in listOf(english, russian)) {
            rule.runOnIdle { context.value = locale }
            assertNoHint()
        }
    }

    @Test
    fun englishToJapaneseChoicesNeverShowTheHint() {
        install("搾る" to "扌", "絞る" to "糸", "締める" to "糸", "閉める" to "門", direction = WordDirection.EnToJp)
        val context = mount(WordDirection.EnToJp)
        for (locale in listOf(english, russian)) {
            rule.runOnIdle { context.value = locale }
            val shown = listOf("搾る", "絞る", "締める", "閉める").filter {
                rule.onAllNodesWithText(it, substring = true, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(listOf("搾る", "絞る", "締める", "閉める"), shown)
            assertNoHint()
            for (radical in listOf("扌", "糸", "門")) {
                rule.onNodeWithText(radical, substring = true).assertDoesNotExist()
            }
        }
    }

    @Test
    fun authoredAlternativeIsExplicitlyAcceptedInEnglishAndRussianFeedback() = assertAlternativeFeedback("ちょっと", "少し")

    @Test
    fun reverseAlternativeIsExplicitlyAcceptedInEnglishAndRussianFeedback() = assertAlternativeFeedback("少し", "ちょっと")

    @Test
    fun readingFeedbackNamesTheAlternativeSpellingToPractice() = assertAlternativeFeedback("ちょっと", "少し", "すこし")

    private fun assertAlternativeFeedback(target: String, peer: String, typed: String = peer) {
        install(
            target to null,
            direction = WordDirection.Type,
            later = listOf(peer),
            alternatives = mapOf(target to listOf(peer)),
        )
        val context = mount(WordDirection.Type)
        viewModel.onDraft(typed)
        viewModel.submit()
        for (locale in listOf(english, russian, english)) {
            rule.runOnIdle { context.value = locale }
            val ru = locale === russian
            val feedback = if (typed == peer) {
                if (ru) "Правильно — допустимый вариант ответа: $peer" else "Correct — accepted alternative: $peer"
            } else {
                if (ru) "Повторите написание: $peer" else "Review the spelling: $peer"
            }
            rule.onNodeWithText(feedback).assertIsDisplayed()
            rule.onNodeWithText(if (ru) "Вы ввели: $typed" else "You typed $typed").assertIsDisplayed()
        }
    }
}
