import io.github.stopcran.kanji.core.draw.StrokeMatcher
import io.github.stopcran.kanji.core.kana.KanaReference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Synthetic-only checks of the diagnostic adapter against the production matcher. */
object ReplayChecks {
    @JvmStatic
    fun main(args: Array<String>) {
        val directory = Files.createTempDirectory("drawing-replay-check-").toFile()
        try {
            val glyphs = loadGlyphs(File(args[0]))
            val reference = requireNotNull(KanaReference.compose("が", glyphs))
            val points = JsonArray(reference.strokes.map { stroke ->
                JsonArray(stroke.map { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) })
            })
            val sample = buildJsonObject {
                put("kanji", "が")
                put("strokes", points)
                put("outcome", "Clean")
                put("newField", true)
            }
            val synthetic = File(directory, "synthetic.json").apply { writeText("[]") }
            val archive = File(directory, "export.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                fun entry(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                entry("good.json", sample.toString())
                entry("nested/good.json", sample.toString())
                entry("broken.json", """{"kanji":"が","outcome":"Clean"}""")
                entry("trace.json", """{"kanji":"が","outcome":"Clean","kana":{"script":"hiragana","kana":"が","mode":"Draw","trace":true}}""")
                entry("kanji.json", """{"kanji":"漢","outcome":"Clean"}""")
            }
            val output = File(directory, "out").apply { mkdir() }
            val selected = listOf("good.json", "broken.json", "trace.json", "kanji.json", "nonexistent")
            runReplay(arrayOf(args[0], synthetic.path, archive.path, output.path), selected)
            val overlays = Json.parseToJsonElement(File(output, "overlay.json").readText()).jsonObject
            check(overlays.keys == setOf("good.json"))
            val expected = StrokeMatcher().matchComponents(reference.strokes, reference.strokes, reference.components)
            check(overlays.getValue("good.json").jsonObject.getValue("verdict").jsonPrimitive.content == verdict(expected))
            val renderedReference = strokes(overlays.getValue("good.json").jsonObject.getValue("ref"))
            check(renderedReference.zip(reference.strokes).all { (a, b) ->
                a.zip(b).all { (p, q) -> kotlin.math.abs(p.x - q.x) <= 0.051 && kotlin.math.abs(p.y - q.y) <= 0.051 }
            })
            val report = File(output, "replay.txt").readText()
            check("MALFORMED broken.json: missing strokes" in report)
            check("WARNING good.json: unknown keys newField" in report)
            check("trace: 1" in report && "no Kana reference (Kanji or unknown): 1" in report && "export records: 5" in report)
            check("MALFORMED good.json: duplicate replay id: good.json" in report)
            check(Regex("export legacy=.* component=.*: 1").findAll(report).count() == 1)
            check("no kana field (replayed): 1" in report)
            check("no captured reference (replayed): 1" in report)
            check("no kana field: trace unknown" in report)
            check("WARNING unknown ONLY ids: nonexistent" in report)
            val original = File(output, "replay.txt").readBytes()
            val failure = runCatching { runReplay(arrayOf(args[0], synthetic.path, archive.path, output.path), selected) }.exceptionOrNull()
            check(failure is java.nio.file.FileAlreadyExistsException)
            check(original.contentEquals(File(output, "replay.txt").readBytes()))
            synthetic.writeText("""[{"id":"known","target":"が","expect":"acceptable","strokes":$points}]""")
            listOf(listOf("nonexistent"), listOf("known", "nonexistent")).forEachIndexed { index, ids ->
                val syntheticOutput = File(directory, "synthetic-only-$index").apply { mkdir() }
                runReplay(arrayOf(args[0], synthetic.path, "", syntheticOutput.path), ids)
                check("WARNING unknown ONLY ids: nonexistent" in File(syntheticOutput, "replay.txt").readText())
                val actual = Json.parseToJsonElement(File(syntheticOutput, "overlay.json").readText()).jsonObject.keys
                check(actual == ids.filter { it == "known" }.toSet())
            }
            println("Replay checks passed: core parity, trace/legacy/unknown/malformed records, overwrite refusal")
        } finally {
            check(directory.deleteRecursively()) { "Cannot remove synthetic replay check directory: $directory" }
        }
    }
}
