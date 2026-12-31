package io.github.stopcran.kanji.data

import android.app.Application
import androidx.room.Room
import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.ContentException
import io.github.stopcran.kanji.core.content.ContentType
import io.github.stopcran.kanji.core.content.GrammarVocabulary
import io.github.stopcran.kanji.core.content.GrammarVocabularyData
import io.github.stopcran.kanji.core.content.GrammarVocabularySpan
import io.github.stopcran.kanji.core.content.GrammarSet
import io.github.stopcran.kanji.core.content.GrammarCurriculum
import io.github.stopcran.kanji.core.content.GrammarCurriculumState
import io.github.stopcran.kanji.core.content.Manifest
import io.github.stopcran.kanji.core.content.PackageIndex
import io.github.stopcran.kanji.core.content.RepoSource
import io.github.stopcran.kanji.core.content.SceneCatalog
import io.github.stopcran.kanji.core.content.WordScene
import io.github.stopcran.kanji.core.content.WordSceneFile
import io.github.stopcran.kanji.core.kana.KANA_SOURCE_ID
import io.github.stopcran.kanji.core.grammar.GrammarScope
import io.github.stopcran.kanji.core.listening.ListeningScope
import io.github.stopcran.kanji.core.listening.ListeningTaskContent
import io.github.stopcran.kanji.core.srs.KanjiTransitionChecks
import io.github.stopcran.kanji.core.srs.Stacks
import io.github.stopcran.kanji.core.approvedTask
import io.github.stopcran.kanji.core.taskTone
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.SQLiteMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.CRC32
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val SHA_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
private const val SHA_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

private fun kanjiMd(kanji: String, title: String) = """
    ---
    kanji: $kanji
    title: $title
    jlpt: 5
    tags: [jlpt-n5]
    strokes: 4
    onyomi: [ニチ]
    kunyomi: [ひ]
    distractors: []
    ---

    # $kanji
""".trimIndent()

/** Builds a GitHub-style archive (single top-level folder) with a valid manifest. */
private fun archive(
    version: String,
    cards: Map<String, String>,
    corrupt: Set<String> = emptySet(),
    grammar: Pair<String, String>? = null,
    additionalGrammar: Map<String, String> = emptyMap(),
): ByteArray {
    val files = cards.entries.associate { (k, title) ->
        "kanji/$k.md" to (if (k in corrupt) "no front matter here" else kanjiMd(k, title)).toByteArray()
    } + additionalGrammar.map { (id, text) -> "grammar/$id.json" to text.toByteArray() }.toMap() +
        if (grammar == null) emptyMap() else mapOf(
        "articles/pilot.md" to "# Pilot\n".toByteArray(),
        "grammar/${grammar.first}.json" to grammar.second.toByteArray(),
    )
    return archiveFiles(version, files)
}

private fun archiveFiles(version: String, files: Map<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        contentFiles(version, files).forEach { (p, b) ->
            zip.putNextEntry(ZipEntry("repo-main/$p"))
            zip.write(b)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

/** [files] plus the manifest.json that lists them, as the content repository publishes them. */
private fun contentFiles(version: String, files: Map<String, ByteArray>): Map<String, ByteArray> {
    val images = files.filterKeys { it.startsWith("images/") }
    val scenes = files.filterKeys { it.startsWith("scenes/") }
    val curriculum = files.filterKeys { it.startsWith("curriculum/") }
    val tasks = files.filterKeys { it.startsWith("listening-tasks/") }
    val taskAudio = files.filterKeys { it.startsWith("task-audio/") }
    val taskImages = files.filterKeys { it.startsWith("task-images/") }
    val listening = files.filterKeys { it.startsWith("listening/") }
    val audio = files.filterKeys { it.startsWith("audio/") }
    val reading = files.filterKeys { it.startsWith("reading/") }
    val readingImages = files.filterKeys { it.startsWith("reading-images/") }
    val text = files - images.keys - scenes.keys - curriculum.keys - tasks.keys - taskAudio.keys - taskImages.keys -
        listening.keys - audio.keys - reading.keys - readingImages.keys
    val manifest = Json.encodeToString(
        Manifest.serializer(),
        Manifest(
            1, version, text.mapValues { ContentParser.sha256(it.value) },
            images.mapValues { ContentParser.rawSha256(it.value) }, scenes.mapValues { ContentParser.sha256(it.value) },
            curriculum = JsonObject(curriculum.mapValues { JsonPrimitive(ContentParser.sha256(it.value)) }),
            listeningTasks = JsonObject(tasks.mapValues { JsonPrimitive(ContentParser.sha256(it.value)) }),
            listeningTaskAudio = JsonObject(taskAudio.mapValues { JsonPrimitive(ContentParser.rawSha256(it.value)) }),
            listeningTaskImages = JsonObject(taskImages.mapValues { JsonPrimitive(ContentParser.rawSha256(it.value)) }),
            listening = listening.mapValues { ContentParser.sha256(it.value) },
            audio = audio.mapValues { ContentParser.rawSha256(it.value) },
            reading = JsonObject(reading.mapValues { JsonPrimitive(ContentParser.sha256(it.value)) }),
            readingImages = JsonObject(readingImages.mapValues { JsonPrimitive(ContentParser.rawSha256(it.value)) }),
        ),
    ).toByteArray()
    return files + ("manifest.json" to manifest)
}

private class FakeHttp : ContentHttp {
    var beforeOpen: () -> Unit = {}
    var headCode = 200
    var headSha: String? = SHA_A
    var headEtag: String? = "\"etag-1\""
    var headFails = false
    var archiveCode = 200
    var archiveBytes: ByteArray = ByteArray(0)
    var archiveFails = false
    var archiveBody: (InputStream) -> InputStream = { it }
    val requests = mutableListOf<Pair<String, Map<String, String>>>()
    /** Release assets and pinned manifests by URL; anything else under those hosts is a 404 (no package set published). */
    val published = mutableMapOf<String, () -> ByteArray>()
    var assetBody: (String, InputStream) -> InputStream = { _, body -> body }

    val downloads get() = requests.count { it.first.startsWith("https://codeload") }
    val headChecks get() = requests.count { it.first.startsWith("https://api.github.com") }

    override fun open(url: String, headers: Map<String, String>, connectTimeoutMs: Int, readTimeoutMs: Int): ContentResponse {
        beforeOpen()
        requests += url to headers
        if (url.contains("/releases/download/") || url.startsWith("https://raw.githubusercontent.com/")) {
            published[url]?.invoke()?.let { return response(200, assetBody(url, ByteArrayInputStream(it))) }
            return response(404, ByteArrayInputStream(ByteArray(0)))
        }
        val isHead = url.startsWith("https://api.github.com")
        if (if (isHead) headFails else archiveFails) throw IOException("offline")
        val code = if (isHead) headCode else archiveCode
        val bytes = if (isHead) (headSha ?: "").toByteArray() else archiveBytes
        return object : ContentResponse {
            override val code = code
            override val body: InputStream = ByteArrayInputStream(bytes).let { if (isHead) it else archiveBody(it) }
            override fun header(name: String) = if (isHead && name == "ETag") headEtag else null
            override fun close() {}
        }
    }

    private fun response(code: Int, body: InputStream) = object : ContentResponse {
        override val code = code
        override val body = body
        override fun header(name: String): String? = null
        override fun close() {}
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class TextReadingSyncTest {
    @Test fun epochRefreshImportsSameRevisionAndFailureCannotAdvanceAcceptedCapability() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val settings = Settings(context)
            val http = FakeHttp()
            val source = RepoSource("owner", "repo", "main")
            val sync = ContentSync(db, settings.sync, http)
            val raw = requireNotNull(javaClass.getResource("/reading-fixture.json")).readText().toByteArray()
            http.archiveBytes = archiveFiles("reading-v1", mapOf(
                "kanji/日.md" to kanjiMd("日", "sun").toByteArray(), "reading/reading-fixture-peach.json" to raw,
            ))
            val initial = sync.sync(source)
            assertTrue(initial.toString(), initial is SyncResult.Updated && initial.reading == 1)
            assertEquals(1, db.reading().texts(source.id).size)
            val meta = requireNotNull(db.content().meta(source.id))
            db.content().putMeta(meta.copy(readingParserEpoch = 0))
            http.archiveFails = true
            assertTrue(sync.sync(source) is SyncResult.Failed)
            assertEquals(0, db.content().meta(source.id)?.readingParserEpoch)
            assertEquals(1, db.reading().texts(source.id).size)
            http.archiveFails = false
            val before = http.downloads
            assertTrue(sync.sync(source) is SyncResult.Updated)
            assertEquals(before + 1, http.downloads)
            assertEquals(1, db.content().meta(source.id)?.readingParserEpoch)
            assertTrue(sync.sync(source) is SyncResult.UpToDate)
        } finally {
            db.close()
        }
    }

    @Test fun invalidReadingReportsDistinctRejectedFilesWithoutRejectingLegacyCards() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val settings = Settings(context)
            val http = FakeHttp()
            http.archiveBytes = archiveFiles("reading-invalid", mapOf(
                "kanji/日.md" to kanjiMd("日", "sun").toByteArray(), "reading/broken.json" to "{}".toByteArray(),
            ))
            val source = RepoSource("owner", "repo", "main")
            val result = ContentSync(db, settings.sync, http).sync(source)
            assertTrue(result.toString(), result is SyncResult.Updated)
            result as SyncResult.Updated
            assertEquals(1, result.kanji)
            assertEquals(0, result.reading)
            assertEquals(1, result.rejected.files[ContentType.Reading])
            assertNotNull(db.content().meta(source.id)?.readingProblem)
        } finally {
            db.close()
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ListeningN4SyncTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        sync = ContentSync(db, settings.sync, http)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
    }

    @After fun cleanup() { db.close() }

    @Test fun actualDownloadCapAccepts48MiBAndRejectsTheNextByte() {
        val buffer = ByteArray(8192)
        for (extra in listOf(0, 1)) {
            ContentFetcher.CappedInputStream(ByteArrayInputStream(ByteArray(48 * 1024 * 1024 + extra))).use { input ->
                var read = 0
                while (read < 48 * 1024 * 1024) {
                    val count = input.read(buffer)
                    assertTrue("Download ended before its configured boundary", count > 0)
                    read += count
                }
                assertEquals(48 * 1024 * 1024, read)
                if (extra == 0) assertEquals(-1, input.read())
                else assertThrows(ContentException::class.java) { input.read() }
            }
        }
    }

    @Test fun enlargedDownloadAndRetentionGuardsKeepTheLastAcceptedSnapshot() = runBlocking {
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val accepted = requireNotNull(db.content().meta(source.id))
        val acceptedTasks = requireNotNull(db.listeningTasks().sync(source.id))
        for (compressed in listOf(true, false)) {
            val out = ByteArrayOutputStream()
            ZipOutputStream(out).use { zip ->
                val bytes = ByteArray(if (compressed) 49 * 1024 * 1024 else 2 * 1024 * 1024)
                repeat(if (compressed) 1 else 33) { index ->
                    val entry = ZipEntry("repo/${if (compressed) "docs" else "articles"}/padding-$index.md")
                    if (compressed) {
                        entry.method = ZipEntry.STORED
                        entry.size = bytes.size.toLong()
                        entry.compressedSize = entry.size
                        entry.crc = CRC32().apply { update(bytes) }.value
                    }
                    zip.putNextEntry(entry)
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
            http.headSha = SHA_B
            http.archiveBytes = out.toByteArray()
            val result = sync.sync(source)
            assertTrue(result.toString(), result is SyncResult.Failed && result.message.contains("too large"))
            assertEquals("sun", db.content().kanji(source.id).single().title)
            assertEquals(accepted, db.content().meta(source.id))
            assertEquals(acceptedTasks, db.listeningTasks().sync(source.id))
        }
    }

    @Test fun n4EpochRefreshRetriesFailureAndPreservesCapturedN5OnTheSameRevision() = runBlocking {
        settings.setSource("https://github.com/${source.id}", source.branch)
        val n5 = approvedTask()
        val n4 = approvedTask(n5.task.copy(id = "n4-fixture", exposureId = "n4-fixture", schemaVersion = 2, jlpt = 4))
        val files = mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "listening-tasks/${n5.task.id}.json" to n5.json.toByteArray(),
            "listening-tasks/${n4.task.id}.json" to n4.json.toByteArray(),
            "listening-tasks/future.json" to """{"schemaVersion":3,"media":{"future":"unreadable"}}""".toByteArray(),
            "task-audio/test-tone.ogg" to taskTone(),
        )
        http.archiveBytes = archiveFiles("same-task-version", files)
        val initial = sync.sync(source)
        assertTrue(initial.toString(), initial is SyncResult.Updated)
        val study = ListeningTaskStudy(db, settings)
        val id = study.start(source.id, n5.task.id, study = true)
        study.revealEvidence(id, textHelp = true)
        val captured = requireNotNull(db.listeningTasks().encounter(id))
        val accepted = requireNotNull(db.listeningTasks().sync(source.id))
        val oldN4 = db.listeningTasks().tasks(source.id).single { it.id == n4.task.id }
        db.listeningTasks().putTasks(listOf(oldN4.copy(json = null, contentHash = null, exposureId = null,
            taskType = null, ready = false, reason = "Requires newer app")))
        db.listeningTasks().putSync(accepted.copy(parserEpoch = 1))
        val downloads = http.downloads
        http.archiveBytes = archiveFiles("same-task-version", files + ("task-audio/test-tone.ogg" to byteArrayOf(0)))
        val failure = sync.sync(source)
        assertTrue(failure is SyncResult.Updated && failure.problems.isNotEmpty())
        assertEquals(1, db.listeningTasks().sync(source.id)?.parserEpoch)
        assertEquals(accepted.acceptedRevision, db.listeningTasks().sync(source.id)?.acceptedRevision)
        assertEquals(captured, db.listeningTasks().encounter(id))
        assertNotNull(db.listeningTasks().asset(source.id, n5.assetHashes.single()))
        http.archiveBytes = archiveFiles("same-task-version", files)
        val recovered = sync.sync(source)
        assertTrue(recovered.toString(), recovered is SyncResult.Updated)
        assertEquals(downloads + 2, http.downloads)
        assertEquals(ListeningTaskContent.PARSER_EPOCH, db.listeningTasks().sync(source.id)?.parserEpoch)
        assertEquals(2, db.listeningTasks().tasks(source.id).count { it.ready })
        assertEquals(1, db.listeningTasks().tasks(source.id).count { it.json == null })
        assertEquals(captured, db.listeningTasks().encounter(id))
        assertEquals(1, study.overview(source.id).tasks.count { it.ready })
        settings.setListeningScope(source.id, ListeningScope.N4)
        assertEquals(2, study.overview(source.id).tasks.count { it.ready })
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertTrue(db.reviews().allLog().isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SyncReportingTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private lateinit var db: AppDatabase
    private lateinit var sync: ContentSync
    private val base = mapOf("kanji/日.md" to kanjiMd("日", "sun").toByteArray())

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        sync = ContentSync(db, Settings(context).sync, http)
    }

    @After fun cleanup() { db.close() }

    private fun taskFiles(id: String = "n5-task-open-window", exposure: String = id): Map<String, ByteArray> {
        val task = io.github.stopcran.kanji.core.taskFixture().task.copy(id = id, exposureId = exposure, vocabulary = emptyList())
        return mapOf("listening-tasks/$id.json" to
            Json.encodeToString(io.github.stopcran.kanji.core.listening.ListeningTaskPackage.serializer(), task).toByteArray())
    }

    private suspend fun import(files: Map<String, ByteArray>): SyncResult {
        http.archiveBytes = archiveFiles("report", base + files)
        return sync.sync(source, force = true)
    }

    @Test fun totalsIncludeGrammarExercisesAllTaskFormatsAndLegacyButNotUnsupportedPlaceholders() = runBlocking {
        val grammar = io.github.stopcran.kanji.core.grammarFixture()
        val legacy = io.github.stopcran.kanji.core.listeningPassage()
        val tasks = listOf("open-window", "rainy-class", "borrow-pencil", "park-invitation").associate { name ->
            val task = io.github.stopcran.kanji.core.taskFixture(name).task.copy(vocabulary = emptyList())
            "listening-tasks/${task.id}.json" to
                Json.encodeToString(io.github.stopcran.kanji.core.listening.ListeningTaskPackage.serializer(), task).toByteArray()
        }
        val result = import(tasks + mapOf(
            grammar.article to "# Grammar".toByteArray(),
            "grammar/${grammar.id}.json" to Json.encodeToString(GrammarSet.serializer(), grammar).toByteArray(),
            "listening/${legacy.id}.json" to
                Json.encodeToString(io.github.stopcran.kanji.core.listening.ListeningPassage.serializer(), legacy).toByteArray(),
            "listening-tasks/future.json" to """{"schemaVersion":3}""".toByteArray(),
        )) as SyncResult.Updated
        assertEquals(6, result.grammar)
        assertEquals(5, result.listening)
        assertEquals(mapOf(ContentType.Listening to 1), result.rejected.files)
        assertEquals(5, db.listeningTasks().tasks(source.id).size)
        assertEquals(4, db.listeningTasks().importedCount(source.id))
        db.listeningTasks().putTasks(db.listeningTasks().tasks(source.id).map { it.copy(sourceId = "other/repo") })
        assertEquals(4, db.listeningTasks().importedCount(source.id))
    }

    @Test fun rejectedCandidateCountsDoNotCountValidSiblingsOrTheRetainedCatalogAsNew() = runBlocking {
        assertEquals(1, (import(taskFiles()) as SyncResult.Updated).listening)
        val candidate = taskFiles("new-one") + taskFiles("new-two") +
            ("listening-tasks/n5-task-open-window.json" to "{".toByteArray())
        val result = import(candidate) as SyncResult.Updated
        assertEquals(1, result.listening)
        assertEquals(mapOf(ContentType.Listening to 1), result.rejected.files)
        assertEquals(listOf("n5-task-open-window"), db.listeningTasks().tasks(source.id).map { it.id })
        assertTrue(result.problems.any { "keeping the last accepted" in it })
    }

    @Test fun identityConflictsAreRejectedEvenWhenDocumentsParsedSuccessfully() = runBlocking {
        import(taskFiles())
        val changed = import(taskFiles(exposure = "changed")) as SyncResult.Updated
        assertEquals(1, changed.listening)
        assertEquals(mapOf(ContentType.Listening to 1), changed.rejected.files)
        val legacy = io.github.stopcran.kanji.core.listeningPassage("n5-task-open-window")
        val collision = import(mapOf("listening/${legacy.id}.json" to
            Json.encodeToString(io.github.stopcran.kanji.core.listening.ListeningPassage.serializer(), legacy).toByteArray())) as SyncResult.Failed
        assertEquals(mapOf(ContentType.Listening to 1), collision.rejected.files)
        assertEquals(1, db.listeningTasks().importedCount(source.id))
        val previousLegacy = io.github.stopcran.kanji.core.listeningPassage("old-passage")
        import(mapOf("listening/old-passage.json" to
            Json.encodeToString(io.github.stopcran.kanji.core.listening.ListeningPassage.serializer(), previousLegacy).toByteArray()))
        val reusedLegacy = import(taskFiles("old-passage")) as SyncResult.Updated
        assertEquals(mapOf(ContentType.Listening to 1), reusedLegacy.rejected.files)
        assertEquals(0, reusedLegacy.listening)
    }

    @Test fun failedImportStillReportsMalformedFilesWithoutClaimingSyncedTotals() = runBlocking {
        import(emptyMap())
        val result = import(mapOf(
            "kanji/日.md" to "malformed".toByteArray(),
            "grammar/bad.json" to "{".toByteArray(),
            "words/bad.md" to "malformed".toByteArray(),
            "listening/bad.json" to "{".toByteArray(),
        )) as SyncResult.Failed
        assertEquals(mapOf(ContentType.Kanji to 1, ContentType.Words to 1, ContentType.Grammar to 1, ContentType.Listening to 1),
            result.rejected.files)
        assertEquals("sun", db.content().kanji(source.id).single().title)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CounterSyncTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        sync = ContentSync(db, settings.sync, http)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun counterEpochRefreshesSameHeadAndVersionWithoutResettingOtherSources() = runBlocking {
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val epoch = io.github.stopcran.kanji.core.counters.CounterExpressions.PARSER_EPOCH
        assertEquals(epoch, settings.sync.counterParserEpoch(source.id))
        settings.sync.setCounterParserEpoch(source.id, epoch - 1)
        settings.sync.setCounterParserEpoch("other/repo", 0)
        val downloads = http.downloads
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertEquals(epoch, settings.sync.counterParserEpoch(source.id))
        assertEquals(0, settings.sync.counterParserEpoch("other/repo"))
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertEquals(SyncActivity.Finished(SyncResult.UpToDate), sync.activity.value[source]?.state)
        assertEquals(downloads + 1, http.downloads)
        settings.sync.setCounterParserEpoch(source.id, 0)
        http.headSha = SHA_B
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 2, http.downloads)
    }

    @Test
    fun failedCounterUpgradeLeavesEpochPendingAndRetriesSameHead() = runBlocking {
        assertTrue(sync.sync(source) is SyncResult.Updated)
        settings.sync.setCounterParserEpoch(source.id, 0)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"), corrupt = setOf("日"))
        assertTrue(sync.sync(source) is SyncResult.Failed)
        assertEquals(0, settings.sync.counterParserEpoch(source.id))
        assertEquals("sun", db.content().kanji(source.id).single().title)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(io.github.stopcran.kanji.core.counters.CounterExpressions.PARSER_EPOCH,
            settings.sync.counterParserEpoch(source.id))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ContentLoadStateTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync

    @Test fun syncActivityRetainsSourceAndBranchBoundResultsAndReportsCancellation() = runBlocking {
        val success = sync.sync(source)
        assertTrue(success is SyncResult.Updated)
        assertEquals(SyncActivity.Finished(success), sync.activity.value[source]?.state)
        val branch = source.copy(branch = "alternate")
        http.archiveCode = 503
        val failure = sync.sync(branch, force = true)
        assertTrue(failure is SyncResult.Failed)
        assertEquals(SyncActivity.Finished(failure), sync.activity.value[branch]?.state)
        assertEquals(SyncActivity.Finished(success), sync.activity.value[source]?.state)

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        http.beforeOpen = { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
        val other = source.copy(repo = "other")
        val job = launch(Dispatchers.IO) { sync.sync(other) }
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            assertEquals(SyncActivity.Running, sync.activity.value[other]?.state)
            job.cancel()
        } finally {
            release.countDown()
            job.join()
        }
        assertEquals(SyncActivity.Interrupted, sync.activity.value[other]?.state)
        assertEquals(SyncActivity.Finished(success), sync.activity.value[source]?.state)
        assertNull(db.content().meta(other.id))
    }

    @Test fun launchPreflightDatabaseFailureSettlesActivityAndQueuedSyncRecoversAfterRepair() = runBlocking {
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val database = db.openHelper.writableDatabase
        database.execSQL("ALTER TABLE listening_task_sync RENAME TO unavailable_task_sync")
        val ownerScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        val failedPreflight = kotlinx.coroutines.CompletableDeferred<SyncResult>()
        val repaired = kotlinx.coroutines.CompletableDeferred<Unit>()
        val owner = SyncCoordinator(ownerScope, sync.activity) { request ->
            if (request.kind == SyncKind.Automatic) {
                sync.syncAutomatically(request.source, 6).also { failedPreflight.complete(it); repaired.await() }
            } else sync.sync(request.source, force = request.kind == SyncKind.Forced)
        }
        var restored = false
        try {
            kotlinx.coroutines.withTimeout(10_000) {
                val launch = owner.request(source, SyncKind.Automatic)
                val failure = failedPreflight.await() as SyncResult.Failed
                assertEquals(false, failure.retryable)
                assertEquals(SyncActivity.Finished(failure), sync.activity.value[source]?.state)
                assertNull(settings.sync.lastAutomaticAttemptMs(source))
                val queued = owner.request(source, SyncKind.Forced)
                database.execSQL("ALTER TABLE unavailable_task_sync RENAME TO listening_task_sync")
                restored = true
                repaired.complete(Unit)
                assertEquals(failure, launch.await())
                assertTrue(queued.await() is SyncResult.Updated)
                assertEquals(SyncResult.UpToDate, owner.request(source).await())
                assertEquals(SyncActivity.Finished(SyncResult.UpToDate), owner.activity.value[source])
            }
        } finally {
            if (!restored) database.execSQL("ALTER TABLE unavailable_task_sync RENAME TO listening_task_sync")
            repaired.complete(Unit)
            ownerScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }

    @Test fun contentAvailabilityKeepsMetadataLessCacheAndSeparatesSources() = runBlocking {
        assertEquals(false, db.content().observeContentReady(source.id).first())
        db.content().insertWords(listOf(WordEntity(source.id, "語", "ご", "word", null, "語", "", "body")))
        assertNull(db.content().meta(source.id))
        assertEquals(true, db.content().observeContentReady(source.id).first())
        assertEquals(false, db.content().observeContentReady("fixture/other").first())
        db.content().clearWords(source.id)
        db.content().putMeta(SyncMetaEntity(source.id, "empty-optional-sections", 0, 0))
        assertEquals(true, db.content().observeContentReady(source.id).first())
    }

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        sync = ContentSync(db, settings.sync, http)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
    }

    @After fun cleanup() { db.close() }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class KanjiReadingSyncTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync

    private fun meaningArchive(declaration: String = "") = archiveFiles("v1", mapOf(
        "kanji/日.md" to kanjiMd("日", "sun").replace("distractors:", "$declaration\ndistractors:").toByteArray(),
        "kanji/月.md" to kanjiMd("月", "moon").toByteArray(),
    ))

    @Test
    fun removingAnAskableReadingCancelsItsTransitionAndRestoresItsNaturalDueDate() = runBlocking {
        fun snapshot(removeReading: Boolean): ByteArray {
            val rest = kanjiMd("休", "rest")
                .replace("onyomi: [ニチ]", "onyomi: [キュウ]")
                .replace("distractors:", "${if (removeReading) "quizOnyomi: []\n" else ""}distractors:")
            val body = kanjiMd("体", "body")
                .replace("jlpt: 5", "jlpt: 4")
                .replace("jlpt-n5", "jlpt-n4")
                .replace("onyomi: [ニチ]", "onyomi: [タイ]")
            return archiveFiles("v1", mapOf(
                "kanji/休.md" to rest.toByteArray(), "kanji/体.md" to body.toByteArray(),
                "kanji/白.md" to kanjiMd("白", "white").replace("onyomi: [ニチ]", "onyomi: [ハク]").toByteArray(),
            ))
        }
        http.archiveBytes = snapshot(false)
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val now = System.currentTimeMillis()
        val naturalDue = now + 90 * KanjiTransitionChecks.DAY_MS
        val target = ReviewStateEntity(source.id, Stacks.JLPT_STATE, "休", "KanjiOn", "Review", 30.0, 4.0,
            naturalDue, now - KanjiTransitionChecks.DAY_MS, 8, 1, "きゅう")
        db.reviews().putState(target)
        val trigger = ReviewStateEntity(source.id, Stacks.JLPT_STATE, "体", "KanjiOn", "Review", 1.0, 5.0,
            now + KanjiTransitionChecks.DAY_MS, now, 1, 0, "たい")
        db.recordKanjiReview(trigger, ReviewLogEntity(0, source.id, Stacks.JLPT_STATE, "体", "KanjiOn", 3, now, "たい"))
        val reserved = db.reviews().allTransitionChecks().single()
        assertEquals(reserved.dueMs, db.reviews().states(source.id, Stacks.JLPT_STATE, "KanjiOn").single { it.kanji == "休" }.dueMs)

        http.archiveBytes = snapshot(true)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_transition_cancel BEFORE UPDATE OF cancelledAtMs ON jlpt_transition_checks " +
                "BEGIN SELECT RAISE(ABORT, 'fixture failure'); END",
        )
        try {
            assertTrue(sync.sync(source, force = true) is SyncResult.Failed)
            assertEquals(reserved, db.reviews().allTransitionChecks().single())
            assertEquals(reserved.dueMs, db.reviews().states(source.id, Stacks.JLPT_STATE, "KanjiOn").single { it.kanji == "休" }.dueMs)
            assertNull(db.content().kanji(source.id).single { it.kanji == "休" }.quizOnyomi)
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_transition_cancel")
        }
        assertTrue(sync.sync(source, force = true) is SyncResult.Updated)
        val cancelled = db.reviews().allTransitionChecks().single()
        assertNotNull(cancelled.cancelledAtMs)
        assertNull(cancelled.completedAtMs)
        assertEquals(target, db.reviews().states(source.id, Stacks.JLPT_STATE, "KanjiOn").single { it.kanji == "休" })
        assertEquals(1, db.reviews().allLog().size)
    }

    @Test
    fun meaningEpochRefreshesSameHeadAndVersionThroughFullAndSlimMappings() = runBlocking {
        http.archiveBytes = meaningArchive()
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val other = source.copy(owner = "Other")
        assertTrue(sync.sync(other) is SyncResult.Updated)
        val otherMeta = db.content().meta(other.id)!!.copy(kanjiMeaningParserEpoch = 0)
        db.content().putMeta(otherMeta)
        db.reviews().record(
            ReviewStateEntity(source.id, "all", "日", "Quiz", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, "all", "日", "Quiz", 3, 500),
        )
        val history = db.reviews().allStates() to db.reviews().allLog()
        val oldMeta = db.content().meta(source.id)!!.copy(kanjiMeaningParserEpoch = 0)
        db.content().putMeta(oldMeta)
        val downloads = http.downloads
        http.archiveBytes = meaningArchive("quiz_exclusions: [月]")
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        val full = db.content().kanji(source.id).map { it.toQuizCard() }
        assertEquals(listOf("月"), full.single { it.kanji == "日" }.quizExclusions)
        assertEquals(full, db.content().kanjiLite(source.id).map { it.toQuizCard() })
        assertEquals(full, db.content().observeKanjiLite(source.id).first().map { it.toQuizCard() })
        for (target in full) {
            assertEquals(listOf(target.kanji), io.github.stopcran.kanji.core.quiz.QuizBuilder
                .options(target, full, kotlin.random.Random(4)).map { it.kanji })
        }
        assertEquals(history, db.reviews().allStates() to db.reviews().allLog())
        assertEquals(otherMeta, db.content().meta(other.id))
        assertTrue(db.content().kanji(other.id).all { it.quizExclusions.isEmpty() })
        assertEquals(ContentParser.KANJI_MEANING_PARSER_EPOCH, db.content().meta(source.id)!!.kanjiMeaningParserEpoch)
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertEquals(downloads + 1, http.downloads)
    }

    @Test
    fun kanaNoteRefreshAndReplacementAreBoundToAcceptedSnapshot() = runBlocking {
        val note = "---\ntitle: Fixture note\nkana: [は, へ, を, ヲ]\n---\n# Fixture note\n\n[Details](details.md)"
        http.archiveBytes = archiveFiles("v1", mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "articles/kana-particles.md" to note.toByteArray(),
            "articles/details.md" to "# Details".toByteArray(),
        ))
        suspend fun lookup(id: String = source.id, branch: String = source.branch, revision: String = SHA_A,
            language: String = "en", glyph: String = "は") = db.content().observeKanaNote(id, branch, revision, language, glyph).first()
        assertNull(lookup())
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val meta = requireNotNull(db.content().meta(source.id))
        db.content().clearKanaNotes(source.id)
        db.content().putMeta(meta.copy(articleParserEpoch = 0, importedBranch = null))
        assertNull(lookup())
        val downloads = http.downloads
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertEquals(meta.contentRevision, db.content().meta(source.id)?.contentRevision)
        assertEquals("# Fixture note\n\n[Details](details.md)", lookup()?.body)
        assertEquals("kana-particles", lookup(glyph = "ヲ")?.slug)
        assertNull(lookup(glyph = "ハ"))
        assertNull(lookup(branch = "other"))
        assertNull(lookup(id = "other/source"))
        assertNull(lookup(revision = SHA_B))
        assertNull(lookup(language = "ru"))
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertEquals(downloads + 1, http.downloads)
        http.headFails = true
        assertTrue(sync.sync(source, force = true) is SyncResult.Updated)
        assertNull(db.content().meta(source.id)?.contentRevision)
        assertNull(lookup())
        http.headFails = false
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals("kana-particles", lookup()?.slug)
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        http.headSha = SHA_B
        http.archiveBytes = archive("v2", mapOf("日" to "sun"))
        assertTrue(sync.sync(source.copy(branch = "other")) is SyncResult.Updated)
        assertNull(lookup())
        assertNull(lookup(branch = "other", revision = SHA_B))
        assertNull(db.content().article(source.id, "kana-particles"))
    }

    @Test
    fun writingEntryRefreshAndAdmissionFollowSelectedSnapshot() = runBlocking {
        val overview = "---\ntitle: Writing\napp_entry: writing-system\n---\n# Writing overview"
        http.archiveBytes = archiveFiles("v1", mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "articles/japanese-writing-system-overview.md" to overview.toByteArray(),
        ))
        suspend fun lookup(
            id: String = source.id, branch: String = source.branch, language: String = "en", entry: String = "writing-system",
        ) = db.content().observeArticleEntry(id, branch, language, entry).first()
        assertNull(lookup())
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val meta = requireNotNull(db.content().meta(source.id))
        db.content().clearArticleEntries(source.id)
        db.content().putMeta(meta.copy(articleParserEpoch = 0, importedBranch = null))
        assertNull(lookup())
        val downloads = http.downloads
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertEquals("japanese-writing-system-overview", lookup()?.slug)
        assertNull(lookup(language = "ru"))
        assertNull(lookup(entry = "another-entry"))
        assertNull(lookup(branch = "other"))
        assertNull(lookup(id = "other/source"))
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertEquals(downloads + 1, http.downloads)
        // Unlike a captured Kana question, the entry is not revision-bound: an unknown head keeps the accepted article.
        http.headFails = true
        assertTrue(sync.sync(source, force = true) is SyncResult.Updated)
        assertNull(db.content().meta(source.id)?.contentRevision)
        assertEquals("japanese-writing-system-overview", lookup()?.slug)
        http.headFails = false
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals("japanese-writing-system-overview", lookup()?.slug)
        http.headSha = SHA_B
        http.archiveBytes = archive("v2", mapOf("日" to "sun"))
        assertTrue(sync.sync(source.copy(branch = "other")) is SyncResult.Updated)
        assertNull(lookup())
    }

    /** #194: like #193 notes, a committed-but-unmirrored candidate for another source or branch hides the entry. */
    @Test
    fun writingEntryHonoursTheDurableAcceptedSource() = runBlocking {
        val meta = SyncMetaEntity(source.id, "v1", 1, 0, contentRevision = SHA_A, importedBranch = source.branch,
            articleParserEpoch = ContentParser.ARTICLE_PARSER_EPOCH)
        db.content().replaceContent(source.id, ContentRows(emptyList(), emptyList(),
            listOf(ArticleEntity(source.id, "overview", "Overview", "Body")),
            articleEntries = listOf(ArticleEntryEntity(source.id, "writing-system", "overview"))), meta)
        suspend fun lookup() = db.content().observeArticleEntry(source.id, source.branch, "en", "writing-system").first()
        fun accepted(id: String, branch: String) = AcceptedSourceEntity(token = "t", sourceId = id, url = "https://github.com/$id",
            branch = branch, baseLanguage = "en", head = SHA_A, grammarParserEpoch = 0, counterParserEpoch = 0,
            sceneParserEpoch = 0, listeningParserEpoch = 0, acceptedAtMs = 0)
        assertEquals("overview", lookup()?.slug)
        db.sourceAcceptance().put(accepted("other/source", source.branch))
        assertNull(lookup())
        db.sourceAcceptance().put(accepted(source.id, "other"))
        assertNull(lookup())
        db.sourceAcceptance().put(accepted(source.id, source.branch))
        assertEquals("overview", lookup()?.slug)
    }

    /** #194: the writing-entry epoch must not hide #193 notes from an epoch-1 cache that cannot be refreshed offline. */
    @Test
    fun epochOneKanaNotesStayVisibleOfflineWhileWritingEntryAwaitsReimport() = runBlocking {
        val note = "---\ntitle: Fixture note\nkana: [は]\n---\n# Fixture note"
        val overview = "---\ntitle: Writing\napp_entry: writing-system\n---\n# Writing overview"
        http.archiveBytes = archiveFiles("v1", mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "articles/kana-particles.md" to note.toByteArray(),
            "articles/japanese-writing-system-overview.md" to overview.toByteArray(),
        ))
        suspend fun note() = db.content().observeKanaNote(source.id, source.branch, SHA_A, "en", "は").first()
        suspend fun entry() = db.content().observeArticleEntry(source.id, source.branch, "en", "writing-system").first()
        assertTrue(sync.sync(source) is SyncResult.Updated)
        db.content().clearArticleEntries(source.id)
        db.content().putMeta(requireNotNull(db.content().meta(source.id)).copy(articleParserEpoch = 1))
        assertEquals("kana-particles", note()?.slug)
        assertNull(entry())
        http.archiveFails = true
        assertTrue(sync.sync(source) is SyncResult.Failed)
        assertEquals(1, db.content().meta(source.id)?.articleParserEpoch)
        assertEquals("kana-particles", note()?.slug)
        assertNull(entry())
        http.archiveFails = false
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(ContentParser.ARTICLE_PARSER_EPOCH, db.content().meta(source.id)?.articleParserEpoch)
        assertEquals("kana-particles", note()?.slug)
        assertEquals("japanese-writing-system-overview", entry()?.slug)
    }

    /**
     * #194 degraded case (owner decision: keep the #193 rule): when the epoch reimport's head lookup fails but the branch
     * archive downloads, no revision is pinned, so Kana notes wait for a resolved sync while the unpinned entry appears.
     */
    @Test
    fun epochReimportWithUnresolvedHeadHidesPinnedNotesUntilAResolvedSync() = runBlocking {
        val note = "---\ntitle: Fixture note\nkana: [は]\n---\n# Fixture note"
        val overview = "---\ntitle: Writing\napp_entry: writing-system\n---\n# Writing overview"
        http.archiveBytes = archiveFiles("v1", mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "articles/kana-particles.md" to note.toByteArray(),
            "articles/japanese-writing-system-overview.md" to overview.toByteArray(),
        ))
        suspend fun note() = db.content().observeKanaNote(source.id, source.branch, SHA_A, "en", "は").first()
        suspend fun entry() = db.content().observeArticleEntry(source.id, source.branch, "en", "writing-system").first()
        assertTrue(sync.sync(source) is SyncResult.Updated)
        db.content().clearArticleEntries(source.id)
        db.content().putMeta(requireNotNull(db.content().meta(source.id)).copy(articleParserEpoch = 1))
        assertEquals("kana-particles", note()?.slug)
        assertNull(entry())
        http.headFails = true
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val degraded = requireNotNull(db.content().meta(source.id))
        assertEquals(ContentParser.ARTICLE_PARSER_EPOCH, degraded.articleParserEpoch)
        assertNull(degraded.contentRevision)
        assertNull(note())
        assertEquals("japanese-writing-system-overview", entry()?.slug)
        http.headFails = false
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(SHA_A, db.content().meta(source.id)?.contentRevision)
        assertEquals("kana-particles", note()?.slug)
        assertEquals("japanese-writing-system-overview", entry()?.slug)
    }

    /** #153/#155: a same-head, same-version deck is reimported once when word typing metadata is newly retained. */
    @Test
    fun wordEpochRefreshesTypingMetadataOnceForSameHeadVersionThroughFullAndLiteMappings() = runBlocking {
        fun word(word: String, hint: String?, alternative: String? = null) =
            ("---\nword: $word\nreading: しぼる\ntitle: to squeeze $word\nkanji: []\n" +
                (if (hint == null) "" else "typing_hint: $hint\n") +
                (if (alternative == null) "" else "typing_alternatives: [$alternative]\n") + "---\nBody\n").toByteArray()
        http.archiveBytes = archiveFiles("v1", mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "words/搾る.md" to word("搾る", "扌", "絞る"),
            "words/絞る.md" to word("絞る", "糸"),
            "words/猫.md" to word("猫", null),
        ))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val hints = mapOf("搾る" to "扌", "絞る" to "糸", "猫" to null)
        val alternatives = mapOf("搾る" to listOf("絞る"), "絞る" to emptyList(), "猫" to emptyList())
        // Simulates the pre-#153 import of the same snapshot: the hint column was not populated then.
        db.openHelper.writableDatabase.execSQL("UPDATE words SET typingHint = NULL")
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertTrue(db.content().words(source.id).all { it.typingHint == null })
        db.content().putMeta(db.content().meta(source.id)!!.copy(wordParserEpoch = 0))
        db.reviews().record(
            ReviewStateEntity(source.id, "all", "搾る", "WordType", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, "all", "搾る", "WordType", 3, 500),
        )
        val history = db.reviews().allStates() to db.reviews().allLog()
        val downloads = http.downloads
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertEquals(hints, db.content().words(source.id).associate { it.word to it.typingHint })
        assertEquals(hints, db.content().wordsLite(source.id).associate { it.word to it.typingHint })
        assertEquals(hints, db.content().observeWordsLite(source.id).first().associate { it.word to it.typingHint })
        assertEquals(hints, db.content().observeWords(source.id).first().associate { it.word to it.typingHint })
        assertEquals(alternatives, db.content().words(source.id).associate { it.word to it.toCard().typingAlternatives })
        assertEquals(alternatives, db.content().wordsLite(source.id).associate { it.word to it.toCard().typingAlternatives })
        assertEquals(alternatives, db.content().observeWordsLite(source.id).first().associate { it.word to it.toCard().typingAlternatives })
        assertEquals(alternatives, db.content().observeWords(source.id).first().associate { it.word to it.toCard().typingAlternatives })
        assertEquals(history, db.reviews().allStates() to db.reviews().allLog())
        assertEquals(ContentParser.WORD_PARSER_EPOCH, db.content().meta(source.id)!!.wordParserEpoch)
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertEquals(downloads + 1, http.downloads)
    }

    @Test
    fun failedMeaningEpochRefreshPreservesSnapshotAndEpochAndRetriesWithoutHeadOrVersionChange() = runBlocking {
        http.archiveBytes = meaningArchive()
        assertTrue(sync.sync(source) is SyncResult.Updated)
        db.content().putMeta(db.content().meta(source.id)!!.copy(kanjiMeaningParserEpoch = 0))
        val accepted = db.content().meta(source.id) to db.content().kanji(source.id)
        for (declaration in listOf("quiz_exclusions: null", "quiz_exclusions: [未]")) {
            http.archiveBytes = meaningArchive(declaration)
            assertTrue(sync.sync(source) is SyncResult.Failed)
            assertEquals(accepted, db.content().meta(source.id) to db.content().kanji(source.id))
        }
        http.archiveFails = true
        assertTrue(sync.sync(source) is SyncResult.Failed)
        assertEquals(accepted, db.content().meta(source.id) to db.content().kanji(source.id))
        http.archiveFails = false
        http.archiveBytes = meaningArchive("quiz_exclusions: [月]")
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_meaning_meta BEFORE INSERT ON sync_meta BEGIN SELECT RAISE(ABORT, 'fixture failure'); END",
        )
        try {
            assertTrue(sync.sync(source) is SyncResult.Failed)
            assertEquals(accepted, db.content().meta(source.id) to db.content().kanji(source.id))
        } finally {
            db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_meaning_meta")
        }
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(ContentParser.KANJI_MEANING_PARSER_EPOCH, db.content().meta(source.id)!!.kanjiMeaningParserEpoch)
    }

    @Test
    fun acceptedReadingEpochRefreshesSameHeadAndVersionWithoutResettingSchedules() = runBlocking {
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val other = source.copy(owner = "Other")
        assertTrue(sync.sync(other) is SyncResult.Updated)
        db.reviews().record(
            ReviewStateEntity(source.id, "all", "日", "KanjiOn", "Review", 12.5, 5.0, 999, 500, 3, 1, "にち"),
            ReviewLogEntity(0, source.id, "all", "日", "KanjiOn", 3, 500, "にち"),
        )
        val before = db.reviews().allStates() to db.reviews().allLog()
        db.content().putMeta(db.content().meta(source.id)!!.copy(kanjiReadingParserEpoch = 0))
        val downloads = http.downloads
        http.archiveBytes = archiveFiles("v1", mapOf("kanji/日.md" to kanjiMd("日", "sun")
            .replace("distractors:", "quizOnyomi: []\nquizKunyomi: [ひ]\ndistractors:").toByteArray()))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        val card = db.content().kanji(source.id).single()
        assertEquals(emptyList<String>(), card.toReadingCard().askOn)
        assertEquals(listOf("ひ"), card.toReadingCard().askKun)
        assertEquals(listOf("ニチ"), card.toReadingCard().on)
        assertEquals(card.toReadingCard(), db.content().kanjiLite(source.id).single().toReadingCard())
        assertEquals(card.toReadingCard(), db.content().observeKanjiLite(source.id).first().single().toReadingCard())
        assertEquals(before, db.reviews().allStates() to db.reviews().allLog())
        assertNull(db.content().kanji(other.id).single().quizOnyomi)
        assertNull(db.content().kanjiLite(other.id).single().quizOnyomi)
        assertEquals(ContentParser.KANJI_READING_PARSER_EPOCH, db.content().meta(source.id)!!.kanjiReadingParserEpoch)
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
        assertEquals(downloads + 1, http.downloads)
    }

    @Test
    fun rejectedReadingRefreshRetainsAcceptedContentAndEpochThenRetriesUnchangedHead() = runBlocking {
        assertTrue(sync.sync(source) is SyncResult.Updated)
        db.content().putMeta(db.content().meta(source.id)!!.copy(kanjiReadingParserEpoch = 0))
        val accepted = db.content().meta(source.id)
        http.archiveBytes = archiveFiles("v1", mapOf("kanji/日.md" to kanjiMd("日", "sun")
            .replace("distractors:", "quizOnyomi: null\ndistractors:").toByteArray()))
        assertTrue(sync.sync(source) is SyncResult.Failed)
        assertEquals(accepted, db.content().meta(source.id))
        assertNull(db.content().kanji(source.id).single().quizOnyomi)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(ContentParser.KANJI_READING_PARSER_EPOCH, db.content().meta(source.id)!!.kanjiReadingParserEpoch)
    }

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        sync = ContentSync(db, settings.sync, http)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
    }

    @After
    fun tearDown() {
        db.close()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContentSyncTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync

    @Test
    fun taskRejectionRetainsCatalogButUpdatesOtherContentAndRetriesUnchangedHead() = runBlocking {
        val task = io.github.stopcran.kanji.core.approvedTask()
        val path = "listening-tasks/${task.task.id}.json"
        val taskFiles = mapOf(path to task.json.toByteArray(), "task-audio/test-tone.ogg" to io.github.stopcran.kanji.core.taskTone())
        http.archiveBytes = archiveFiles("task-v1", taskFiles + ("kanji/日.md" to kanjiMd("日", "sun").toByteArray()))
        val first = sync.sync(source)
        assertTrue(first.toString(), first is SyncResult.Updated)
        assertEquals(SHA_A, db.listeningTasks().sync(source.id)?.acceptedRevision)
        http.headSha = SHA_B
        http.archiveBytes = archiveFiles("task-v2", taskFiles + (path to "{".toByteArray()) +
            ("kanji/日.md" to kanjiMd("日", "day").toByteArray()))
        val rejected = sync.sync(source)
        assertTrue(rejected is SyncResult.Updated && rejected.problems.any { it.contains("keeping the last accepted") })
        assertEquals("day", db.content().kanji(source.id).single().title)
        assertEquals(task.json, db.listeningTasks().tasks(source.id).single().json)
        assertEquals(SHA_A, db.listeningTasks().sync(source.id)?.acceptedRevision)
        assertEquals(SHA_B, db.listeningTasks().sync(source.id)?.attemptedRevision)
        val downloads = http.downloads
        http.archiveBytes = archiveFiles("task-v2", taskFiles + ("kanji/日.md" to kanjiMd("日", "day").toByteArray()))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertEquals(SHA_B, db.listeningTasks().sync(source.id)?.acceptedRevision)
        assertNull(db.listeningTasks().sync(source.id)?.problem)
        assertTrue(sync.sync(source) is SyncResult.UpToDate)
    }

    @RunWith(RobolectricTestRunner::class)
    @Config(sdk = [28], manifest = Config.NONE, application = Application::class)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @SQLiteMode(SQLiteMode.Mode.NATIVE)
    class SourceCandidateImportTest {
        private val source = RepoSource("Owner", "Accepted", "main")
        private val http = FakeHttp()
        private lateinit var db: AppDatabase
        private lateinit var settings: Settings
        private lateinit var sync: ContentSync

        @Before
        fun setup() {
            val context = RuntimeEnvironment.getApplication()
            context.getSharedPreferences("settings", 0).edit().clear().commit()
            db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
            settings = Settings(context)
            settings.setSource("https://github.com/${source.owner}/${source.repo}", source.branch)
            sync = ContentSync(db, settings.sync, http, selectedSource = { settings.source.value })
            http.archiveBytes = archive("accepted-v1", mapOf("日" to "sun"))
        }

        @After
        fun cleanup() {
            db.close()
        }

        @Test
        fun candidateSupersededDuringImportRollsBackWithoutChangingAcceptedSourceOrCache() = runBlocking {
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val before = requireNotNull(db.content().meta(source.id))
            val candidate = requireNotNull(sync.beginSourceCandidate(settings, "https://github.com/Candidate/Repo", "ru-pilot-a"))
            http.archiveBytes = archive("candidate-v1", mapOf("月" to "moon"))
            val validated = sync.validateSourceCandidate(candidate.source, candidate.token) as SourceCandidateResult.Validated
            var checks = 0

            val result = sync.acceptSourceCandidate(
                validated.candidate,
                { ++checks < 3 },
                { accepted -> check(settings.acceptSourceCandidate(accepted)) },
            )

            assertTrue(result is SyncResult.Failed)
            assertEquals(source, settings.source.value)
            assertEquals(before, db.content().meta(source.id))
            assertNull(db.content().meta(candidate.source.id))
            assertNull(settings.sync.baseLanguage(candidate.source.id))
            assertNull(db.sourceAcceptance().current())
        }

        @Test
        fun cancellationAtTransactionCommitBoundaryCannotSplitSelectedBranchFromSharedCache() = runBlocking {
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val candidate = requireNotNull(
                sync.beginSourceCandidate(settings, "https://github.com/${source.owner}/${source.repo}", "candidate-b"),
            )
            http.archiveBytes = archive("candidate-v1", mapOf("月" to "moon"))
            val validated = sync.validateSourceCandidate(candidate.source, candidate.token) as SourceCandidateResult.Validated
            val atCommit = CompletableDeferred<Unit>()
            val releaseCommit = CompletableDeferred<Unit>()
            sync.beforeCandidateCommit = { atCommit.complete(Unit); releaseCommit.await() }

            val accepting = async(Dispatchers.IO) {
                sync.acceptSourceCandidate(
                    validated.candidate,
                    { settings.isCurrentSourceCandidate(candidate.token) },
                    { accepted -> check(settings.acceptSourceCandidate(accepted)) },
                )
            }
            atCommit.await()
            val cancelling = async(Dispatchers.IO) {
                sync.cancelSourceCandidate(settings, candidate.token)
            }
            yield()
            assertFalse(cancelling.isCompleted)
            releaseCommit.complete(Unit)

            assertTrue(accepting.await() is SyncResult.Updated)
            cancelling.await()
            assertEquals(candidate.source, settings.source.value)
            assertEquals("moon", db.content().kanji(source.id).single().title)
            assertEquals(candidate.token, db.sourceAcceptance().current()?.token)
            assertEquals(candidate.source.branch, db.sourceAcceptance().current()?.branch)
        }

        @Test
        fun failedSameSourceCandidateAcceptanceKeepsNewerAcceptedCache() = runBlocking {
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val candidate = requireNotNull(
                sync.beginSourceCandidate(settings, "https://github.com/${source.owner}/${source.repo}", source.branch),
            )
            http.archiveBytes = archive(
                "candidate-v2",
                mapOf("日" to "candidate day", "月" to "moon"),
                corrupt = setOf("月"),
            )
            val validated = sync.validateSourceCandidate(candidate.source, candidate.token) as SourceCandidateResult.Validated

            http.headSha = SHA_B
            http.archiveBytes = archive("accepted-v3", mapOf("日" to "newer day", "月" to "moon"))
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val cacheBeforeFailure = db.content().kanji(source.id)

            val result = sync.acceptSourceCandidate(
                validated.candidate,
                { settings.isCurrentSourceCandidate(candidate.token) },
                { accepted -> check(settings.acceptSourceCandidate(accepted)) },
            )

            assertTrue(result.toString(), result is SyncResult.Failed)
            assertEquals(source, candidate.source)
            assertEquals(source, settings.source.value)
            assertTrue(settings.isCurrentSourceCandidate(candidate.token))
            assertEquals(cacheBeforeFailure, db.content().kanji(source.id))
            assertEquals("newer day", db.content().kanji(source.id).single { it.kanji == "日" }.title)
            assertNull(db.sourceAcceptance().current())
        }

        @Test
        fun queuedOrdinarySyncCannotOverwriteAcceptedBranchOrProgress() = runBlocking {
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val reviewProgress = ReviewStateEntity(source.id, "all", "日", "Quiz", "Review", 2.0, 5.0, 900, 800, 2, 1)
            val kanaProgress = ReviewStateEntity(KANA_SOURCE_ID, "hiragana", "あ", "KanaToRomaji", "Review", 3.0, 4.0, 900, 800, 3, 0)
            db.reviews().putState(reviewProgress)
            db.reviews().putState(kanaProgress)
            val candidate = requireNotNull(
                sync.beginSourceCandidate(settings, "https://github.com/${source.owner}/${source.repo}", "candidate-b"),
            )
            http.archiveBytes = archive("candidate-v1", mapOf("月" to "moon"))
            http.headSha = SHA_B
            val validated = sync.validateSourceCandidate(candidate.source, candidate.token) as SourceCandidateResult.Validated
            val atCommit = CompletableDeferred<Unit>()
            val releaseCommit = CompletableDeferred<Unit>()
            sync.beforeCandidateCommit = { atCommit.complete(Unit); releaseCommit.await() }

            val accepting = async(Dispatchers.IO) {
                sync.acceptSourceCandidate(
                    validated.candidate,
                    { settings.isCurrentSourceCandidate(candidate.token) },
                    { accepted -> check(settings.acceptSourceCandidate(accepted)) },
                )
            }
            atCommit.await()

            val ordinaryScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val enteredOrdinarySync = CompletableDeferred<Unit>()
                val coordinator = SyncCoordinator(ordinaryScope, sync.activity) { request ->
                    enteredOrdinarySync.complete(Unit)
                    sync.sync(request.source, force = request.kind == SyncKind.Forced)
                }
                val staleRequest = coordinator.request(source)
                enteredOrdinarySync.await()
                http.archiveBytes = archive("stale-branch-a", mapOf("日" to "stale sun"))
                releaseCommit.complete(Unit)

                assertTrue(accepting.await() is SyncResult.Updated)
                val downloadsAfterAcceptance = http.downloads
                assertTrue(staleRequest.await() is SyncResult.UpToDate)

                assertEquals(candidate.source, settings.source.value)
                assertEquals(candidate.source.branch, db.sourceAcceptance().current()?.branch)
                assertEquals("moon", db.content().kanji(source.id).single().title)
                assertEquals(downloadsAfterAcceptance, http.downloads)
                assertEquals(reviewProgress, db.reviews().states(source.id, "all", "Quiz").single())
                assertEquals(kanaProgress, db.reviews().states(KANA_SOURCE_ID, "hiragana", "KanaToRomaji").single())
            } finally {
                releaseCommit.complete(Unit)
                ordinaryScope.cancel()
            }
        }

        @Test
        fun processRestartRecoversCandidateCommittedBeforeSettingsMirror() = runBlocking {
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val candidate = requireNotNull(
                sync.beginSourceCandidate(settings, "https://github.com/${source.owner}/${source.repo}", "candidate-restart"),
            )
            http.archiveBytes = archive("candidate-v1", mapOf("月" to "moon"))
            val validated = sync.validateSourceCandidate(candidate.source, candidate.token) as SourceCandidateResult.Validated

            try {
                sync.acceptSourceCandidate(
                    validated.candidate,
                    { settings.isCurrentSourceCandidate(candidate.token) },
                ) { error("Simulated process death after the durable Room commit") }
                error("Expected the post-commit process-death simulation")
            } catch (expected: IllegalStateException) {
                assertEquals("Simulated process death after the durable Room commit", expected.message)
            }

            assertEquals(source, settings.source.value)
            assertEquals(candidate.token, db.sourceAcceptance().current()?.token)
            assertEquals("moon", db.content().kanji(source.id).single().title)
            val restartedSettings = Settings(RuntimeEnvironment.getApplication())
            val restartedSync = ContentSync(db, restartedSettings.sync, http)
            restartedSync.recoverCommittedCandidate(restartedSettings)
            assertEquals(candidate.source, restartedSettings.source.value)
            assertNull(restartedSettings.pendingSourceCandidate.value)
            assertEquals("moon", db.content().kanji(source.id).single().title)
        }

        @Test
        fun intentionalDefaultTransitionsReplaceObsoleteAuthorityAndSyncNormalAndForcedMain() = runBlocking {
            val english = LanguageSources.defaultForBase("en")
            val russian = LanguageSources.defaultForBase("ru")
            settings.setSource("https://github.com/${english.owner}/${english.repo}", english.branch)
            sync = ContentSync(db, settings.sync, http, selectedSource = { settings.source.value })
            assertTrue(sync.sync(english) is SyncResult.Updated)

            val reviewProgress = ReviewStateEntity(english.id, "all", "日", "Quiz", "Review", 2.0, 5.0, 900, 800, 2, 1)
            val kanaProgress = ReviewStateEntity(KANA_SOURCE_ID, "hiragana", "あ", "KanaToRomaji", "Review", 3.0, 4.0, 900, 800, 3, 0)
            db.reviews().putState(reviewProgress)
            db.reviews().putState(kanaProgress)

            val draft = requireNotNull(sync.beginSourceCandidate(
                settings, "https://github.com/${english.owner}/${english.repo}", "accepted-non-main",
            ))
            http.archiveBytes = archive("accepted-non-main", mapOf("月" to "candidate moon"))
            val validated = sync.validateSourceCandidate(draft.source, draft.token) as SourceCandidateResult.Validated
            assertTrue(sync.acceptSourceCandidate(
                validated.candidate,
                { settings.isCurrentSourceCandidate(draft.token) },
                { accepted -> check(settings.acceptSourceCandidate(accepted)) },
            ) is SyncResult.Updated)
            assertEquals("accepted-non-main", settings.source.value.branch)

            assertNull(sync.selectAppLanguage(settings, AppLanguage.Russian))
            assertEquals(draft.source, settings.source.value)
            assertTrue(sync.selectDefaultSource(settings, russian, AppLanguage.Russian))
            assertEquals(russian, settings.source.value)
            assertTrue(db.sourceAcceptance().current()?.token?.startsWith("source-authority:") == true)

            assertEquals(english, sync.selectAppLanguage(settings, AppLanguage.English))
            assertEquals(english, settings.source.value)
            assertEquals(english.branch, db.sourceAcceptance().current()?.branch)

            http.headSha = SHA_B
            http.archiveBytes = archive("english-main-normal", mapOf("日" to "normal main sun"))
            val normal = sync.sync(english)
            assertTrue(normal.toString(), normal is SyncResult.Updated)
            assertEquals("normal main sun", db.content().kanji(english.id).single().title)
            assertEquals(reviewProgress, db.reviews().states(english.id, "all", "Quiz").single())
            assertEquals(kanaProgress, db.reviews().states(KANA_SOURCE_ID, "hiragana", "KanaToRomaji").single())

            http.headSha = "cccccccccccccccccccccccccccccccccccccccc"
            http.archiveBytes = archive("english-main-forced", mapOf("日" to "forced main sun"))
            val forced = sync.sync(english, force = true)
            assertTrue(forced.toString(), forced is SyncResult.Updated)
            assertEquals("forced main sun", db.content().kanji(english.id).single().title)
        }

        @Test
        fun interruptedDefaultTransitionRecoversTheDurableSelectionMirror() = runBlocking {
            val english = LanguageSources.defaultForBase("en")
            val russian = LanguageSources.defaultForBase("ru")
            settings.setSource("https://github.com/${english.owner}/${english.repo}", english.branch)
            sync = ContentSync(db, settings.sync, http, selectedSource = { settings.source.value })
            sync.beforeDefaultSelectionMirror = { error("Simulated process death after the durable source selection commit") }

            try {
                sync.selectDefaultSource(settings, russian, AppLanguage.Russian)
                error("Expected the post-commit mirror interruption")
            } catch (expected: IllegalStateException) {
                assertEquals("Simulated process death after the durable source selection commit", expected.message)
            }

            assertEquals(english, settings.source.value)
            val restartedSettings = Settings(RuntimeEnvironment.getApplication())
            val restartedSync = ContentSync(db, restartedSettings.sync, http, selectedSource = { restartedSettings.source.value })
            restartedSync.recoverCommittedCandidate(restartedSettings)
            assertEquals(russian, restartedSettings.source.value)
            assertEquals(AppLanguage.Russian, restartedSettings.appLanguage.value)
        }
    }

    @Test
    fun independentTaskParserEpochReimportsAnUnchangedHead() = runBlocking {
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val previous = requireNotNull(db.listeningTasks().sync(source.id))
        db.listeningTasks().putSync(previous.copy(parserEpoch = 0))
        val downloads = http.downloads
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertEquals(io.github.stopcran.kanji.core.listening.ListeningTaskContent.PARSER_EPOCH,
            db.listeningTasks().sync(source.id)?.parserEpoch)
    }

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        sync = ContentSync(db, settings.sync, http)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun run(force: Boolean = false) = runBlocking { sync.sync(source, force) }

    private fun sceneArchive(
        version: String = "scenes",
        eligible: Boolean = true,
        second: Boolean = false,
        bytes: ByteArray = sceneWebp(),
        grammar: Pair<String, String>? = null,
    ): ByteArray {
        val legacy = if (eligible) "image: images/a.webp\nimage_scene: A scene\n" else ""
        val word = "---\nword: a\nreading: a\ntitle: warmth\nkanji: []\ntags: [onomatopoeia]\n$legacy---\nBody\n"
        val catalog = WordSceneFile(
            1, "a",
            listOf(WordScene("warmth", "Warmth", "images/a.webp", "A scene", eligible)) +
                if (second) listOf(WordScene("diagram", "Diagram", "images/b.webp", "A diagram", false)) else emptyList(),
        )
        return archiveFiles(version, buildMap {
            put("kanji/日.md", kanjiMd("日", "sun").toByteArray())
            put("words/a.md", word.toByteArray())
            put("images/a.webp", bytes)
            if (second) put("images/b.webp", sceneWebp(blue = true))
            put("scenes/a.json", Json.encodeToString(WordSceneFile.serializer(), catalog).toByteArray())
            grammar?.let {
                put("articles/pilot.md", "# Pilot\n".toByteArray())
                put("grammar/${it.first}.json", it.second.toByteArray())
            }
        })
    }

    @Test
    fun sceneEpochRefreshesAnUnchangedSnapshotWithoutResettingWordOrGrammarProgress() = runBlocking {
        val grammar = io.github.stopcran.kanji.core.grammarFixture().copy(article = "articles/pilot.md")
        http.archiveBytes = sceneArchive(second = true, grammar = grammar.id to Json.encodeToString(GrammarSet.serializer(), grammar))
        assertEquals(SyncResult.Updated(1, 1, emptyList(), grammar = grammar.exercises.size), sync.sync(source))
        assertEquals(listOf(true, false), db.content().wordScenes(source.id).map { it.quizEligible })
        assertEquals(SceneCatalog.PARSER_EPOCH, settings.sync.sceneParserEpoch(source.id))
        assertEquals(0, settings.sync.sceneParserEpoch("other/repo"))
        db.reviews().record(
            ReviewStateEntity(source.id, "words-onomatopoeia", "a", "WordPicture", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, "words-onomatopoeia", "a", "WordPicture", 3, 500),
        )
        db.reviews().recordGrammar(
            ReviewStateEntity(source.id, GRAMMAR_STACK, "alpha-a-0", "Grammar", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, GRAMMAR_STACK, "alpha-a-0", "Grammar", 3, 500),
            GrammarResponseEntity(0, source.id, GRAMMAR_STACK, "alpha-a-0", "a", "contrast", "type", "a", true),
        )
        val before = Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses())
        db.content().clearScenes(source.id)
        settings.sync.setSceneParserEpoch(source.id, 0)
        settings.setGrammarNewScope(source.id, GrammarScope.N3)
        assertEquals(SyncResult.Updated(1, 1, emptyList(), grammar = grammar.exercises.size), sync.sync(source))
        assertEquals(2, http.downloads)
        assertEquals(2, db.content().wordScenes(source.id).size)
        assertEquals(GrammarScope.N3, settings.grammarFor(source.id).newScope)
        assertEquals(ContentParser.GRAMMAR_PARSER_EPOCH, settings.grammarFor(source.id).parserEpoch)
        assertEquals(listOf(grammar), db.grammarSets(source.id))
        assertEquals(before, Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses()))
        http.headFails = true
        http.archiveFails = true
        assertTrue(sync.sync(source, force = true) is SyncResult.Failed)
        assertEquals(2, db.content().wordScenes(source.id).size)
        org.junit.Assert.assertArrayEquals(sceneWebp(), db.content().imageBytes(source.id, "a.webp"))
    }

    @Test
    fun rejectedSceneInsertionRollsBackTheWholeSnapshotAndDoesNotMarkTheUpgradeComplete() = runBlocking {
        http.archiveBytes = sceneArchive()
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val beforeWords = db.content().words(source.id)
        val beforeScenes = db.content().wordScenes(source.id)
        val beforeMeta = db.content().meta(source.id)
        db.content().insertWords(beforeWords.map { it.copy(sourceId = "other/repo") })
        db.content().insertScenes(beforeScenes.map { it.copy(sourceId = "other/repo") })
        db.content().insertImages(listOf(ImageEntity("other/repo", "a.webp", sceneWebp())))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_scene BEFORE INSERT ON word_scenes BEGIN SELECT RAISE(ABORT, 'injected scene failure'); END",
        )
        settings.sync.setSceneParserEpoch(source.id, 0)
        http.headSha = SHA_B
        http.archiveBytes = sceneArchive("changed", bytes = sceneWebp(blue = true))
        val rejected = sync.sync(source)
        assertTrue(rejected is SyncResult.Failed)
        assertEquals(beforeWords, db.content().words(source.id))
        assertEquals(beforeScenes, db.content().wordScenes(source.id))
        assertEquals(beforeMeta, db.content().meta(source.id))
        org.junit.Assert.assertArrayEquals(sceneWebp(), db.content().imageBytes(source.id, "a.webp"))
        assertEquals(0, settings.sync.sceneParserEpoch(source.id))
        assertEquals(SHA_A, settings.sync.syncedCommit(source.copy(branch = "main")))
        assertEquals(beforeScenes.map { it.copy(sourceId = "other/repo") }, db.content().wordScenes("other/repo"))
    }

    @Test
    fun sceneUpdatesRemoveOldAssetsAndNeverQuizArticleOnlyOrUndecodableImages() = runBlocking {
        http.archiveBytes = sceneArchive(second = true)
        assertTrue(sync.sync(source) is SyncResult.Updated)
        http.archiveBytes = sceneArchive("article-only", eligible = false, bytes = sceneWebp(blue = true))
        assertEquals(SyncResult.Updated(1, 1, emptyList()), sync.sync(source, force = true))
        assertEquals(1, db.content().wordScenes(source.id).size)
        assertNull(db.content().imageBytes(source.id, "b.webp"))
        org.junit.Assert.assertArrayEquals(sceneWebp(blue = true), db.content().imageBytes(source.id, "a.webp"))
        assertEquals("images/a.webp", db.content().word(source.id, "a")!!.image)
        assertNull(db.content().word(source.id, "a")!!.quizImage)
        assertTrue(db.content().observeWordsLite(source.id).first().forDirection(io.github.stopcran.kanji.core.words.WordDirection.Picture).isEmpty())
        val fake = "RIFF".toByteArray() + byteArrayOf(8, 0, 0, 0) + "WEBPxxxx".toByteArray()
        http.archiveBytes = sceneArchive("undecodable", bytes = fake)
        val result = sync.sync(source, force = true) as SyncResult.Updated
        assertTrue(result.problems.any { "Picture" in it })
        assertEquals(1, db.content().words(source.id).size)
        assertNull(db.content().word(source.id, "a")!!.quizImage)
        assertTrue(db.content().wordScenes(source.id).isEmpty())
        assertNull(db.content().imageBytes(source.id, "a.webp"))
    }

    @Test
    fun freshSyncImportsCards() {
        val r = run()
        assertEquals(SyncResult.Updated(1, 0, emptyList()), r)
        assertEquals(1, runBlocking { db.content().kanjiCount(source.id) })
        assertEquals(SHA_A, settings.sync.syncedCommit(source.copy(branch = "main")))
    }

    @Test
    fun syncStoresValidatedGrammarSetsWithTheirContentSnapshot() {
        val grammar = """{"schemaVersion":1,"id":"pilot","title":"Pilot","article":"articles/pilot.md",
            "constructions":[{"id":"alpha","label":"甲"},{"id":"beta","label":"乙"}],
            "relationships":[{"id":"contrast","label":"contrast","constructions":["alpha","beta"]}],
            "exercises":[
              {"id":"alpha-one","target":"alpha","relationship":"contrast","prompt":"A ____.","translation":"A.",
               "jlpt":4,
               "evidence":"Context.","explanation":"Reason.","answer":"alpha","acceptedAnswers":["甲"],
               "options":[{"id":"alpha","label":"甲","rationale":"Fits."},{"id":"beta","label":"乙","rationale":"No."}]},
              {"id":"beta-one","target":"beta","relationship":"contrast","prompt":"B ____.","translation":"B.",
               "evidence":"Context.","explanation":"Reason.","answer":"beta","acceptedAnswers":["乙"],
               "options":[{"id":"alpha","label":"甲","rationale":"No."},{"id":"beta","label":"乙","rationale":"Fits."}]}
            ]}"""
        http.archiveBytes = archive("v2", mapOf("日" to "sun"), grammar = "pilot" to grammar)
        assertEquals(SyncResult.Updated(1, 0, emptyList(), grammar = 2), run())
        val stored = runBlocking { db.grammarSets(source.id) }
        assertEquals(listOf("alpha-one", "beta-one"), stored.single().exercises.map { it.id })
        assertEquals(listOf(4, null), stored.single().exercises.map { it.jlpt })
        assertEquals(1, runBlocking { db.content().grammarCount(source.id) })
        val before = runBlocking {
            db.reviews().recordGrammar(
                ReviewStateEntity(source.id, GRAMMAR_STACK, "alpha-one", "Grammar", "Review", 12.5, 5.0, 999, 500, 3, 1),
                ReviewLogEntity(0, source.id, GRAMMAR_STACK, "alpha-one", "Grammar", 3, 500),
                GrammarResponseEntity(0, source.id, GRAMMAR_STACK, "alpha-one", "alpha", "contrast", "type", "甲", true),
            )
            Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses())
        }
        // Reproduce the old parser's typed cache without changing either upstream version.
        runBlocking {
            db.content().insertGrammar(stored.mapIndexed { index, set ->
                val old = set.copy(exercises = set.exercises.map { it.copy(jlpt = null) })
                GrammarEntity(source.id, set.id, Json.encodeToString(GrammarSet.serializer(), old), index)
            })
        }
        settings.sync.setGrammarParserEpoch(source.id, 0)
        settings.setGrammarNewScope(source.id, GrammarScope.N3)
        settings.setGrammarBrowseScope(source.id, GrammarScope.Unclassified)
        assertEquals(SyncResult.Updated(1, 0, emptyList(), grammar = 2), runBlocking { sync.sync(source) })
        assertEquals(2, http.downloads)
        assertEquals(listOf(4, null), runBlocking { db.grammarSets(source.id).single().exercises.map { it.jlpt } })
        assertEquals(GrammarPreferences(GrammarScope.N3, GrammarScope.Unclassified, ContentParser.GRAMMAR_PARSER_EPOCH), settings.grammarFor(source.id))
        assertEquals(before, runBlocking {
            Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses())
        })
        http.headSha = SHA_B
        http.archiveBytes = archive("v3", mapOf("日" to "sun"), grammar = "pilot" to grammar.replace("Context.", "Updated context."))
        assertEquals(SyncResult.Updated(1, 0, emptyList(), grammar = 2), run())
        assertEquals("Updated context.", runBlocking { db.grammarSets(source.id).single().exercises.first().evidence })
        assertEquals(before, runBlocking {
            Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses())
        })
    }

    @Test
    fun curriculumRefreshAndFailuresPreserveLearningAndDistinguishAbsentFromInvalid() = runBlocking {
        val set = io.github.stopcran.kanji.core.grammarFixture()
        val text = Json.encodeToString(GrammarSet.serializer(), set)
        val catalog = """{"schemaVersion":1,"chapters":[{"id":"first","label":"First","groups":["alpha"]}]}"""
        val files = mapOf(
            "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
            "articles/x.md" to "# Fixture\n".toByteArray(),
            "grammar/${set.id}.json" to text.toByteArray(),
            GrammarCurriculum.PATH to catalog.toByteArray(),
        )
        http.archiveBytes = archiveFiles("curriculum", files)
        assertEquals(GrammarCurriculumState.PendingRefresh, db.grammarCurriculum(settings, source.id))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val ready = db.grammarCurriculum(settings, source.id)
        assertTrue(ready is GrammarCurriculumState.Ready)
        db.reviews().recordGrammar(
            ReviewStateEntity(source.id, GRAMMAR_STACK, "alpha-a-0", "Grammar", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, GRAMMAR_STACK, "alpha-a-0", "Grammar", 3, 500),
            GrammarResponseEntity(0, source.id, GRAMMAR_STACK, "alpha-a-0", "a", "contrast", "type", "a", true),
        )
        val history = Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses())
        settings.setGrammarGuided(source.id, true)
        val ordinary = db.grammarStudy(settings, source.id, java.time.Instant.now()).ordinaryIds
        db.content().putMeta(db.content().meta(source.id)!!.copy(grammarCurriculumJson = null))
        settings.sync.setGrammarParserEpoch(source.id, 4)
        assertEquals(GrammarCurriculumState.PendingRefresh, db.grammarCurriculum(settings, source.id))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(2, http.downloads)
        assertEquals(ready, db.grammarCurriculum(settings, source.id))

        http.archiveFails = true
        assertTrue(sync.sync(source, force = true) is SyncResult.Failed)
        assertEquals(ready, db.grammarCurriculum(settings, source.id))
        http.archiveFails = false
        http.headSha = SHA_B
        http.archiveBytes = archiveFiles("bad-curriculum", files + (GrammarCurriculum.PATH to "{}".toByteArray()))
        val invalid = sync.sync(source)
        assertTrue(invalid is SyncResult.Updated)
        assertTrue((invalid as SyncResult.Updated).problems.any { it.startsWith("curriculum/") })
        assertTrue(db.grammarCurriculum(settings, source.id) is GrammarCurriculumState.Invalid)
        assertNull(db.content().meta(source.id)!!.grammarProblem)
        assertEquals(listOf(set), db.grammarSets(source.id))
        assertEquals(ordinary, db.grammarStudy(settings, source.id, java.time.Instant.now()).ordinaryIds)
        assertEquals(history, Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses()))
        assertEquals(GrammarCurriculumState.PendingRefresh, db.grammarCurriculum(settings, "another/repo"))

        http.archiveBytes = archiveFiles("no-curriculum", files - GrammarCurriculum.PATH)
        assertTrue(sync.sync(source, force = true) is SyncResult.Updated)
        assertEquals(GrammarCurriculumState.Absent, db.grammarCurriculum(settings, source.id))
        assertEquals(history, Triple(db.reviews().allStates(), db.reviews().allLog(), db.reviews().allGrammarResponses()))
    }

    @Test
    fun groupEpochRefreshAndRejectedDownloadsPreserveTheLastAcceptedSnapshot() {
        val set = io.github.stopcran.kanji.core.grammarFixture().copy(article = "articles/pilot.md")
        val json = Json.encodeToString(GrammarSet.serializer(), set)
        http.archiveBytes = archive("groups", mapOf("日" to "sun"), grammar = set.id to json)
        assertTrue(run() is SyncResult.Updated)
        runBlocking {
            val old = set.copy(introductionGroups = emptyList())
            db.content().insertGrammar(listOf(GrammarEntity(source.id, set.id, Json.encodeToString(GrammarSet.serializer(), old), 0)))
        }
        settings.sync.setGrammarParserEpoch(source.id, GRAMMAR_LEVEL_EPOCH)
        assertTrue(runBlocking { sync.sync(source) } is SyncResult.Updated)
        assertEquals(2, http.downloads)
        assertEquals(listOf(set), runBlocking { db.grammarSets(source.id) })
        assertEquals(ContentParser.GRAMMAR_PARSER_EPOCH, settings.grammarFor(source.id).parserEpoch)
        val before = runBlocking { db.content().meta(source.id) }
        val broken = set.copy(introductionGroups = set.introductionGroups.map { it.copy(requires = listOf("absent")) })
        http.archiveBytes = archive("broken", mapOf("日" to "sun"), grammar = set.id to Json.encodeToString(GrammarSet.serializer(), broken))
        http.headSha = SHA_B
        assertTrue(run() is SyncResult.Failed)
        assertEquals(before, runBlocking { db.content().meta(source.id) })
        assertEquals(listOf(set), runBlocking { db.grammarSets(source.id) })
        assertNull(before!!.grammarProblem)
    }

    @Test
    fun vocabularyEpochRefreshesCachedHintsAndBrokenHintsDoNotBlockGrammar() = runBlocking {
        val base = io.github.stopcran.kanji.core.grammarFixture().copy(article = "articles/pilot.md")
        val first = base.exercises.first()
        val hints = GrammarVocabularyData(1, ContentParser.rawSha256(first.prompt.toByteArray()), listOf(
            GrammarVocabularySpan(0, 9, "Synthetic", "synthetic", "synthetic", "A test word"),
        ))
        val set = base.copy(exercises = base.exercises.mapIndexed { i, e -> if (i == 0) e.copy(vocabulary = hints) else e })
        http.archiveBytes = archive("vocabulary", mapOf("日" to "sun"), grammar = set.id to Json.encodeToString(GrammarSet.serializer(), set))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        db.content().insertGrammar(listOf(GrammarEntity(source.id, base.id, Json.encodeToString(GrammarSet.serializer(), base), 0)))
        db.reviews().record(
            ReviewStateEntity(source.id, GRAMMAR_STACK, first.id, "Grammar", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, GRAMMAR_STACK, first.id, "Grammar", 3, 500),
        )
        val before = db.reviews().allStates() to db.reviews().allLog()
        settings.sync.setGrammarParserEpoch(source.id, GRAMMAR_GROUP_EPOCH)
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(set, db.grammarSets(source.id).single())
        assertEquals(2, http.downloads)
        val broken = set.copy(exercises = set.exercises.mapIndexed { i, e ->
            if (i == 0) e.copy(vocabulary = hints.copy(promptSha256 = "stale")) else e
        })
        http.headSha = SHA_B
        http.archiveBytes = archive("broken-vocabulary", mapOf("日" to "sun"), grammar = set.id to Json.encodeToString(GrammarSet.serializer(), broken))
        val result = sync.sync(source)
        assertTrue(result is SyncResult.Updated)
        assertTrue((result as SyncResult.Updated).problems.any { it.startsWith("Vocabulary (") })
        assertNull(db.content().meta(source.id)!!.grammarProblem)
        val cached = db.grammarSets(source.id).single()
        assertEquals(base.introductionGroups, cached.introductionGroups)
        assertEquals(base.exercises.size, cached.exercises.size)
        assertNull(cached.exercises.first().vocabulary)
        assertNotNull(cached.exercises.first().vocabularyProblem)
        assertEquals(before, db.reviews().allStates() to db.reviews().allLog())
    }

    @Test
    fun foundationEpochRefreshesIgnoredGatesAtTheSameHeadAndVersionWithoutChangingHistory() = runBlocking {
        val first = io.github.stopcran.kanji.core.grammarFixture().copy(article = "articles/pilot.md")
        val second = io.github.stopcran.kanji.core.grammarFixture("beta").copy(article = "articles/pilot.md")
        val raw = Json.encodeToJsonElement(GrammarSet.serializer(), second).jsonObject
        val text = kotlinx.serialization.json.JsonObject(raw + ("foundationRequirements" to Json.parseToJsonElement(
            """{"schemaVersion":1,"requires":{"beta":["alpha"]}}""",
        ))).toString()
        http.archiveBytes = archive(
            "foundations", mapOf("日" to "sun"), grammar = first.id to Json.encodeToString(GrammarSet.serializer(), first),
            additionalGrammar = mapOf(second.id to text),
        )
        assertTrue(sync.sync(source) is SyncResult.Updated)
        db.content().insertGrammar(listOf(GrammarEntity(source.id, second.id, Json.encodeToString(GrammarSet.serializer(), second), 1)))
        db.reviews().record(
            ReviewStateEntity(source.id, GRAMMAR_STACK, "beta-a-0", "Grammar", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, GRAMMAR_STACK, "beta-a-0", "Grammar", 3, 500),
        )
        val history = db.reviews().allStates() to db.reviews().allLog()
        settings.sync.setGrammarParserEpoch(source.id, io.github.stopcran.kanji.core.content.GrammarCurriculum.PARSER_EPOCH)
        settings.setGrammarGuided(source.id, true)
        val pending = db.grammarStudy(settings, source.id, java.time.Instant.now())
        assertEquals(listOf("beta-a-0"), pending.ordinaryIds)
        assertTrue(pending.notice!!.contains("Sync needed"))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(2, http.downloads)
        assertEquals(listOf("alpha"), db.grammarSets(source.id).single { it.id == "beta" }.introductionGroups.single().requires)
        assertEquals(history, db.reviews().allStates() to db.reviews().allLog())
        assertEquals(ContentParser.GRAMMAR_PARSER_EPOCH, settings.grammarFor(source.id).parserEpoch)
        val ready = db.grammarStudy(settings, source.id, java.time.Instant.now())
        assertEquals(listOf("alpha"), ready.availability.getValue("beta").missingPrerequisites)
        assertTrue("beta-a-0" in ready.ordinaryIds)
    }

    @Test
    fun choiceEpochRefreshesUnchangedSnapshotsWithoutResettingHistoryOrAcceptingBadMetadata() = runBlocking {
        val base = io.github.stopcran.kanji.core.grammarFixture().copy(article = "articles/pilot.md")
        val first = base.exercises.first()
        val choice = io.github.stopcran.kanji.core.content.GrammarOption("alternate", "alternative", "Also fits.")
        val set = base.copy(exercises = base.exercises.mapIndexed { index, exercise ->
            if (index == 0) exercise.copy(
                acceptedAnswers = exercise.acceptedAnswers + choice.label, additionalCorrectOptions = listOf(choice),
            ) else exercise
        })
        http.archiveBytes = archive("choices", mapOf("日" to "sun"), grammar = set.id to Json.encodeToString(GrammarSet.serializer(), set))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        db.content().insertGrammar(listOf(GrammarEntity(source.id, base.id, Json.encodeToString(GrammarSet.serializer(), base), 0)))
        db.reviews().record(
            ReviewStateEntity(source.id, GRAMMAR_STACK, first.id, "Grammar", "Review", 12.5, 5.0, 999, 500, 3, 1),
            ReviewLogEntity(0, source.id, GRAMMAR_STACK, first.id, "Grammar", 3, 500),
        )
        val before = db.reviews().allStates() to db.reviews().allLog()
        settings.sync.setGrammarParserEpoch(source.id, GrammarVocabulary.PARSER_EPOCH)
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(set, db.grammarSets(source.id).single())
        assertEquals(2, http.downloads)
        assertEquals(ContentParser.GRAMMAR_PARSER_EPOCH, settings.grammarFor(source.id).parserEpoch)
        settings.sync.setGrammarParserEpoch(source.id, GrammarVocabulary.PARSER_EPOCH)
        val broken = Json.encodeToString(GrammarSet.serializer(), set).replace("\"id\":\"alternate\"", "\"id\":\"a\"")
        http.archiveBytes = archive("choices", mapOf("日" to "sun"), grammar = set.id to broken)
        assertTrue(sync.sync(source) is SyncResult.Failed)
        assertEquals(GrammarVocabulary.PARSER_EPOCH, settings.grammarFor(source.id).parserEpoch)
        assertEquals(set, db.grammarSets(source.id).single())
        assertEquals(before, db.reviews().allStates() to db.reviews().allLog())
    }

    @Test
    fun acceptedPartialSnapshotBlocksGuidedNewMaterialButPreservesAvailableReviews() {
        val good = io.github.stopcran.kanji.core.grammarFixture().copy(article = "articles/pilot.md")
        val bad = io.github.stopcran.kanji.core.grammarFixture("beta", requires = listOf("absent")).copy(article = "articles/pilot.md")
        http.archiveBytes = archive(
            "partial", mapOf("日" to "sun"), grammar = good.id to Json.encodeToString(GrammarSet.serializer(), good),
            additionalGrammar = mapOf(bad.id to Json.encodeToString(GrammarSet.serializer(), bad)),
        )
        assertTrue(run() is SyncResult.Updated)
        runBlocking {
            assertEquals(listOf(good), db.grammarSets(source.id))
            assertTrue(db.content().meta(source.id)!!.grammarProblem!!.contains("beta"))
            db.reviews().recordGrammar(
                ReviewStateEntity(source.id, GRAMMAR_STACK, "alpha-a-0", "Grammar", "Review", 12.5, 5.0, 999, 500, 3, 1),
                ReviewLogEntity(0, source.id, GRAMMAR_STACK, "alpha-a-0", "Grammar", 3, 500),
                GrammarResponseEntity(0, source.id, GRAMMAR_STACK, "alpha-a-0", "a", "contrast", "choose", "a", true),
            )
            db.changeGrammarGuided(settings, source.id, true)
            val study = db.grammarStudy(settings, source.id, java.time.Instant.now(), reserve = true)
            assertEquals(listOf("alpha-a-0"), study.ordinaryIds)
            assertEquals(6, study.extraIds.size)
            assertTrue(study.notice!!.contains("content errors"))
            assertNull(study.ticket)
            assertEquals(1, db.reviews().allGrammarResponses().size)
            db.changeGrammarGuided(settings, source.id, false)
            assertEquals(6, db.grammarStudy(settings, source.id, java.time.Instant.now()).ordinaryIds.size)
        }
    }

    @Test
    fun unchangedHeadSkipsTheDownload() {
        run()
        val r = run()
        assertEquals(SyncResult.UpToDate, r)
        assertEquals(1, http.downloads)
    }

    @Test
    fun notModifiedReusesTheCachedHeadAndSendsTheEtag() {
        run()
        http.headCode = 304
        http.headSha = null
        assertEquals(SyncResult.UpToDate, run())
        assertEquals(1, http.downloads)
        assertEquals("\"etag-1\"", http.requests.last { it.first.startsWith("https://api") }.second["If-None-Match"])
    }

    @Test
    fun movedHeadWithSameContentVersionOnlyRecordsTheCommit() {
        run()
        http.headSha = SHA_B
        http.headEtag = "\"etag-2\""
        assertEquals(SyncResult.UpToDate, run())
        assertEquals(SHA_B, settings.sync.syncedCommit(source.copy(branch = "main")))
    }

    @Test
    fun rateLimitedHeadFallsBackToTheArchiveOnlyOncePerInterval() {
        run()
        http.headCode = 403
        val r1 = run()
        assertEquals(SyncResult.UpToDate, r1)
        assertEquals(2, http.downloads)
        assertTrue(http.requests.last().first.endsWith("/refs/heads/main"))
        val r2 = run()
        assertEquals(SyncResult.Failed("Could not check for updates", retryable = false), r2)
        assertEquals(2, http.downloads)
    }

    @Test
    fun knownHeadDownloadsTheArchivePinnedToThatCommit() {
        run()
        assertTrue(http.requests.last().first.endsWith("/zip/$SHA_A"))
    }

    @Test
    fun offlineHeadWithNoContentStillDownloads() {
        http.headFails = true
        assertTrue(run() is SyncResult.Updated)
    }

    @Test
    fun forceBypassesTheHeadShortCut() {
        run()
        run(force = true)
        assertEquals(2, http.downloads)
    }

    @Test
    fun missingRepositoryIsAPermanentFailure() {
        http.archiveCode = 404
        val r = run() as SyncResult.Failed
        assertEquals(false, r.retryable)
        assertTrue(r.message, r.message.contains("not found"))
    }

    @Test
    fun serverErrorIsRetryable() {
        http.archiveCode = 503
        val r = run() as SyncResult.Failed
        assertEquals(true, r.retryable)
        assertEquals("HTTP 503", r.message)
    }

    @Test
    fun networkFailureIsRetryable() {
        http.archiveFails = true
        val r = run() as SyncResult.Failed
        assertEquals(true, r.retryable)
    }

    @Test
    fun garbageArchiveIsAPermanentFailureNotACrash() {
        http.archiveBytes = "not a zip".toByteArray()
        val r = run() as SyncResult.Failed
        assertEquals(false, r.retryable)
    }

    @Test
    fun archiveWithoutValidCardsIsRejected() {
        http.archiveBytes = archive("v1", mapOf("日" to "sun"), corrupt = setOf("日"))
        val r = run() as SyncResult.Failed
        assertEquals(false, r.retryable)
        assertTrue(r.message, r.message.startsWith("No valid cards"))
    }

    @Test
    fun updateThatLosesCardsKeepsThePreviousContent() {
        http.archiveBytes = archive("v1", mapOf("日" to "sun", "月" to "moon"))
        run()
        http.archiveBytes = archive("v2", mapOf("日" to "sun", "月" to "moon"), corrupt = setOf("月"))
        http.headSha = SHA_B
        val r = run() as SyncResult.Failed
        assertEquals(true, r.retryable)
        assertEquals(2, runBlocking { db.content().kanjiCount(source.id) })
    }

    @Test
    fun pendingParserUpgradeDoesNotBypassBadContentOrOfflineFallbackSafeguards() {
        http.archiveBytes = archive("v1", mapOf("日" to "sun", "月" to "moon"))
        assertTrue(run() is SyncResult.Updated)
        settings.sync.setGrammarParserEpoch(source.id, 0)
        settings.setGrammarNewScope(source.id, GrammarScope.Unclassified)
        val before = runBlocking { db.content().kanji(source.id) }
        val preferences = settings.grammarFor(source.id)
        http.archiveBytes = archive("v1", mapOf("日" to "sun", "月" to "moon"), corrupt = setOf("月"))
        val rejected = runBlocking { sync.sync(source) } as SyncResult.Failed
        assertTrue(rejected.message, rejected.message.contains("keeping previous cards"))
        assertTrue(rejected.retryable)
        assertEquals(preferences, settings.grammarFor(source.id))
        assertEquals(before, runBlocking { db.content().kanji(source.id) })

        http.headFails = true
        http.archiveFails = true
        assertTrue(runBlocking { sync.sync(source) } is SyncResult.Failed)
        val downloads = http.downloads
        assertTrue(runBlocking { sync.sync(source) } is SyncResult.Failed)
        assertEquals(downloads, http.downloads)
        assertEquals(preferences, settings.grammarFor(source.id))
        assertEquals(before, runBlocking { db.content().kanji(source.id) })
    }

    @Test
    fun newerContentReplacesOldCards() {
        run()
        http.archiveBytes = archive("v2", mapOf("日" to "sun, day"))
        http.headSha = SHA_B
        assertTrue(run() is SyncResult.Updated)
        assertEquals("sun, day", runBlocking { db.content().kanjiCard(source.id, "日")?.title })
    }

    @Test
    fun automaticChecksPersistFailedAttemptsAndManualRetryBypassesThem() = runBlocking {
        var now = 10_000L
        val interval = java.util.concurrent.TimeUnit.HOURS.toMillis(3)
        fun engine() = ContentSync(db, Settings(RuntimeEnvironment.getApplication()).sync, http).apply { nowMs = { now } }
        val first = engine()
        http.archiveCode = 503
        assertTrue(first.syncAutomatically(source, 3) is SyncResult.Failed)
        val requests = http.requests.size
        http.archiveCode = 200
        val restarted = engine()
        assertEquals(SyncResult.NotDue, restarted.syncAutomatically(source, 3))
        assertEquals(requests, http.requests.size)
        assertTrue(restarted.sync(source, force = true) is SyncResult.Updated)
        now += interval
        assertEquals(SyncResult.UpToDate, restarted.syncAutomatically(source, 3))
        assertEquals(now, settings.sync.lastAutomaticAttemptMs(source))
    }

    @Test
    fun simultaneousAutomaticChecksCoalesceUnderTheEngineLockAndDoNotShareBranchTimestamps() = runBlocking {
        val now = 10_000L
        val engine = ContentSync(db, settings.sync, http).apply { nowMs = { now } }
        val attempts = List(2) { async(Dispatchers.IO) { engine.syncAutomatically(source, 6) } }.awaitAll()
        assertEquals(1, attempts.count { it is SyncResult.Updated })
        assertEquals(1, attempts.count { it == SyncResult.NotDue })
        assertEquals(now, settings.sync.lastAutomaticAttemptMs(source))
        val other = source.copy(branch = "other")
        assertTrue(engine.syncAutomatically(other, 6) is SyncResult.Updated)
        assertEquals(now, settings.sync.lastAutomaticAttemptMs(other))
    }

    @Test
    fun intervalChoicePersistsAndChangingItReevaluatesLastAttempt() = runBlocking {
        var now = 10_000L
        val engine = ContentSync(db, settings.sync, http).apply { nowMs = { now } }
        assertEquals(6, settings.syncIntervalHours.value)
        assertTrue(engine.syncAutomatically(source, settings.syncIntervalHours.value) is SyncResult.Updated)
        now += java.util.concurrent.TimeUnit.HOURS.toMillis(4)
        assertEquals(SyncResult.NotDue, engine.syncAutomatically(source, settings.syncIntervalHours.value))
        settings.setSyncIntervalHours(3)
        val restored = Settings(RuntimeEnvironment.getApplication())
        assertEquals(3, restored.syncIntervalHours.value)
        assertEquals(SyncResult.UpToDate, engine.syncAutomatically(source, restored.syncIntervalHours.value))
    }

}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PendingParserSyncTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        sync = ContentSync(db, settings.sync, http)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun pendingParserEpochWaitsForAutomaticIntervalThenReimportsUnchangedRevision() = runBlocking {
        var now = 10_000L
        val interval = java.util.concurrent.TimeUnit.HOURS.toMillis(6)
        sync.nowMs = { now }
        assertTrue(sync.syncAutomatically(source, 6) is SyncResult.Updated)
        val accepted = requireNotNull(db.content().meta(source.id))
        assertEquals(SHA_A, accepted.contentRevision)
        val requests = http.requests.size
        val downloads = http.downloads
        settings.sync.setGrammarParserEpoch(source.id, 0)

        now += interval - 1
        assertEquals(SyncResult.NotDue, sync.syncAutomatically(source, 6))
        assertEquals(requests, http.requests.size)
        assertEquals(0, settings.sync.grammarParserEpoch(source.id))
        assertEquals(accepted, db.content().meta(source.id))

        now++
        http.headCode = 304
        assertTrue(sync.syncAutomatically(source, 6) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertTrue(http.requests.last().first.endsWith("/zip/$SHA_A"))
        val refreshed = requireNotNull(db.content().meta(source.id))
        assertEquals(accepted.contentRevision, refreshed.contentRevision)
        assertEquals(accepted.contentVersion, refreshed.contentVersion)
        assertEquals(ContentParser.GRAMMAR_PARSER_EPOCH, settings.sync.grammarParserEpoch(source.id))
    }

    @Test
    fun ordinaryRetryRefreshesPendingEpochWithoutChangingAutomaticAttemptTimestamp() = runBlocking {
        val firstAttempt = 10_000L
        var now = firstAttempt
        sync.nowMs = { now }
        assertTrue(sync.syncAutomatically(source, 6) is SyncResult.Updated)
        assertEquals(firstAttempt, settings.sync.lastAutomaticAttemptMs(source))
        val downloads = http.downloads
        settings.sync.setGrammarParserEpoch(source.id, 0)

        now += java.util.concurrent.TimeUnit.MINUTES.toMillis(1)
        http.headCode = 304
        assertTrue(sync.sync(source, force = false) is SyncResult.Updated)
        assertEquals(downloads + 1, http.downloads)
        assertTrue(http.requests.last().first.endsWith("/zip/$SHA_A"))
        assertEquals(SHA_A, db.content().meta(source.id)?.contentRevision)
        assertEquals(ContentParser.GRAMMAR_PARSER_EPOCH, settings.sync.grammarParserEpoch(source.id))
        val restored = Settings(RuntimeEnvironment.getApplication())
        assertEquals(firstAttempt, restored.sync.lastAutomaticAttemptMs(source))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ContentStagingSyncTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private val root = java.nio.file.Files.createTempDirectory("sync-staging").toFile()
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        settings.setSource("https://github.com/${source.owner}/${source.repo}", source.branch)
        sync = ContentSync(db, settings.sync, http, selectedSource = { settings.source.value }, stagingRoot = root)
        http.archiveBytes = archive("v1", mapOf("日" to "sun"))
        runBlocking { assertTrue(sync.sync(source) is SyncResult.Updated) }
        http.headSha = SHA_B
        http.archiveBytes = archive("v2", mapOf("日" to "day", "月" to "moon"))
    }

    @After fun cleanup() {
        db.close()
        root.deleteRecursively()
    }

    private fun attempts() = root.listFiles().orEmpty().filter { it.name.startsWith("attempt-") }

    private suspend fun assertLastKnownGood() {
        assertEquals(listOf("sun"), db.content().kanji(source.id).map { it.title })
        assertEquals("v1", db.content().meta(source.id)?.contentVersion)
        assertTrue(attempts().isEmpty())
    }

    @Test fun successfulImportLeavesNoStagedFilesAndSweepsAnAbandonedAttempt() = runBlocking<Unit> {
        val abandoned = java.io.File(root, "attempt-00000000-0000-0000-0000-00000000abcd").apply { mkdirs() }
        java.io.File(abandoned, "000000.bin").writeText("interrupted")
        val unrelated = java.io.File(root, "keep.txt").apply { writeText("not staging") }
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(setOf("day", "moon"), db.content().kanji(source.id).map { it.title }.toSet())
        assertTrue(attempts().isEmpty())
        assertTrue(unrelated.exists())
    }

    @Test fun diskErrorIsRetryableAndKeepsTheLastKnownGoodContent() = runBlocking<Unit> {
        root.deleteRecursively()
        root.writeText("occupied")
        val result = sync.sync(source)
        assertTrue(result.toString(), result is SyncResult.Failed && result.retryable)
        assertEquals(listOf("sun"), db.content().kanji(source.id).map { it.title })
        assertEquals("v1", db.content().meta(source.id)?.contentVersion)
        val candidate = requireNotNull(sync.beginSourceCandidate(settings, "https://github.com/Other/Repo", "main"))
        assertEquals(SourceCandidateResult.Rejected(SourceCandidateFailure.UpdatesUnavailable),
            sync.validateSourceCandidate(candidate.source, candidate.token))
        assertEquals(source, settings.source.value)
        root.delete()
    }

    @Test fun truncatedOrOversizedArchiveKeepsTheLastKnownGoodContent() = runBlocking<Unit> {
        val full = http.archiveBytes
        http.archiveBytes = full.copyOf(full.size / 2)
        val truncated = sync.sync(source)
        assertTrue(truncated.toString(), truncated is SyncResult.Failed)
        assertLastKnownGood()
        http.archiveBytes = archiveFiles("v3", mapOf("kanji/日.md" to kanjiMd("日", "x".repeat(3 * 1024 * 1024)).toByteArray()))
        assertTrue(sync.sync(source) is SyncResult.Failed)
        assertLastKnownGood()
    }

    @Test fun cancellationWhileStreamingAbandonsTheAttemptAndKeepsTheLastKnownGoodContent() = runBlocking<Unit> {
        val random = java.util.Random(148)
        val content = (1..40).associate { i ->
            "kanji/k$i.md" to kanjiMd("$i", String(CharArray(20_000) { ('a' + random.nextInt(26)) })).toByteArray()
        }
        http.archiveBytes = archiveFiles("big", content)
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        http.archiveBody = { body ->
            object : java.io.FilterInputStream(body) {
                private var seen = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    seen += 1
                    if (seen == 3) { reading.complete(Unit); release.await(5, TimeUnit.SECONDS) }
                    return super.read(b, off, len)
                }
            }
        }
        val scope = CoroutineScope(SupervisorJob())
        val job = scope.launch(Dispatchers.IO) { sync.sync(source) }
        reading.await()
        assertTrue(attempts().isNotEmpty())
        job.cancel()
        release.countDown()
        job.join()
        assertTrue(job.isCancelled)
        assertLastKnownGood()
        scope.cancel()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class IndexedPackageSyncTest {
    private val source = RepoSource("Owner", "Repo", "main")
    private val http = FakeHttp()
    private val root = java.nio.file.Files.createTempDirectory("sync-packages").toFile()
    private val sets = java.nio.file.Files.createTempDirectory("published-sets").toFile()
    private val packages = java.io.File(root, ContentFetcher.PACKAGE_DIR)
    private lateinit var db: AppDatabase
    private lateinit var settings: Settings
    private lateinit var sync: ContentSync
    private var published = 0

    @Before fun setup() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        settings = Settings(context)
        settings.setSource("https://github.com/${source.owner}/${source.repo}", source.branch)
        sync = ContentSync(db, settings.sync, http, selectedSource = { settings.source.value }, stagingRoot = root)
    }

    @After fun cleanup() {
        db.close()
        root.deleteRecursively()
        sets.deleteRecursively()
    }

    private fun files(version: String, cards: Map<String, String>, image: ByteArray = sceneWebp()): Map<String, ByteArray> {
        val word = "---\nword: a\nreading: a\ntitle: warmth\nkanji: []\ntags: [onomatopoeia]\n" +
            "image: images/a.webp\nimage_scene: A scene\n---\nBody\n"
        val scenes = WordSceneFile(1, "a", listOf(WordScene("warmth", "Warmth", "images/a.webp", "A scene", true)))
        return contentFiles(
            version,
            cards.entries.associate { (k, title) -> "kanji/$k.md" to kanjiMd(k, title).toByteArray() } + mapOf(
                "words/a.md" to word.toByteArray(),
                "images/a.webp" to image,
                "scenes/a.json" to Json.encodeToString(WordSceneFile.serializer(), scenes).toByteArray(),
            ),
        )
    }

    /** Publishes [files] as release `content-<sha>` of [target]; [boundTo] is the commit the index claims. */
    private fun publish(
        sha: String,
        files: Map<String, ByteArray>,
        target: RepoSource = source,
        boundTo: String = sha,
    ): io.github.stopcran.kanji.core.PackageSetFixture {
        val set = io.github.stopcran.kanji.core.PackageSetFixture.write(
            java.io.File(sets, "set-${published++}"), files, "${target.owner}/${target.repo}", boundTo,
        )
        http.published[target.pinnedManifestUrl(sha)] = { set.manifest }
        http.published[target.packageAssetUrl(sha, PackageIndex.FILE_NAME)] = { set.indexBytes }
        set.archives.forEach { (name, file) -> http.published[target.packageAssetUrl(sha, name)] = { file.readBytes() } }
        return set
    }

    private fun io.github.stopcran.kanji.core.PackageSetFixture.archiveOf(kind: String) = archives.keys.single { it.startsWith("$kind-") }
    private fun requested(url: String) = http.requests.count { it.first == url }
    private fun staged() = root.listFiles().orEmpty().filter { it.name.startsWith("indexed-") || it.name.startsWith("attempt-") }
    private fun blobs() = packages.list().orEmpty().toSet()

    private suspend fun assertLastKnownGood() {
        assertEquals(listOf("sun"), db.content().kanji(source.id).map { it.title })
        assertEquals("v1", db.content().meta(source.id)?.contentVersion)
        org.junit.Assert.assertArrayEquals(sceneWebp(), db.content().imageBytes(source.id, "a.webp"))
        assertTrue(staged().isEmpty())
        assertTrue(blobs().none { it.startsWith("tmp-") })
    }

    @Test fun publishedSetImportsEveryPackageWithoutTheRepositoryArchive() = runBlocking<Unit> {
        val set = publish(SHA_A, files("v1", mapOf("日" to "sun")))
        val result = sync.sync(source)
        assertTrue(result.toString(), result is SyncResult.Updated)
        assertEquals(0, http.downloads)
        assertLastKnownGood()
        assertEquals(set.index.packages.map { it.sha256 }.toSet(), blobs())
        assertEquals(1, requested(source.packageAssetUrl(SHA_A, set.archiveOf("images"))))
        val before = http.requests.size
        assertEquals(SyncResult.UpToDate, sync.sync(source))
        assertTrue(http.requests.drop(before).none { it.first.contains("/releases/download/") })
    }

    @Test fun commitWithoutAPublishedSetFallsBackToItsCommitArchive() = runBlocking<Unit> {
        http.archiveBytes = archiveFiles("v1", files("v1", mapOf("日" to "sun")) - "manifest.json")
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(1, requested(source.packageAssetUrl(SHA_A, PackageIndex.FILE_NAME)))
        assertTrue(http.requests.single { it.first.startsWith("https://codeload") }.first.contains(SHA_A))
        assertLastKnownGood()
        assertTrue(blobs().isEmpty())
    }

    @Test fun newerIndexVersionFallsBackToTheCommitArchive() = runBlocking<Unit> {
        val set = publish(SHA_A, files("index", mapOf("日" to "day")))
        val newer = set.indexBytes.decodeToString().replace("\"indexVersion\":1", "\"indexVersion\":2").toByteArray()
        http.published[source.packageAssetUrl(SHA_A, PackageIndex.FILE_NAME)] = { newer }
        http.archiveBytes = archiveFiles("v1", files("v1", mapOf("日" to "sun")) - "manifest.json")
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(1, http.downloads)
        assertLastKnownGood()
    }

    @Test fun headFailureUsesOnlyTheBranchArchiveNeverAPackageSet() = runBlocking<Unit> {
        publish(SHA_A, files("v1", mapOf("日" to "sun")))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val before = http.requests.size
        http.headFails = true
        http.archiveBytes = archiveFiles("v2", files("v2", mapOf("日" to "day")) - "manifest.json")
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val after = http.requests.drop(before).map { it.first }
        assertTrue(after.toString(), after.none { it.contains("/releases/download/") || it.startsWith("https://raw.") })
        assertEquals(source.zipUrl, after.single { it.startsWith("https://codeload") })
        assertEquals(listOf("day"), db.content().kanji(source.id).map { it.title })
    }

    @Test fun rejectedOrUnavailablePackageSetsNeverActivateAMixedSnapshot() = runBlocking<Unit> {
        publish(SHA_A, files("v1", mapOf("日" to "sun")))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        http.headSha = SHA_B
        val next = files("v2", mapOf("日" to "day", "月" to "moon"), image = sceneWebp(blue = true))
        val failures = listOf<Pair<String, (io.github.stopcran.kanji.core.PackageSetFixture) -> Unit>>(
            "index bound to another commit" to { _ -> publish(SHA_B, next, boundTo = SHA_A) },
            "tampered package" to { set ->
                val name = set.archiveOf("core")
                val bytes = set.archives.getValue(name).readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
                http.published[source.packageAssetUrl(SHA_B, name)] = { bytes }
            },
            "missing package" to { set -> http.published.remove(source.packageAssetUrl(SHA_B, set.archiveOf("images"))) },
            "manifest not pinned to the commit" to { _ ->
                http.published[source.pinnedManifestUrl(SHA_B)] = { next.getValue("manifest.json") + ' '.code.toByte() }
            },
            "missing pinned manifest" to { _ -> http.published.remove(source.pinnedManifestUrl(SHA_B)) },
            "offline while downloading" to { set ->
                http.published[source.packageAssetUrl(SHA_B, set.archiveOf("images"))] = { throw IOException("offline") }
            },
        )
        failures.forEach { (case, damage) ->
            http.published.clear()
            damage(publish(SHA_B, next))
            val result = sync.sync(source)
            assertTrue("$case: $result", result is SyncResult.Failed)
            assertEquals(case, case == "offline while downloading", (result as SyncResult.Failed).retryable)
            assertEquals(case, 0, http.downloads)
            assertLastKnownGood()
        }
        http.published.clear()
        publish(SHA_B, next)
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(setOf("day", "moon"), db.content().kanji(source.id).map { it.title }.toSet())
        org.junit.Assert.assertArrayEquals(sceneWebp(blue = true), db.content().imageBytes(source.id, "a.webp"))
        assertEquals(0, http.downloads)
    }

    @Test fun unchangedPackagesAreReusedAcrossCommitsOnlyAfterReverification() = runBlocking<Unit> {
        val first = publish(SHA_A, files("v1", mapOf("日" to "sun")))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        http.headSha = SHA_B
        val second = publish(SHA_B, files("v2", mapOf("日" to "day")))
        val images = second.archiveOf("images")
        assertEquals("an unchanged package is byte-identical", first.archiveOf("images"), images)
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals(0, requested(source.packageAssetUrl(SHA_B, images)))
        assertEquals(1, requested(source.packageAssetUrl(SHA_B, second.archiveOf("core"))))
        assertEquals("blobs outside the active set are dropped", second.index.packages.map { it.sha256 }.toSet(), blobs())

        val sha = second.index.packages.single { it.archive == images }.sha256
        java.io.File(packages, sha).writeBytes("corrupted on disk".toByteArray())
        val shaC = "c".repeat(40)
        http.headSha = shaC
        publish(shaC, files("v3", mapOf("日" to "light")))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertEquals("a corrupt cached blob is fetched again", 1, requested(source.packageAssetUrl(shaC, images)))
        assertEquals(listOf("light"), db.content().kanji(source.id).map { it.title })
        org.junit.Assert.assertArrayEquals(sceneWebp(), db.content().imageBytes(source.id, "a.webp"))
    }

    @Test fun insufficientStorageFailsRetryablyBeforeDownloadingPackages() = runBlocking<Unit> {
        val set = publish(SHA_A, files("v1", mapOf("日" to "sun")))
        sync.usableSpace = { 0L }
        val result = sync.sync(source)
        assertTrue(result.toString(), result is SyncResult.Failed && result.retryable)
        set.archives.keys.forEach { assertEquals(0, requested(source.packageAssetUrl(SHA_A, it))) }
        assertNull(db.content().meta(source.id))
        sync.usableSpace = { Long.MAX_VALUE }
        assertTrue(sync.sync(source) is SyncResult.Updated)
        assertLastKnownGood()
    }

    @Test fun cancellationWhileDownloadingAPackageLeavesNoPartialBlob() = runBlocking<Unit> {
        publish(SHA_A, files("v1", mapOf("日" to "sun")))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        http.headSha = SHA_B
        val random = java.util.Random(149)
        val big = (1..40).associate { i -> "$i" to String(CharArray(20_000) { ('a' + random.nextInt(26)) }) }
        val core = publish(SHA_B, files("big", big)).archiveOf("core")
        val reading = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        http.assetBody = { url, body ->
            if (!url.endsWith(core)) body else object : java.io.FilterInputStream(body) {
                private var seen = 0
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    seen += 1
                    if (seen == 3) { reading.complete(Unit); release.await(5, TimeUnit.SECONDS) }
                    return super.read(b, off, len)
                }
            }
        }
        val scope = CoroutineScope(SupervisorJob())
        val job = scope.launch(Dispatchers.IO) { sync.sync(source) }
        reading.await()
        assertTrue(blobs().any { it.startsWith("tmp-") })
        job.cancel()
        release.countDown()
        job.join()
        assertTrue(job.isCancelled)
        assertLastKnownGood()
        scope.cancel()
    }

    @Test fun candidateSnapshotStaysOpenUntilItIsAcceptedOrCancelled() = runBlocking<Unit> {
        publish(SHA_A, files("v1", mapOf("日" to "sun")))
        assertTrue(sync.sync(source) is SyncResult.Updated)
        val other = RepoSource("Other", "Repo", "main")
        publish(SHA_A, files("other", mapOf("月" to "moon")), target = other)

        val cancelled = requireNotNull(sync.beginSourceCandidate(settings, "https://github.com/Other/Repo", "main"))
        assertTrue(sync.validateSourceCandidate(cancelled.source, cancelled.token) is SourceCandidateResult.Validated)
        assertEquals(1, staged().size)
        sync.cancelSourceCandidate(settings, cancelled.token)
        assertTrue(staged().isEmpty())

        val candidate = requireNotNull(sync.beginSourceCandidate(settings, "https://github.com/Other/Repo", "main"))
        val validated = sync.validateSourceCandidate(candidate.source, candidate.token) as SourceCandidateResult.Validated
        val result = sync.acceptSourceCandidate(
            validated.candidate, { true }, { accepted -> check(settings.acceptSourceCandidate(accepted)) },
        )
        assertTrue(result.toString(), result is SyncResult.Updated)
        assertEquals(listOf("moon"), db.content().kanji(other.id).map { it.title })
        assertEquals(other, settings.source.value)
        assertEquals(0, http.downloads)
        assertTrue(staged().isEmpty())
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class DomainFingerprintSyncTest {
    private fun counter(id: String, cardId: String) = """
        {"schemaVersion":1,"id":"$id","counter":"本","reading":"ほん","title":"Long objects",
         "cards":[{"id":"$cardId","text":"本を{}","en":"one book",
          "noun":"本","phrase":"一本","reading":"いっぽん","good":["本"],
          "distractors":["枚","人","個"]}]}
    """.trimIndent().toByteArray()

    @Test fun robolectricReproducesTheCommittedVector() {
        val fp = io.github.stopcran.kanji.core.content.DomainFingerprint
        assertEquals(io.github.stopcran.kanji.core.FingerprintVector.E_HEX, fp.hex(fp.encode(io.github.stopcran.kanji.core.FingerprintVector.input)))
        assertEquals(io.github.stopcran.kanji.core.FingerprintVector.FP, fp.fingerprint(io.github.stopcran.kanji.core.FingerprintVector.input))
    }

    @Test fun everyAcceptedImportRewritesFingerprintsAndADropFailsClosed() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val http = FakeHttp()
            val source = RepoSource("owner", "repo", "main")
            val sync = ContentSync(db, Settings(context).sync, http)
            val kanji = "kanji/日.md" to kanjiMd("日", "sun").toByteArray()
            http.archiveBytes = archiveFiles("v1", mapOf(kanji, "counters/count.json" to counter("count", "count-1")))
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val first = requireNotNull(db.content().meta(source.id))
            val fp = io.github.stopcran.kanji.core.content.DomainFingerprint
            assertEquals(fp.VERSION, first.fv)
            assertNotNull(first.fpg)
            val stored = db.content().counters(source.id).map { fp.jsonRow(it.sourceId, it.id, it.json, it.position) }
            val evidence = io.github.stopcran.kanji.core.content.DomainEvidence()
            assertEquals(fp.forDomain(fp.COUNTERS, source.id, source.branch, evidence, stored), first.fpc)

            http.headSha = SHA_B
            http.archiveBytes = archiveFiles("v2", mapOf(
                kanji, "counters/count.json" to counter("count", "count-1"), "counters/other.json" to counter("other", "count-1"),
            ))
            assertTrue(sync.sync(source) is SyncResult.Updated)
            val second = requireNotNull(db.content().meta(source.id))
            assertNull(second.fpc)
            assertEquals(first.fpg, second.fpg)
            assertEquals(fp.VERSION, second.fv)
        } finally {
            db.close()
        }
    }

    /** The JVM review tool must list exactly the rows and f1 values that an accepted sync stores. */
    @Test fun reviewToolListingEqualsTheStoredSyncFingerprints() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("settings", 0).edit().clear().commit()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val review = io.github.stopcran.kanji.core.concept.ConceptReview
            assertEquals(GRAMMAR_STACK, review.GRAMMAR_STACK)
            assertEquals(COUNTER_STACK, review.COUNTER_STACK)
            val grammar = io.github.stopcran.kanji.core.grammarFixture().copy(article = "articles/pilot.md")
            val files = mapOf(
                "kanji/日.md" to kanjiMd("日", "sun").toByteArray(),
                "articles/pilot.md" to "# Pilot\n".toByteArray(),
                "grammar/${grammar.id}.json" to Json.encodeToString(GrammarSet.serializer(), grammar).toByteArray(),
                "counters/count.json" to counter("count", "count-1"),
            )
            val http = FakeHttp()
            val source = RepoSource("owner", "repo", "main")
            http.archiveBytes = archiveFiles("v1", files)
            assertTrue(ContentSync(db, Settings(context).sync, http).sync(source) is SyncResult.Updated)
            val meta = requireNotNull(db.content().meta(source.id))
            val parsed = ContentParser.parse(contentFiles("v1", files))
            val provenance = io.github.stopcran.kanji.core.concept.Provenance(source.id, source.branch)
            val g = review.listing(parsed, "g", provenance)
            val c = review.listing(parsed, "c", provenance)
            assertNotNull(meta.fpg)
            assertEquals(meta.fpg, g.fp)
            assertEquals(meta.fpc, c.fp)
            assertEquals(db.content().counters(source.id).map { it.json }, c.rows.map { it.json })
            assertEquals(listOf(grammar.id), g.rows.map { it.id })
            assertEquals(listOf("count-1"), review.inventory(parsed, "c").items.map { it.item })
        } finally {
            db.close()
        }
    }
}
