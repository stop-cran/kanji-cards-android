package io.github.stopcran.kanji.core.content

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipInputStream

/** Reads a GitHub archive zip with hard limits (zip-slip, zip bombs, entry count); see [ContentStaging] for the on-disk form. */
object SafeZip {
    data class Limits(
        val maxEntries: Int = 20_000,
        val maxFileBytes: Long = 2L * 1024 * 1024,
        /** Scene images are small by contract (<= 100 KiB in the content validator); a larger one is hostile or broken. */
        val maxImageBytes: Long = 150L * 1024,
        val maxAudioBytes: Long = 512L * 1024,
        /** Retained (wanted) bytes; for staging this is also the on-disk storage budget of one attempt. */
        val maxTotalBytes: Long = 64L * 1024 * 1024,
        /** Everything inflated from the archive, including entries we skip; bounds CPU spent on a hostile zip. */
        val maxInflatedBytes: Long = 100L * 1024 * 1024,
    )

    /** Receives the wanted entries of [scan]; written bytes have already been counted against every limit. */
    internal interface Sink {
        fun open(relative: String): OutputStream
        fun close(relative: String, out: OutputStream, size: Long)
    }

    private val allowedFolders = setOf("kanji", "words", "articles", "strokes", "counters", "grammar", "scenes", "listening",
        "curriculum", "listening-tasks", "reading")

    /** Returns repo-relative path -> bytes for manifest.json and the content folders; the archive's top-level folder is stripped. */
    fun read(input: InputStream, limits: Limits = Limits()): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        scan(input, limits, sink = object : Sink {
            override fun open(relative: String): OutputStream = ByteArrayOutputStream()
            override fun close(relative: String, out: OutputStream, size: Long) {
                result[relative] = (out as ByteArrayOutputStream).toByteArray()
            }
        })
        return result
    }

    /**
     * Streams every entry once, enforcing all limits on the actually inflated bytes (never on declared ZIP sizes).
     * [checkpoint] runs between chunks so a caller can abandon a long archive (for example on cancellation).
     */
    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "ThrowsCount", "LoopWithTooManyJumpStatements", "TooGenericExceptionCaught")
    internal fun scan(input: InputStream, limits: Limits, checkpoint: () -> Unit = {}, sink: Sink) {
        val budget = Budget(limits)
        var entries = 0
        val buffer = ByteArray(8192)
        ZipInputStream(input).use { zip ->
            while (true) {
                checkpoint()
                val entry = zip.nextEntry ?: break
                if (++entries > limits.maxEntries) throw ContentException("Archive has too many entries")
                if (entry.isDirectory) continue
                val name = entry.name
                if (name.contains('\\') || name.startsWith("/") || name.split('/').any { it == ".." }) {
                    throw ContentException("Unsafe path in archive: $name")
                }
                val relative = name.substringAfter('/', missingDelimiterValue = "")
                val wanted = relative.isNotEmpty() && isWanted(relative)
                val limit = if (wanted) limitFor(relative, limits) else Long.MAX_VALUE
                val out = if (wanted) sink.open(relative) else null
                val size = try {
                    budget.copy(zip, buffer, limit, out, checkpoint)
                } catch (error: Throwable) {
                    if (out != null) runCatching { out.close() }
                    throw error
                }
                if (out == null) continue
                budget.total += size
                sink.close(relative, out, size)
            }
        }
    }

    /** Running totals shared across entries; [copy] counts every inflated chunk, including skipped entries. */
    private class Budget(private val limits: Limits) {
        var total = 0L
        private var inflated = 0L

        @Suppress("ThrowsCount")
        fun copy(zip: InputStream, buffer: ByteArray, limit: Long, out: OutputStream?, checkpoint: () -> Unit): Long {
            var size = 0L
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) return size
                inflated += n
                if (inflated > limits.maxInflatedBytes) throw ContentException("Archive is too large")
                size += n
                if (size > limit) throw ContentException("File in archive exceeds size limit")
                if (out != null) {
                    if (total + size > limits.maxTotalBytes) throw ContentException("Archive is too large")
                    out.write(buffer, 0, n)
                }
                checkpoint()
            }
        }
    }
    private fun limitFor(relative: String, limits: Limits): Long = when {
        relative.startsWith("images/") || relative.startsWith("task-images/") || relative.startsWith("reading-images/") ->
            limits.maxImageBytes
        relative.startsWith("audio/") || relative.startsWith("task-audio/") -> limits.maxAudioBytes
        else -> limits.maxFileBytes
    }

    private fun isWanted(relative: String): Boolean {
        if (relative == "manifest.json") return true
        val parts = relative.split('/')
        if (parts.size != 2 || parts[1].isEmpty()) return false
        return parts[0] in allowedFolders || (parts[0] in setOf("images", "task-images", "reading-images") && parts[1].endsWith(".webp")) ||
            (parts[0] in setOf("audio", "task-audio") && parts[1].endsWith(".ogg"))
    }
}
