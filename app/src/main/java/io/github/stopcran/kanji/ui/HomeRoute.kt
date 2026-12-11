package io.github.stopcran.kanji.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import io.github.stopcran.kanji.KanjiApp
import io.github.stopcran.kanji.core.srs.NewAllowance
import io.github.stopcran.kanji.core.words.WordStacks
import io.github.stopcran.kanji.data.Settings
import io.github.stopcran.kanji.data.AdvancementKey
import io.github.stopcran.kanji.data.AdvancementSection
import kotlinx.coroutines.flow.first
import java.time.Clock

internal class HomePreferencesActions(
    val selectStack: (String) -> Unit,
    val selectWordStack: (String) -> Unit,
    val acceptN4: () -> Unit,
    val dismissN4: () -> Unit,
    val showStartingGuide: (Boolean) -> Unit,
    val dismissLevel: (AdvancementSection, Int) -> Unit = { _, _ -> },
)

internal fun homePreferences(settings: Settings, clock: Clock = Clock.systemDefaultZone()) = HomePreferencesActions(
    settings::setStack, settings::setWordStack,
    { settings.setN4Unlocked(true); settings.setWordStack(WordStacks.n4.id) },
    { settings.dismissAdvancement(AdvancementKey(settings.source.value.id, AdvancementSection.Words, 5), clock.millis()) },
    settings::setStartingGuideVisible,
    { section, level -> settings.dismissAdvancement(AdvancementKey(settings.source.value.id, section, level), clock.millis()) },
)

internal class HomeOverview(
    val kana: String, val counters: String, val grammar: String, val listening: String,
    val kanaAllowance: NewAllowance?, val guide: HomeGuide,
)

/**
 * Starting-guide visibility and the content-declared writing-system article it may offer (#194).
 * `writing.loaded` also gates Home scroll restoration, so keep the lookup even while the guide is hidden.
 */
internal class HomeGuide(val visible: Boolean, val writing: WritingSystemLookup)

/** Data/platform boundary; the scoped Home, Kanji and Words presentation only sees state and actions. */
@Composable
internal fun HomeRoute(app: KanjiApp, route: String, onBack: () -> Unit, actions: HomeActions) {
    val source by app.settings.source.collectAsState()
    key(source) {
        val state = rememberHomeState(app.services, app.syncCoordinator.activity)
        val meta by remember(source) { app.db.content().observeMeta(source.id) }.collectAsState(null)
        val uiLanguage = androidx.compose.ui.platform.LocalConfiguration.current.locales.get(0)?.language
            ?.takeIf { it == "ru" } ?: "en"
        val content = state.content.copy(
            languageMismatch = state.content.ready == true && (meta?.baseLanguage ?: app.settings.sync.baseLanguage(source.id) ?: "en") != uiLanguage,
            rolloutBlocked = !app.contentSync.ordinaryEntryAllowed(source),
        )
        val safeState = state.copy(content = content)
        val preferences = remember(app.settings) { homePreferences(app.settings) }
        val retry: () -> Unit = { app.syncCoordinator.request(source) }
        LaunchedEffect(source) {
            if (!app.services.home.ready(source).first()) app.syncCoordinator.request(source)
        }
        val section = when (route) {
            "kanji-home" -> io.github.stopcran.kanji.R.string.home_kanji
            "words-home" -> io.github.stopcran.kanji.R.string.home_words
            "counters-home" -> io.github.stopcran.kanji.R.string.home_counters
            "grammar-home" -> io.github.stopcran.kanji.R.string.home_grammar
            else -> null
        }
        if (section != null) {
            ContentSection(safeState.content, androidx.compose.ui.res.stringResource(section), onBack, retry) {
                when (route) {
                    "kanji-home" -> KanjiPage(safeState.data, preferences, onBack, actions)
                    "words-home" -> WordsPage(preferences, safeState.data, onBack, actions.onWordCards, actions.onWords)
                    "counters-home" -> CountersPage(app, onBack, actions)
                    else -> GrammarPage(app, onBack, actions.onGrammarDoc, actions.onGrammar, actions.onGrammarTarget)
                }
            }
        } else if (route == "kana-home") {
            KanaPage(app, onBack, actions.onKanaStudy) {
                actions.onOpenWriting(it.sourceId, it.path)
            }
        } else {
            val kana = rememberKanaOverview(app)
            val writing = rememberWritingSystemEntry(app)
            val guideVisible by app.settings.startingGuideVisible.collectAsState()
            val readings by remember(source.id) { app.db.reading().observeTexts(source.id) }.collectAsState(null)
            MainPage(
                safeState,
                HomeOverview(
                    kana.summary(), rememberCounterHome(app).localizedSummary(), rememberGrammarHome(app).value.summary(),
                    rememberListeningHome(app).value.localizedSummary(), kana.allowance, HomeGuide(guideVisible, writing),
                ),
                preferences, actions, retry,
                readings?.let { androidx.compose.ui.res.stringResource(io.github.stopcran.kanji.R.string.reading_count, it.size) }
                    ?: androidx.compose.ui.res.stringResource(io.github.stopcran.kanji.R.string.loading),
            )
        }
    }
}
