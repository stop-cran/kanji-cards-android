package io.github.stopcran.kanji.core.content

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/**
 * Every file declared by a commit-pinned `manifest.json`, with the hashing rule its section uses.
 *
 * The manifest fetched at the pinned commit is the trust anchor for indexed package snapshots (#68/#149): package
 * archives are untrusted transport, and each extracted file must match this inventory exactly.
 */
class ManifestInventory private constructor(
    val manifestBytes: ByteArray,
    /** Raw SHA-256 of the exact manifest bytes, which a package index must declare for its commit. */
    val manifestSha256: String,
    val entries: Map<String, Expected>,
) {
    enum class Hashing { LfNormalized, Raw }

    data class Expected(val sha256: String, val hashing: Hashing)

    /** Declared content paths plus `manifest.json` itself: the exact union all packages must provide. */
    val requiredPaths: Set<String> get() = entries.keys + MANIFEST

    companion object {
        const val MANIFEST = "manifest.json"

        private val json = Json { ignoreUnknownKeys = true }
        private val hashPattern = Regex("[0-9a-f]{64}")

        private val sections = listOf(
            "files" to Hashing.LfNormalized,
            "images" to Hashing.Raw,
            "scenes" to Hashing.LfNormalized,
            "listening" to Hashing.LfNormalized,
            "audio" to Hashing.Raw,
            "curriculum" to Hashing.LfNormalized,
            "listeningTasks" to Hashing.LfNormalized,
            "listeningTaskAudio" to Hashing.Raw,
            "listeningTaskImages" to Hashing.Raw,
            "reading" to Hashing.LfNormalized,
            "readingImages" to Hashing.Raw,
        )

        /** Strict: any malformed section, unsafe path, invalid hash or conflicting declaration rejects the manifest. */
        fun of(manifestBytes: ByteArray): ManifestInventory {
            val root = parseRoot(manifestBytes)
            val entries = LinkedHashMap<String, Expected>()
            for ((section, hashing) in sections) {
                val value = root[section] ?: continue
                val map = value as? JsonObject ?: throw ContentException("manifest.$section must be an object")
                map.forEach { (path, hash) -> declare(entries, section, path, hash, hashing) }
            }
            return ManifestInventory(manifestBytes.copyOf(), ContentParser.rawSha256(manifestBytes), entries)
        }

        private fun parseRoot(bytes: ByteArray): JsonObject {
            val root = try {
                json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (e: IllegalArgumentException) {
                throw ContentException("manifest.json is invalid: ${e.message}", e)
            } catch (e: java.nio.charset.CharacterCodingException) {
                throw ContentException("manifest.json is not valid UTF-8", e)
            }
            reject(root !is JsonObject) { "manifest.json must be an object" }
            return root as JsonObject
        }

        private fun declare(entries: MutableMap<String, Expected>, section: String, path: String, hash: JsonElement, hashing: Hashing) {
            val sha = (hash as? JsonPrimitive)?.takeIf { it.isString && hashPattern.matches(it.content) }?.content
                ?: throw ContentException("manifest.$section: invalid SHA-256 for $path")
            reject(!isSafePath(path) || path == MANIFEST) { "manifest.$section: unsafe path $path" }
            val expected = Expected(sha, hashing)
            val previous = entries.putIfAbsent(path, expected)
            reject(previous != null && previous != expected) { "manifest declares $path with conflicting hashes" }
        }

        private inline fun reject(condition: Boolean, message: () -> String) {
            if (condition) throw ContentException(message())
        }

        internal fun isSafePath(path: String): Boolean =
            path.isNotEmpty() && !path.startsWith("/") && !path.contains('\\') && !path.contains('\u0000') &&
                path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}

/** Incremental SHA-256 with the manifest's hashing rules; LF normalisation matches [ContentParser.sha256] across chunk splits. */
class ContentDigest(private val hashing: ManifestInventory.Hashing) {
    private val digest = MessageDigest.getInstance("SHA-256")
    private var pendingCr = false

    fun update(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset) {
        if (hashing == ManifestInventory.Hashing.Raw) {
            digest.update(buffer, offset, length)
            return
        }
        var start = offset
        val end = offset + length
        if (pendingCr && length > 0) {
            pendingCr = false
            if (buffer[start] != LF) digest.update(CR)
        }
        for (i in start until end) {
            if (buffer[i] == CR && (i + 1 == end || buffer[i + 1] == LF)) {
                digest.update(buffer, start, i - start)
                start = i + 1
                if (i + 1 == end) pendingCr = true
            }
        }
        digest.update(buffer, start, end - start)
    }

    fun hex(): String {
        if (pendingCr) {
            digest.update(CR)
            pendingCr = false
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val CR = '\r'.code.toByte()
        const val LF = '\n'.code.toByte()
    }
}

/**
 * Checks that the files extracted from all packages are exactly the manifest inventory: no extra or duplicate paths,
 * every hash matching, and `manifest.json` byte-identical to the pinned anchor. Any failure rejects the whole snapshot.
 */
class PackageSnapshotVerifier(
    private val inventory: ManifestInventory,
    private val limits: Limits = Limits(),
) {
    /**
     * Budget for one complete indexed snapshot. Deliberately independent of [SafeZip.Limits.maxTotalBytes]: the monolithic
     * ZIP's 64 MiB compatibility ceiling must not cap an indexed snapshot, which is verified while streaming to disk.
     */
    data class Limits(
        val maxFileBytes: Long = 2L * 1024 * 1024,
        val maxSnapshotBytes: Long = 512L * 1024 * 1024,
    )

    private val owners = HashMap<String, String>()
    private val verified = HashSet<String>()

    /** Extracted bytes accepted so far across all packages. */
    var snapshotBytes = 0L
        private set

    /** Starts checking one package entry; reject before its bytes are staged if the path is unexpected or repeated. */
    fun open(packageName: String, path: String): FileCheck {
        if (path != ManifestInventory.MANIFEST && path !in inventory.entries) {
            throw ContentException("Package $packageName contains undeclared file $path")
        }
        owners.putIfAbsent(path, packageName)?.let { throw ContentException("$path appears in both $it and $packageName") }
        val hashing = inventory.entries[path]?.hashing ?: ManifestInventory.Hashing.Raw
        return FileCheck(packageName, path, ContentDigest(hashing))
    }

    fun verify(packageName: String, path: String, bytes: ByteArray) = open(packageName, path).apply { update(bytes) }.finish()

    /** Throws unless every required path was provided and verified. */
    fun requireComplete() {
        val missing = inventory.requiredPaths - verified
        if (missing.isNotEmpty()) throw ContentException("Packages are missing ${missing.size} declared file(s), e.g. ${missing.sorted().first()}")
    }

    inner class FileCheck internal constructor(
        private val packageName: String,
        val path: String,
        private val digest: ContentDigest,
    ) {
        private var finished = false
        private var fileBytes = 0L

        fun update(buffer: ByteArray, offset: Int = 0, length: Int = buffer.size - offset) {
            check(!finished) { "File check already finished" }
            fileBytes += length
            snapshotBytes += length
            if (fileBytes > limits.maxFileBytes) throw ContentException("Package $packageName: $path exceeds the file size limit")
            if (snapshotBytes > limits.maxSnapshotBytes) throw ContentException("Indexed snapshot exceeds its disk budget")
            digest.update(buffer, offset, length)
        }

        fun finish() {
            check(!finished) { "File check already finished" }
            finished = true
            val expected = inventory.entries[path]?.sha256 ?: inventory.manifestSha256
            if (digest.hex() != expected) throw ContentException("Package $packageName: hash mismatch for $path")
            verified += path
        }
    }
}
