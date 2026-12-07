package io.github.stopcran.kanji.data

import android.app.Application
import android.content.ContextWrapper
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.IssueType
import io.github.stopcran.kanji.core.draw.MatchResult
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.ShapeFault
import io.github.stopcran.kanji.core.draw.StrokeIssue
import io.github.stopcran.kanji.ui.TimedPt
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class DrawingLogTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context get() = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        override fun getFilesDir(): File = temporary.root
    }

    @Test fun kanaRecordKeepsRawInkExactReferenceAndGradingDetails() {
        val reference = listOf(listOf(Pt(10.0, 20.0), Pt(80.0, 90.0)))
        for ((kana, script) in listOf("が" to "hiragana", "ぱ" to "hiragana", "ガ" to "katakana")) {
            val saved = recording(kana).withReference(reference)
                .copy(kana = SavedKana(script, kana, "Draw", true))
            val restored = Json.decodeFromString<SavedDrawing>(Json.encodeToString(saved))
            assertEquals(kana, restored.kanji)
            assertEquals(SavedKana(script, kana, "Draw", true), restored.kana)
            assertEquals(listOf(listOf(listOf(12f, 34f, 56f), listOf(78f, 90f, 123f))), restored.strokes)
            assertEquals(listOf(listOf(listOf(10.0, 20.0), listOf(80.0, 90.0))), restored.reference)
            assertEquals(109.0, restored.referenceBox)
            assertEquals(SavedMatch(5, 1, 1, 0.25), restored.matcher)
            assertEquals(SavedIssue("WrongShape", 4, 1, listOf("TooShort")), restored.issues.single())
            assertEquals(DrawOutcome.Mistakes.name, restored.outcome)
            assertEquals(listOf(kana, "か"), restored.candidates)
        }
    }

    @Test fun oldRecordsStillDecodeWithoutNewFields() {
        val old = """{"kanji":"が","savedAt":123,"canvasPx":300.0,"outcome":"Clean","issues":[],"candidates":null,"strokes":[[[1.0,2.0,3.0]]]}"""
        val restored = Json.decodeFromString<SavedDrawing>(old)
        assertNull(restored.kana)
        assertNull(restored.reference)
        assertNull(restored.matcher)
        assertEquals(1, restored.strokes.size)
    }

    @Test fun zipContainsAllCommittedRecordsWithoutOverwritingSameTimestampOrExportingPartialFiles() {
        val record = recording("が")
        repeat(2) { assertTrue(DrawingLog.save(context, record)) }
        File(DrawingLog.dir(context), "unfinished.tmp").writeText("partial")
        assertEquals(2, DrawingLog.count(context))
        val output = ByteArrayOutputStream()
        assertEquals(2, DrawingLog.exportZip(context, output))
        val names = mutableSetOf<String>()
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                assertTrue(names.add(entry.name))
                assertTrue(entry.name.endsWith(".json"))
                assertEquals(record, Json.decodeFromString<SavedDrawing>(zip.readBytes().decodeToString()))
            }
        }
        assertEquals(2, names.size)
        assertEquals(2, DrawingLog.count(context))
    }

    @Test fun emptyGiveUpDoesNotProduceADiagnosticAndAnEmptyExportIsValid() {
        assertFalse(DrawingLog.save(context, recording("ぱ").copy(strokes = emptyList())))
        assertFalse(DrawingLog.save(context, recording("ぱ").copy(strokes = listOf(emptyList()))))
        val output = ByteArrayOutputStream()
        assertEquals(0, DrawingLog.exportZip(context, output))
        ZipInputStream(output.toByteArray().inputStream()).use { assertNull(it.nextEntry) }
        assertEquals(0, DrawingLog.count(context))
    }

    @Test fun failedPersistenceIsReportedWithoutPublishingARecord() {
        File(temporary.root, "drawings").writeText("not a directory")
        assertFalse(DrawingLog.save(context, recording("ガ")))
        assertTrue(org.robolectric.shadows.ShadowLog.getLogsForTag("DrawingLog").any {
            it.msg == "Cannot save drawing" && it.throwable is java.io.IOException
        })
    }

    private fun recording(kana: String): SavedDrawing {
        val match = MatchResult(listOf(StrokeIssue(IssueType.WrongShape, 3, 0, listOf(ShapeFault.TooShort))), 5, 1, 1, 0.25)
        return match.savedDrawing(
            kana,
            300f,
            listOf(listOf(TimedPt(12f, 34f, 56), TimedPt(78f, 90f, 123))),
            DrawOutcome.Mistakes,
            listOf(kana, "か"),
        )
    }
}
