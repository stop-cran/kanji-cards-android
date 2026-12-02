package io.github.stopcran.kanji.data

import io.github.stopcran.kanji.core.srs.StudyMode
import io.github.stopcran.kanji.core.words.VocabularyFamiliarity
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/** Source-scoped word familiarity snapshot for provided vocabulary help (#151); reads only, never writes SRS state. */
suspend fun AppDatabase.familiarWords(sourceId: String, candidates: Set<String>, now: Instant): Set<String> =
    if (candidates.isEmpty()) emptySet() else VocabularyFamiliarity.familiar(
        reviews().statesAcrossStacks(sourceId, StudyMode.WordJpEn.name).map { it.kanji to it.toSrs() }, candidates, now,
    )

/** Load state for a familiarity snapshot; [Unavailable] keeps the list usable through "Show all". */
sealed interface WordFamiliarity {
    data object Loading : WordFamiliarity
    data object Unavailable : WordFamiliarity
    data class Ready(val words: Set<String>) : WordFamiliarity
}

/** [familiarWords] as a load state: database failures become [WordFamiliarity.Unavailable]; cancellation still propagates. */
suspend fun AppDatabase.wordFamiliarity(sourceId: String, candidates: Set<String>, now: Instant): WordFamiliarity =
    runCatching { familiarWords(sourceId, candidates, now) }.fold(
        { WordFamiliarity.Ready(it) },
        { if (it is CancellationException) throw it else WordFamiliarity.Unavailable },
    )
