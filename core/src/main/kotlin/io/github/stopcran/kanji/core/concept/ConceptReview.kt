package io.github.stopcran.kanji.core.concept

import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.content.DomainFingerprint
import io.github.stopcran.kanji.core.content.GrammarSet
import io.github.stopcran.kanji.core.content.ParsedContent
import io.github.stopcran.kanji.core.counters.CounterIndex
import io.github.stopcran.kanji.core.counters.CounterMode
import io.github.stopcran.kanji.core.srs.StudyMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Review tooling for mapping artifacts and effective-content fingerprints (docs/CONCEPT-MAPS.md, docs/CONCEPT-FP.md).
 * It never approves or registers anything: semantic associations come only from an explicit [ReviewProposal], and
 * its outputs are review material for a human. Rows and fingerprints are built exactly as `ContentSync` stores them.
 */
object ConceptReview {
    /** Copies of the app's `GRAMMAR_STACK`/`COUNTER_STACK`; an app test checks that they stay equal. */
    const val GRAMMAR_STACK = "grammar"
    const val COUNTER_STACK = "counters"
    private const val ID_SPACE = 2_176_782_336L // 36^6 opaque IDs of 1..6 base-36 characters
    private val rowJson = Json

    fun stack(domain: String) = when (domain) {
        DomainFingerprint.GRAMMAR -> GRAMMAR_STACK
        DomainFingerprint.COUNTERS -> COUNTER_STACK
        else -> throw ReviewException(listOf("unknown domain $domain"))
    }

    /** Canonical mode order: the order in which [inventory] emits modes for one item. */
    fun modeOrder(domain: String): List<String> =
        if (domain == DomainFingerprint.GRAMMAR) listOf(StudyMode.Grammar.name) else CounterMode.entries.map { it.mode.name }

    /** Every SRS item of the domain with its modes and the rows that produce it; more than one origin is ambiguous. */
    fun inventory(parsed: ParsedContent, domain: String): Inventory {
        val origins = LinkedHashMap<String, MutableList<Origin>>()
        val modes = HashMap<String, MutableSet<String>>()
        fun add(item: String, origin: Origin) = origins.getOrPut(item) { mutableListOf() }.add(origin)
        if (domain == DomainFingerprint.GRAMMAR) {
            parsed.grammar.forEach { set -> set.exercises.forEach { add(it.id, Origin(set.id, "exercise")) } }
            origins.keys.forEach { modes[it] = mutableSetOf(StudyMode.Grammar.name) }
        } else {
            stack(domain)
            parsed.counters.forEach { f ->
                f.cards.forEach { add(it.id, Origin(f.id, "card")) }
                f.reverse.forEach { add(it.id, Origin(f.id, "reverse")) }
                f.expressions.forEach { add(it.id, Origin(f.id, "expression")) }
            }
            val index = CounterIndex(parsed.counters)
            CounterMode.entries.forEach { mode -> index.ids(mode).forEach { modes.getOrPut(it) { mutableSetOf() } += mode.mode.name } }
        }
        val unknown = modes.keys - origins.keys
        if (unknown.isNotEmpty()) throw ReviewException(unknown.sorted().map { "index item $it has no content origin" })
        val order = modeOrder(domain)
        val items = origins.map { (item, from) ->
            InventoryItem(item, order.filter { it in modes[item].orEmpty() }, from.sortedWith(ORIGIN_ORDER))
        }.filter { it.modes.isNotEmpty() }.sortedWith { a, b -> DomainFingerprint.compareUtf8(a.item, b.item) }
        return Inventory(domain, stack(domain), items, evidence(parsed, domain).dropped, domainProblems(parsed, domain))
    }

    private fun evidence(parsed: ParsedContent, domain: String) =
        if (domain == DomainFingerprint.GRAMMAR) parsed.grammarEvidence else parsed.counterEvidence

    private fun domainProblems(parsed: ParsedContent, domain: String): List<String> {
        val prefix = if (domain == DomainFingerprint.GRAMMAR) "grammar/" else "counters/"
        return parsed.problems.filter { it.startsWith(prefix) }.sortedWith(DomainFingerprint::compareUtf8)
    }

    /** The stored rows, dependency triples and `fp` exactly as `ContentSync.withFingerprints` computes them. */
    fun listing(parsed: ParsedContent, domain: String, provenance: Provenance): Listing {
        if (!ConceptIds.SOURCE.matches(provenance.source)) throw ReviewException(listOf("invalid source ${provenance.source}"))
        if (provenance.branch.isEmpty()) throw ReviewException(listOf("empty branch"))
        val evidence = evidence(parsed, domain)
        val stored = rows(parsed, domain)
        val fp = DomainFingerprint.forDomain(domain, provenance.source, provenance.branch, evidence,
            stored.map { DomainFingerprint.jsonRow(provenance.source, it.id, it.json, it.position) })
        val keys = inventory(parsed, domain).items.flatMap { item -> item.origins.map { it.row to item } }
            .groupBy({ it.first }, { it.second })
        return Listing(
            tool = TOOL_VERSION, fv = DomainFingerprint.VERSION, domain = domain, provenance = provenance,
            epochs = if (domain == DomainFingerprint.GRAMMAR) DomainFingerprint.grammarEpochs else DomainFingerprint.counterEpochs,
            fp = fp, dropped = evidence.dropped,
            domainProblems = domainProblems(parsed, domain),
            dependencies = evidence.dependencies.map { ListedDependency(it.kind, it.id, it.resolved) }.sortedWith(DEPENDENCY_ORDER),
            rows = stored.sortedWith { a, b -> DomainFingerprint.compareFields(listOf(provenance.source, a.id), listOf(provenance.source, b.id)) }
                .map { row ->
                    val items = keys[row.id].orEmpty().sortedWith { a, b -> DomainFingerprint.compareUtf8(a.item, b.item) }
                    ListedRow(row.id, row.position, ConceptRegistry.sha256(row.json.toByteArray()),
                        items.flatMap { i -> i.modes.map { "${i.item}/$it" } }, row.json)
                },
        )
    }

    /**
     * Rows and dependencies whose canonical bytes differ from [previous] (the listing of the previously approved `fp`
     * under the same `mv`); with a different source, domain, `fv` or epochs every row and dependency is listed.
     */
    fun changes(current: Listing, previous: Listing?): Changes {
        val comparable = previous != null && previous.domain == current.domain && previous.provenance.source == current.provenance.source &&
            previous.fv == current.fv && previous.epochs == current.epochs
        val before = if (comparable) previous!!.rows.associateBy { it.id } else emptyMap()
        val changed = current.rows.filter { row -> before[row.id]?.let { it.position != row.position || it.jsonSha256 != row.jsonSha256 } ?: true }
        val removed = before.values.filter { old -> current.rows.none { it.id == old.id } }
            .sortedWith { a, b -> DomainFingerprint.compareUtf8(a.id, b.id) }
        val oldDeps = if (comparable) previous!!.dependencies.toSet() else emptySet()
        val newDeps = current.dependencies.toSet()
        val keys = (changed.flatMap { it.keys } + removed.flatMap { it.keys }).distinct().sortedWith(DomainFingerprint::compareUtf8)
        return Changes(
            previousFp = previous?.fp, firstApproval = !comparable,
            changedRows = changed.map { it.id }, removedRows = removed.map { it.id },
            addedDependencies = current.dependencies.filter { it !in oldDeps },
            removedDependencies = if (comparable) previous!!.dependencies.filter { it !in newDeps } else emptyList(),
            keys = keys,
        )
    }

    /**
     * Builds an artifact from explicit associations only. Every non-ambiguous item must be named either in `items`
     * (with a declared concept and context) or in `unmapped`; IDs are base-36 counters in declaration order.
     */
    fun author(proposal: ReviewProposal, inventory: Inventory, mv: String, files: Set<String>): Authored {
        val problems = inventory.incomplete().ifEmpty { proposalProblems(proposal, inventory, files) }
        if (problems.isNotEmpty()) throw ReviewException(problems)
        val cids = proposal.concepts.mapIndexed { i, c -> c.key to id(i.toLong()) }.toMap()
        val cxs = proposal.contexts.mapIndexed { i, c -> c.key to id(i.toLong()) }.toMap()
        val byItem = inventory.items.associateBy { it.item }
        val itemOrder = Comparator<ProposedItem> { a, b -> DomainFingerprint.compareUtf8(a.item, b.item) }
        val artifact = ConceptArtifact(
            mv = mv, source = proposal.source, domain = proposal.domain,
            concepts = proposal.concepts.map { c ->
                MappedConcept(cids.getValue(c.key), c.name, c.paths,
                    proposal.items.filter { it.concept == c.key }.sortedWith(itemOrder)
                        .map { MappedItem(inventory.stack, it.item, byItem.getValue(it.item).modes, cxs.getValue(it.context)) })
            },
            contexts = proposal.contexts.map { c ->
                MappedContext(cxs.getValue(c.key), c.label, proposal.items.filter { it.context == c.key }.sortedWith(itemOrder).map { it.item })
            },
            ambiguous = inventory.ambiguousKeys(),
        )
        val invalid = artifact.problems() + validate(artifact, inventory)
        if (invalid.isNotEmpty()) throw ReviewException(invalid)
        ConceptIndex(artifact)
        return Authored(artifact, proposal.concepts.map { IdTrace(it.key, cids.getValue(it.key)) },
            proposal.contexts.map { IdTrace(it.key, cxs.getValue(it.key)) }, proposal.unmapped.sortedWith(DomainFingerprint::compareUtf8))
    }

    /** §2.2 key/mode validation of an artifact against content: exact modes per mapped item and the exact ambiguous list. */
    fun validate(artifact: ConceptArtifact, inventory: Inventory): List<String> = buildList {
        addAll(inventory.incomplete())
        if (artifact.domain != inventory.domain) add("artifact domain ${artifact.domain} is not ${inventory.domain}")
        val byItem = inventory.items.associateBy { it.item }
        val mapped = artifact.concepts.flatMap { it.items }
        mapped.filter { it.stack != inventory.stack }.forEach { add("item ${it.stack}/${it.item} is not in stack ${inventory.stack}") }
        mapped.forEach { m ->
            val item = byItem[m.item]
            when {
                item == null -> add("item ${m.item} is not in the content")
                item.ambiguous -> add("item ${m.item} is ambiguous and cannot be mapped")
                m.modes != item.modes -> add("item ${m.item} modes ${m.modes} differ from content ${item.modes}")
            }
        }
        val expected = inventory.ambiguousKeys()
        if (artifact.ambiguous != expected) add("ambiguous keys ${artifact.ambiguous.size} differ from content ${expected.size}")
        val contextItems = artifact.contexts.associate { it.cx to it.items.sorted() }
        val actual = mapped.groupBy({ it.cx }, { it.item }).mapValues { it.value.sorted() }
        artifact.contexts.filter { contextItems[it.cx] != actual[it.cx].orEmpty() }.forEach { add("context ${it.cx} items do not match its items' cx") }
    }

    /** Items the artifact neither maps nor lists as ambiguous: they resolve as unmapped. */
    fun unmapped(artifact: ConceptArtifact, inventory: Inventory): List<String> {
        val mapped = artifact.concepts.flatMap { c -> c.items.map { it.item } }.toSet()
        return inventory.items.filter { !it.ambiguous && it.item !in mapped }.map { it.item }
    }

    /** The next unused `mv` after every artifact in [registry], as a base-36 counter. */
    fun nextMv(registry: RegistryFile): String {
        val used = registry.artifacts.map { it.mv }.toSet()
        var next = (used.mapNotNull { it.toLongOrNull(36) }.maxOrNull() ?: -1L) + 1
        while (id(next) in used) next++
        return id(next)
    }

    fun id(n: Long): String {
        if (n !in 0 until ID_SPACE) throw ReviewException(listOf("six-character ID namespace exhausted"))
        return n.toString(36)
    }

    private fun proposalProblems(p: ReviewProposal, inventory: Inventory, files: Set<String>): List<String> = buildList {
        if (p.domain != inventory.domain) add("proposal domain ${p.domain} is not ${inventory.domain}")
        if (!ConceptIds.SOURCE.matches(p.source)) add("invalid source ${p.source}")
        addAll(duplicates("concept", p.concepts.map { it.key }) + duplicates("context", p.contexts.map { it.key }))
        if (p.concepts.size > ID_SPACE || p.contexts.size > ID_SPACE) add("six-character ID namespace exhausted")
        p.concepts.filter { it.key.isBlank() || it.name.isBlank() }.forEach { add("concept '${it.key}' needs a key and a name") }
        p.contexts.filter { it.key.isBlank() || it.label.isBlank() }.forEach { add("context '${it.key}' needs a key and a label") }
        p.concepts.flatMap { it.paths }.filter { it !in files }.distinct().forEach { add("path $it is not in the content") }
        addAll(itemProblems(p, inventory) + coverageProblems(p, inventory))
    }

    private fun itemProblems(p: ReviewProposal, inventory: Inventory): List<String> = buildList {
        val concepts = p.concepts.map { it.key }.toSet()
        val contexts = p.contexts.map { it.key }.toSet()
        val byItem = inventory.items.associateBy { it.item }
        p.items.forEach { i ->
            val content = byItem[i.item]
            when {
                content == null -> add("item ${i.item} is not in the content")
                content.ambiguous -> add("item ${i.item} is ambiguous and cannot be mapped")
                i.modes != null && i.modes != content.modes -> add("item ${i.item} modes ${i.modes} differ from content ${content.modes}")
            }
            if (i.concept !in concepts) add("item ${i.item} names undeclared concept '${i.concept}'")
            if (i.context !in contexts) add("item ${i.item} names undeclared context '${i.context}'")
        }
        p.unmapped.filter { byItem[it]?.ambiguous != false }.forEach { add("unmapped item $it is absent or ambiguous") }
    }

    private fun coverageProblems(p: ReviewProposal, inventory: Inventory): List<String> = buildList {
        val named = p.items.map { it.item } + p.unmapped
        named.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.sorted().forEach { add("item $it is named more than once") }
        inventory.items.filter { !it.ambiguous && it.item !in named }.forEach { add("item ${it.item} is neither mapped nor explicitly unmapped") }
        val usedConcepts = p.items.groupingBy { it.concept }.eachCount()
        p.concepts.filter { it.key !in usedConcepts }.forEach { add("concept '${it.key}' has no items") }
        usedConcepts.filter { it.value > ConceptArtifact.MAX_CONCEPT_ITEMS }.forEach { add("concept '${it.key}' has ${it.value} items") }
        p.contexts.filter { c -> p.items.none { it.context == c.key } }.forEach { add("context '${it.key}' has no items") }
    }

    private fun duplicates(kind: String, keys: List<String>) =
        keys.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.sorted().map { "duplicate $kind key '$it'" }

    private data class StoredRow(val id: String, val json: String, val position: Int)

    private fun rows(parsed: ParsedContent, domain: String): List<StoredRow> = if (domain == DomainFingerprint.GRAMMAR) {
        parsed.grammar.mapIndexed { i, set -> StoredRow(set.id, rowJson.encodeToString(GrammarSet.serializer(), set), i) }
    } else {
        stack(domain)
        parsed.counters.mapIndexed { i, c -> StoredRow(c.id, rowJson.encodeToString(CounterFile.serializer(), c), i) }
    }

    const val TOOL_VERSION = "concept-review-1"
    private val ORIGIN_ORDER = Comparator<Origin> { a, b -> DomainFingerprint.compareFields(listOf(a.row, a.kind), listOf(b.row, b.kind)) }
    private val DEPENDENCY_ORDER = Comparator<ListedDependency> { a, b ->
        DomainFingerprint.compareFields(listOf(a.kind, a.id, if (a.resolved) "1" else "0"), listOf(b.kind, b.id, if (b.resolved) "1" else "0"))
    }
}

class ReviewException(val problems: List<String>) : IllegalArgumentException(problems.joinToString("\n"))

/** Where content came from; `fp` binds [source] and [branch], the rest is review evidence. */
@Serializable
data class Provenance(
    val source: String,
    val branch: String,
    val commit: String? = null,
    val branchRef: String? = null,
    val branchHead: String? = null,
    val commitIsBranchHead: Boolean? = null,
    val remote: String? = null,
    val archiveSha256: String? = null,
)

@Serializable
data class Origin(val row: String, val kind: String)

@Serializable
data class InventoryItem(val item: String, val modes: List<String>, val origins: List<Origin>) {
    val ambiguous: Boolean get() = origins.size > 1
}

/**
 * [dropped] means the parser rejected a domain file. Resolution keeps the first of two colliding files and drops the
 * other, so the surviving items hide that ambiguity and lack the dropped keys: such an inventory is incomplete.
 */
data class Inventory(
    val domain: String,
    val stack: String,
    val items: List<InventoryItem>,
    val dropped: Boolean = false,
    val domainProblems: List<String> = emptyList(),
) {
    fun incomplete(): List<String> =
        if (dropped) listOf("domain $domain dropped parser evidence; its key set is incomplete") + domainProblems else emptyList()

    fun ambiguousKeys(): List<SrsKey> = items.filter { it.ambiguous }.flatMap { i -> i.modes.map { SrsKey(stack, i.item, it) } }
}

/** Explicit, human-proposed associations. Keys are reviewer handles; they never become IDs or approvals. */
@Serializable
data class ReviewProposal(
    val source: String,
    val domain: String,
    val concepts: List<ProposedConcept>,
    val contexts: List<ProposedContext>,
    val items: List<ProposedItem>,
    val unmapped: List<String> = emptyList(),
)

@Serializable
data class ProposedConcept(val key: String, val name: String, val paths: List<String> = emptyList())

@Serializable
data class ProposedContext(val key: String, val label: String)

/** [modes], when given, must equal the content's modes for the item exactly; it is a check, never a selection. */
@Serializable
data class ProposedItem(val item: String, val concept: String, val context: String, val modes: List<String>? = null)

@Serializable
data class IdTrace(val key: String, val id: String)

data class Authored(val artifact: ConceptArtifact, val concepts: List<IdTrace>, val contexts: List<IdTrace>, val unmapped: List<String>)

@Serializable
data class ListedDependency(val kind: String, val id: String, val resolved: Boolean)

/** One stored domain row: `json` is the persisted column byte for byte, `keys` the `item/mode` keys it produces. */
@Serializable
data class ListedRow(val id: String, val position: Int, val jsonSha256: String, val keys: List<String>, val json: String)

@Serializable
data class Listing(
    val tool: String,
    val fv: String,
    val domain: String,
    val provenance: Provenance,
    val epochs: List<Long>,
    val fp: String?,
    val dropped: Boolean,
    val domainProblems: List<String>,
    val dependencies: List<ListedDependency>,
    val rows: List<ListedRow>,
)

@Serializable
data class Changes(
    val previousFp: String?,
    val firstApproval: Boolean,
    val changedRows: List<String>,
    val removedRows: List<String>,
    val addedDependencies: List<ListedDependency>,
    val removedDependencies: List<ListedDependency>,
    val keys: List<String>,
)
