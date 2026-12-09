package io.github.stopcran.kanji.core.words

import io.github.stopcran.kanji.core.reading.ReadingKey
import java.text.Normalizer

/** How a typed answer relates to the asked word. */
enum class TypedVerdict {
    /** The written form of the word, or of a same-meaning word (a synonym). */
    Exact,

    /** An explicitly authored exact written form accepted only for this prompt. */
    Alternative,

    /** The word's reading in kana where the word has kanji: right word, kanji not recalled. */
    KanaOnly,

    /** The asked word's kana reading where every kanji is above the selected level deck: a full answer (#191). */
    KanaAccepted,

    /** Anything else, including a different known word ([matched]). */
    Wrong,
}

data class TypedResult(val verdict: TypedVerdict, val matched: WordCard? = null) {
    val ok: Boolean get() = verdict != TypedVerdict.Wrong
}

/**
 * Grades an answer to "English -> type the Japanese word". The keyboard's conversion is accepted as typed. An authored
 * alternative is scoped to this prompt; otherwise, synonyms require the same English title and type.
 */
object TypedAnswer {
    fun normalize(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).filter { !it.isWhitespace() }

    private fun kana(s: String) = ReadingKey.fold(normalize(s))

    fun grade(
        input: String, target: WordCard, all: List<WordCard>,
        resolveAlternative: (String) -> WordCard? = { id -> all.firstOrNull { it.word == id } },
        kanaAccepted: Boolean = false,
    ): TypedResult {
        val typed = normalize(input)
        if (typed.isEmpty()) return TypedResult(TypedVerdict.Wrong)
        val kanaWord = target.word == target.reading
        if (typed == normalize(target.word) || (kanaWord && kana(typed) == kana(target.word))) return TypedResult(TypedVerdict.Exact, target)
        val alternatives = target.typingAlternatives.mapNotNull(resolveAlternative)
        alternatives.firstOrNull { normalize(it.word) == typed }?.let { return TypedResult(TypedVerdict.Alternative, it) }
        if (!kanaWord && kana(typed) == kana(target.reading)) {
            return TypedResult(if (kanaAccepted) TypedVerdict.KanaAccepted else TypedVerdict.KanaOnly, target)
        }
        val known = all.firstOrNull { it.word != target.word && normalize(it.word) == typed }
        val synonym = known?.takeIf { it.title == target.title && it.type == target.type }
        if (synonym != null) return TypedResult(TypedVerdict.Exact, synonym)
        val readingMatch = alternatives.firstOrNull { it.word != it.reading && kana(typed) == kana(it.reading) }
        return if (readingMatch != null) TypedResult(TypedVerdict.KanaOnly, readingMatch) else TypedResult(TypedVerdict.Wrong, known)
    }
}
