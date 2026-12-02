package io.github.stopcran.kanji.core.words

import io.github.stopcran.kanji.core.srs.SrsState
import java.time.Instant

/**
 * Shared "not yet familiar" filter for provided vocabulary help (Grammar and Listening, #151). A canonical word is familiar when
 * any of its source-scoped Japanese -> English word states is [Advancement.isSolid] at the captured instant. Entries without a
 * canonical word, or without state, are never familiar. Filtering keeps authored order and repeated entries.
 */
object VocabularyFamiliarity {
    fun familiar(states: Iterable<Pair<String, SrsState>>, candidates: Set<String>, now: Instant): Set<String> =
        states.filter { (word, state) -> word in candidates && Advancement.isSolid(state, now) }.mapTo(linkedSetOf()) { it.first }

    fun <T> visible(entries: List<T>, word: (T) -> String?, familiar: Set<String>, showAll: Boolean): List<T> =
        if (showAll) entries else entries.filterNot { word(it)?.let(familiar::contains) == true }
}
