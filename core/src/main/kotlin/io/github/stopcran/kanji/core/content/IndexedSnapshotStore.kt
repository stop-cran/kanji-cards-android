package io.github.stopcran.kanji.core.content

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/**
 * Disk staging of one complete indexed package set (#149; format v1 of the content repository's
 * `docs/content-packages.md`, reference consumer `verify_package_set`).
 *
 * Only a [PackageIndex.Bound] can be staged, so every path is already tied to the commit-pinned `manifest.json`. Each
 * archive is checked against its index entry (size and SHA-256 of the exact bytes, entries equal to its list, stored or
 * deflated only, declared and actual sizes, exact-byte file hashes) and every file against the manifest's own hashing
 * rule while it streams to disk. Nothing becomes visible unless every package passes: the result is an offline-complete
 * [Snapshot] whose read-through [Snapshot.files] lets the parser read one file at a time, so no whole-content byte map
 * is ever built. The snapshot is not the active content: Room's import transaction is, and the caller closes the
 * snapshot (deleting it) after that transaction commits or fails.
 *
 * Disk budget: extracted bytes are capped by [Limits.maxSnapshotBytes] and archive bytes by [Limits.maxArchiveBytes],
 * both enforced on actual bytes. They default to the format's set limits (512 MiB each) and are independent of the
 * monolithic ZIP's 64 MiB retained-content ceiling ([SafeZip.Limits.maxTotalBytes]).
 */
class IndexedSnapshotStore(private val root: File, private val limits: Limits = Limits()) {
    data class Limits(
        val maxSnapshotBytes: Long = PackageIndex.SET_MAX_INFLATED,
        val maxArchiveBytes: Long = PackageIndex.SET_MAX_COMPRESSED,
        val maxSnapshotEntries: Int = PackageIndex.SET_MAX_ENTRIES,
    )

    /**
     * Verifies and extracts every package of [bound]; [archive] supplies each package's local archive file. Any failure,
     * including an exception from [checkpoint] (called before each archive, entry and chunk), deletes the attempt and rethrows.
     */
    @Suppress("TooGenericExceptionCaught")
    fun stage(bound: PackageIndex.Bound, archive: (PackageIndex.Package) -> File, checkpoint: () -> Unit = {}): Snapshot {
        val directory = newAttempt()
        try {
            val verifier = PackageSnapshotVerifier(bound.manifest, PackageSnapshotVerifier.Limits(maxSnapshotBytes = limits.maxSnapshotBytes))
            val stored = HashMap<String, Stored>()
            var compressed = 0L
            for (p in bound.index.packages) {
                checkpoint()
                val file = archive(p)
                compressed += file.length()
                reject(compressed > limits.maxArchiveBytes) { "Indexed snapshot archives exceed their disk budget" }
                checkArchive(p, file, checkpoint)
                extract(p, file, verifier, Target(directory, stored, checkpoint))
                reject(stored.size > limits.maxSnapshotEntries) { "Indexed snapshot has too many entries" }
            }
            verifier.requireComplete()
            return Snapshot(directory, bound, stored)
        } catch (error: Throwable) {
            release(directory)
            throw error
        }
    }

    /** Removes staging attempts (for example after process death) that no open [Snapshot] in this process owns. */
    fun sweepAbandoned(): Int {
        val children = root.listFiles() ?: return 0
        return children.count { child ->
            attemptName.matches(child.name) && child.absolutePath !in active &&
                Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS) && removeDirectory(child)
        }
    }

    /** A complete, verified package set on disk, valid until [close]. */
    class Snapshot internal constructor(
        val directory: File,
        val bound: PackageIndex.Bound,
        private val stored: Map<String, Stored>,
    ) : Closeable {
        @Volatile private var closed = false

        val manifest: ManifestInventory get() = bound.manifest

        /** Extracted bytes on disk. */
        val stagedBytes: Long = stored.values.sumOf { it.size }

        /**
         * Read-through, uncached view keyed by manifest path. A file that cannot be read back exactly throws [IOException]
         * (never a missing value), so a damaged snapshot fails the import instead of becoming a per-file content problem.
         */
        val files: Map<String, ByteArray> = object : AbstractMap<String, ByteArray>() {
            override val size: Int get() = stored.size
            override val keys: Set<String> get() = stored.keys
            override fun containsKey(key: String): Boolean = key in stored
            override fun get(key: String): ByteArray? = stored[key]?.let(::load)
            override val entries: Set<Map.Entry<String, ByteArray>>
                get() = object : AbstractSet<Map.Entry<String, ByteArray>>() {
                    override val size: Int get() = stored.size
                    override fun iterator(): Iterator<Map.Entry<String, ByteArray>> =
                        stored.entries.asSequence().map { (path, file) ->
                            object : Map.Entry<String, ByteArray> {
                                override val key = path
                                override val value: ByteArray get() = load(file)
                            }
                        }.iterator()
                }
        }

        private fun load(file: Stored): ByteArray {
            if (closed) throw IOException("Indexed snapshot was closed")
            val bytes = file.file.readBytes()
            if (bytes.size.toLong() != file.size) throw IOException("Indexed snapshot changed on disk")
            return bytes
        }

        override fun close() {
            if (closed) return
            closed = true
            release(directory)
        }
    }

    internal class Stored(val file: File, val size: Long)

    private class Target(val directory: File, val stored: MutableMap<String, Stored>, val checkpoint: () -> Unit)

    private fun newAttempt(): File {
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("Cannot create indexed snapshot directory")
        val directory = File(root, ATTEMPT_PREFIX + UUID.randomUUID())
        if (!directory.mkdir()) throw IOException("Cannot create indexed snapshot attempt")
        active += directory.absolutePath
        return directory
    }

    /** Size and exact-byte SHA-256 against the index, before the ZIP structure is trusted at all. */
    private fun checkArchive(p: PackageIndex.Package, file: File, checkpoint: () -> Unit) {
        val length = file.length()
        reject(length > PackageIndex.PACKAGE_MAX_COMPRESSED || length != p.compressedBytes) {
            "${p.id}: archive size $length does not match the index"
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        file.inputStream().use { input ->
            while (true) {
                checkpoint()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        reject(hex(digest.digest()) != p.sha256) { "${p.id}: archive sha256 does not match the index" }
    }

    private fun extract(p: PackageIndex.Package, file: File, verifier: PackageSnapshotVerifier, target: Target) {
        val expected = p.files.associateBy { it.path }
        val seen = HashSet<String>()
        var inflated = 0L
        try {
            ZipInputStream(file.inputStream().buffered(BUFFER)).use { zip ->
                while (true) {
                    target.checkpoint()
                    val entry = zip.nextEntry ?: break
                    reject(seen.size >= expected.size) { "${p.id}: archive has more entries than the ${expected.size} the index lists" }
                    val item = checkEntry(p, entry, expected, seen)
                    inflated += copyEntry(p, zip, item, verifier.open(p.id, item.path), target)
                    reject(inflated > PackageIndex.PACKAGE_MAX_INFLATED) { "${p.id}: ${item.path} size does not match the index" }
                }
            }
        } catch (error: ZipException) {
            throw ContentException("${p.id}: not a valid ZIP archive: ${error.message}", error)
        } catch (error: java.io.EOFException) {
            throw ContentException("${p.id}: archive is truncated", error)
        }
        reject(seen.size != expected.size) { "${p.id}: archive has ${seen.size} entries, index lists ${expected.size}" }
    }

    private fun checkEntry(
        p: PackageIndex.Package,
        entry: ZipEntry,
        expected: Map<String, PackageIndex.FileEntry>,
        seen: MutableSet<String>,
    ): PackageIndex.FileEntry {
        val path = PackageIndex.checkPath(entry.name)
        val item = expected[path]
        reject(item == null || !seen.add(path)) { "${p.id}: unexpected or duplicate entry $path" }
        reject(entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
            "${p.id}: $path uses unsupported encryption/compression"
        }
        // A streamed entry without sizes in its local header (data descriptor) reports -1 and is rejected too.
        reject(entry.size != checkNotNull(item).bytes) { "${p.id}: $path declares ${entry.size} bytes, index lists ${item.bytes}" }
        return item
    }

    /** Reads at most the listed size plus one byte, so a forged header cannot make the client inflate more. */
    private fun copyEntry(
        p: PackageIndex.Package,
        zip: InputStream,
        item: PackageIndex.FileEntry,
        check: PackageSnapshotVerifier.FileCheck,
        target: Target,
    ): Long {
        val limit = minOf(item.bytes, p.kind.maxFileBytes(item.path)) + 1
        val raw = MessageDigest.getInstance("SHA-256")
        val file = File(target.directory, "%06d.bin".format(target.stored.size + 1))
        var size = 0L
        val buffer = ByteArray(BUFFER)
        val input = DigestInputStream(zip, raw)
        FileOutputStream(file).use { out ->
            var n = 0
            // Reads never pass the limit, so a body longer than listed stops at exactly listed + 1 bytes.
            while (size < limit && n >= 0) {
                target.checkpoint()
                n = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - size).toInt())
                if (n > 0) size += n
                if (n > 0 && size <= item.bytes) {
                    check.update(buffer, 0, n)
                    out.write(buffer, 0, n)
                }
            }
        }
        target.stored[item.path] = Stored(file, size)
        reject(size != item.bytes) { "${p.id}: ${item.path} size does not match the index" }
        reject(hex(raw.digest()) != item.sha256) { "${p.id}: ${item.path} sha256 does not match the index" }
        check.finish()
        return size
    }

    private inline fun reject(condition: Boolean, message: () -> String) {
        if (condition) throw ContentException(message())
    }

    private companion object {
        const val ATTEMPT_PREFIX = "indexed-"
        const val BUFFER = 64 * 1024
        val attemptName = Regex("indexed-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val storedName = Regex("[0-9]{6}\\.bin")
        val active: MutableSet<String> = ConcurrentHashMap.newKeySet()

        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        fun release(directory: File) {
            try {
                removeDirectory(directory)
            } finally {
                active -= directory.absolutePath
            }
        }

        /** Deletes only stored files and then the directory; an unexpected entry keeps the directory in place. */
        fun removeDirectory(directory: File): Boolean {
            directory.listFiles()?.forEach {
                if (storedName.matches(it.name) && Files.isRegularFile(it.toPath(), LinkOption.NOFOLLOW_LINKS)) it.delete()
            }
            return directory.delete()
        }
    }
}
