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
import java.util.zip.ZipFile

// args: kana-strokes.json, synthetic drawings.json, export ZIP (or ""), output directory.
// Writes replay.txt (saved issues, legacy match and component match per drawing, skip counts) and overlay.json
// (for render_overlay.py). Set ONLY=id1,id2 to replay selected drawings. Kana trace attempts are skipped: they are not
// unaided handwriting. A captured reference that differs from the current composed one is flagged.

const val REFERENCE_TOLERANCE = 0.5

fun strokes(v: JsonElement): List<Stroke> =
    v.jsonArray.map { s -> s.jsonArray.map { p -> Pt(p.jsonArray[0].jsonPrimitive.double, p.jsonArray[1].jsonPrimitive.double) } }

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

fun main(args: Array<String>) {
    val assets = parse(File(args[0]).readText()).jsonObject
    val glyphs = assets.mapValues { (_, v) -> strokes(JsonArray(v.jsonObject.getValue("strokes").jsonArray.map { it.jsonObject.getValue("points") })) }
    val matcher = StrokeMatcher()
    val out = StringBuilder()
    val overlay = mutableMapOf<String, JsonElement>()
    val only = System.getenv("ONLY")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
    fun arr(ss: List<Stroke>) = JsonArray(ss.map { s ->
        JsonArray(s.map { JsonArray(listOf(JsonPrimitive(Math.round(it.x * 10) / 10.0), JsonPrimitive(Math.round(it.y * 10) / 10.0))) })
    })
    val skipped = sortedMapOf<String, Int>()
    fun skip(reason: String) { skipped[reason] = (skipped[reason] ?: 0) + 1 }
    fun replay(label: String, target: String, raw: List<Stroke>, note: String, captured: List<Stroke>? = null) {
        val ref = KanaReference.compose(target, glyphs) ?: run {
            skip("no reference")
            out.appendLine("$label [$target]: no reference")
            return
        }
        if (captured != null && captured.isNotEmpty() && !sameReference(captured, ref.strokes)) {
            skip("captured reference differs (replayed)")
            out.appendLine("$label [$target]: captured reference differs from the current KanaReference.compose")
        }
        val legacy = matcher.match(ref.strokes, raw)
        val current = matcher.matchComponents(ref.strokes, raw, ref.components)
        val fit = current.fit
        overlay[label] = buildJsonObject {
            put("target", target)
            put("ref", arr(ref.strokes))
            put("drawn", arr(raw.map { s -> fit?.apply(s) ?: s }))
            put("verdict", verdict(current))
            put("extra", note)
        }
        out.appendLine("$label [$target] $note\n   legacy:    ${verdict(legacy)}\n   component: ${verdict(current)}")
    }
    out.appendLine("=== SYNTHETIC")
    parse(File(args[1]).readText()).jsonArray.forEach { e ->
        val o = e.jsonObject
        if (only != null && o.getValue("id").jsonPrimitive.content !in only) return@forEach
        replay(
            o.getValue("id").jsonPrimitive.content, o.getValue("target").jsonPrimitive.content, strokes(o.getValue("strokes")),
            "${o.getValue("expect").jsonPrimitive.content} ${o["mistake"]?.jsonPrimitive?.contentOrNull ?: ""}",
        )
    }
    if (args[2].isNotEmpty()) {
        out.appendLine("=== EXPORT")
        ZipFile(args[2]).use { z ->
            z.entries().asSequence().filter { it.name.endsWith(".json") }.sortedBy { it.name }.forEach { e ->
                val label = e.name.substringAfterLast('/')
                if (only != null && label !in only) return@forEach
                val r = parse(z.getInputStream(e).reader().readText()).jsonObject
                val target = r.getValue("kanji").jsonPrimitive.content
                val kana = r["kana"]
                if (kana is JsonObject && kana["trace"]?.jsonPrimitive?.booleanOrNull == true) return@forEach skip("trace")
                val legacyKana = kana == null || kana is JsonNull
                if (legacyKana && KanaReference.compose(target, glyphs) == null) return@forEach skip("Kanji target")
                val captured = r["reference"]?.takeIf { it is JsonArray }?.let(::strokes)
                val notes = buildList {
                    if (legacyKana) add("no kana field: trace unknown").also { skip("no kana field (replayed)") }
                    if (captured == null) add("no captured reference (older record)").also { skip("no captured reference (replayed)") }
                    if (captured != null && captured.isEmpty()) {
                        add("captured reference empty (missing asset)").also { skip("captured reference empty (replayed)") }
                    }
                }
                val extra = if (notes.isEmpty()) "" else " [${notes.joinToString("; ")}]"
                replay(label, target, strokes(r.getValue("strokes")),
                    "saved=${r.getValue("outcome").jsonPrimitive.content}$extra\n   saved:     ${saved(r["issues"])}", captured)
            }
        }
    }
    out.appendLine("=== SKIPPED OR NOTED")
    if (skipped.isEmpty()) out.appendLine("none") else skipped.forEach { (k, v) -> out.appendLine("$k: $v") }
    File(args[3], "replay.txt").writeText(out.toString())
    File(args[3], "overlay.json").writeText(JsonObject(overlay).toString())
    println("Wrote ${overlay.size} replays to ${args[3]}")
}

private fun parse(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text)
