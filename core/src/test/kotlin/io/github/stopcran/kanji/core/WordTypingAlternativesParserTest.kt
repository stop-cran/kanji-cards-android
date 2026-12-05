package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.ParsedContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordTypingAlternativesParserTest {
    private fun parseWords(vararg words: Pair<String, String>): ParsedContent {
        val files = words.associate { (id, header) ->
            "words/$id.md" to (
                "---\nword: $id\nreading: reading-$id\ntitle: meaning-$id\n$header\n---\nbody"
                    .toByteArray()
                )
        }
        val entries = files.entries.joinToString(",") { (path, bytes) -> "\"$path\":\"${ContentParser.sha256(bytes)}\"" }
        val manifest = """{"schemaVersion":1,"contentVersion":"typing-alternatives","files":{$entries}}""".toByteArray()
        return ContentParser.parse(files + ("manifest.json" to manifest))
    }

    @Test
    fun alternativesAreExactPromptScopedReferencesWithoutImpliedReciprocity() {
        val parsed = parseWords(
            "a" to "typing_alternatives: [b]",
            "b" to "",
            "c" to "typing_alternatives: [d]",
            "d" to "",
        )
        assertTrue(parsed.problems.isEmpty())
        assertEquals(listOf("b"), parsed.words.single { it.word == "a" }.typingAlternatives)
        assertTrue(parsed.words.single { it.word == "b" }.typingAlternatives.isEmpty())
        assertEquals(listOf("d"), parsed.words.single { it.word == "c" }.typingAlternatives)
        assertTrue(parsed.words.single { it.word == "d" }.typingAlternatives.isEmpty())
    }

    @Test
    fun malformedAlternativesRejectOnlyTheirWordAndDanglingReferencesCascade() {
        for ((value, reason) in listOf(
            "[other, other]" to "contains duplicate IDs",
            "[bad]" to "must not contain the word itself",
            "[a/b]" to "contains an empty or invalid word ID",
            "[5]" to "must be an inline list of strings",
            "[other" to "must be an inline list of strings",
        )) {
            val parsed = parseWords("bad" to "typing_alternatives: $value", "other" to "", "good" to "")
            assertEquals(listOf("good", "other"), parsed.words.map { it.word })
            assertTrue(parsed.problems.any { it == "words/bad.md: 'typing_alternatives' $reason" })
        }
        val chain = parseWords(
            "a" to "typing_alternatives: [b]",
            "b" to "typing_alternatives: [missing]",
            "c" to "typing_alternatives: [a]",
            "good" to "",
        )
        assertEquals(listOf("good"), chain.words.map { it.word })
        assertTrue(chain.problems.contains("words/b.md: 'typing_alternatives' references missing words: missing"))
        assertTrue(chain.problems.contains("words/a.md: 'typing_alternatives' references missing words: b"))
        assertTrue(chain.problems.contains("words/c.md: 'typing_alternatives' references missing words: a"))
    }
}
