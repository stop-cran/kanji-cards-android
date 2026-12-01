package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentException
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.IndexedSnapshotStore
import io.github.stopcran.kanji.core.content.Manifest
import io.github.stopcran.kanji.core.content.ManifestInventory
import io.github.stopcran.kanji.core.content.PackageIndex
import io.github.stopcran.kanji.core.content.UnsupportedIndexVersionException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Random
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Indexed package sets (#149) against the #68 format v1 fixtures, synthetic sets and, opt-in, a real release set. */
class IndexedSnapshotImportTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun resource(path: String): File = File(checkNotNull(javaClass.getResource("/content-packages/$path")).toURI())

    private fun stageDirectory(dir: File, store: IndexedSnapshotStore = IndexedSnapshotStore(temp.newFolder())): IndexedSnapshotStore.Snapshot {
        val source = Json.parseToJsonElement(File(dir, "source.json").readText()).jsonObject
        val bound = PackageIndex.parse(File(dir, PackageIndex.FILE_NAME).readBytes()).bind(
            source.getValue("repository").jsonPrimitive.content,
            source.getValue("commit").jsonPrimitive.content,
            ManifestInventory.of(File(dir, ManifestInventory.MANIFEST).readBytes()),
        )
        return store.stage(bound, { File(dir, it.archive) })
    }

    @Test
    fun formatFixtureStagesByteExactlyAndParses() {
        val root = temp.newFolder("store")
        stageDirectory(resource("fixture-v1"), IndexedSnapshotStore(root)).use { snapshot ->
            assertEquals(9, snapshot.files.size)
            val card = checkNotNull(snapshot.files["words/日本.md"])
            assertTrue("packages carry exact blobs, so the CRLF card stays CRLF", card.decodeToString().contains("\r\n"))
            assertTrue(snapshot.files.getValue(ManifestInventory.MANIFEST).contentEquals(resource("fixture-v1/manifest.json").readBytes()))
            // The format fixture's cards are stubs; the parser must still accept the verified snapshot as its input.
            assertEquals("127c6f0839abbec5", ContentParser.parse(snapshot.files).manifest.contentVersion)
        }
        assertTrue("a closed snapshot leaves nothing behind", root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun everyNegativeFormatFixtureIsRejectedWithItsExpectedError() {
        val cases = resource("negative-v1").listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }
        assertEquals(9, cases.size)
        val root = temp.newFolder("store")
        cases.forEach { case ->
            val expected = File(case, "EXPECTED_ERROR.txt").readText().trim()
            val error = assertThrows(case.name, ContentException::class.java) { stageDirectory(case, IndexedSnapshotStore(root)).close() }
            assertTrue("${case.name}: '${error.message}' should contain '$expected'", error.message.orEmpty().contains(expected))
            // Only a newer format version may fall back to the legacy archive (#69); every other rejection keeps old content.
            assertEquals(case.name, case.name == "unsupported-index-version", error is UnsupportedIndexVersionException)
        }
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    private fun smallFiles(): Map<String, ByteArray> {
        val words = listOf("あか", "あお", "しろ").associate { "words/$it.md" to word(it, "images/$it.webp") }
        val images = listOf("あか", "あお", "しろ").withIndex().associate { (i, n) -> "images/$n.webp" to webp(SMALL_IMAGE, i.toLong()) }
        return words + images + (ManifestInventory.MANIFEST to manifest(words, images))
    }

    private fun smallSet(files: Map<String, ByteArray> = smallFiles()): PackageSetFixture = PackageSetFixture.write(temp.newFolder(), files)

    @Test
    fun synthesizedSetStagesAndAClosedSnapshotCannotBeRead() {
        val set = smallSet()
        val store = IndexedSnapshotStore(temp.newFolder("store"))
        val snapshot = store.stage(set.bound(), set::archive)
        assertEquals(7, snapshot.files.size)
        assertEquals(3, ContentParser.parse(snapshot.files).images.size)
        snapshot.close()
        assertFalse(snapshot.directory.exists())
        assertThrows(IOException::class.java) { snapshot.files["words/あか.md"] }
    }

    @Test
    fun indexBindsOnlyToItsCommitRepositoryAndManifest() {
        val set = smallSet()
        assertThrows(ContentException::class.java) { set.bound(commit = "f".repeat(40)) }
        assertThrows(ContentException::class.java) { set.bound(repository = "other/content") }
        val otherManifest = set.manifest.decodeToString().replace("\"v\"", "\"w\"").toByteArray()
        val other = ManifestInventory.of(otherManifest)
        assertThrows(ContentException::class.java) { set.index.bind(PackageSetFixture.REPOSITORY, PackageSetFixture.COMMIT, other) }
    }

    @Test
    fun manifestHasItsOwnLimitAboveTheCorePerFileCap() {
        val files = smallFiles()
        // JSON whitespace keeps the manifest valid while taking it past the 2 MiB core cap (#68, bac24a95).
        val manifest = files.getValue(ManifestInventory.MANIFEST) + ByteArray(3 * 1024 * 1024) { ' '.code.toByte() }
        assertTrue(manifest.size > PackageIndex.Kind.Core.maxFileBytes && manifest.size <= PackageIndex.MAX_MANIFEST_BYTES)
        val set = smallSet(files + (ManifestInventory.MANIFEST to manifest))
        IndexedSnapshotStore(temp.newFolder("store")).stage(set.bound(), set::archive).use { snapshot ->
            assertTrue(snapshot.files.getValue(ManifestInventory.MANIFEST).contentEquals(manifest))
            assertEquals(3, ContentParser.parse(snapshot.files).images.size)
        }
    }

    /** Replaces package [id]'s archive with [write]'s ZIP, keeping the index's file list, and returns the new bound index. */
    private fun withArchive(set: PackageSetFixture, id: String, write: (ZipOutputStream) -> Unit): Pair<PackageIndex.Bound, (PackageIndex.Package) -> File> {
        val raw = File(set.directory, "$id.raw").also { f -> ZipOutputStream(f.outputStream()).use(write) }
        return withArchiveBytes(set, id, raw.readBytes())
    }

    private fun withArchiveBytes(set: PackageSetFixture, id: String, bytes: ByteArray): Pair<PackageIndex.Bound, (PackageIndex.Package) -> File> {
        val sha = PackageSetFixture.sha256(bytes)
        val name = "$id-${sha.take(16)}.zip"
        File(set.directory, name).writeBytes(bytes)
        val index = Json.parseToJsonElement(set.indexBytes.decodeToString()).jsonObject
        val packages = index.getValue("packages").jsonArray.map { p ->
            if (p.jsonObject.getValue("id").jsonPrimitive.content != id) p
            else JsonObject(
                p.jsonObject + mapOf(
                    "archive" to JsonPrimitive(name),
                    "sha256" to JsonPrimitive(sha),
                    "compressedBytes" to JsonPrimitive(bytes.size),
                ),
            )
        }
        val patched = JsonObject(index + ("packages" to JsonArray(packages))).toString().toByteArray()
        val bound = PackageIndex.parse(patched).bind(PackageSetFixture.REPOSITORY, PackageSetFixture.COMMIT, set.inventory)
        return bound to { p: PackageIndex.Package -> File(set.directory, p.archive) }
    }

    private fun ZipOutputStream.stored(name: String, bytes: ByteArray) {
        putNextEntry(
            ZipEntry(name).apply {
                method = ZipEntry.STORED
                size = bytes.size.toLong()
                compressedSize = bytes.size.toLong()
                crc = CRC32().apply { update(bytes) }.value
            },
        )
        write(bytes)
        closeEntry()
    }

    @Test
    fun archiveStructureMustEqualItsIndexEntry() {
        val files = smallFiles()
        val set = smallSet(files)
        val images = set.index.packages.single { it.kind == PackageIndex.Kind.Images }
        val bodies = images.files.map { it.path }
        val body = { path: String -> files.getValue(path).copyOf() }
        val root = temp.newFolder("store")
        val store = IndexedSnapshotStore(root)
        fun rejects(expected: String, write: (ZipOutputStream) -> Unit) {
            val (bound, archive) = withArchive(set, images.id, write)
            val error = assertThrows(ContentException::class.java) { store.stage(bound, archive).close() }
            assertTrue("'${error.message}' should contain '$expected'", error.message.orEmpty().contains(expected))
        }
        rejects("more entries") { zip -> bodies.forEach { zip.stored(it, body(it)) }; zip.stored("images/extra.webp", webp(SMALL_IMAGE, 9)) }
        rejects("entries, index lists") { zip -> bodies.drop(1).forEach { zip.stored(it, body(it)) } }
        rejects("images/': unsafe file name") { zip ->
            zip.putNextEntry(ZipEntry("images/")); zip.closeEntry(); bodies.forEach { zip.stored(it, body(it)) }
        }
        rejects("declares -1 bytes") { zip -> bodies.forEach { zip.putNextEntry(ZipEntry(it)); zip.write(body(it)); zip.closeEntry() } }
        rejects("sha256 does not match the index") { zip ->
            bodies.forEach { zip.stored(it, body(it).also { b -> if (it == bodies.first()) b[b.size - 1] = (b.last() + 1).toByte() }) }
        }

        // A duplicate entry, written under a placeholder name of the same length and renamed in the raw bytes.
        val first = bodies.first()
        val placeholder = first.dropLast(6) + "#.webp"
        val raw = File(set.directory, "dup.raw").also { f ->
            ZipOutputStream(f.outputStream()).use { zip -> bodies.forEach { zip.stored(it, body(it)) }; zip.stored(placeholder, body(first)) }
        }.readBytes()
        val renamed = String(raw, Charsets.ISO_8859_1).replace(
            String(placeholder.toByteArray(), Charsets.ISO_8859_1), String(first.toByteArray(), Charsets.ISO_8859_1),
        ).toByteArray(Charsets.ISO_8859_1)
        val (bound, archive) = withArchiveBytes(set, images.id, renamed)
        assertThrows(ContentException::class.java) { store.stage(bound, archive).close() }
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun aggregateAndArchiveBudgetsApplyToActualBytes() {
        val set = smallSet()
        val total = set.bound().index.packages.sumOf { p -> p.files.sumOf { it.bytes } }
        val archives = set.archives.values.sumOf { it.length() }
        val root = temp.newFolder("store")
        val snapshotBudget = IndexedSnapshotStore(root, IndexedSnapshotStore.Limits(maxSnapshotBytes = total - 1))
        assertTrue(assertThrows(ContentException::class.java) { snapshotBudget.stage(set.bound(), set::archive) }.message.orEmpty().contains("disk budget"))
        val archiveBudget = IndexedSnapshotStore(root, IndexedSnapshotStore.Limits(maxArchiveBytes = archives - 1))
        assertTrue(assertThrows(ContentException::class.java) { archiveBudget.stage(set.bound(), set::archive) }.message.orEmpty().contains("disk budget"))
        val entryBudget = IndexedSnapshotStore(root, IndexedSnapshotStore.Limits(maxSnapshotEntries = 6))
        assertTrue(assertThrows(ContentException::class.java) { entryBudget.stage(set.bound(), set::archive) }.message.orEmpty().contains("too many entries"))
        assertTrue(root.listFiles().orEmpty().isEmpty())
        IndexedSnapshotStore(root, IndexedSnapshotStore.Limits(maxSnapshotBytes = total, maxArchiveBytes = archives, maxSnapshotEntries = 7))
            .stage(set.bound(), set::archive).close()
    }

    @Test
    fun cancellationDeletesTheAttemptAndSweepKeepsOpenSnapshots() {
        val set = smallSet()
        val root = temp.newFolder("store")
        val store = IndexedSnapshotStore(root)
        var calls = 0
        assertThrows(CancellationException::class.java) {
            store.stage(set.bound(), set::archive) { if (++calls == CANCEL_AFTER) throw CancellationException("cancelled") }
        }
        assertTrue(root.listFiles().orEmpty().isEmpty())

        val stale = File(root, "indexed-${UUID.randomUUID()}").apply { mkdirs(); File(this, "000001.bin").writeText("old") }
        val unrelated = File(root, "keep-me").apply { mkdirs() }
        store.stage(set.bound(), set::archive).use { open ->
            assertEquals(1, store.sweepAbandoned())
            assertFalse(stale.exists())
            assertTrue(open.directory.exists())
            assertTrue(unrelated.exists())
            assertEquals(3, ContentParser.parse(open.files).images.size)
        }
    }

    /**
     * #149's measurable requirement: a complete indexed snapshot beyond the monolithic 64 MiB retained-content ceiling
     * (each archive within its own 40 MiB limit) stages, parses and yields every media file to an importer in a JVM whose
     * heap is smaller than both the ceiling and the content, so no whole-content byte map can have been built.
     */
    @Test
    fun snapshotBeyondMonolithicCeilingActivatesInAHeapSmallerThanItsContent() {
        val dir = temp.newFolder("large")
        val names = LargeSet.names(LARGE_WORDS)
        val words = names.associate { "words/$it.md" to word(it, "images/$it.webp") }
        val imageHashes = names.withIndex().associate { (i, n) -> "images/$n.webp" to ContentParser.rawSha256(LargeSet.image(i)) }
        val manifest = Json.encodeToString(Manifest.serializer(), Manifest(1, "large", words.mapValues { ContentParser.sha256(it.value) }, imageHashes))
            .toByteArray()
        val half = names.size / 2
        val set = PackageSetFixture.write(
            dir, manifest,
            listOf(
                "core-01" to words.map { (path, bytes) -> PackageSetFixture.Body(path) { bytes } },
                "images-01" to (0 until half).map { i -> PackageSetFixture.Body("images/${names[i]}.webp") { LargeSet.image(i) } },
                "images-02" to (half until names.size).map { i -> PackageSetFixture.Body("images/${names[i]}.webp") { LargeSet.image(i) } },
            ),
        )
        File(dir, ManifestInventory.MANIFEST).writeBytes(manifest)
        val total = set.index.packages.sumOf { p -> p.files.sumOf { it.bytes } }
        assertTrue("$total bytes should exceed the monolithic ceiling", total > MONOLITHIC_CEILING)
        set.archives.values.forEach { assertTrue(it.length() <= PackageIndex.PACKAGE_MAX_COMPRESSED) }

        val java = File(System.getProperty("java.home"), "bin/java").path
        val command = listOf(
            java, "-Xmx${PROBE_HEAP_MIB}m", "-cp", System.getProperty("java.class.path"), IndexedImportProbe::class.java.name,
            temp.newFolder("store").path, dir.path,
        )
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertTrue("probe timed out", process.waitFor(PROBE_TIMEOUT_MINUTES, TimeUnit.MINUTES))
        assertEquals(output, 0, process.exitValue())
        val (heap, bytes, images) = Regex("ACTIVATED heap=(\\d+) bytes=(\\d+) images=(\\d+)").find(output)?.destructured
            ?: throw AssertionError(output)
        assertTrue("probe heap $heap", heap.toLong() < MONOLITHIC_CEILING && heap.toLong() < total)
        assertEquals(total, bytes.toLong())
        assertEquals(names.size, images.toInt())
        println("Indexed snapshot of $total bytes activated with a $heap-byte heap")
    }

    /**
     * Opt-in acceptance against a real package set from the content repository's builder (#68) or release workflow (#69).
     * [PACKAGE_SET_ENV] is either a directory holding `manifest.json` and `packages/` or a flat directory of release assets
     * whose trusted `manifest.json` (the exact blob at the index's commit) is given by [MANIFEST_ENV].
     */
    @Test
    fun realPackageSetStagesAndParsesWhenProvided() {
        val dir = System.getenv(PACKAGE_SET_ENV)?.let(::File)
        assumeTrue("$PACKAGE_SET_ENV not set", dir != null && dir.isDirectory)
        val set = checkNotNull(dir)
        val packages = File(set, "packages").takeIf { it.isDirectory } ?: set
        val manifestFile = System.getenv(MANIFEST_ENV)?.let(::File) ?: File(set, ManifestInventory.MANIFEST)
        val index = PackageIndex.parse(File(packages, PackageIndex.FILE_NAME).readBytes())
        val commit = System.getenv(COMMIT_ENV) ?: index.commit
        val bound = index.bind(REAL_REPOSITORY, commit, ManifestInventory.of(manifestFile.readBytes()))
        IndexedSnapshotStore(temp.newFolder("store")).stage(bound, { File(packages, it.archive) }).use { snapshot ->
            assertEquals(bound.manifest.requiredPaths.size, snapshot.files.size)
            val parsed = ContentParser.parse(snapshot.files)
            assertTrue(parsed.kanji.isNotEmpty() && parsed.words.isNotEmpty())
            var media = 0L
            parsed.images.values.forEach { media += it.size }
            parsed.audio.values.forEach { media += it.size }
            println(
                "REAL_PACKAGE_SET commit=$commit contentVersion=${index.contentVersion} packages=${index.packages.size} " +
                    "files=${snapshot.files.size} bytes=${snapshot.stagedBytes} kanji=${parsed.kanji.size} words=${parsed.words.size} " +
                    "images=${parsed.images.size} audio=${parsed.audio.size} mediaBytes=$media problems=${parsed.problems.size}",
            )
        }
    }

    companion object {
        const val MONOLITHIC_CEILING = 64L * 1024 * 1024
        const val SMALL_IMAGE = 2048
        const val LARGE_WORDS = 460
        const val CANCEL_AFTER = 5
        const val PROBE_HEAP_MIB = 32
        const val PROBE_TIMEOUT_MINUTES = 5L
        const val PACKAGE_SET_ENV = "KANJI_CARDS_PACKAGE_SET"
        const val MANIFEST_ENV = "KANJI_CARDS_PACKAGE_MANIFEST"
        const val COMMIT_ENV = "KANJI_CARDS_PACKAGE_COMMIT"
        const val REAL_REPOSITORY = "stop-cran/learning-japanese"

        fun word(name: String, image: String) =
            "---\nword: $name\nreading: $name\ntitle: thing\nkanji: []\nimage: $image\nimage_scene: A scene\n---\n\n# $name\n".toByteArray()

        /** A WebP envelope of exactly [total] bytes with a seeded, incompressible body. */
        fun webp(total: Int, seed: Long): ByteArray {
            val bytes = ByteArray(total)
            Random(seed).nextBytes(bytes)
            "RIFF".toByteArray().copyInto(bytes)
            val riff = total - 8
            (0..3).forEach { bytes[4 + it] = ((riff shr (8 * it)) and 0xFF).toByte() }
            "WEBP".toByteArray().copyInto(bytes, 8)
            return bytes
        }

        fun manifest(words: Map<String, ByteArray>, images: Map<String, ByteArray>): ByteArray = Json.encodeToString(
            Manifest.serializer(),
            Manifest(1, "v", words.mapValues { ContentParser.sha256(it.value) }, images.mapValues { ContentParser.rawSha256(it.value) }),
        ).toByteArray()
    }
}

/** Deterministic large-set bodies, regenerated on demand by both the test and the child JVM. */
object LargeSet {
    private const val KANA = "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわ"

    fun names(count: Int): List<String> = (0 until count).map { "${KANA[it / KANA.length]}${KANA[it % KANA.length]}" }

    fun image(index: Int): ByteArray = IndexedSnapshotImportTest.webp(ContentParser.MAX_IMAGE_BYTES, index.toLong())
}

/**
 * Child-JVM entry for the large-set test: stages the set, parses it and reads every verified media file back through the
 * parser's read-through views, as Room insertion does, then reports its own maximum heap.
 */
object IndexedImportProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args[1])
        val inventory = ManifestInventory.of(File(dir, ManifestInventory.MANIFEST).readBytes())
        val bound = PackageIndex.parse(File(dir, PackageIndex.FILE_NAME).readBytes())
            .bind(PackageSetFixture.REPOSITORY, PackageSetFixture.COMMIT, inventory)
        IndexedSnapshotStore(File(args[0])).stage(bound, { File(dir, it.archive) }).use { snapshot ->
            val parsed = ContentParser.parse(snapshot.files)
            check(parsed.problems.isEmpty()) { parsed.problems.take(5).toString() }
            var images = 0
            parsed.images.forEach { (path, bytes) ->
                check(ContentParser.rawSha256(bytes) == inventory.entries.getValue(path).sha256) { "Imported $path differs" }
                images++
            }
            println("ACTIVATED heap=${Runtime.getRuntime().maxMemory()} bytes=${snapshot.stagedBytes} images=$images")
        }
    }
}
