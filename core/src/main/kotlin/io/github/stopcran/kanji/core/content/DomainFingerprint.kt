package io.github.stopcran.kanji.core.content

import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * Effective-content fingerprint of one cached domain (#165 Phase B, c2s-7 §2.4, `fv = f1`).
 *
 * `E` is an injective byte encoding: every field is an 8-byte big-endian length plus its UTF-8 bytes, every list an
 * 8-byte big-endian count plus its elements, integers are decimal-ASCII fields and every row column carries a one-byte
 * type tag (`N` null without a field, `S` string, `I` integer, `B` "0"/"1", `R` 16 lower-hex IEEE-754 bits).
 * Order: "f1", domain, lower-case source, branch, parser epochs, sorted dependency triples, rows sorted by primary key.
 * Any change of a stored column, its order or its serializer changes `fp`; such a change must bump [VERSION] or an epoch.
 */
object DomainFingerprint {
    const val VERSION = "f1"
    const val GRAMMAR = "g"
    const val COUNTERS = "c"

    /** Fixed epoch order per domain: any parser change affecting stored rows must advance one of these. */
    val grammarEpochs: List<Long>
        get() = listOf(ContentParser.GRAMMAR_PARSER_EPOCH, GrammarVocabulary.PARSER_EPOCH, GrammarRequirements.PARSER_EPOCH)
            .map { it.toLong() }
    val counterEpochs: List<Long>
        get() = listOf(io.github.stopcran.kanji.core.counters.CounterExpressions.PARSER_EPOCH.toLong())

    /** A stored `(sourceId, id, json, position)` domain row in entity-declaration order. */
    fun jsonRow(sourceId: String, id: String, json: String, position: Int) = Row(
        listOf(sourceId, id),
        listOf(Column.Str(sourceId), Column.Str(id), Column.Str(json), Column.Int64(position.toLong())),
    )

    /** `null` when the accepted import dropped anything from the domain (fail closed, §2.4). */
    fun forDomain(domain: String, source: String, branch: String, evidence: DomainEvidence, rows: List<Row>): String? =
        if (evidence.dropped) null else fingerprint(
            Input(domain, source, branch, if (domain == GRAMMAR) grammarEpochs else counterEpochs, evidence.dependencies, rows),
        )

    sealed interface Column {
        data object Null : Column
        data class Str(val value: String) : Column
        data class Int64(val value: Long) : Column
        data class Bool(val value: Boolean) : Column
        data class Real(val value: Double) : Column
    }

    /** A referenced ID outside the domain's own rows; `resolved` is false when nothing was removed but the target is absent. */
    data class Dependency(val kind: String, val id: String, val resolved: Boolean)

    /** One persisted row: [key] are its primary-key columns in declaration order, [columns] all persisted columns. */
    data class Row(val key: List<String>, val columns: List<Column>)

    data class Input(
        val domain: String,
        val source: String,
        val branch: String,
        val epochs: List<Long>,
        val dependencies: Collection<Dependency>,
        val rows: List<Row>,
    )

    fun encode(input: Input): ByteArray {
        require(input.domain == GRAMMAR || input.domain == COUNTERS) { "unknown domain ${input.domain}" }
        val out = ByteArrayOutputStream()
        out.field(VERSION)
        out.field(input.domain)
        out.field(input.source.lowercase())
        out.field(input.branch)
        out.count(input.epochs.size)
        input.epochs.forEach { out.field(it.toString()) }
        val deps = input.dependencies.distinct().sortedWith { a, b ->
            compareFields(listOf(a.kind, a.id, a.resolved.flag()), listOf(b.kind, b.id, b.resolved.flag()))
        }
        out.count(deps.size)
        deps.forEach {
            out.count(3)
            out.field(it.kind)
            out.field(it.id)
            out.field(it.resolved.flag())
        }
        val rows = input.rows.sortedWith { a, b -> compareFields(a.key, b.key) }
        require(rows.zipWithNext().none { (a, b) -> a.key == b.key }) { "duplicate primary key" }
        out.count(rows.size)
        rows.forEach { row ->
            out.count(row.columns.size)
            row.columns.forEach { out.column(it) }
        }
        return out.toByteArray()
    }

    fun fingerprint(input: Input): String = hex(MessageDigest.getInstance("SHA-256").digest(encode(input)))

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** Unsigned UTF-8 byte order, field by field; a proper prefix sorts first. */
    fun compareFields(a: List<String>, b: List<String>): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val c = compareUtf8(a[i], b[i])
            if (c != 0) return c
        }
        return a.size.compareTo(b.size)
    }

    fun compareUtf8(a: String, b: String): Int {
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        for (i in 0 until minOf(x.size, y.size)) {
            val c = (x[i].toInt() and 0xFF).compareTo(y[i].toInt() and 0xFF)
            if (c != 0) return c
        }
        return x.size.compareTo(y.size)
    }

    private fun Boolean.flag() = if (this) "1" else "0"

    private fun ByteArrayOutputStream.count(n: Int) = long(n.toLong())

    private fun ByteArrayOutputStream.long(n: Long) {
        for (shift in 56 downTo 0 step 8) write((n ushr shift).toInt() and 0xFF)
    }

    private fun ByteArrayOutputStream.field(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        long(bytes.size.toLong())
        write(bytes)
    }

    private fun ByteArrayOutputStream.column(column: Column) {
        when (column) {
            Column.Null -> write('N'.code)
            is Column.Str -> { write('S'.code); field(column.value) }
            is Column.Int64 -> { write('I'.code); field(column.value.toString()) }
            is Column.Bool -> { write('B'.code); field(column.value.flag()) }
            is Column.Real -> { write('R'.code); field("%016x".format(column.value.toRawBits())) }
        }
    }
}

/** Per-domain parse evidence for [DomainFingerprint]: whether the parser dropped anything, and the external references. */
data class DomainEvidence(val dropped: Boolean = false, val dependencies: Set<DomainFingerprint.Dependency> = emptySet()) {
    companion object {
        /**
         * Fingerprint evidence (#165 §2.4). Every Grammar drop is reported with a `grammar/` problem (skipped file, duplicate,
         * missing article, rejected group chain, dropped optional link); disabled malformed vocabulary also removes data.
         * Missing word links only null a span, so they stay unresolved dependencies rather than drops.
         */
        fun grammar(
            resolved: List<GrammarSet>,
            stored: List<GrammarSet>,
            problems: List<String>,
            words: List<WordArticle>,
        ): DomainEvidence {
            val wordIds = words.mapTo(hashSetOf()) { it.word }
            val dropped = problems.any { it.startsWith("grammar/") } ||
                stored.any { set -> set.exercises.any { it.vocabularyProblem?.startsWith("Vocabulary hints disabled") == true } }
            val deps = resolved.flatMapTo(hashSetOf()) { set ->
                listOf(DomainFingerprint.Dependency("article", set.article, true)) +
                    set.exercises.flatMap { exercise ->
                        exercise.vocabulary?.spans.orEmpty().mapNotNull { it.word }
                            .map { DomainFingerprint.Dependency("word", it, it in wordIds) }
                    }
            }
            return DomainEvidence(dropped, deps)
        }

        /** Every Counter drop (skipped file, missing article, duplicate card ID, reverse item with a missing card) has a `counters/` problem. */
        fun counters(counters: List<CounterFile>, problems: List<String>): DomainEvidence {
            val cards = counters.flatMapTo(hashSetOf()) { f -> f.cards.map { it.id } }
            val deps = counters.flatMapTo(hashSetOf()) { f ->
                listOfNotNull(f.article?.let { DomainFingerprint.Dependency("article", it, true) }) +
                    f.reverse.flatMap { r -> r.options.map { DomainFingerprint.Dependency("counter-card", it, it in cards) } }
            }
            return DomainEvidence(problems.any { it.startsWith("counters/") }, deps)
        }
    }
}
