package io.github.stopcran.kanji.core.content

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/**
 * Verified package archives on disk, keyed by the raw SHA-256 of their bytes, so unchanged packages can be reused
 * across revisions. A hit only proves the bytes match the digest a target index asks for; their files must still be
 * checked against that target's commit-pinned [ManifestInventory] before use.
 *
 * Not thread-safe: callers serialize access (ContentSync's lock); [retainOnly] also removes unfinished writes.
 */
class PackageBlobStore(private val dir: File) {
    fun file(sha256: String): File = File(dir, requireDigest(sha256))

    /** Streams [input] to disk, keeping it only when it is at most [maxBytes] and matches [sha256]. */
    fun put(sha256: String, input: InputStream, maxBytes: Long): File {
        val target = file(sha256)
        dir.mkdirs()
        val temp = File(dir, "$TEMP_PREFIX${UUID.randomUUID()}")
        try {
            val actual = FileOutputStream(temp).use { out ->
                hashStream(input, maxBytes) { buffer, n -> out.write(buffer, 0, n) }.also { out.fd.sync() }
            }
            if (actual != sha256) throw ContentException("Package digest mismatch")
            move(temp, target)
            return target
        } finally {
            temp.delete()
        }
    }

    /** The stored archive if its bytes still hash to [sha256]; a corrupt copy is deleted and treated as absent. */
    fun get(sha256: String): File? {
        val target = file(sha256)
        if (!target.isFile) return null
        if (target.inputStream().use { hashStream(it, Long.MAX_VALUE) { _, _ -> } } == sha256) return target
        target.delete()
        return null
    }

    /**
     * Deletes every stored archive outside [keep]. Blobs are only a download cache (active content and captured media live
     * in Room), so a caller may drop non-target blobs before fetching a new set to stay within one set's disk budget.
     */
    fun retainOnly(keep: Set<String>) {
        keep.forEach(::requireDigest)
        dir.listFiles()?.forEach { if (it.name !in keep) it.deleteRecursively() }
    }

    private fun move(temp: File, target: File) {
        try {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val TEMP_PREFIX = "tmp-"
        const val BUFFER = 64 * 1024
        val digestPattern = Regex("[0-9a-f]{64}")

        fun requireDigest(sha256: String): String {
            require(digestPattern.matches(sha256)) { "Not a SHA-256 digest" }
            return sha256
        }

        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

        /** Raw SHA-256 of [input], rejecting more than [maxBytes]; [sink] sees every chunk. */
        fun hashStream(input: InputStream, maxBytes: Long, sink: (ByteArray, Int) -> Unit): String {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER)
            var size = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                size += n
                if (size > maxBytes) throw ContentException("Package exceeds $maxBytes bytes")
                digest.update(buffer, 0, n)
                sink(buffer, n)
            }
            return hex(digest.digest())
        }
    }
}
