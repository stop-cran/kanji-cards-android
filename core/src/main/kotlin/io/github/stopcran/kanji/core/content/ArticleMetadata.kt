package io.github.stopcran.kanji.core.content

import io.github.stopcran.kanji.core.kana.KanaCatalog

/**
 * Optional article front matter learned at import: Kana notes (`kana`, #193) and the app entry (`app_entry`, #194).
 * A malformed declaration costs only its mapping, never the article; conflicts go to the lexically first slug.
 */
internal class ArticleMetadata(private val problems: MutableList<String>) {
    private val kanaClaims = mutableMapOf<String, List<String>>()
    private val entryClaims = mutableMapOf<String, String>()

    /** Reports declarations inside a header that [FrontMatter.parse] rejected. */
    fun invalidHeader(path: String, header: String) {
        val keys = header.lineSequence().map { it.substringBefore(':').trim().trim('\'', '"') }.toSet()
        if ("kana" in keys) problems += "$path: invalid front matter for 'kana' mapping"
        if ("app_entry" in keys) problems += "$path: invalid front matter for 'app_entry' declaration"
    }

    fun record(path: String, slug: String, fm: FrontMatter.Parsed?) {
        // Room stores articles by basename. Only the surviving body can supply its mapping.
        kanaClaims.remove(slug)
        entryClaims.remove(slug)
        if (fm == null || path != "articles/$slug.md") return
        val glyphs = fm.noteKana(path)
        if (glyphs.isNotEmpty()) kanaClaims[slug] = glyphs
        fm.appEntry(path)?.let { entry ->
            // The entry becomes a document route, so only names other article references accept may claim it.
            if (slug.matches(NAME)) entryClaims[slug] = entry
            else problems += "$path: 'app_entry' needs an article name matching [a-z0-9-]+"
        }
    }

    fun kanaNotes(): Map<String, String> = buildMap {
        for ((slug, glyphs) in kanaClaims.toSortedMap()) {
            for (glyph in glyphs) {
                val winner = putIfAbsent(glyph, slug)
                if (winner != null) problems += "articles/$slug.md: $glyph already mapped by articles/$winner.md"
            }
        }
    }

    fun articleEntries(): Map<String, String> = buildMap {
        for ((slug, entry) in entryClaims.toSortedMap()) {
            val winner = putIfAbsent(entry, slug)
            if (winner != null) problems += "articles/$slug.md: $entry already mapped by articles/$winner.md"
        }
    }

    private fun FrontMatter.Parsed.noteKana(path: String): List<String> {
        val claims = entries.filter { it.key.trim('\'', '"') == "kana" }
        if (claims.isEmpty()) return emptyList()
        val raw = claims.singleOrNull()?.takeIf { it.key == "kana" && !it.indented }
        val list = raw?.let { FrontMatter.parseStringList(it.rawValue) }
        if (list == null || list.size !in 1..MAX_NOTE_KANA) {
            problems += "$path: 'kana' must be one top-level inline list of 1 to $MAX_NOTE_KANA strings"
            return emptyList()
        }
        return list.distinct().filter { it in catalogKana }
    }

    private fun FrontMatter.Parsed.appEntry(path: String): String? {
        val claims = entries.filter { it.key.trim('\'', '"') == "app_entry" }
        if (claims.isEmpty()) return null
        val raw = claims.singleOrNull()?.takeIf { it.key == "app_entry" && !it.indented }
        val value = raw?.rawValue
            ?.takeIf { it.matches(NAME) }
            ?.takeIf { it == WRITING_SYSTEM_ENTRY }
        if (value == null && raw != null && raw.rawValue.matches(NAME)) return null
        if (value == null) problems += "$path: 'app_entry' must be a single top-level key with one kebab-case value"
        return value
    }

    private companion object {
        const val MAX_NOTE_KANA = 80
        const val WRITING_SYSTEM_ENTRY = "writing-system"
        val NAME = Regex("[a-z0-9-]+")
        val catalogKana = KanaCatalog.cards.values.flatten().mapTo(hashSetOf()) { it.kana }
    }
}
