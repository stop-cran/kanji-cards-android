import io.github.stopcran.kanji.core.draw.MatchResult
import io.github.stopcran.kanji.core.draw.DrawGrader
import io.github.stopcran.kanji.core.draw.LookalikeGate
import io.github.stopcran.kanji.core.draw.Pt
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.core.draw.StrokeMatcher
import io.github.stopcran.kanji.core.draw.describe
import io.github.stopcran.kanji.core.draw.isSingleHan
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

// args: kana-strokes.json, synthetic drawings.json, export ZIP (or ""), output directory,
// mode (all/kana/kanji), content repository, gate (true/false), code root, adapter scripts directory.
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

fun loadGlyphs(file: File): Map<String, List<Stroke>> = loadGlyphs(file.readBytes())

private fun loadGlyphs(bytes: ByteArray): Map<String, List<Stroke>> =
    parse(bytes.decodeToString()).jsonObject.mapValues { (_, v) ->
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
    val glyphBytes = File(args[0]).readBytes()
    val glyphs = loadGlyphs(glyphBytes)
    val syntheticBytes = File(args[1]).readBytes()
    val export = args[2].takeIf { it.isNotEmpty() }?.let(::File)
    val exportHash = export?.replayHash()
    val mode = args.getOrNull(4) ?: "all"
    require(mode in setOf("all", "kana", "kanji")) { "replayMode must be all, kana or kanji" }
    val gate = args.getOrNull(6) ?: "false"
    require(gate in setOf("true", "false")) { "replayGate must be true or false" }
    require(gate != "true" || mode != "kana") { "replayGate requires Kanji replay" }
    val content = args.getOrNull(5)?.takeIf { it.isNotEmpty() }?.let(::File)
    val contentHashes = mutableMapOf<String, String>()
    val kanjiReferences = if (mode == "kana") emptyMap() else loadKanjiReferences(content, contentHashes)
    val codeRoot = args.getOrNull(7)?.let(::File)
    val adapterRoot = args.getOrNull(8)?.let(::File)
    val codeHash = codeRoot?.let { root ->
        val files = listOf("build.gradle.kts", "settings.gradle.kts", "gradle.properties",
            "gradle", "core/build.gradle.kts", "core/src/main")
        hashFiles(files.flatMap { File(root, it).walkTopDown().filter(File::isFile).toList() }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.replayHash() })
    }
    val adapterHash = adapterRoot?.let { root ->
        hashFiles((File(root, "replay-src").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() +
            File(root, "replay.init.gradle")).associate { it.relativeTo(root).invariantSeparatorsPath to it.replayHash() })
    }
    if (gate == "true") require(kanjiReferences.isNotEmpty()) { "replayGate requires a nonempty content strokes directory" }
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
    var origin = "synthetic"
    fun skip(reason: String) {
        val key = "$origin $reason"
        skipped[key] = (skipped[key] ?: 0) + 1
    }
    fun compare(key: String) { comparisons[key] = (comparisons[key] ?: 0) + 1 }
    fun emit(label: String, target: String, reference: List<Stroke>, raw: List<Stroke>, current: MatchResult,
             note: String, provenance: String, referenceContext: JsonArray, fields: JsonObject,
             candidates: List<String>? = null) {
        overlay[label] = buildJsonObject {
            put("target", target)
            put("ref", arr(reference))
            put("drawn", arr(raw.map { s -> current.fit?.apply(s) ?: s }))
            put("verdict", verdict(current))
            put("referenceSource", provenance)
            put("referenceSha256", strokeHash(reference, referenceContext))
            val candidateInput = candidates?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull
            put("recordSha256", strokeHash(raw, JsonArray(listOf(candidateInput))))
            put("fit", current.fit?.let(::exactFit) ?: JsonNull)
            put("origin", origin)
            put("issues", JsonArray(current.issues.map { issue -> buildJsonObject {
                put("type", issue.type.name)
                put("refIndex", issue.refIndex?.let(::JsonPrimitive) ?: JsonNull)
                put("drawnIndex", issue.drawnIndex?.let(::JsonPrimitive) ?: JsonNull)
                put("faults", JsonArray(issue.faults.map { JsonPrimitive(it.name) }))
                put("part", issue.part?.name?.let(::JsonPrimitive) ?: JsonNull)
                put("component", issue.component?.name?.let(::JsonPrimitive) ?: JsonNull)
                put("otherRef", JsonArray(issue.otherRef.map(::JsonPrimitive)))
                put("otherDrawn", JsonArray(issue.otherDrawn.map(::JsonPrimitive)))
            } }))
            put("extra", note)
            fields.forEach { (key, value) -> put(key, value) }
        }
    }
    fun replayKanji(label: String, target: String, raw: List<Stroke>, note: String, captured: List<Stroke>?,
                    candidates: List<String>?, outcome: String?, savedIssues: String?) {
        val authored = kanjiReferences[target]
        val reference = captured ?: authored?.strokes
        if (reference.isNullOrEmpty()) {
            skip(if (captured != null) "Kanji empty captured reference (missing asset)" else "Kanji no reference")
            out.appendLine("$label [$target]: missing Kanji reference; not graded")
            return
        }
        val provenance = if (captured != null) "captured" else "current content"
        val variants = authored?.takeIf { sameReference(it.strokes, reference) }?.orders.orEmpty()
        if (authored != null && !sameReference(authored.strokes, reference)) {
            out.appendLine("WARNING $label: captured reference differs from current content; current order variants not applied")
        }
        val match = matcher.match(reference, raw, variants)
        val lookalike = if (gate == "true") LookalikeGate(matcher).find(
            target, match, raw, kanjiReferences.map { (key, value) -> key to value.strokes }, candidates
        ) else null
        val current = DrawGrader.outcome(candidates, target, match, strokeLookalike = lookalike)
        compare("Kanji reference $provenance")
        compare("Kanji candidates ${when { candidates == null -> "unavailable"; candidates.isEmpty() -> "empty"; else -> "saved" }}")
        compare("Kanji ${if (outcome == null) "synthetic" else "saved=$outcome"} -> current=$current gate=$gate")
        match.issues.forEach { compare("Kanji issue ${it.type}") }
        val orderContext = JsonArray(variants.map { JsonArray(it.map(::JsonPrimitive)) })
        emit(label, target, reference, raw, match, note, provenance, orderContext, buildJsonObject {
            put("matcherClean", match.clean)
            put("outcome", current.name)
            put("gateEnabled", gate == "true")
            put("gatePool", if (gate == "true") "all current content strokes (experimental, not accepted-card membership)" else "disabled")
            put("strokeLookalike", lookalike?.let(::JsonPrimitive) ?: JsonNull)
            put("candidatesAvailable", candidates != null)
            put("orderVariants", variants.size)
            put("verdict", "$current (gate=${if (gate == "true") "all-strokes experiment" else "disabled"}): ${verdict(match)}")
            savedIssues?.let { put("savedIssues", it) }
        }, candidates)
        out.appendLine("$label [$target] $note\n   Kanji reference=$provenance orderVariants=${variants.size}" +
            "\n   matcher: ${verdict(match)}\n   outcome: $current gate=$gate lookalike=$lookalike")
        savedIssues?.let { out.appendLine("   saved: $it") }
    }
    fun replay(label: String, target: String, raw: List<Stroke>, note: String, captured: List<Stroke>? = null,
               savedIssues: String? = null, candidates: List<String>? = null, outcome: String? = null): Boolean {
        require(label !in overlay) { "duplicate replay id: $label" }
        if (isSingleHan(target)) {
            if (mode == "kana") { skip("mode filter"); return false }
            replayKanji(label, target, raw, note, captured, candidates, outcome, savedIssues)
            return label in overlay
        }
        if (mode == "kanji") { skip("mode filter"); return false }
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
        val componentContext = JsonArray(ref.components.map { component -> buildJsonObject {
            put("kind", component.kind.name)
            put("strokes", JsonArray(component.strokes.map(::JsonPrimitive)))
            put("owner", component.owner?.let(::JsonPrimitive) ?: JsonNull)
            put("toSolo", exactFit(component.toSolo))
        } })
        emit(label, target, ref.strokes, raw, current, note, "current KanaReference.compose (not captured)", componentContext, buildJsonObject {
            put("legacyClean", legacy.clean)
            put("componentClean", current.clean)
            put("capturedReferenceMatches", captured?.let { sameReference(it, ref.strokes) }?.let(::JsonPrimitive) ?: JsonNull)
            savedIssues?.let { put("savedIssues", it) }
        })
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
    parse(syntheticBytes.decodeToString()).jsonArray.forEach { e ->
        val o = e.jsonObject
        if (!selected(o.text("id"))) return@forEach
        replay(
            o.text("id"), o.text("target"), strokes(o.required("strokes")),
            "${o.text("expect")} ${o["mistake"]?.jsonPrimitive?.contentOrNull ?: ""}",
            captured = capturedReference(o),
        )
    }
    if (export != null) {
        origin = "export"
        out.appendLine("=== EXPORT")
        ZipFile(export).use { z ->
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
                    require(!isSingleHan(target)) { "Han target with Kana context" }
                }
                if (legacyKana && !isSingleHan(target) && KanaReference.compose(target, glyphs) == null) {
                    skip("no Kana reference (Kanji or unknown)")
                    return@record
                }
                val captured = capturedReference(r)
                val notes = buildList {
                    if (legacyKana && !isSingleHan(target)) add("no kana field: trace unknown" to "no kana field (replayed)")
                    if (captured == null) add("no captured reference (older record)" to "no captured reference (replayed)")
                    if (captured != null && captured.isEmpty()) {
                        add("captured reference empty (missing asset)" to "captured reference empty (replayed)")
                    }
                }
                val extra = if (notes.isEmpty()) "" else " [${notes.joinToString("; ") { it.first }}]"
                val raw = strokes(r.required("strokes"))
                require(raw.isNotEmpty()) { "empty drawing" }
                val candidates = r["candidates"]?.takeUnless { it is JsonNull }?.let { values ->
                    require(values is JsonArray) { "candidates must be an array or null" }
                    values.map { value ->
                        require(value is JsonPrimitive && value.isString) { "candidate must be a string" }
                        value.content
                    }
                }
                if (replay(label, target, raw, "saved=$outcome$extra", captured, saved(r["issues"]), candidates, outcome)) {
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
    out.appendLine("=== COMPARISONS (Kana matcher-only; Kanji DrawGrader with saved candidates, gate=$gate)")
    out.appendLine("Kanji gate pool: ${if (gate == "true") "all current content strokes (experimental, not accepted-card membership or historical cache)" else "disabled"}")
    out.appendLine("Issue counts are occurrences, not rejected drawings")
    comparisons.forEach { (key, value) -> out.appendLine("$key: $value") }
    check(export?.replayHash() == exportHash) { "Export changed during replay; use a fixed copy" }
    val overlayBytes = JsonObject(overlay).toString().toByteArray()
    val manifest = buildJsonObject {
        put("version", 1)
        put("codeHead", gitHead(codeRoot))
        put("codeSha256", codeHash)
        put("adapterSha256", adapterHash)
        put("contentHead", gitHead(content.takeUnless { mode == "kana" }))
        put("runtime", listOf("java.runtime.version", "os.name", "os.arch").joinToString(" / ") { System.getProperty(it) })
        put("mode", mode)
        put("gate", gate == "true")
        put("only", only?.distinct()?.sorted()?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull)
        put("inputs", buildJsonObject {
            put("glyphs", sha256(glyphBytes))
            put("synthetic", sha256(syntheticBytes))
            put("export", exportHash)
            put("contentStrokes", hashFiles(contentHashes))
        })
        put("coverage", buildJsonObject {
            put("replayed", overlay.size)
            put("exportSelected", inventory["export records"] ?: 0)
            put("skippedOrNoted", JsonObject(skipped.mapValues { JsonPrimitive(it.value) }))
        })
        put("overlaySha256", sha256(overlayBytes))
    }
    Files.newBufferedWriter(File(args[3], "replay.txt").toPath(), Charsets.UTF_8, CREATE_NEW, WRITE).use {
        it.write(out.toString())
    }
    Files.write(File(args[3], "overlay.json").toPath(), overlayBytes, CREATE_NEW, WRITE)
    Files.writeString(File(args[3], "run.json").toPath(), manifest.toString(), Charsets.UTF_8, CREATE_NEW, WRITE)
    println("Wrote ${overlay.size} replays to ${args[3]}")
}

private fun parse(text: String) = kotlinx.serialization.json.Json.parseToJsonElement(text)

private fun capturedReference(record: JsonObject): List<Stroke>? {
    val value = record["reference"]?.takeUnless { it is JsonNull } ?: return null
    require(value is JsonArray) { "reference must be an array or null" }
    record["referenceBox"]?.takeUnless { it is JsonNull }?.let {
        require(it.jsonPrimitive.double == 109.0) { "referenceBox must be 109" }
    }
    return strokes(value)
}

private data class KanjiReference(val strokes: List<Stroke>, val orders: List<List<Int>>)

private fun loadKanjiReferences(content: File?, hashes: MutableMap<String, String>): Map<String, KanjiReference> {
    if (content == null || !content.exists()) return emptyMap()
    val directory = File(content, "strokes")
    require(directory.isDirectory) { "replayContent must contain a strokes directory" }
    val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    return requireNotNull(directory.listFiles()) { "Cannot list content strokes" }
        .filter { it.extension == "json" && isSingleHan(it.nameWithoutExtension) }.sortedBy { it.name }
        .associate { file ->
            val bytes = file.readBytes()
            hashes[file.name] = sha256(bytes)
            val text = bytes.decodeToString()
            val data = json.decodeFromString(io.github.stopcran.kanji.core.content.StrokeData.serializer(), text)
            require(data.kanji == file.nameWithoutExtension) { "content stroke target differs from filename" }
            val points = strokes(parse(text).jsonObject.required("strokes").jsonArray.let { entries ->
                JsonArray(entries.map { it.jsonObject.required("points") })
            })
            require(points.isNotEmpty()) { "empty content reference" }
            data.kanji to KanjiReference(points, data.orderVariants)
        }
}
