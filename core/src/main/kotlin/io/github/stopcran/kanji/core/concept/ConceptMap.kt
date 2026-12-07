package io.github.stopcran.kanji.core.concept

import kotlinx.serialization.Serializable

/** One reviewed SRS key group: an item, the modes it is reviewed in, and its logical context (docs/C2-POLICIES.md §2.1). */
@Serializable
data class MappedItem(val stack: String, val item: String, val modes: List<String>, val cx: String)

@Serializable
data class MappedConcept(val cid: String, val name: String, val paths: List<String> = emptyList(), val items: List<MappedItem>)

/** A reviewed logical context, such as one example sentence, and the items that share it. */
@Serializable
data class MappedContext(val cx: String, val label: String, val items: List<String> = emptyList())

@Serializable
data class SrsKey(val stack: String, val item: String, val mode: String)

/** One immutable mapping artifact `mv`, bound to a source and domain (`g` or `c`). */
@Serializable
data class ConceptArtifact(
    val mv: String,
    val source: String,
    val domain: String,
    val concepts: List<MappedConcept>,
    val contexts: List<MappedContext>,
    val ambiguous: List<SrsKey> = emptyList(),
) {
    /** Every §2.1 rejection, in a stable order; empty means the artifact is structurally valid. */
    fun problems(): List<String> = buildList {
        if (!ConceptIds.valid(mv)) add("invalid mv")
        if (domain !in DOMAINS) add("invalid domain")
        if (!ConceptIds.SOURCE.matches(source)) add("invalid source")
        addAll(idProblems("cid", concepts.map { it.cid }))
        addAll(idProblems("cx", contexts.map { it.cx }))
        addAll(itemProblems())
    }

    private fun itemProblems(): List<String> = buildList {
        val defined = contexts.map { it.cx }.toSet()
        concepts.filter { it.items.size > MAX_CONCEPT_ITEMS }.forEach { add("concept ${it.cid} has ${it.items.size} items") }
        val items = concepts.flatMap { c -> c.items.map { c.cid to it } }
        items.filter { (_, it) -> it.cx !in defined }.forEach { (_, it) -> add("missing cx for ${it.stack}/${it.item}") }
        items.filter { (_, it) -> it.modes.isEmpty() }.forEach { (_, it) -> add("no modes for ${it.stack}/${it.item}") }
        items.groupBy { (_, it) -> it.stack to it.item }.filter { (_, g) -> g.map { it.second.cx }.distinct().size > 1 }
            .forEach { (k, _) -> add("item ${k.first}/${k.second} has two cx") }
        val keys = items.flatMap { (cid, it) -> it.modes.map { m -> SrsKey(it.stack, it.item, m) to cid } }
        keys.groupBy({ it.first }, { it.second }).filter { it.value.size > 1 }
            .forEach { (k, _) -> add("key ${k.stack}/${k.item}/${k.mode} mapped twice") }
        val mapped = keys.map { it.first }.toSet()
        ambiguous.filter { it in mapped }.forEach { add("ambiguous key ${it.stack}/${it.item}/${it.mode} is mapped") }
    }

    companion object {
        const val MAX_CONCEPT_ITEMS = 200
        val DOMAINS = setOf("g", "c")

        private fun idProblems(name: String, ids: List<String>): List<String> =
            ids.filterNot(ConceptIds::valid).map { "invalid $name $it" } +
                ids.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.map { "duplicate $name $it" }
    }
}

/** How one SRS key resolves under a validated artifact. */
sealed interface KeyResolution {
    data class Mapped(val cid: String, val cx: String, val contexts: List<String>) : KeyResolution
    data object Ambiguous : KeyResolution
    data object Unmapped : KeyResolution
}

/** Lookups over a validated [ConceptArtifact]; construction rejects an invalid artifact. */
class ConceptIndex(val artifact: ConceptArtifact) {
    private val byKey: Map<SrsKey, Pair<String, String>>
    private val contextsByConcept: Map<String, List<String>>
    private val ambiguous = artifact.ambiguous.toSet()

    init {
        val problems = artifact.problems()
        require(problems.isEmpty()) { "Invalid concept artifact ${artifact.mv}: ${problems.take(PROBLEMS_SHOWN)}" }
        byKey = artifact.concepts.flatMap { c ->
            c.items.flatMap { i -> i.modes.map { SrsKey(i.stack, i.item, it) to (c.cid to i.cx) } }
        }.toMap()
        contextsByConcept = artifact.concepts.associate { c -> c.cid to c.items.map { it.cx }.distinct().sorted() }
    }

    fun resolve(key: SrsKey): KeyResolution = when (key) {
        in ambiguous -> KeyResolution.Ambiguous
        else -> byKey[key]?.let { (cid, cx) -> KeyResolution.Mapped(cid, cx, contextsByConcept.getValue(cid)) } ?: KeyResolution.Unmapped
    }

    /** The context of an evidence row's key, or null when it is not mapped (it then cannot count as evidence). */
    fun cx(key: SrsKey): String? = (resolve(key) as? KeyResolution.Mapped)?.cx

    /** Every key of one concept, used to query its as-of evidence rows. */
    fun keys(cid: String): List<SrsKey> =
        byKey.filterValues { it.first == cid }.keys.sortedWith(compareBy({ it.stack }, { it.item }, { it.mode }))

    private companion object {
        const val PROBLEMS_SHOWN = 5
    }
}

object ConceptIds {
    private val ID = Regex("^[a-z0-9]{1,6}$")
    val SOURCE = Regex("^[a-z0-9._-]{1,39}/[a-z0-9._-]{1,100}$")
    val FP = Regex("^[0-9a-f]{64}$")
    val REVISION = Regex("^[0-9a-f]{40}$")

    fun valid(id: String): Boolean = ID.matches(id)
}
