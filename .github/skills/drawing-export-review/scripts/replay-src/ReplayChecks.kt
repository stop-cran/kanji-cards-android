import io.github.stopcran.kanji.core.draw.StrokeMatcher
import io.github.stopcran.kanji.core.draw.DrawGrader
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.LookalikeGate
import io.github.stopcran.kanji.core.kana.KanaReference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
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
            runReplay(arrayOf(args[0], synthetic.path, archive.path, output.path, "kana"), selected)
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
            check("trace: 1" in report && "MALFORMED kanji.json: missing strokes" in report && "export records: 5" in report)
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
            checkKanji(args[0], directory)
            println("Replay checks passed: Kana/Kanji parity, gate/candidates/reference provenance, schema edges, overwrite refusal")
        } finally {
            check(directory.deleteRecursively()) { "Cannot remove synthetic replay check directory: $directory" }
        }
    }

        private fun checkKanji(glyphs: String, directory: File) {
            val reference = Json.parseToJsonElement("[[[0,0],[0,100]],[[0,40],[100,40]],[[100,0],[100,100]]]")
            val alternative = Json.parseToJsonElement("[[[0,0],[0,100]],[[0,48],[100,48]],[[100,0],[100,100]]]")
            val reversed = Json.parseToJsonElement("[[[0,100],[0,0]],[[0,40],[100,40]],[[100,0],[100,100]]]")
            val content = File(directory, "content").apply { mkdir() }
            val strokeDirectory = File(content, "strokes").apply { mkdir() }
            fun contentReference(target: String, points: kotlinx.serialization.json.JsonElement) {
                val entries = points.toString().let { Json.parseToJsonElement(it) as JsonArray }
                File(strokeDirectory, "$target.json").writeText(buildJsonObject {
                    put("schemaVersion", 1)
                    put("kanji", target)
                    put("viewBox", JsonArray(listOf(0, 0, 109, 109).map(::JsonPrimitive)))
                    put("strokeCount", entries.size)
                    put("strokes", JsonArray(entries.mapIndexed { index, stroke -> buildJsonObject {
                        put("id", index + 1)
                        put("points", stroke)
                    } }))
                }.toString())
            }
            contentReference("日", reference)
            contentReference("目", alternative)
            fun sample(points: kotlinx.serialization.json.JsonElement, captured: kotlinx.serialization.json.JsonElement? = reference,
                       candidates: kotlinx.serialization.json.JsonElement = JsonNull) = buildJsonObject {
                put("kanji", "日")
                put("outcome", "Clean")
                put("strokes", points)
                captured?.let { put("reference", it) }
                put("candidates", candidates)
            }
            val archive = File(directory, "kanji.zip")
            val records = mapOf(
                "captured.json" to sample(reference),
                "fallback.json" to sample(reference, captured = null),
                "null-candidates.json" to sample(reversed),
                "empty-candidates.json" to sample(reversed, candidates = JsonArray(emptyList())),
                "gate.json" to sample(alternative),
                "gate-target-first.json" to sample(alternative, candidates = JsonArray(listOf("日", "目").map(::JsonPrimitive))),
                "gate-target-lower.json" to sample(alternative, candidates = JsonArray(listOf("目", "日").map(::JsonPrimitive))),
                "gate-empty.json" to sample(alternative, candidates = JsonArray(emptyList())),
                "empty-reference.json" to sample(reference, captured = JsonArray(emptyList())),
                "bad-reference.json" to sample(reference, captured = JsonPrimitive("bad")),
                "bad-box.json" to JsonObject(sample(reference) + ("referenceBox" to JsonPrimitive(300))),
                "mismatch.json" to sample(reference, captured = alternative),
                "unknown.json" to JsonObject(sample(reference, captured = null) + ("kanji" to JsonPrimitive("漢"))),
                "filtered-kana.json" to JsonObject(sample(reference) + ("kanji" to JsonPrimitive("が"))),
            )
            ZipOutputStream(archive.outputStream()).use { zip ->
                records.forEach { (name, value) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.toString().toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            val synthetic = File(directory, "kanji-synthetic.json").apply {
                writeText("""[{"id":"filtered-synthetic","target":"が","expect":"acceptable","strokes":$reference}]""")
            }
            fun run(name: String, contentPath: String = content.path, gate: String = "false"): Pair<JsonObject, String> {
                val output = File(directory, name).apply { mkdir() }
                runReplay(arrayOf(glyphs, synthetic.path, archive.path, output.path, "kanji", contentPath, gate), null)
                return Json.parseToJsonElement(File(output, "overlay.json").readText()).jsonObject to File(output, "replay.txt").readText()
            }
            val (overlays, report) = run("kanji-out")
            fun field(id: String, key: String) = overlays.getValue(id).jsonObject.getValue(key).jsonPrimitive.content
            check(field("captured.json", "referenceSource") == "captured")
            check(field("fallback.json", "referenceSource") == "current content")
            check(strokes(overlays.getValue("mismatch.json").jsonObject.getValue("ref")) == strokes(alternative))
            val matcher = StrokeMatcher()
            val nonclean = matcher.match(strokes(reference), strokes(reversed))
            check(!nonclean.clean && nonclean.recognizable) { "Candidate fixture must reach recognizable nonclean branch" }
            check(DrawGrader.outcome(null, "日", nonclean) == DrawOutcome.Mistakes)
            check(field("null-candidates.json", "outcome") == DrawGrader.outcome(null, "日", nonclean).name)
            check(field("empty-candidates.json", "outcome") == DrawGrader.outcome(emptyList(), "日", nonclean).name)
            check(field("empty-candidates.json", "outcome") == "NotRecognized")
            check("Kanji saved=Clean -> current=Mistakes gate=false:" in report)
            check("Kanji saved=Clean -> current=NotRecognized gate=false: 1" in report)
            check(listOf("empty-reference.json", "bad-reference.json", "bad-box.json", "unknown.json").none { it in overlays })
            check("Kanji empty captured reference (missing asset): 1" in report)
            check("Kanji no reference: 1" in report)
            check("MALFORMED bad-reference.json" in report && "MALFORMED bad-box.json" in report)
            check("synthetic mode filter: 1" in report && "export mode filter: 1" in report)
            check("captured reference differs from current content" in report)
            val (capturedOnly, _) = run("captured-only", File(directory, "absent").path)
            check("captured.json" in capturedOnly && "fallback.json" !in capturedOnly)
            val match = matcher.match(strokes(reference), strokes(alternative))
            check(match.clean) { "Gate fixture must be matcher-clean" }
            val expected = LookalikeGate(matcher).find("日", match, strokes(alternative), listOf("目" to strokes(alternative)))
            check(expected == "目") { "Gate fixture must produce a lookalike" }
            val (gated, gatedReport) = run("gated", gate = "true")
            check(gated.getValue("gate.json").jsonObject.getValue("strokeLookalike").jsonPrimitive.content == expected)
            check(gated.getValue("gate.json").jsonObject.getValue("outcome").jsonPrimitive.content ==
                DrawGrader.outcome(null, "日", match, strokeLookalike = expected).name)
            val top = gated.getValue("gate-target-first.json").jsonObject
            check(top.getValue("outcome").jsonPrimitive.content == "Clean")
            check(top.getValue("strokeLookalike") == JsonNull)
            for (id in listOf("gate-target-lower.json", "gate-empty.json")) {
                val row = gated.getValue(id).jsonObject
                check(row.getValue("strokeLookalike").jsonPrimitive.content == expected)
                check(row.getValue("outcome").jsonPrimitive.content == "NotRecognized")
            }
            check(field("gate.json", "outcome") == "Clean")
            // The synthetic checkout deliberately has no accepted cards: this is an all-strokes experiment.
            check("experimental, not accepted-card membership" in gatedReport)
            check(gated.getValue("gate.json").jsonObject.getValue("gatePool").jsonPrimitive.content.contains("experimental"))
            check(runCatching { run("missing-gate-pool", File(directory, "absent").path, "true") }.exceptionOrNull()
                is IllegalArgumentException)
            val noStrokes = File(directory, "content-without-strokes").apply { mkdir() }
            val configurationError = runCatching { run("bad-content-directory", noStrokes.path) }.exceptionOrNull()
            check(configurationError is IllegalArgumentException && configurationError.message!!.contains("replayContent"))
            check(!File(directory, "bad-content-directory/replay.txt").exists())
            File(strokeDirectory, "漢.json").writeText("invalid")
            check(runCatching { run("bad-content-json") }.exceptionOrNull() is IllegalArgumentException)
            check(!File(directory, "bad-content-json/replay.txt").exists())
        }
}
