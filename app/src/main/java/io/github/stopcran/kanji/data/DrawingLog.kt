package io.github.stopcran.kanji.data

import android.content.Context
import android.util.Log
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.MatchResult
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.ui.TimedPt
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable
data class SavedIssue(
    val type: String,
    val refStroke: Int?,
    val drawnStroke: Int?,
    val faults: List<String> = emptyList(),
    /** Which part of the stroke the faults are about (a [io.github.stopcran.kanji.core.draw.StrokePart] name), if only one is. */
    val part: String? = null,
    /** The component a placement issue is about (a [io.github.stopcran.kanji.core.draw.ComponentKind] name). */
    val component: String? = null,
)

@Serializable
data class SavedKana(val script: String, val kana: String, val mode: String, val trace: Boolean)

@Serializable
data class SavedMatch(val referenceStrokes: Int, val drawnStrokes: Int, val matchedStrokes: Int, val fitCost: Double)

@Serializable
data class SavedDrawing(
    val kanji: String,
    val savedAt: Long,
    val canvasPx: Float,
    val outcome: String,
    val issues: List<SavedIssue>,
    val candidates: List<String>?,
    /** Strokes as [x, y, t] triples in canvas pixels / ms. */
    val strokes: List<List<List<Float>>>,
    val kana: SavedKana? = null,
    /** Exact grading reference, before display jitter; coordinates in [referenceBox] units. */
    val reference: List<List<List<Double>>>? = null,
    val referenceBox: Double? = null,
    val matcher: SavedMatch? = null,
) {
    fun withReference(strokes: List<Stroke>): SavedDrawing = copy(
        reference = strokes.map { stroke -> stroke.map { listOf(it.x, it.y) } },
        referenceBox = 109.0,
    )
}

fun MatchResult.savedDrawing(
    kanji: String,
    canvasPx: Float,
    strokes: List<List<TimedPt>>,
    outcome: DrawOutcome,
    candidates: List<String>?,
) = SavedDrawing(
    kanji, System.currentTimeMillis(), canvasPx, outcome.name,
    issues.map {
        SavedIssue(
            it.type.name, it.refIndex?.plus(1), it.drawnIndex?.plus(1), it.faults.map { fault -> fault.name },
            it.part?.name, it.component?.name,
        )
    },
    candidates?.take(5),
    strokes.map { stroke -> stroke.map { listOf(it.x, it.y, it.t.toFloat()) } },
    matcher = SavedMatch(referenceStrokes, drawnStrokes, matchedStrokes, fitCost),
)

/** Opt-in local-only log of drawings, used to tune the matcher. Nothing is uploaded. */
object DrawingLog {
    private val json = Json { prettyPrint = false }

    fun dir(context: Context) = File(context.filesDir, "drawings")

    fun save(context: Context, rec: SavedDrawing): Boolean {
        if (rec.strokes.none { it.isNotEmpty() }) return false
        var pending: File? = null
        return try {
            val directory = dir(context)
            checkDirectory(directory)
            val file = File.createTempFile("${rec.savedAt}-", ".tmp", directory)
            pending = file
            file.writeText(json.encodeToString(rec))
            if (!file.renameTo(File(directory, "${file.nameWithoutExtension}.json"))) {
                throw IOException("Cannot publish drawing record")
            }
            true
        } catch (error: IOException) {
            Log.e("DrawingLog", "Cannot save drawing", error)
            false
        } finally {
            pending?.let { if (it.exists() && !it.delete()) Log.w("DrawingLog", "Cannot remove unfinished drawing") }
        }
    }

    private fun checkDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create drawing directory")
    }

    fun count(context: Context): Int = dir(context).listFiles { f -> f.extension == "json" }?.size ?: 0

    /** Writes every saved drawing into a zip so the data can be kept off the device (the app's private storage is wiped on uninstall). */
    fun exportZip(context: Context, out: java.io.OutputStream): Int {
        var n = 0
        java.util.zip.ZipOutputStream(out).use { zip ->
            dir(context).listFiles { f -> f.extension == "json" }?.sortedBy { it.name }?.forEach { f ->
                zip.putNextEntry(java.util.zip.ZipEntry(f.name))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                n++
            }
        }
        return n
    }
}
