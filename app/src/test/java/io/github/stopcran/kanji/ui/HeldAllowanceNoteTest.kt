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
import io.github.stopcran.kanji.core.srs.AllowanceSection
import java.time.LocalTime
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #163: the held-allowance line names its sections and release time in the composed locale. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HeldAllowanceNoteTest {
    @get:Rule val rule = createComposeRule()

    @Test fun noticeFollowsTheComposedLocale() {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val english = application.createConfigurationContext(Configuration(application.resources.configuration).apply {
            setLocale(Locale.US)
        })
        val russian = english.createConfigurationContext(Configuration(english.resources.configuration).apply {
            setLocale(Locale.forLanguageTag("ru"))
        })
        val context = mutableStateOf<Context>(english)
        val notice = mutableStateOf<HeldAllowanceNotice?>(HeldAllowanceNotice(listOf(AllowanceSection.Counters), LocalTime.of(18, 0)))
        rule.setContent {
            CompositionLocalProvider(
                LocalContext provides context.value,
                LocalConfiguration provides context.value.resources.configuration,
            ) {
                MaterialTheme { HeldAllowanceNote(notice.value) }
            }
        }
        val two = HeldAllowanceNotice(listOf(AllowanceSection.Grammar, AllowanceSection.Counters), LocalTime.of(18, 0))
        val three = HeldAllowanceNotice(listOf(AllowanceSection.Kanji, AllowanceSection.Grammar, AllowanceSection.Counters), LocalTime.of(18, 0))
        val cases = listOf(
            Triple(english, notice.value, "New items are reserved for Counters until 6:00"),
            Triple(english, two, "New items are reserved for Grammar and Counters until 6:00"),
            Triple(english, three, "New items are reserved for Kanji, Grammar and Counters until 6:00"),
            Triple(russian, notice.value, "До 18:00 новые элементы оставлены для раздела «Счётные суффиксы»"),
            Triple(russian, two, "До 18:00 новые элементы оставлены для разделов «Грамматика» и «Счётные суффиксы»"),
            Triple(russian, three, "До 18:00 новые элементы оставлены для разделов «Кандзи», «Грамматика» и «Счётные суффиксы»"),
            Triple(english, notice.value, "New items are reserved for Counters until 6:00"),
        )
        for ((localeContext, shown, text) in cases) {
            rule.runOnIdle {
                context.value = localeContext
                notice.value = shown
            }
            rule.onNodeWithText(text, substring = true).assertIsDisplayed()
        }
        rule.runOnIdle { notice.value = null }
        rule.onNodeWithText("New items are reserved", substring = true).assertDoesNotExist()
    }
}
