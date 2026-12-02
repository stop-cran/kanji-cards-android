package io.github.stopcran.kanji.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.stopcran.kanji.R
import io.github.stopcran.kanji.core.words.VocabularyFamiliarity
import io.github.stopcran.kanji.data.WordFamiliarity

/**
 * Provided-vocabulary list with the shared "Not yet familiar" / "Show all" filter (#151). Lookup only: it never writes SRS
 * state. While familiarity is loading or unavailable, the list stays hidden until the learner asks for the unfiltered list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ProvidedVocabulary(
    entries: List<T>,
    wordOf: (T) -> String?,
    familiarity: WordFamiliarity,
    showAll: Boolean,
    onShowAll: (Boolean) -> Unit,
    onRetry: (() -> Unit)?,
    item: @Composable (T) -> Unit,
) {
    if (entries.isEmpty()) {
        Text(stringResource(R.string.vocabulary_none_provided), style = MaterialTheme.typography.bodySmall)
        return
    }
    when (familiarity) {
        is WordFamiliarity.Ready -> {
            val unfamiliar = VocabularyFamiliarity.visible(entries, wordOf, familiarity.words, showAll = false)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !showAll, onClick = { onShowAll(false) }, modifier = Modifier.heightIn(min = 48.dp),
                    label = { Text(stringResource(R.string.vocabulary_filter_unfamiliar, unfamiliar.size)) })
                FilterChip(selected = showAll, onClick = { onShowAll(true) }, modifier = Modifier.heightIn(min = 48.dp),
                    label = { Text(stringResource(R.string.vocabulary_filter_all, entries.size)) })
            }
            if (!showAll && unfamiliar.size < entries.size) {
                Text(stringResource(R.string.vocabulary_filter_note), style = MaterialTheme.typography.bodySmall)
            }
            val visible = if (showAll) entries else unfamiliar
            if (visible.isEmpty()) Text(stringResource(R.string.vocabulary_all_familiar), style = MaterialTheme.typography.bodyMedium)
            visible.forEach { item(it) }
        }
        else -> {
            val loading = familiarity == WordFamiliarity.Loading
            Text(stringResource(if (loading) R.string.vocabulary_familiarity_loading else R.string.vocabulary_familiarity_unavailable),
                style = MaterialTheme.typography.bodySmall)
            if (!loading && onRetry != null) {
                TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.vocabulary_familiarity_retry))
                }
            }
            if (showAll) entries.forEach { item(it) } else {
                TextButton(onClick = { onShowAll(true) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.vocabulary_show_unfiltered))
                }
            }
        }
    }
}
