package io.github.stopcran.kanji.data

import android.util.Log
import io.github.stopcran.kanji.core.content.ContentException
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.ContentStaging
import io.github.stopcran.kanji.core.content.IndexedSnapshotStore
import io.github.stopcran.kanji.core.content.ManifestInventory
import io.github.stopcran.kanji.core.content.PackageBlobStore
import io.github.stopcran.kanji.core.content.PackageIndex
import io.github.stopcran.kanji.core.content.ParsedContent
import io.github.stopcran.kanji.core.content.RepoSource
import io.github.stopcran.kanji.core.content.UnsupportedIndexVersionException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream

/**
 * A parsed, fully verified candidate snapshot whose media are read lazily from its staging directory. It must stay open
 * until the Room replacement transaction has read it, and be closed afterwards (success, rejection or failure).
 */
internal class StagedContent(
    val parsed: ParsedContent,
    private val resource: Closeable,
    private val verifyReads: () -> Unit,
    private val onActivated: () -> Unit,
) : Closeable {
    /** Throws when a lazy read failed on disk; call inside the replacement transaction, before it commits. */
    fun verifyReads() = verifyReads.invoke()

    /** Housekeeping after this snapshot became the active content (never before: blobs are a cache, not authority). */
    fun activated() = onActivated()

    override fun close() = resource.close()
}

/**
 * Downloads and verifies one complete snapshot for a resolved commit. A published package set (release `content-<sha>`)
 * is preferred; it is accepted only when its untrusted index binds to the commit-pinned `manifest.json` and every
 * package verifies, so a failure can never yield a mixed snapshot. Without a resolved commit, or when the commit has no
 * index (404) or an index version this client does not understand, the legacy branch/commit archive is used.
 *
 * Disk budget (independent of the legacy 64 MiB retained / 48 MiB compressed archive caps): package blobs are limited to
 * the target set ([PackageIndex.SET_MAX_COMPRESSED]) and one staged snapshot to [PackageIndex.SET_MAX_INFLATED]; a free
 * space preflight fails retryably before downloading. Callers serialize all use (ContentSync's lock).
 */
internal class ContentFetcher(
    private val http: ContentHttp,
    private val stagingRoot: File,
    private val packageRoot: File = File(stagingRoot, PACKAGE_DIR),
    private val usableSpace: (File) -> Long = { it.usableSpace },
) {
    private val blobs = PackageBlobStore(packageRoot)

    @Suppress("TooGenericExceptionCaught") // cleanup, then rethrow
    suspend fun fetch(source: RepoSource, head: String?): StagedContent {
        val job = currentCoroutineContext()[Job]
        ContentStaging.sweepAbandoned(stagingRoot)
        IndexedSnapshotStore(stagingRoot).sweepAbandoned()
        val staged = head?.let { fetchIndexed(source, it, job) } ?: fetchArchive(source, head, job)
        try {
            currentCoroutineContext().ensureActive()
        } catch (cancelled: Throwable) {
            staged.close()
            throw cancelled
        }
        return staged
    }

    private fun fetchIndexed(source: RepoSource, head: String, job: Job?): StagedContent? {
        val indexBytes = readSmall(source.packageAssetUrl(head, PackageIndex.FILE_NAME), PackageIndex.MAX_INDEX_BYTES, job)
            ?: return null
        val index = try {
            PackageIndex.parse(indexBytes)
        } catch (_: UnsupportedIndexVersionException) {
            return null
        }
        val manifest = readSmall(source.pinnedManifestUrl(head), PackageIndex.MAX_MANIFEST_BYTES, job)
            ?: throw ContentException("manifest.json is missing at $head")
        val bound = index.bind(source.id, head, ManifestInventory.of(manifest))
        val targets = bound.index.packages.mapTo(hashSetOf()) { it.sha256 }
        blobs.retainOnly(targets)
        preflight(bound.index)
        var reused = 0
        bound.index.packages.forEach { p ->
            job?.ensureActive()
            if (blobs.get(p.sha256) != null) {
                reused++
            } else {
                download(source.packageAssetUrl(head, p.archive), job, missing = "Package ${p.id} is missing") {
                    blobs.put(p.sha256, it, p.compressedBytes)
                }
            }
        }
        Log.i(TAG, "Indexed set ${source.id}@$head: ${bound.index.packages.size} packages verified, $reused reused")
        val snapshot = IndexedSnapshotStore(stagingRoot).stage(bound, { blobs.file(it.sha256) }, { job?.ensureActive() })
        return parse(snapshot, verifyReads = {}, onActivated = {}) { snapshot.files }
    }

    private fun fetchArchive(source: RepoSource, head: String?, job: Job?): StagedContent {
        val url = head?.let(source::commitZipUrl) ?: source.zipUrl
        Log.i(TAG, "Archive fallback for ${source.id}@${head ?: source.branch}")
        val staged = download(url, job, missing = "Repository or branch not found (or private)") { input ->
            ContentStaging.stage(CappedInputStream(input), stagingRoot, checkpoint = { job?.ensureActive() })
        }
        // A commit without a published set no longer needs cached packages once this snapshot is active.
        val clearBlobs = if (head != null) ({ blobs.retainOnly(emptySet()) }) else ({})
        return parse(staged, staged::verifyReads, clearBlobs) { staged.files }
    }

    @Suppress("TooGenericExceptionCaught") // cleanup, then rethrow
    private fun parse(resource: Closeable, verifyReads: () -> Unit, onActivated: () -> Unit, files: () -> Map<String, ByteArray>) =
        try {
            StagedContent(ContentParser.parse(files(), SceneImages::problem).also { verifyReads() }, resource, verifyReads, onActivated)
        } catch (failure: Throwable) {
            resource.close()
            throw failure
        }

    private fun preflight(index: PackageIndex) {
        val missing = index.packages.filterNot { blobs.file(it.sha256).isFile }.sumOf { it.compressedBytes }
        val inflated = index.packages.sumOf { it.inflatedBytes }
        // Staged files, then roughly the same again for the Room rows and journal, plus headroom for the rest of the app.
        val needed = missing + 2 * inflated + SPACE_RESERVE
        stagingRoot.mkdirs()
        val free = usableSpace(stagingRoot)
        if (free < needed) throw IOException("Not enough storage for the content update: need $needed bytes, $free free")
    }

    /** Small JSON documents; null for 404 so a missing index selects the archive fallback. */
    private fun readSmall(url: String, maxBytes: Long, job: Job?): ByteArray? =
        http.open(url, emptyMap(), CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS).use { r ->
            if (r.code == HTTP_NOT_FOUND) return null
            if (r.code !in HTTP_OK) throw IOException("HTTP ${r.code}")
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(BUFFER)
            val input = Checkpointed(r.body, job)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > maxBytes) throw ContentException("$url exceeds $maxBytes bytes")
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }

    private fun <T> download(url: String, job: Job?, missing: String, block: (InputStream) -> T): T =
        http.open(url, emptyMap(), CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS).use { r ->
            if (r.code == HTTP_NOT_FOUND) throw ContentException(missing)
            if (r.code !in HTTP_OK) throw IOException("HTTP ${r.code}")
            block(Checkpointed(r.body, job))
        }

    /** Lets cancellation interrupt a long body between reads. */
    private class Checkpointed(input: InputStream, private val job: Job?) : FilterInputStream(input) {
        override fun read(): Int {
            job?.ensureActive()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            job?.ensureActive()
            return super.read(b, off, len)
        }
    }

    /** The legacy whole-repository archive keeps its compressed cap; package sets are bounded by their index instead. */
    internal class CappedInputStream(private val inner: InputStream) : FilterInputStream(inner) {
        private var total = 0L

        override fun read(): Int = inner.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { if (it > 0) count(it) }
        private fun count(n: Int) {
            total += n
            if (total > MAX_ARCHIVE_BYTES) throw ContentException("Archive is too large")
        }
    }

    companion object {
        const val PACKAGE_DIR = "packages"
        const val MAX_ARCHIVE_BYTES = 48L * 1024 * 1024
        const val SPACE_RESERVE = 32L * 1024 * 1024
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val HTTP_NOT_FOUND = 404
        private val HTTP_OK = 200..299
        private const val BUFFER = 64 * 1024
        private const val TAG = "ContentFetcher"
    }
}
