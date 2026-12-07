package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.DomainFingerprint
import io.github.stopcran.kanji.core.content.DomainFingerprint.Column
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainFingerprintTest {
    @Test
    fun committedVectorMatches() {
        assertEquals(FingerprintVector.E_HEX, DomainFingerprint.hex(DomainFingerprint.encode(FingerprintVector.input)))
        assertEquals(FingerprintVector.FP, DomainFingerprint.fingerprint(FingerprintVector.input))
    }

    @Test
    fun rowAndDependencyOrderDoNotMatterButContentBranchAndEpochsDo() {
        val base = FingerprintVector.input
        val fp = DomainFingerprint.fingerprint(base)
        assertEquals(fp, DomainFingerprint.fingerprint(base.copy(rows = base.rows.reversed(), dependencies = base.dependencies.reversed())))
        assertNotEquals(fp, DomainFingerprint.fingerprint(base.copy(branch = "ru-pilot-a")))
        assertNotEquals(fp, DomainFingerprint.fingerprint(base.copy(epochs = listOf(3L, 10L))))
        assertNotEquals(fp, DomainFingerprint.fingerprint(base.copy(domain = DomainFingerprint.GRAMMAR)))
        val unresolved = base.dependencies.map { it.copy(resolved = !it.resolved) }
        assertNotEquals(fp, DomainFingerprint.fingerprint(base.copy(dependencies = unresolved)))
        val moved = base.rows.map { if (it.key[1] == "a") DomainFingerprint.jsonRow("owner/repo", "a", "{}", 2) else it }
        assertNotEquals(fp, DomainFingerprint.fingerprint(base.copy(rows = moved)))
    }

    @Test
    fun nullAndEmptyAndFieldBoundariesAreDistinct() {
        fun fp(vararg columns: Column) = DomainFingerprint.fingerprint(
            FingerprintVector.input.copy(rows = listOf(DomainFingerprint.Row(listOf("k"), columns.toList()))),
        )
        assertNotEquals(fp(Column.Null), fp(Column.Str("")))
        assertNotEquals(fp(Column.Str("ab"), Column.Str("c")), fp(Column.Str("a"), Column.Str("bc")))
        assertNotEquals(fp(Column.Int64(1)), fp(Column.Str("1")))
        assertNotEquals(fp(Column.Bool(true)), fp(Column.Int64(1)))
    }

    @Test
    fun duplicatePrimaryKeysAreRejected() {
        val row = DomainFingerprint.jsonRow("s", "x", "{}", 0)
        assertThrows(IllegalArgumentException::class.java) {
            DomainFingerprint.encode(FingerprintVector.input.copy(rows = listOf(row, row.copy())))
        }
    }

    @Test
    fun cleanCountersHaveEvidenceAndAnyCounterDropFailsClosed() {
        val clean = ContentParser.parse(files(counter("count", "count-1")))
        assertTrue(!clean.counterEvidence.dropped)
        assertNotNull(DomainFingerprint.forDomain(DomainFingerprint.COUNTERS, "o/r", "main", clean.counterEvidence, emptyList()))

        val clash = ContentParser.parse(files(counter("count", "count-1"), counter("other", "count-1")))
        assertTrue(clash.counterEvidence.dropped)
        assertNull(DomainFingerprint.forDomain(DomainFingerprint.COUNTERS, "o/r", "main", clash.counterEvidence, emptyList()))

        val broken = ContentParser.parse(files(counter("count", "count-1"), "counters/bad.json" to "{".toByteArray()))
        assertTrue(broken.counterEvidence.dropped)
    }

    private fun assertNotNull(value: Any?) = org.junit.Assert.assertNotNull(value)

    private fun counter(id: String, cardId: String) = "counters/$id.json" to """
        {"schemaVersion":1,"id":"$id","counter":"本","reading":"ほん","title":"Long objects",
         "cards":[{"id":"$cardId","text":"本を{}","en":"one book",
          "noun":"本","phrase":"一本","reading":"いっぽん","good":["本"],
          "distractors":["枚","人","個"]}]}
    """.trimIndent().toByteArray()

    private fun files(vararg extra: Pair<String, ByteArray>): Map<String, ByteArray> {
        val files = mapOf(*extra)
        val entries = files.entries.joinToString(",") { (path, bytes) -> "\"$path\":\"${ContentParser.sha256(bytes)}\"" }
        return files + ("manifest.json" to """{"schemaVersion":1,"contentVersion":"v1","files":{$entries}}""".toByteArray())
    }
}
