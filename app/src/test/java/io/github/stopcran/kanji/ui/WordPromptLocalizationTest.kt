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
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import io.github.stopcran.kanji.core.srs.KanjiFont
import io.github.stopcran.kanji.core.words.WordDirection
import io.github.stopcran.kanji.data.WordEntity
import io.github.stopcran.kanji.data.joinSep
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class WordPromptLocalizationTest {
    @get:Rule val rule = createComposeRule()

    @Test fun canonicalWordHintsFollowTheLocaleWithoutChangingTheirIdentifiers() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val english = application.createConfigurationContext(Configuration(application.resources.configuration).apply {
            setLocale(Locale.ENGLISH)
        })
        val russian = english.createConfigurationContext(Configuration(english.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ru"))
        })
        val context = mutableStateOf<Context>(english)
        val word = WordEntity(
            "fixture/content", "川", "かわ", "река", "wago", "川",
            listOf("noun", "nature", "wago").joinSep(), "",
        )
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides context.value,
                LocalConfiguration provides context.value.resources.configuration,
            ) {
                MaterialTheme { WordQuizPrompt(word, WordDirection.Type, KanjiFont.Gothic, true) }
            }
        }
        for (localeContext in listOf(english, russian, english)) {
            rule.runOnIdle { context.value = localeContext }
            val russianLabels = localeContext.resources.configuration.locales.get(0).language == "ru"
            rule.onNodeWithText(if (russianLabels) "существительное · природа" else "noun · nature").assertIsDisplayed()
            rule.onNodeWithText(if (russianLabels) "noun · nature" else "существительное · природа").assertDoesNotExist()
            rule.onNodeWithText("wago").assertDoesNotExist()
        }
    }

    @Test fun pilotBHintsFollowTheLocaleWithoutRewritingCanonicalContentTags() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val english = application.createConfigurationContext(Configuration(application.resources.configuration).apply {
            setLocale(Locale.ENGLISH)
        })
        val russian = english.createConfigurationContext(Configuration(english.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ru"))
        })
        val context = mutableStateOf<Context>(english)
        val word = mutableStateOf(WordEntity("fixture/content", "ぎらぎら", "ぎらぎら", "резко блестеть", "wago", "", "", ""))
        val cases = listOf(
            Triple(
                listOf("onomatopoeia", "gitaigo", "reduplication", "voiced", "appearance", "wago"),
                "onomatopoeia · gitaigo · reduplication · voiced · appearance",
                "ономатопея · образное слово · повтор · звонкие согласные · внешний вид",
            ),
            Triple(listOf("conversation", "personality"), "conversation · personality", "общение · характер"),
            Triple(
                listOf("wago", "mimetic", "expression", "onomatopoeia", "gitaigo", "sokuon", "ri-ending"),
                "mimetic · expression · onomatopoeia · gitaigo · sokuon · ri-ending",
                "образное описание · выражение · ономатопея · образное слово · маленькое っ · окончание -り",
            ),
            Triple(
                listOf("onomatopoeia", "gitaigo", "giongo", "reduplication", "texture", "movement", "wago"),
                "onomatopoeia · gitaigo · giongo · reduplication · texture · movement",
                "ономатопея · образное слово · подражание звукам · повтор · фактура · движение",
            ),
            Triple(
                listOf("wago", "onomatopoeia", "gitaigo", "giseigo", "giongo", "reduplication"),
                "onomatopoeia · gitaigo · giseigo · giongo · reduplication",
                "ономатопея · образное слово · подражание голосам · подражание звукам · повтор",
            ),
            Triple(listOf("wago", "verb", "intransitive", "light"), "verb · intransitive · light", "глагол · непереходный · свет"),
            Triple(listOf("wago", "feelings", "appearance"), "feelings · appearance", "чувства · внешний вид"),
        )
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides context.value,
                LocalConfiguration provides context.value.resources.configuration,
            ) {
                MaterialTheme { WordQuizPrompt(word.value, WordDirection.Type, KanjiFont.Gothic, true) }
            }
        }
        for ((tags, englishHint, russianHint) in cases) {
            rule.runOnIdle { word.value = word.value.copy(tags = tags.joinSep()) }
            for (localeContext in listOf(english, russian, english)) {
                rule.runOnIdle { context.value = localeContext }
                val russianLabels = localeContext.resources.configuration.locales.get(0).language == "ru"
                rule.onNodeWithText(if (russianLabels) russianHint else englishHint).assertIsDisplayed()
                rule.onNodeWithText(if (russianLabels) englishHint else russianHint).assertDoesNotExist()
                rule.onNodeWithText("wago").assertDoesNotExist()
            }
        }
    }

    private fun assertKanaOnlyReadingDetail(russian: Boolean) {
        val chosen = if (russian) "Вы выбрали «よく» — это often; well."
            else "You chose “よく” — that is often; well."
        val typed = if (russian) "Вы ввели: よく — often; well"
            else "You typed よく — often; well"
        rule.onNodeWithText("よく", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("often; well", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText(chosen, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText(typed, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun assertDistinctReadingDetail(russian: Boolean) {
        rule.onNodeWithText("たべる — to eat", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText(
            if (russian) "Вы выбрали 食べる (たべる) — to eat." else "You chose 食べる (たべる) — to eat.",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        rule.onNodeWithText(
            if (russian) "Вы ввели: たべる — to eat" else "You typed たべる — to eat",
            useUnmergedTree = true,
        ).assertIsDisplayed()
        rule.onNodeWithText("たべる", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun identicalWordReadingsAreNotRepeatedAcrossStudyAndFeedbackInEitherLocale() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val english = application.createConfigurationContext(Configuration(application.resources.configuration).apply {
            setLocale(Locale.ENGLISH)
        })
        val russian = english.createConfigurationContext(Configuration(english.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ru"))
        })
        val context = mutableStateOf<Context>(english)
        val word = mutableStateOf(
            WordEntity("fixture/content", "よく", "よく", "often; well", "wago", "", "", ""),
        )
        val typedInput = mutableStateOf("よく")
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides context.value,
                LocalConfiguration provides context.value.resources.configuration,
            ) {
                MaterialTheme {
                    androidx.compose.foundation.layout.Column {
                        WordReadingLabel(word.value)
                        WordFeedbackTitle(word.value)
                        WordChosenDetail(word.value.word, word.value.reading, word.value.title)
                        WordTypedMatchDetail(typedInput.value, word.value.reading, word.value.title)
                    }
                }
            }
        }

        for (locale in listOf(english, russian, english)) {
            rule.runOnIdle { context.value = locale }
            val russianLabels = locale.resources.configuration.locales.get(0).language == "ru"
            assertKanaOnlyReadingDetail(russianLabels)
            rule.runOnIdle {
                word.value = WordEntity("fixture/content", "食べる", "たべる", "to eat", "wago", "", "", "")
                typedInput.value = "たべる"
            }
            assertDistinctReadingDetail(russianLabels)
            val nonrepeatedTyped = if (russianLabels) "Вы ввели: ちがう — たべる, to eat"
                else "You typed ちがう — たべる, to eat"
            rule.runOnIdle { typedInput.value = "ちがう" }
            rule.onNodeWithText(nonrepeatedTyped, useUnmergedTree = true).assertIsDisplayed()
            rule.runOnIdle {
                word.value = WordEntity("fixture/content", "よく", "よく", "often; well", "wago", "", "", "")
                typedInput.value = "よく"
            }
        }
    }
}
