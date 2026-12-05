package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import io.github.stopcran.kanji.core.content.ContentException
import org.junit.Test

/** #153: 搾る and 絞る share a reading and gloss; only typed answers get a hint toward the intended spelling. */
class WordTypingHintParserTest {
    private fun wordMd(extra: String = "") = """
        ---
        word: ねこ
        reading: ねこ
        title: cat
        kanji: []
        $extra
        ---

        # ねこ
    """.trimIndent()

    private fun parseAll(text: String): List<String> {
        val files = mapOf("words/ねこ.md" to text.toByteArray())
        val entries = files.entries.joinToString(",") { (p, b) -> "\"$p\":\"${ContentParser.sha256(b)}\"" }
        val manifest = """{"schemaVersion":1,"contentVersion":"v1","files":{$entries}}""".toByteArray()
        return ContentParser.parse(files + ("manifest.json" to manifest)).words.map { it.word }
    }

    @Test
    fun typingHintIsOptionalPlainTextAndNeverCostsTheWord() {
        assertEquals("扌", ContentParser.parseWord("words/ねこ.md", wordMd("typing_hint: 扌")).typingHint)
        assertEquals("糸", ContentParser.parseWord("words/ねこ.md", wordMd("typing_hint: 糸")).typingHint)
        assertEquals("radical 扌 (hand)", ContentParser.parseWord("words/ねこ.md", wordMd("typing_hint: radical 扌 (hand)")).typingHint)
        assertEquals("扌".repeat(32), ContentParser.parseWord("words/ねこ.md", wordMd("typing_hint: ${"扌".repeat(32)}")).typingHint)
        assertNull(ContentParser.parseWord("words/ねこ.md", wordMd()).typingHint)
        assertEquals(listOf("ねこ"), parseAll(wordMd("typing_hint: 扌")))
        for (header in listOf(
            "typing_hint:",
            "typing_hint:    ",
            "typing_hint: '扌'",
            "typing_hint: \"扌\"",
            "typing_hint: [扌]",
            "typing_hint: {a: 扌}",
            "typing_hint: 扌 # comment",
            "typing_hint: a: b",
            "typing_hint: ~",
            "typing_hint: null",
            "typing_hint: - 扌",
            "typing_hint: &anchor 扌",
            "typing_hint: *alias",
            "typing_hint: 扌\ntyping_hint: 糸",
            "typing_hint: ${"扌".repeat(33)}",
            "typing_hint: 扌\u0007",
        )) {
            val text = wordMd().replace("kanji: []", "kanji: []\n$header")
            val word = ContentParser.parseWord("words/ねこ.md", text)
            assertNull(header, word.typingHint)
            assertEquals(header, "ねこ", word.word)
            assertEquals(header, listOf("ねこ"), parseAll(text))
        }
        // Multi-line values break the existing plain-key word-header rule for every key, so they skip the file as before.
        for (header in listOf("typing_hint: |\n  扌", "typing_hint: >-\n  扌", "typing_hint:\n  扌", "notes: |\n  typing_hint: 扌")) {
            assertThrows(header, ContentException::class.java) {
                ContentParser.parseWord("words/ねこ.md", wordMd().replace("kanji: []", "kanji: []\n$header"))
            }
        }
    }
}
