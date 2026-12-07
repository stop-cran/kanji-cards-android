package io.github.stopcran.kanji.core.concept

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/** A registered mapping artifact (docs/CONCEPT-MAPS.md): a `:core` resource with its SHA-256. */
@Serializable
data class RegisteredArtifact(
    val mv: String,
    val source: String,
    val domain: String,
    val resource: String,
    val sha256: String,
    /** At most one active `mv` per (source, domain) in a build; older artifacts stay registered for replay. */
    val active: Boolean = true,
)

/**
 * One append-only effective-content approval `(n, mv, source, domain, branch, fp)` (docs/CONCEPT-FP.md). One approval
 * revision `n` may approve several tuples; entries are non-decreasing in `n` and distinct in (source, domain, branch) per `n`.
 */
@Serializable
data class ApprovalEntry(val n: Int, val mv: String, val source: String, val domain: String, val branch: String, val fp: String)

@Serializable
data class RegistryFile(val artifacts: List<RegisteredArtifact> = emptyList(), val approvals: List<ApprovalEntry> = emptyList())

/** The result of resolving a session's capture: `mv` is null whenever any part fails to verify. */
data class RegistryResolution(val ar: Int?, val mv: String?, val index: ConceptIndex?)

/**
 * The bundled mapping/approval registry (docs/C2-POLICIES.md §2.3–§2.4). An empty registry has no `ar`: callers then
 * omit `shadow_capture` and treat the session as unverified. Test registries are injected only by harnesses.
 */
class ConceptRegistry(val file: RegistryFile, private val bytes: (String) -> ByteArray?) {
    /** The build's approval revision: the largest `n`, or null for an empty registry. */
    val ar: Int? = file.approvals.maxOfOrNull { it.n }

    private val indexes = HashMap<String, ConceptIndex?>()

    fun problems(): List<String> = buildList {
        val ns = file.approvals.map { it.n }
        if (ns.any { it !in 1..MAX_AR }) add("approval n out of range")
        if (ns.zipWithNext().any { (a, b) -> b < a }) add("approval n decreasing")
        file.approvals.groupBy { it.n }.filterValues { e -> e.map { Triple(it.source, it.domain, it.branch) }.toSet().size < e.size }
            .forEach { (n, _) -> add("approval $n repeats a source/domain/branch") }
        val mvs = file.artifacts.map { it.mv }
        if (mvs.size != mvs.toSet().size) add("duplicate mv")
        file.artifacts.filter { it.active }.groupBy { it.source to it.domain }.filterValues { it.size > 1 }
            .forEach { (k, _) -> add("two active mv for ${k.first}/${k.second}") }
        file.artifacts.filter { !ConceptIds.valid(it.mv) || !SHA.matches(it.sha256) }.forEach { add("invalid artifact ${it.mv}") }
        file.approvals.filter { a -> file.artifacts.none { it.mv == a.mv && it.source == a.source && it.domain == a.domain } }
            .forEach { add("approval ${it.n} names an unregistered artifact") }
        file.approvals.filter { !ConceptIds.FP.matches(it.fp) || it.branch.isEmpty() }.forEach { add("invalid approval ${it.n}") }
    }

    /** Resolves the active mapping for a capture at this build's [ar]. */
    fun resolve(source: String?, domain: String, branch: String?, fp: String?): RegistryResolution =
        resolveAt(ar, source, domain, branch, fp)

    /** As [resolve], restricted to approvals with `n <= ar` (replay uses the archived registry at the capture's `ar`). */
    fun resolveAt(ar: Int?, source: String?, domain: String, branch: String?, fp: String?): RegistryResolution {
        if (ar == null) return RegistryResolution(null, null, null)
        val unresolved = RegistryResolution(ar, null, null)
        if (source == null || branch == null || fp == null) return unresolved
        val artifact = file.artifacts.singleOrNull { it.active && it.source == source && it.domain == domain } ?: return unresolved
        if (!approved(ApprovalEntry(ar, artifact.mv, source, domain, branch, fp))) return unresolved
        val index = index(artifact) ?: return unresolved
        return RegistryResolution(ar, artifact.mv, index)
    }

    /**
     * Whether [entry]'s `fp` is approved for its `mv`/source/domain/branch at revision `entry.n` (an `ar`);
     * lookback under another approved `fp` of the same `mv` stays verified.
     */
    fun approved(entry: ApprovalEntry): Boolean =
        file.approvals.any { it.n <= entry.n && it == entry.copy(n = it.n) }

    /** The validated index of a registered artifact, or null when its resource is missing, hash-failing or invalid. */
    fun index(mv: String): ConceptIndex? = file.artifacts.singleOrNull { it.mv == mv }?.let(::index)

    private fun index(artifact: RegisteredArtifact): ConceptIndex? = synchronized(indexes) {
        indexes.getOrPut(artifact.mv) {
            val data = bytes(artifact.resource) ?: return@getOrPut null
            if (sha256(data) != artifact.sha256) return@getOrPut null
            val parsed = runCatching { json.decodeFromString(ConceptArtifact.serializer(), data.decodeToString()) }.getOrNull()
            parsed?.takeIf { it.mv == artifact.mv && it.source == artifact.source && it.domain == artifact.domain && it.problems().isEmpty() }
                ?.let(::ConceptIndex)
        }
    }

    companion object {
        const val MAX_AR = 999_999
        const val RESOURCE = "concept/registry.json"
        private val SHA = Regex("^[0-9a-f]{64}$")
        private val json = Json { ignoreUnknownKeys = false }

        fun sha256(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

        fun parse(text: String, bytes: (String) -> ByteArray?): ConceptRegistry =
            ConceptRegistry(json.decodeFromString(RegistryFile.serializer(), text), bytes)

        /** The registry bundled with this build; resources are read from the `:core` jar. */
        val bundled: ConceptRegistry by lazy {
            val loader = ConceptRegistry::class.java.classLoader
            fun read(path: String): ByteArray? = loader.getResourceAsStream(path)?.use { it.readBytes() }
            parse(requireNotNull(read(RESOURCE)) { "Missing $RESOURCE" }.decodeToString(), ::read)
        }
    }
}
