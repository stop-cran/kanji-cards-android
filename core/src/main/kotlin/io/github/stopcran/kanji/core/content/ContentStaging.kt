package io.github.stopcran.kanji.core.content

import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Bounded, private on-disk staging of one downloaded archive.
 *
 * Each attempt owns a fresh `attempt-<uuid>` directory below the staging root and writes only regular files named by entry
 * index (`000001.bin`), never by archive path, so archive names cannot address the filesystem. Every limit of
 * [SafeZip.Limits] applies to the streamed bytes; [SafeZip.Limits.maxTotalBytes] is the attempt's storage budget.
 * Staged files are never the active snapshot (that lives in Room), so removing an abandoned attempt cannot affect accepted
 * content. Cleanup deletes only files that match the staging name patterns, without following links.
 */
object ContentStaging {
    private const val ATTEMPT_PREFIX = "attempt-"
    private val attemptName = Regex("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val stagedName = Regex("[0-9]{6}\\.bin")
    private val active: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /**
     * Streams [input] into a new attempt directory below [root]. Any failure, including an exception from [checkpoint]
     * (for example coroutine cancellation), removes everything this attempt wrote before rethrowing.
     */
    @Suppress("TooGenericExceptionCaught")
    fun stage(
        input: InputStream,
        root: File,
        limits: SafeZip.Limits = SafeZip.Limits(),
        checkpoint: () -> Unit = {},
        output: (File) -> OutputStream = { FileOutputStream(it) },
    ): StagedArchive {
        val directory = newAttempt(root)
        val index = LinkedHashMap<String, StagedArchive.Entry>()
        var next = 0
        try {
            SafeZip.scan(input, limits, checkpoint, object : SafeZip.Sink {
                private val opened = HashMap<String, File>()

                override fun open(relative: String): OutputStream {
                    val file = File(directory, "%06d.bin".format(++next))
                    opened[relative] = file
                    return output(file)
                }

                override fun close(relative: String, out: OutputStream, size: Long) {
                    out.close()
                    val file = checkNotNull(opened.remove(relative))
                    if (file.length() != size) throw IOException("Content staging write was incomplete")
                    // A duplicate archive path replaces the earlier entry, as the in-memory reader does.
                    index.put(relative, StagedArchive.Entry(file, size))?.let { deleteStaged(it.file) }
                }
            })
        } catch (error: Throwable) {
            release(directory)
            throw error
        }
        return StagedArchive(directory, index)
    }

    private fun newAttempt(root: File): File {
        if (!root.isDirectory && !root.mkdirs() && !root.isDirectory) throw IOException("Cannot create content staging directory")
        val directory = File(root, ATTEMPT_PREFIX + UUID.randomUUID())
        if (!directory.mkdir()) throw IOException("Cannot create content staging attempt")
        active += directory.absolutePath
        return directory
    }

    /** Removes abandoned attempts (for example after process death) that no live [StagedArchive] in this process owns. */
    fun sweepAbandoned(root: File): Int {
        val children = root.listFiles() ?: return 0
        return children.count { child ->
            child.name.matches(attemptName) && child.absolutePath !in active &&
                Files.isDirectory(child.toPath(), LinkOption.NOFOLLOW_LINKS) && removeDirectory(child)
        }
    }

    internal fun release(directory: File) {
        try {
            removeDirectory(directory)
        } finally {
            active -= directory.absolutePath
        }
    }

    /** Deletes only staged files and then the directory itself; any unexpected entry keeps the directory in place. */
    private fun removeDirectory(directory: File): Boolean {
        directory.listFiles()?.forEach { if (it.name.matches(stagedName)) deleteStaged(it) }
        return directory.delete()
    }

    private fun deleteStaged(file: File) {
        if (Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) file.delete()
    }
}

/**
 * Staged archive contents as a read-through [files] map: lookups read one file from disk and nothing is cached, so the
 * parser no longer needs every raw archive file in memory at once. Close it to delete the attempt directory.
 */
class StagedArchive internal constructor(
    val directory: File,
    private val index: Map<String, Entry>,
) : Closeable {
    internal data class Entry(val file: File, val size: Long)

    @Volatile private var closed = false
    @Volatile private var readFailure: IOException? = null

    /** Total bytes written to disk for retained entries. */
    val stagedBytes: Long = index.values.sumOf { it.size }

    val files: Map<String, ByteArray> = object : AbstractMap<String, ByteArray>() {
        override val size: Int get() = index.size
        override val keys: Set<String> get() = index.keys
        override fun containsKey(key: String): Boolean = key in index
        override fun get(key: String): ByteArray? = index[key]?.let(::load)
        override val entries: Set<Map.Entry<String, ByteArray>>
            get() = object : AbstractSet<Map.Entry<String, ByteArray>>() {
                override val size: Int get() = index.size
                override fun iterator(): Iterator<Map.Entry<String, ByteArray>> =
                    index.entries.asSequence().map { (path, entry) ->
                        object : Map.Entry<String, ByteArray> {
                            override val key = path
                            override val value: ByteArray get() = load(entry) ?: ByteArray(0)
                        }
                    }.iterator()
            }
    }
    /**
     * Rethrows the first failed read. A missing or changed staged file must fail the whole import rather than surface as an
     * ordinary per-file content problem, which the parser would otherwise tolerate.
     */
    fun verifyReads() {
        readFailure?.let { throw it }
        if (closed) throw IOException("Content staging was closed")
    }

    override fun close() {
        if (closed) return
        closed = true
        ContentStaging.release(directory)
    }

    private fun load(entry: Entry): ByteArray? {
        if (closed) return fail(IOException("Content staging was closed"))
        val bytes = try {
            entry.file.readBytes()
        } catch (error: IOException) {
            return fail(error)
        }
        if (bytes.size.toLong() != entry.size) return fail(IOException("Staged content changed on disk"))
        return bytes
    }

    private fun fail(error: IOException): ByteArray? {
        if (readFailure == null) readFailure = error
        return null
    }
}
