package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentDigest
import io.github.stopcran.kanji.core.content.ContentException
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.ManifestInventory
import io.github.stopcran.kanji.core.content.ManifestInventory.Hashing
import io.github.stopcran.kanji.core.content.PackageBlobStore
import io.github.stopcran.kanji.core.content.PackageSnapshotVerifier
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PackageSnapshotTest {
    private val text = "---\nkanji: 日\n---\r\nbody\r\n".toByteArray()
    private val image = byteArrayOf(1, 13, 10, 2)
    private val task = "{\"a\":1}\r\n".toByteArray()
    private val manifest = """
        {"schemaVersion":1,"contentVersion":"1",
         "files":{"kanji/日.md":"${ContentParser.sha256(text)}"},
         "images":{"images/日.webp":"${ContentParser.rawSha256(image)}"},
         "listeningTasks":{"listening-tasks/a.json":"${ContentParser.sha256(task)}"}}
    """.trimIndent().toByteArray()
    private val inventory = ManifestInventory.of(manifest)

    @Test
    fun streamingDigestMatchesWholeFileHashesAtEverySplit() {
        listOf("a\r\nb", "\r\r\n", "\r", "x\r", "\r\n\r\n", "\n\r", "plain").map { it.toByteArray() }.forEach { input ->
            for (split in 0..input.size) {
                val lf = ContentDigest(Hashing.LfNormalized).apply {
                    update(input, 0, split)
                    update(input, split, input.size - split)
                }
                assertEquals(String(input), ContentParser.sha256(input), lf.hex())
                val raw = ContentDigest(Hashing.Raw).apply {
                    update(input, 0, split)
                    update(input, split, input.size - split)
                }
                assertEquals(ContentParser.rawSha256(input), raw.hex())
            }
        }
    }

    @Test
    fun indexedSnapshotBeyondMonolithicCeilingVerifiesWhileStreamingWithinItsOwnBudget() {
        val monolithicCeiling = 64L * 1024 * 1024
        val fileSize = 7 * 256 * 1024 // 1.75 MiB, within the per-file limit
        val count = 40 // 70 MiB in total
        val chunk = 64 * 1024
        fun stream(index: Int, sink: (ByteArray, Int) -> Unit) {
            val buffer = ByteArray(chunk)
            var offset = 0
            while (offset < fileSize) {
                val length = minOf(chunk, fileSize - offset)
                for (j in 0 until length) buffer[j] = ((offset + j) * 31 + index * 7).toByte()
                sink(buffer, length)
                offset += length
            }
        }
        val audio = (0 until count).associate { i ->
            val digest = ContentDigest(Hashing.Raw)
            stream(i) { buffer, length -> digest.update(buffer, 0, length) }
            "audio/a$i.mp3" to digest.hex()
        }
        val big = """{"schemaVersion":1,"contentVersion":"1","audio":{${audio.entries.joinToString(",") { "\"${it.key}\":\"${it.value}\"" }}}}"""
            .toByteArray()
        val bigInventory = ManifestInventory.of(big)
        fun verifyAll(verifier: PackageSnapshotVerifier) {
            verifier.verify("core", "manifest.json", big)
            for (i in 0 until count) {
                val check = verifier.open("audio-${i % 4}", "audio/a$i.mp3")
                stream(i) { buffer, length -> check.update(buffer, 0, length) }
                check.finish()
            }
            verifier.requireComplete()
        }

        val verifier = PackageSnapshotVerifier(bigInventory)
        verifyAll(verifier)
        assertTrue(verifier.snapshotBytes > monolithicCeiling)

        val tight = PackageSnapshotVerifier(bigInventory, PackageSnapshotVerifier.Limits(maxSnapshotBytes = monolithicCeiling))
        assertTrue(assertThrows(ContentException::class.java) { verifyAll(tight) }.message.orEmpty().contains("disk budget"))
        val smallFiles = PackageSnapshotVerifier(bigInventory, PackageSnapshotVerifier.Limits(maxFileBytes = fileSize - 1L))
        assertTrue(assertThrows(ContentException::class.java) { verifyAll(smallFiles) }.message.orEmpty().contains("file size limit"))
    }

    @Test
    fun inventoryUsesEachSectionsHashingAndAnchorsExactManifestBytes() {
        assertEquals(Hashing.LfNormalized, inventory.entries.getValue("kanji/日.md").hashing)
        assertEquals(Hashing.Raw, inventory.entries.getValue("images/日.webp").hashing)
        assertEquals(Hashing.LfNormalized, inventory.entries.getValue("listening-tasks/a.json").hashing)
        assertEquals(ContentParser.rawSha256(manifest), inventory.manifestSha256)
        assertEquals(setOf("kanji/日.md", "images/日.webp", "listening-tasks/a.json", "manifest.json"), inventory.requiredPaths)
    }

    @Test
    fun inventoryRejectsUnsafeOrAmbiguousDeclarations() {
        val hash = "0".repeat(64)
        val version = "\"contentVersion\":\"1\""
        listOf(
            """{$version,"files":{"../x.md":"$hash"}}""",
            """{$version,"files":{"kanji//x.md":"$hash"}}""",
            """{$version,"files":{"manifest.json":"$hash"}}""",
            """{$version,"files":{"kanji/x.md":"ABC"}}""",
            """{$version,"files":{"images/x.webp":"$hash"}}""",
            """{$version,"files":{"kanji/X.md":"$hash"},"other":{"kanji/x.md":"$hash"}}""",
            """{$version,"files":{"kanji/x.md":"$hash","kanji/x.md":"$hash"}}""",
            """{"files":{"kanji/x.md":"$hash"}}""",
            """[]""",
        ).forEach { bad ->
            assertThrows(bad, ContentException::class.java) { ManifestInventory.of(bad.toByteArray()) }
        }
    }

    @Test
    fun completeExactPackageSetVerifies() {
        val verifier = PackageSnapshotVerifier(inventory)
        verifier.verify("core", "manifest.json", manifest)
        verifier.verify("core", "kanji/日.md", text.decodeToString().replace("\r\n", "\n").toByteArray())
        verifier.verify("media", "images/日.webp", image)
        verifier.open("tasks", "listening-tasks/a.json").apply {
            update(task, 0, 8)
            update(task, 8, task.size - 8)
        }.finish()
        verifier.requireComplete()
    }

    @Test
    fun extraDuplicateMissingOrMismatchedFilesRejectTheSnapshot() {
        assertThrows(ContentException::class.java) { PackageSnapshotVerifier(inventory).open("core", "kanji/extra.md") }
        PackageSnapshotVerifier(inventory).apply {
            verify("core", "kanji/日.md", text)
            assertThrows(ContentException::class.java) { open("other", "kanji/日.md") }
        }
        PackageSnapshotVerifier(inventory).apply {
            verify("core", "manifest.json", manifest)
            verify("core", "kanji/日.md", text)
            verify("media", "images/日.webp", image)
            assertThrows(ContentException::class.java) { requireComplete() }
        }
        assertThrows(ContentException::class.java) {
            PackageSnapshotVerifier(inventory).verify("media", "images/日.webp", byteArrayOf(1, 10, 2))
        }
        assertThrows(ContentException::class.java) {
            PackageSnapshotVerifier(inventory).verify("core", "kanji/日.md", "changed".toByteArray())
        }
        assertThrows(ContentException::class.java) {
            PackageSnapshotVerifier(inventory).verify("core", "manifest.json", manifest + '\n'.code.toByte())
        }
    }

    @Test
    fun blobStoreKeepsOnlyVerifiedArchivesAndCollectsUnreferencedOnes() {
        val dir = Files.createTempDirectory("packages").toFile()
        try {
            val store = PackageBlobStore(dir)
            val a = "package a".toByteArray()
            val b = "package b".toByteArray()
            val shaA = ContentParser.rawSha256(a)
            val shaB = ContentParser.rawSha256(b)
            store.put(shaA, a.inputStream(), maxBytes = 100)
            store.put(shaB, b.inputStream(), maxBytes = 100)
            assertArrayEquals(a, store.get(shaA)!!.readBytes())

            assertThrows(ContentException::class.java) { store.put(shaA, b.inputStream(), maxBytes = 100) }
            assertArrayEquals(a, store.get(shaA)!!.readBytes())
            val shaC = ContentParser.rawSha256("c".repeat(10).toByteArray())
            assertThrows(ContentException::class.java) { store.put(shaC, "c".repeat(10).byteInputStream(), maxBytes = 9) }
            assertNull(store.get(shaC))
            assertEquals(setOf(shaA, shaB), dir.list()!!.toSet())

            store.file(shaB).writeBytes("tampered".toByteArray())
            assertNull(store.get(shaB))
            assertFalse(store.file(shaB).exists())

            File(dir, "tmp-interrupted").writeBytes(b)
            store.retainOnly(setOf(shaA))
            assertEquals(setOf(shaA), dir.list()!!.toSet())
            assertThrows(IllegalArgumentException::class.java) { store.file("../$shaA") }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun realPublishableContentMatchesItsManifestInventoryWhenRepoPresent() {
        val root = File("../../learning-japanese")
        assumeTrue(File(root, "manifest.json").exists())
        val files = PublishableContentFixture.load(root)
        val inventory = ManifestInventory.of(files.getValue("manifest.json"))
        val verifier = PackageSnapshotVerifier(inventory)
        inventory.requiredPaths.forEach { path -> verifier.verify("all", path, files.getValue(path)) }
        verifier.requireComplete()
        assertTrue(inventory.entries.values.any { it.hashing == Hashing.Raw })
    }
}
