package io.github.stopcran.kanji.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.stopcran.kanji.KanjiApp
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.data.isOrdinaryEntryAllowed
import io.github.stopcran.kanji.core.kana.KanaCatalog
import io.github.stopcran.kanji.core.kana.KanaMode
import io.github.stopcran.kanji.core.kana.KanaScript
import kotlinx.coroutines.flow.map

internal data class WritingSystemEntry(val sourceId: String, val path: String)

/** [loaded] is false until the first lookup emits, so pages can hold restored scroll until their height is final. */
internal data class WritingSystemLookup(val loaded: Boolean, val entry: WritingSystemEntry?) {
    companion object {
        val Loading = WritingSystemLookup(false, null)
        val Absent = WritingSystemLookup(true, null)
    }
}

@Composable
internal fun KanaPage(
    app: KanjiApp,
    onBack: () -> Unit,
    onStudy: (KanaScript, KanaMode, extra: Boolean) -> Unit,
    writing: WritingSystemLookup = rememberWritingSystemEntry(app),
    onOpenWriting: ((WritingSystemEntry) -> Unit)? = null,
) {
    KanaPage(rememberKanaOverview(app), onBack, onStudy, writing, onOpenWriting)
}

@Composable
internal fun KanaPage(
    overview: KanaOverview,
    onBack: () -> Unit,
    onStudy: (KanaScript, KanaMode, extra: Boolean) -> Unit,
    writing: WritingSystemLookup = WritingSystemLookup.Absent,
    onOpenWriting: ((WritingSystemEntry) -> Unit)? = null,
) {
    var selectedId by rememberSaveable { mutableStateOf(KanaScript.Hiragana.id) }
    val script = KanaScript.entries.first { it.id == selectedId }
    val scriptLabels = KanaScript.entries.associateWith { stringResource(kanaScriptLabel(it)) }
    Page(stringResource(R.string.kana_title), onBack, scrollable = writing.loaded) {
        Text(pluralStringResource(
            R.plurals.kana_script_cards,
            KanaCatalog.all(script).size,
            KanaCatalog.all(script).size,
            stringResource(kanaScriptLabel(script)),
        ), style = MaterialTheme.typography.bodyLarge)
        Text(
            stringResource(R.string.kana_intro),
            style = MaterialTheme.typography.bodyMedium,
        )
        val entry = writing.entry
        if (entry != null && onOpenWriting != null) {
            TextButton(onClick = { onOpenWriting(entry) }) {
                Text(stringResource(R.string.writing_system_entry_open))
            }
        }
        LevelFilter(
            KanaScript.entries,
            script,
            { selectedId = it.id },
            { scriptLabels.getValue(it) },
            progress = { overview.progress(it) },
            skillLabel = { stringResource(kanaModeLabel(KanaMode.valueOf(it))) },
        )
        KanaProgressionHelp()
        KanaMode.entries.forEach { mode ->
            val locked = overview.lockedCount(script, mode)
            val lockSummary = when (locked) {
                null -> stringResource(R.string.kana_checking_locked)
                0 -> stringResource(R.string.kana_no_locked)
                else -> pluralStringResource(R.plurals.kana_locked_count, locked, locked)
            }
            ModeRow(
                stringResource(kanaModeLabel(mode)),
                overview.modeState(script, mode),
                onStart = { extra -> onStudy(script, mode, extra) },
                supportingText = lockSummary,
            )
        }
    }
}

@Composable
internal fun rememberWritingSystemEntry(app: KanjiApp): WritingSystemLookup {
    val source by app.settings.source.collectAsState()
    if (!isOrdinaryEntryAllowed(source)) return WritingSystemLookup.Absent
    val language = if (LocalConfiguration.current.locales[0].language == "ru") "ru" else "en"
    val lookup by remember(source, language) {
        app.db.content().observeArticleEntry(source.id, source.branch, language, "writing-system").map { article ->
            WritingSystemLookup(true, article?.let { WritingSystemEntry(it.sourceId, "articles/${it.slug}.md") })
        }
    }.collectAsState(WritingSystemLookup.Loading)
    return lookup
}

@Composable
private fun KanaProgressionHelp() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(stringResource(if (expanded) R.string.kana_help_hide else R.string.kana_help_show))
    }
    if (!expanded) return
    Text(stringResource(R.string.kana_help_combinations, KanaCatalog.UNLOCK_STABILITY_DAYS.toInt()))
    Text(stringResource(R.string.kana_help_voiced, KanaCatalog.VOICED_UNLOCK_STABILITY_DAYS.toInt()))
    Text(stringResource(R.string.kana_help_stability))
    Text(stringResource(R.string.kana_help_scope))
    Text(stringResource(R.string.kana_help_allowance))
    Text(stringResource(R.string.kana_help_typing))
}
