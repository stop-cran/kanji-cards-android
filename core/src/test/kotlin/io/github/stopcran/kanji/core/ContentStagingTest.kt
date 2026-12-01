package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentException
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.ContentStaging
import io.github.stopcran.kanji.core.content.Manifest
import io.github.stopcran.kanji.core.content.ParsedContent
import io.github.stopcran.kanji.core.content.SafeZip
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Normalises byte-valued maps (arrays compare by identity) so two parses of the same archive can be compared. */
internal fun ParsedContent.comparable(): List<Any?> = listOf(
    copy(images = emptyMap(), audio = emptyMap(), listeningTasks = listeningTasks.copy(assets = emptyMap()),
        reading = reading.copy(images = emptyMap())),
    images.mapValues { ContentParser.rawSha256(it.value) },
    audio.mapValues { ContentParser.rawSha256(it.value) },
    listeningTasks.assets.mapValues { ContentParser.rawSha256(it.value) },
    reading.images.mapValues { ContentParser.rawSha256(it.value) },
)

class ContentStagingTest {
    private val root: File = Files.createTempDirectory("content-staging-test").toFile()

    @After fun cleanup() {
        root.deleteRecursively()
    }

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun zip(vararg entries: Pair<String, String>) = zip(entries.map { it.first to it.second.toByteArray() })

    private fun kanjiMd(kanji: String, title: String) = """
        ---
        kanji: $kanji
        title: $title
        jlpt: 5
        tags: [jlpt-n5]
        strokes: 1
        onyomi: [ニチ]
        kunyomi: [ひ]
        distractors: []
        ---

        # $kanji
    """.trimIndent()

    /** A mixed GitHub-style archive: text, strokes, Grammar, Reading, a Listening task with audio, problems and skipped files. */
    private fun representativeArchive(): ByteArray {
        val task = approvedTask()
        val grammar = """
            {"schemaVersion":1,"id":"sample-set","title":"Sample","article":"articles/x.md",
             "constructions":[{"id":"alpha","label":"甲"},{"id":"beta","label":"乙"}],
             "relationships":[{"id":"alpha-vs-beta","label":"contrast","constructions":["alpha","beta"]}],
             "exercises":[
               {"id":"alpha-example","target":"alpha","relationship":"alpha-vs-beta","prompt":"A ____.",
                "translation":"A.","evidence":"Context.","explanation":"Reason.","answer":"alpha","acceptedAnswers":["甲"],
                "options":[{"id":"alpha","label":"甲","rationale":"Fits."},{"id":"beta","label":"乙","rationale":"Does not fit."}]},
               {"id":"beta-example","target":"beta","relationship":"alpha-vs-beta","prompt":"B ____.",
                "translation":"B.","evidence":"Context.","explanation":"Reason.","answer":"beta","acceptedAnswers":["乙"],
                "options":[{"id":"alpha","label":"甲","rationale":"Does not fit."},{"id":"beta","label":"乙","rationale":"Fits."}]}
             ]}
        """.trimIndent()
        val text = mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "kanji/月.md" to "no front matter".toByteArray(),
            "strokes/日.json" to ("""{"schemaVersion":1,"kanji":"日","viewBox":[0,0,109,109],"strokeCount":1,""" +
                """"strokes":[{"id":1,"type":"a","points":[[1,2],[3,4]]}]}""").toByteArray(),
            "words/ねこ.md" to "---\nword: ねこ\nreading: ねこ\ntitle: cat\nkanji: []\n---\n\n# ねこ".toByteArray(),
            "articles/x.md" to "# Title X\ntext".toByteArray(),
            "grammar/sample-set.json" to grammar.toByteArray(),
        )
        val reading = mapOf("reading/reading-fixture-peach.json" to
            requireNotNull(javaClass.getResource("/reading-fixture.json")).readBytes())
        val tasks = mapOf("listening-tasks/${task.task.id}.json" to task.json.toByteArray())
        val taskAudio = mapOf("task-audio/test-tone.ogg" to taskTone())
        val manifest = Json.encodeToString(Manifest.serializer(), Manifest(
            1, "staging", text.mapValues { ContentParser.sha256(it.value) },
            listeningTasks = JsonObject(tasks.mapValues { JsonPrimitive(ContentParser.sha256(it.value)) }),
            listeningTaskAudio = JsonObject(taskAudio.mapValues { JsonPrimitive(ContentParser.rawSha256(it.value)) }),
            reading = JsonObject(reading.mapValues { JsonPrimitive(ContentParser.sha256(it.value)) }),
        )).toByteArray()
        val files = text + reading + tasks + taskAudio + ("manifest.json" to manifest)
        return zip(listOf("repo-main/" to ByteArray(0), "repo-main/docs/notes.md" to "skipped".toByteArray()) +
            files.map { (path, bytes) -> "repo-main/$path" to bytes })
    }

    private fun attempts() = root.listFiles().orEmpty().filter { it.name.startsWith("attempt-") }

    @Test fun stagedParseMatchesTheInMemoryReaderForARepresentativeArchive() {
        val archive = representativeArchive()
        val memory = SafeZip.read(ByteArrayInputStream(archive))
        val expected = ContentParser.parse(memory)
        assertTrue(expected.problems.toString(),
            expected.kanji.isNotEmpty() && expected.words.isNotEmpty() && expected.grammar.isNotEmpty())
        assertTrue("${expected.reading.problems} ${expected.listeningTasks.problems}",
            expected.reading.records.isNotEmpty() && expected.listeningTasks.records.isNotEmpty())
        assertTrue(expected.problems.any { it.startsWith("kanji/月.md") })
        ContentStaging.stage(ByteArrayInputStream(archive), root).use { staged ->
            assertEquals(memory.keys, staged.files.keys)
            memory.forEach { (path, bytes) -> assertArrayEquals(path, bytes, staged.files[path]) }
            assertEquals(memory.values.sumOf { it.size.toLong() }, staged.stagedBytes)
            // Staged names are entry indexes, never archive paths.
            assertTrue(staged.directory.listFiles().orEmpty().all { it.name.matches(Regex("[0-9]{6}\\.bin")) })
            val actual = ContentParser.parse(staged.files)
            staged.verifyReads()
            assertEquals(expected.comparable(), actual.comparable())
        }
        assertTrue("closing removes the attempt", attempts().isEmpty())
    }

    @Test fun perFileLimitIsEnforcedOnStreamedBytesEvenWhenTheZipUnderstatesSizes() {
        val archive = zip("repo/kanji/a.md" to "x".repeat(100))
        // Deflated entries carry their sizes in a trailing data descriptor; claim 5 bytes there.
        val descriptor = (0 until archive.size - 3).first {
            archive[it] == 0x50.toByte() && archive[it + 1] == 0x4b.toByte() && archive[it + 2] == 0x07.toByte() && archive[it + 3] == 0x08.toByte()
        }
        archive[descriptor + 12] = 5
        archive[descriptor + 13] = 0
        val error = assertThrows(ContentException::class.java) {
            ContentStaging.stage(ByteArrayInputStream(archive), root, SafeZip.Limits(maxFileBytes = 10))
        }
        assertEquals("File in archive exceeds size limit", error.message)
        assertTrue(attempts().isEmpty())
    }

    @Test fun totalStorageBudgetAndInflatedCapRejectWithoutLeavingStagedFiles() {
        val budget = SafeZip.Limits(maxTotalBytes = 1_000)
        ContentStaging.stage(ByteArrayInputStream(zip("repo/kanji/a.md" to "x".repeat(600), "repo/kanji/b.md" to "y".repeat(400))),
            root, budget).use { assertEquals(1_000L, it.stagedBytes) }
        assertThrows(ContentException::class.java) {
            ContentStaging.stage(ByteArrayInputStream(zip("repo/kanji/a.md" to "x".repeat(600), "repo/kanji/b.md" to "y".repeat(401))),
                root, budget)
        }
        assertThrows(ContentException::class.java) {
            ContentStaging.stage(ByteArrayInputStream(zip("repo/.github/big.bin" to "0".repeat(10_000))), root,
                SafeZip.Limits(maxInflatedBytes = 1_000))
        }
        assertThrows(ContentException::class.java) {
            ContentStaging.stage(ByteArrayInputStream(zip("repo/../evil.md" to "x")), root)
        }
        assertTrue(attempts().isEmpty())
    }

    @Test fun malformedArchiveAndWriteFailureRemoveThePartialAttempt() {
        val valid = zip("repo/kanji/a.md" to "x".repeat(20_000), "repo/kanji/b.md" to "y")
        assertThrows(IOException::class.java) {
            ContentStaging.stage(ByteArrayInputStream(valid.copyOf(valid.size / 2)), root)
        }
        assertTrue(attempts().isEmpty())
        var written = 0
        val failing = { file: File ->
            object : FilterOutputStream(FileOutputStream(file)) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    written += len
                    if (written > 10_000) throw IOException("No space left on device")
                    out.write(b, off, len)
                }
            }
        }
        val error = assertThrows(IOException::class.java) { ContentStaging.stage(ByteArrayInputStream(valid), root, output = failing) }
        assertEquals("No space left on device", error.message)
        assertTrue(attempts().isEmpty())
    }

    @Test fun checkpointFailureAbandonsTheAttempt() {
        class Cancelled : RuntimeException()
        var chunks = 0
        assertThrows(Cancelled::class.java) {
            ContentStaging.stage(ByteArrayInputStream(zip("repo/kanji/a.md" to "x".repeat(50_000))), root,
                checkpoint = { if (++chunks > 2) throw Cancelled() })
        }
        assertTrue(attempts().isEmpty())
    }

    @Test fun missingOrChangedStagedFileFailsTheImportInsteadOfBecomingAContentProblem() {
        ContentStaging.stage(ByteArrayInputStream(zip("repo/kanji/a.md" to "x", "repo/kanji/b.md" to "yy")), root).use { staged ->
            staged.directory.listFiles()!!.single { it.length() == 2L }.writeText("changed")
            staged.verifyReads()
            assertEquals("x", staged.files["kanji/a.md"]?.decodeToString())
            assertNull(staged.files["kanji/b.md"])
            assertThrows(IOException::class.java) { staged.verifyReads() }
        }
        val staged = ContentStaging.stage(ByteArrayInputStream(zip("repo/kanji/a.md" to "x")), root)
        staged.close()
        assertNull(staged.files["kanji/a.md"])
        assertThrows(IOException::class.java) { staged.verifyReads() }
    }

    @Test fun sweepRemovesOnlyAbandonedStagingAndKeepsUnknownOrLiveFiles() {
        val abandoned = File(root, "attempt-00000000-0000-0000-0000-000000000001").apply { mkdirs() }
        File(abandoned, "000001.bin").writeText("partial")
        val foreign = File(root, "attempt-00000000-0000-0000-0000-000000000002").apply { mkdirs() }
        File(foreign, "000001.bin").writeText("partial")
        File(foreign, "keep.txt").writeText("not ours")
        val unrelated = File(root, "notes").apply { mkdirs() }
        File(unrelated, "000001.bin").writeText("not staging")
        File(root, "000001.bin").writeText("not in an attempt")
        ContentStaging.stage(ByteArrayInputStream(zip("repo/kanji/a.md" to "x")), root).use { live ->
            assertEquals(1, ContentStaging.sweepAbandoned(root))
            assertFalse(abandoned.exists())
            assertTrue(File(foreign, "keep.txt").exists())
            assertFalse(File(foreign, "000001.bin").exists())
            assertTrue(File(unrelated, "000001.bin").exists())
            assertTrue(File(root, "000001.bin").exists())
            assertEquals("x", live.files["kanji/a.md"]?.decodeToString())
            live.verifyReads()
        }
        assertEquals(0, ContentStaging.sweepAbandoned(File(root, "missing")))
    }

    @Test fun unusableStagingRootIsADiskError() {
        val file = File(root, "occupied").apply { writeText("x") }
        assertThrows(IOException::class.java) { ContentStaging.stage(ByteArrayInputStream(zip("repo/kanji/a.md" to "x")), file) }
        assertEquals("x", file.readText())
    }
}
