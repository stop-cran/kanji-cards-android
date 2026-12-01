package io.github.stopcran.kanji.core.content

import java.security.MessageDigest

/**
 * Every file declared by a commit-pinned `manifest.json`, with the package kind and hashing rule of its section.
 *
 * The manifest fetched at the pinned commit is the trust anchor for indexed package snapshots (#68/#149): package
 * archives are untrusted transport, and each extracted file must match this inventory exactly. Rules follow the
 * content repository's reference consumer (`tools/content_packages.py` `parse_manifest`/`manifest_entries`).
 */
class ManifestInventory private constructor(
    val manifestBytes: ByteArray,
    /** Raw SHA-256 of the exact manifest bytes, which a package index must declare for its commit. */
    val manifestSha256: String,
    val contentVersion: String,
    val entries: Map<String, Expected>,
) {
    enum class Hashing { LfNormalized, Raw }

    /** [kind] is null for sections this client does not know; their files may ship in any package but must match raw. */
    data class Expected(val sha256: String, val hashing: Hashing, val kind: PackageIndex.Kind?)

    /** Declared content paths plus `manifest.json` itself: the exact union all packages must provide. */
    val requiredPaths: Set<String> get() = entries.keys + MANIFEST

    private class Section(val kind: PackageIndex.Kind, val hashing: Hashing, val folders: Set<String>)

    companion object {
        const val MANIFEST = "manifest.json"

        private val hashPattern = Regex("[0-9a-f]{64}")

        private val sections = mapOf(
            "files" to Section(PackageIndex.Kind.Core, Hashing.LfNormalized, setOf("kanji", "words", "articles", "strokes", "counters", "grammar")),
            "scenes" to Section(PackageIndex.Kind.Core, Hashing.LfNormalized, setOf("scenes")),
            "listening" to Section(PackageIndex.Kind.Core, Hashing.LfNormalized, setOf("listening")),
            "curriculum" to Section(PackageIndex.Kind.Core, Hashing.LfNormalized, setOf("curriculum")),
            "listeningTasks" to Section(PackageIndex.Kind.Core, Hashing.LfNormalized, setOf("listening-tasks")),
            "reading" to Section(PackageIndex.Kind.Core, Hashing.LfNormalized, setOf("reading")),
            "images" to Section(PackageIndex.Kind.Images, Hashing.Raw, setOf("images")),
            "listeningTaskImages" to Section(PackageIndex.Kind.Images, Hashing.Raw, setOf("task-images")),
            "readingImages" to Section(PackageIndex.Kind.Images, Hashing.Raw, setOf("reading-images")),
            "audio" to Section(PackageIndex.Kind.Audio, Hashing.Raw, setOf("audio")),
            "listeningTaskAudio" to Section(PackageIndex.Kind.Audio, Hashing.Raw, setOf("task-audio")),
        )

        /** Strict: invalid JSON, an unsafe or colliding path, a misplaced file or an invalid hash rejects the manifest. */
        fun of(manifestBytes: ByteArray): ManifestInventory {
            reject(manifestBytes.size > PackageIndex.MAX_MANIFEST_BYTES) { "manifest.json exceeds the size limit" }
            val root = StrictJson.parse(manifestBytes, MANIFEST) as? StrictJson.Obj
            val contentVersion = (root?.fields?.get("contentVersion") as? StrictJson.Str)?.value
                ?: throw ContentException("manifest.json: missing contentVersion")
            val entries = LinkedHashMap<String, Expected>()
            val seen = HashMap<String, String>()
            for ((name, value) in checkNotNull(root).fields) {
                if (value !is StrictJson.Obj) continue
                val section = sections[name]
                value.fields.forEach { (path, hash) ->
                    PackageIndex.checkPath(path)
                    val sha = (hash as? StrictJson.Str)?.value
                    reject(path == MANIFEST || sha == null || !hashPattern.matches(sha)) { "manifest $name: invalid entry '$path'" }
                    reject(section != null && path.substringBefore('/') !in section.folders) {
                        "manifest $name: $path is outside ${section?.folders?.sorted()?.joinToString()}"
                    }
                    seen.put(PackageIndex.collisionKey(path), path)?.let { throw ContentException("manifest lists $path and $it, which collide") }
                    entries[path] = Expected(checkNotNull(sha), section?.hashing ?: Hashing.Raw, section?.kind)
                }
            }
            return ManifestInventory(manifestBytes.copyOf(), ContentParser.rawSha256(manifestBytes), contentVersion, entries)
        }

        private inline fun reject(condition: Boolean, message: () -> String) {
            if (condition) throw ContentException(message())
        }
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
        /** Bounds `manifest.json` (16 MiB in format v1); other files are bounded by their package kind. */
        val maxFileBytes: Long = 16L * 1024 * 1024,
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
            val manifest = path == ManifestInventory.MANIFEST
            val expected = inventory.entries[path]?.sha256 ?: inventory.manifestSha256
            if (digest.hex() != expected) {
                throw ContentException(
                    if (manifest) "packaged manifest.json differs from the commit's manifest.json"
                    else "$path: content does not match manifest.json",
                )
            }
            verified += path
        }
    }
}
