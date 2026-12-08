import io.github.stopcran.kanji.core.draw.MatchResult
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.core.draw.StrokeMatcher
import io.github.stopcran.kanji.core.draw.describe
import io.github.stopcran.kanji.core.kana.KanaReference
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.zip.ZipFile

// args: kana-strokes.json, synthetic drawings.json, export ZIP (or ""), output directory.
// Writes replay.txt (saved issues, legacy match and component match per drawing, skip counts) and overlay.json
// (for render_overlay.py). Set ONLY=id1,id2 to replay selected drawings. Kana trace attempts are skipped: they are not
// unaided handwriting. A captured reference that differs from the current composed one is flagged.

const val REFERENCE_TOLERANCE = 0.5

fun strokes(v: JsonElement): List<Stroke> = v.jsonArray.map { s ->
    require(s.jsonArray.isNotEmpty()) { "empty stroke" }
    s.jsonArray.map { p ->
        require(p.jsonArray.size >= 2) { "point needs x and y" }
        val x = p.jsonArray[0].jsonPrimitive.double
        val y = p.jsonArray[1].jsonPrimitive.double
        require(x.isFinite() && y.isFinite()) { "point must be finite" }
        Pt(x, y)
    }
}

fun loadGlyphs(file: File): Map<String, List<Stroke>> =
    parse(file.readText()).jsonObject.mapValues { (_, v) ->
        strokes(JsonArray(v.jsonObject.required("strokes").jsonArray.map { it.jsonObject.required("points") }))
    }.filterValues { it.isNotEmpty() }

private fun JsonObject.required(key: String) = requireNotNull(get(key)) { "missing $key" }
private fun JsonObject.text(key: String) = required(key).jsonPrimitive.content.also {
    require(it.isNotBlank()) { "empty $key" }
}

fun verdict(m: MatchResult) = if (m.clean) "CLEAN" else m.issues.joinToString("; ") { it.describe() }

fun saved(issues: JsonElement?): String {
    if (issues !is JsonArray || issues.isEmpty()) return "CLEAN"
    return issues.joinToString("; ") { i ->
        i.jsonObject.entries.filter { it.value !is JsonNull }.joinToString(" ") { (k, v) -> "$k=$v" }
    }
}

fun sameReference(captured: List<Stroke>, current: List<Stroke>) = captured.size == current.size &&
    captured.zip(current).all { (a, b) ->
        a.size == b.size && a.zip(b).all { (p, q) ->
            Math.abs(p.x - q.x) <= REFERENCE_TOLERANCE && Math.abs(p.y - q.y) <= REFERENCE_TOLERANCE
        }
    }

fun main(args: Array<String>) = runReplay(args)

fun runReplay(args: Array<String>, only: List<String>? =
    System.getenv("ONLY")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }) {
    val glyphs = loadGlyphs(File(args[0]))
    val matcher = StrokeMatcher()
    val out = StringBuilder()
    val overlay = mutableMapOf<String, JsonElement>()
    val seen = mutableSetOf<String>()
    val inventory = sortedMapOf<String, Int>()
    fun count(key: String) { inventory[key] = (inventory[key] ?: 0) + 1 }
    fun arr(ss: List<Stroke>) = JsonArray(ss.map { s ->
        JsonArray(s.map { JsonArray(listOf(JsonPrimitive(Math.round(it.x * 10) / 10.0), JsonPrimitive(Math.round(it.y * 10) / 10.0))) })
    })
    val skipped = sortedMapOf<String, Int>()
    val comparisons = sortedMapOf<String, Int>()
    fun skip(reason: String) { skipped[reason] = (skipped[reason] ?: 0) + 1 }
    fun replay(label: String, target: String, raw: List<Stroke>, note: String, captured: List<Stroke>? = null,
               savedIssues: String? = null): Boolean {
        require(label !in overlay) { "duplicate replay id: $label" }
        val ref = KanaReference.compose(target, glyphs) ?: run {
            skip("no reference")
            out.appendLine("$label [$target]: no reference")
            return false
        }
        if (captured != null && captured.isNotEmpty() && !sameReference(captured, ref.strokes)) {
            skip("captured reference differs (replayed)")
            out.appendLine("$label [$target]: captured reference differs from the current KanaReference.compose")
        }
        val legacy = matcher.match(ref.strokes, raw)
        val current = matcher.matchComponents(ref.strokes, raw, ref.components)
        val comparison = "${if (savedIssues == null) "synthetic" else "export"} legacy=${legacy.clean} component=${current.clean}"
        comparisons[comparison] = (comparisons[comparison] ?: 0) + 1
        current.issues.forEach {
            val key = "component issue ${it.type}"
            comparisons[key] = (comparisons[key] ?: 0) + 1
        }
        val fit = current.fit
        overlay[label] = buildJsonObject {
            put("target", target)
            put("ref", arr(ref.strokes))
            put("drawn", arr(raw.map { s -> fit?.apply(s) ?: s }))
            put("verdict", verdict(current))
            put("legacyClean", legacy.clean)
            put("componentClean", current.clean)
            put("referenceSource", "current KanaReference.compose (not captured)")
            put("capturedReferenceMatches", captured?.let { sameReference(it, ref.strokes) }?.let(::JsonPrimitive) ?: JsonNull)
            put("issues", JsonArray(current.issues.map { issue -> buildJsonObject {
                put("type", issue.type.name)
                put("refIndex", issue.refIndex?.let(::JsonPrimitive) ?: JsonNull)
                put("drawnIndex", issue.drawnIndex?.let(::JsonPrimitive) ?: JsonNull)
                put("faults", JsonArray(issue.faults.map { JsonPrimitive(it.name) }))
                put("part", issue.part?.name?.let(::JsonPrimitive) ?: JsonNull)
                put("component", issue.component?.name?.let(::JsonPrimitive) ?: JsonNull)
            } }))
            put("extra", note)
            savedIssues?.let { put("savedIssues", it) }
        }
        out.appendLine("$label [$target] $note\n   legacy:    ${verdict(legacy)}\n   component: ${verdict(current)}")
        savedIssues?.let { out.appendLine("   saved:     $it") }
        return true
    }
    fun selected(label: String): Boolean {
        seen += label
        return only == null || label in only
    }
    fun unknown(label: String, value: JsonObject, known: Set<String>) {
        val keys = value.keys - known
        if (keys.isNotEmpty()) out.appendLine("WARNING $label: unknown keys ${keys.sorted().joinToString()}; update the reader")
    }
    fun record(label: String, block: () -> Unit) {
        try {
            block()
        } catch (error: IllegalArgumentException) {
            skip("malformed record")
            out.appendLine("MALFORMED $label: ${error.message}")
        }
    }
    out.appendLine("=== SYNTHETIC")
    parse(File(args[1]).readText()).jsonArray.forEach { e ->
        val o = e.jsonObject
        if (!selected(o.text("id"))) return@forEach
        replay(
            o.text("id"), o.text("target"), strokes(o.required("strokes")),
            "${o.text("expect")} ${o["mistake"]?.jsonPrimitive?.contentOrNull ?: ""}",
        )
    }
    if (args[2].isNotEmpty()) {
        out.appendLine("=== EXPORT")
        ZipFile(args[2]).use { z ->
            z.entries().asSequence().filter { it.name.endsWith(".json") }.sortedBy { it.name }.forEach { e ->
                val label = e.name.substringAfterLast('/')
                if (!selected(label)) return@forEach
                count("export records")
                record(label) {
                val r = parse(z.getInputStream(e).bufferedReader(Charsets.UTF_8).use { it.readText() }).jsonObject
                unknown(label, r, setOf("kanji", "savedAt", "canvasPx", "outcome", "issues", "candidates",
                    "strokes", "kana", "reference", "referenceBox", "matcher"))
                val target = r.text("kanji")
                val kana = r["kana"]
                val legacyKana = kana == null || kana is JsonNull
                count("kana ${if (legacyKana) "absent" else "present"}")
                count("target $target")
                val outcome = r.text("outcome")
                count("outcome $outcome")
                if (outcome !in setOf("Clean", "Mistakes", "NotRecognized")) {
                    out.appendLine("WARNING $label: unknown outcome $outcome; update the reader")
                }
                if (!legacyKana) {
                    require(kana is JsonObject) { "kana must be an object" }
                    unknown("$label kana", kana, setOf("script", "kana", "mode", "trace"))
                    val mode = kana.text("mode")
                    val script = kana.text("script")
                    val trace = requireNotNull(kana.required("trace").jsonPrimitive.booleanOrNull) { "trace must be boolean" }
                    count("mode $mode")
                    count("trace $trace")
                    if (mode != "Draw" || script !in setOf("hiragana", "katakana")) {
                        out.appendLine("WARNING $label: unsupported kana script/mode $script/$mode")
                        skip("unsupported kana script/mode")
                        return@record
                    }
                    if (trace) { skip("trace"); return@record }
                }
                if (legacyKana && KanaReference.compose(target, glyphs) == null) {
                    skip("no Kana reference (Kanji or unknown)")
                    return@record
                }
                val captured = r["reference"]?.takeIf { it is JsonArray }?.let(::strokes)
                val notes = buildList {
                    if (legacyKana) add("no kana field: trace unknown" to "no kana field (replayed)")
                    if (captured == null) add("no captured reference (older record)" to "no captured reference (replayed)")
                    if (captured != null && captured.isEmpty()) {
                        add("captured reference empty (missing asset)" to "captured reference empty (replayed)")
                    }
                }
                val extra = if (notes.isEmpty()) "" else " [${notes.joinToString("; ") { it.first }}]"
                val raw = strokes(r.required("strokes"))
                require(raw.isNotEmpty()) { "empty drawing" }
                if (replay(label, target, raw, "saved=$outcome$extra", captured, saved(r["issues"]))) {
                    notes.forEach { skip(it.second) }
                }
                }
            }
            out.appendLine("=== EXPORT INVENTORY (selected records, before trace/target filtering)")
            inventory.forEach { (key, value) -> out.appendLine("$key: $value") }
        }
    }
    only?.filter { it !in seen }?.takeIf { it.isNotEmpty() }?.let {
        out.appendLine("WARNING unknown ONLY ids: ${it.joinToString()}")
    }
    out.appendLine("=== SKIPPED OR NOTED")
    if (skipped.isEmpty()) out.appendLine("none") else skipped.forEach { (k, v) -> out.appendLine("$k: $v") }
    out.appendLine("=== MATCHER COMPARISONS (not DrawGrader outcomes; issue counts are not rejected drawings)")
    comparisons.forEach { (key, value) -> out.appendLine("$key: $value") }
    Files.newBufferedWriter(File(args[3], "replay.txt").toPath(), Charsets.UTF_8, CREATE_NEW, WRITE).use {
        it.write(out.toString())
    }
    Files.newBufferedWriter(File(args[3], "overlay.json").toPath(), Charsets.UTF_8, CREATE_NEW, WRITE).use {
        it.write(JsonObject(overlay).toString())
    }
    println("Wrote ${overlay.size} replays to ${args[3]}")
}

private fun parse(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text)
