package io.github.stopcran.kanji.core.kana

enum class KanaMode(val title: String) {
    QuizKanaToRomaji("Kana → romaji"),
    QuizRomajiToKana("Romaji → kana"),
    Draw("Draw from romaji"),
    TypeKanaToRomaji("Type the romaji"),
    TypeRomajiToKana("Type the kana");

    fun acceptsTypedAnswer(card: KanaCard, typed: String): Boolean = when (this) {
        TypeKanaToRomaji -> card.romaji.equals(typed, ignoreCase = true) ||
            card.alternateRomaji.any { it.equals(typed, ignoreCase = true) }
        TypeRomajiToKana -> card.kana.equals(typed, ignoreCase = true)
        else -> error("Not a typing mode: $this")
    }

    fun choiceAnswer(card: KanaCard): String = when (this) {
        QuizKanaToRomaji -> card.romaji
        QuizRomajiToKana -> card.kana
        else -> error("Not a choice mode: $this")
    }

    fun choiceOptions(card: KanaCard, eligible: List<KanaCard>): List<String> {
        val answer = choiceAnswer(card)
        val distractors = eligible.map(::choiceAnswer).filter { it != answer }.distinct().shuffled().take(3)
        return (distractors + answer).shuffled()
    }
}

const val KANA_SOURCE_ID = "builtin-kana"
