import io.github.stopcran.kanji.core.draw.FitTransform
import io.github.stopcran.kanji.core.draw.Stroke
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

internal fun sha256(bytes: ByteArray): String = bytes.inputStream().use(::sha256)

private fun sha256(stream: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    while (true) {
        val read = stream.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}

internal fun File.replayHash(): String = inputStream().use(::sha256)

internal fun hashFiles(hashes: Map<String, String>): String =
    sha256(hashes.toSortedMap().entries.joinToString("") { (path, hash) -> "${path.length}:$path$hash" }.toByteArray())

internal fun gitHead(root: File?): String? {
    if (root == null || !File(root, ".git").exists()) return null
    val process = ProcessBuilder("git", "rev-parse", "HEAD").directory(root).redirectErrorStream(true).start()
    val result = process.inputStream.bufferedReader().use { it.readText().trim() }
    check(process.waitFor() == 0 && result.matches(Regex("[0-9a-f]{40}|[0-9a-f]{64}"))) {
        "Cannot read replay checkout revision"
    }
    return result
}

internal fun exactFit(fit: FitTransform): JsonArray =
    JsonArray(listOf(fit.fromX, fit.fromY, fit.toX, fit.toY, fit.sx, fit.sy).map(::JsonPrimitive))

internal fun strokeHash(strokes: List<Stroke>, context: JsonArray): String {
    val points = JsonArray(strokes.map { stroke ->
        JsonArray(stroke.map { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) })
    })
    return sha256(JsonArray(listOf(points, context)).toString().toByteArray())
}
