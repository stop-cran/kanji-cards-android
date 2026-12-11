package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.content.GrammarCurriculum
import io.github.stopcran.kanji.core.content.GrammarCurriculumData
import io.github.stopcran.kanji.core.content.GrammarCurriculumState
import io.github.stopcran.kanji.core.content.GrammarSet
import io.github.stopcran.kanji.core.content.Manifest
import io.github.stopcran.kanji.core.content.SceneCatalog
import io.github.stopcran.kanji.core.content.SafeZip
import io.github.stopcran.kanji.core.counters.CounterGrader
import io.github.stopcran.kanji.core.counters.CounterVerdict
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RealContentTest {
    @Test
    fun hotelBookingDoesNotAcceptTheSchoolClassReadingWhenRepoPresent() {
        val root = File("../../learning-japanese")
        assumeTrue(File(root, "counters/casesken.json").exists())
        val file = ContentParser.parseCounter("counters/casesken.json", File(root, "counters/casesken.json").readText())
        val card = file.cards.single { it.id == "casesken-reservations-1" }
        assertEquals(CounterVerdict.Wrong, CounterGrader.grade("いちくみ", card, file.reading).verdict)
        assertEquals(CounterVerdict.Yellow, CounterGrader.grade("ひとくみ", card, file.reading).verdict)
        listOf("件", "一件", "組", "一組").forEach { answer ->
            assertEquals(answer, CounterVerdict.Good, CounterGrader.grade(answer, card, file.reading).verdict)
        }
    }

    @Test
    fun completeMixedArchiveKeepsShortTaskAudioOutOfTheLegacyReaderWhenRepoPresent() {
        val root = File("../../learning-japanese")
        assumeTrue(File(root, "manifest.json").exists())
        val files = PublishableContentFixture.load(root).toMutableMap()
        val tone = requireNotNull(javaClass.getResourceAsStream("/listening-short-tone.ogg")).use { it.readBytes() }
        val task = approvedTask(taskFixture().task.copy(id = "test-only-content-import", exposureId = "test-only-content-import"), tone, 250)
        val path = "listening-tasks/${task.task.id}.json"
        files[path] = task.json.toByteArray()
        files["task-audio/test-tone.ogg"] = tone
        val json = Json { ignoreUnknownKeys = true }
        val declared = json.decodeFromString(Manifest.serializer(), files.getValue("manifest.json").decodeToString())
        val mixed = declared.copy(contentVersion = "test-only-mixed-archive",
            listeningTasks = JsonObject(declared.listeningTasks.jsonObject + (path to JsonPrimitive(ContentParser.sha256(files.getValue(path))))),
            listeningTaskAudio = JsonObject(declared.listeningTaskAudio.jsonObject +
                ("task-audio/test-tone.ogg" to JsonPrimitive(ContentParser.rawSha256(tone)))))
        files["manifest.json"] = json.encodeToString(Manifest.serializer(), mixed).toByteArray()
        val retained = SafeZip.read(publicationArchive(files).inputStream())
        val current = ContentParser.parse(retained)
        assertTrue(current.problems.toString(), current.problems.isEmpty())
        assertTrue(current.listeningTasks.problems.toString(), current.listeningTasks.problems.isEmpty())
        assertTrue(current.listeningTasks.unsupported.toString(), current.listeningTasks.unsupported.isEmpty())
        assertEquals(mixed.listeningTasks.jsonObject.keys,
            current.listeningTasks.records.map { "listening-tasks/${it.task.id}.json" }.toSet())
        val authorizedPaths = mixed.listeningTasks.jsonObject.keys.filter { name ->
            "approval" in json.parseToJsonElement(files.getValue(name).decodeToString()).jsonObject
        }.toSet()
        assertEquals(authorizedPaths,
            current.listeningTasks.records.filter { it.ready }.map { "listening-tasks/${it.task.id}.json" }.toSet())
        assertTrue(current.listeningTasks.records.single { it.task.id == task.task.id }.ready)
        // Feed the unchanged legacy parser only the maps/files that pre-task clients retained.
        val legacyManifest = mixed.copy(listeningTasks = JsonObject(emptyMap()), listeningTaskAudio = JsonObject(emptyMap()),
            listeningTaskImages = JsonObject(emptyMap()))
        val legacyFiles = retained.filterKeys { it.substringBefore('/') !in setOf("listening-tasks", "task-audio", "task-images") } +
            ("manifest.json" to json.encodeToString(Manifest.serializer(), legacyManifest).toByteArray())
        val legacy = ContentParser.parse(legacyFiles)
        assertTrue(legacy.problems.toString(), legacy.problems.isEmpty())
        assertEquals(declared.listening.size, legacy.listening.size)
        assertEquals(legacy.listening, current.listening)
        assertEquals(legacy.kanji, current.kanji)
        assertEquals(legacy.words, current.words)
        assertTrue(legacy.listeningTasks.records.isEmpty())
    }

    private fun publicationArchive(files: Map<String, ByteArray>): ByteArray {
        val directories = setOf("repo-main/") + files.keys.flatMap { name ->
            val parts = name.split('/')
            (1 until parts.size).map { depth -> "repo-main/${parts.take(depth).joinToString("/")}/" }
        }
        assertTrue("Full fixture archive must retain entry headroom", files.size + directories.size <= 18_000)
        val archive = ByteArrayOutputStream()
        ZipOutputStream(archive).use { zip ->
            directories.forEach { directory ->
                zip.putNextEntry(ZipEntry(directory))
                zip.closeEntry()
            }
            files.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry("repo-main/$name"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        assertTrue("Full fixture archive must retain publication headroom", archive.size() <= 42 * 1024 * 1024)
        return archive.toByteArray()
    }

    @Test
    fun parsesRealContentRepoWhenPresent() {
        val root = File("../../learning-japanese")
        assumeTrue(File(root, "manifest.json").exists())
        val files = PublishableContentFixture.load(root)
        val parsed = ContentParser.parse(files)
        assertEquals(emptyList<String>(), parsed.problems)
        val entryArticles = files.filterKeys { Regex("articles/[^/]+\\.md").matches(it) }.filterValues { bytes ->
            val text = bytes.decodeToString().removePrefix("\uFEFF").replace("\r\n", "\n")
            text.startsWith("---\n") && "app_entry: writing-system" in text.substringAfter("---\n").substringBefore("\n---").lines()
        }.keys.map { it.removePrefix("articles/").removeSuffix(".md") }
        assertTrue("At most one writing-system entry", entryArticles.size <= 1)
        assertEquals(entryArticles.associateBy { "writing-system" }, parsed.articleEntries)
        assertTrue(parsed.articleEntries.values.all { slug -> parsed.articles.any { it.slug == slug } })
        assertTrue(parsed.kanji.size >= 20)
        assertTrue(parsed.words.size >= 20)
        assertEquals(parsed.kanji.size, parsed.strokes.size)
        assertCounters(parsed.counters)
        val j = Json { ignoreUnknownKeys = true }
        val serializer = GrammarSet.serializer()
        val declared = j.decodeFromString(Manifest.serializer(), files.getValue("manifest.json").decodeToString())
        assertEquals(declared.images.keys, parsed.images.keys)
        assertEquals(declared.listening.keys, parsed.listening.map { "listening/${it.passage.id}.json" }.toSet())
        assertEquals(declared.audio.values.toSet(), parsed.audio.keys)
        assertTrue(parsed.listening.all { it.ready == (it.passage.audioReview != null) })
        val words = parsed.words.associateBy { it.word }
        for (path in declared.scenes.keys) {
            val expected = SceneCatalog.parse(path, files.getValue(path).decodeToString())
            val imported = words.getValue(expected.word)
            assertEquals(path, expected.scenes, imported.scenes)
            assertEquals(path, expected.scenes.firstOrNull { it.quizEligible }?.image, imported.quizImage)
        }
        val expectedGrammar = declared.files.keys.filter { it.startsWith("grammar/") }.map { path ->
            val text = files.getValue(path).decodeToString()
            val raw = j.parseToJsonElement(text).jsonObject
            val requirements = raw["foundationRequirements"]?.jsonObject?.get("requires")?.jsonObject.orEmpty()
            val set = j.decodeFromString(serializer, text)
            set.copy(introductionGroups = set.introductionGroups.map { group ->
                group.copy(requires = requirements[group.id]?.jsonArray?.map { it.jsonPrimitive.content } ?: group.requires)
            })
        }.sortedBy { it.id }
        assertTrue(expectedGrammar.isNotEmpty())
        assertEquals(expectedGrammar.size, expectedGrammar.map { it.id }.toSet().size)
        val exerciseIds = expectedGrammar.flatMap { it.exercises }.map { it.id }
        assertEquals(exerciseIds.size, exerciseIds.toSet().size)
        assertEquals(expectedGrammar, parsed.grammar.sortedBy { it.id })
        val grammarAgain = parsed.grammar.map { j.decodeFromString(serializer, j.encodeToString(serializer, it)) }
        assertEquals(parsed.grammar, grammarAgain)
        if (declared.curriculum.jsonObject.isEmpty()) {
            assertEquals(GrammarCurriculumState.Absent, parsed.curriculum)
        } else {
            val expected = j.decodeFromString(GrammarCurriculumData.serializer(), files.getValue(GrammarCurriculum.PATH).decodeToString())
            assertCurriculum(expected, parsed.curriculum as GrammarCurriculumState.Ready, expectedGrammar)
        }
    }

    private fun assertCounters(counters: List<CounterFile>) {
        val n5 = counters.filter { it.level == 5 }
        assertEquals(22, n5.size)
        assertEquals(124, n5.sumOf { it.cards.size })
        assertEquals(20, n5.sumOf { it.reverse.size })
        assertEquals(123, n5.sumOf { it.expressions.size })
        val j = Json { ignoreUnknownKeys = true }
        val again = counters.map { j.decodeFromString(CounterFile.serializer(), j.encodeToString(CounterFile.serializer(), it)) }
        assertEquals(counters, again)
        val all = io.github.stopcran.kanji.core.counters.CounterIndex(again)
        val index = all.inScope(scope = io.github.stopcran.kanji.core.counters.CounterScope.N5)
        assertEquals(124, index.ids(io.github.stopcran.kanji.core.counters.CounterMode.Choose).size)
        assertEquals(123, index.ids(io.github.stopcran.kanji.core.counters.CounterMode.Expression).size)
        val readable = index.ids(io.github.stopcran.kanji.core.counters.CounterMode.Reading)
        assertEquals(246, readable.size)
        assertTrue("Already-kana prompts must not become reading copy questions", "tsu-question-1" !in readable)
        all.ids(io.github.stopcran.kanji.core.counters.CounterMode.Reading).forEach { id ->
            val expression = all.expression(id)
            assertTrue(id, io.github.stopcran.kanji.core.counters.CounterExpressions.grade(expression.reading, expression, true).ok)
        }
        val time = all.inScope(io.github.stopcran.kanji.core.counters.CounterGroup.Time, io.github.stopcran.kanji.core.counters.CounterScope.N5)
        assertEquals(105, time.expressions.size)
        assertTrue(time.cards.isEmpty())
    }

    private fun assertCurriculum(expected: GrammarCurriculumData, actual: GrammarCurriculumState.Ready, sets: List<GrammarSet>) {
        assertEquals(expected, actual.curriculum)
        val groups = sets.flatMap { it.introductionGroups }
        val owners = expected.chapters.flatMap { chapter -> chapter.groups.map { it to chapter.id } }.toMap()
        val leaves = groups.flatMap { group -> group.requires.map { it to group.id } }.toSet()
        assertEquals(owners, actual.graph.chapterByGroup)
        assertEquals(groups.map { it.id }.toSet() - owners.keys, actual.graph.unmappedGroups)
        assertEquals(leaves, actual.graph.leafEdges.map { it.foundation to it.dependent }.toSet())
        val chapterEdges = leaves.mapNotNull { leaf ->
            val foundation = owners[leaf.first]
            val dependent = owners[leaf.second]
            if (foundation == null || dependent == null || foundation == dependent) null
            else (foundation to dependent) to leaf
        }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        assertEquals(chapterEdges, actual.graph.chapterEdges.associate { edge ->
            (edge.foundation to edge.dependent) to edge.supportingEdges.map { it.foundation to it.dependent }.toSet()
        })
    }
}
