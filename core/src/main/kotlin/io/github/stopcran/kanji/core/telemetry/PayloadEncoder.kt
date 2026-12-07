package io.github.stopcran.kanji.core.telemetry

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToLong

/**
 * A payload under construction: an ordered list of keyed fields. Mandatory fields ([rank] 0) are never removed; optional
 * fields are dropped by ascending rank when the encoded payload exceeds [PayloadEncoder.MAX_PAYLOAD_BYTES]. An optional
 * array is first trimmed from its tail and only removed when empty.
 */
class PayloadDraft {
    internal class Field(val key: String, val value: JsonElement, val rank: Int)

    internal val fields = mutableListOf<Field>()

    fun put(key: String, value: String?) = add(key, PayloadEncoder.text(value), 0)

    fun put(key: String, value: Long?) = add(key, JsonPrimitive(value), 0)

    fun put(key: String, value: Int?) = add(key, JsonPrimitive(value), 0)

    fun put(key: String, value: Boolean?) = add(key, JsonPrimitive(value), 0)

    fun put(key: String, value: JsonElement) = add(key, value, 0)

    /** [rank] ≥ 1: lower ranks are dropped first. */
    fun optional(key: String, rank: Int, value: JsonElement) {
        require(rank >= 1) { "optional rank must be at least 1" }
        add(key, value, rank)
    }

    private fun add(key: String, value: JsonElement, rank: Int) {
        require(fields.none { it.key == key }) { "duplicate payload key $key" }
        fields += Field(key, value, rank)
    }
}

/**
 * Deterministic compact JSON for `scheduling_events.payloadJson` with an enforced size contract (#165): the encoded
 * payload never exceeds [MAX_PAYLOAD_BYTES] UTF-8 bytes and encoding never throws on size. Strings are clamped to
 * [MAX_STRING_CHARS] characters; reals are integers in thousandths ([milli]).
 *
 * Over the limit: optional fields are trimmed/dropped in their fixed rank order and `"truncated":true` is added. Only if the
 * mandatory fields alone still exceed the limit (possible only with multi-byte or escaped strings, never with ASCII
 * values within the documented per-field limits) are the longest mandatory string values shortened; their keys stay.
 */
object PayloadEncoder {
    const val MAX_PAYLOAD_BYTES = 384
    const val MAX_STRING_CHARS = 64
    const val TRUNCATED_KEY = "truncated"

    fun text(value: String?, maxChars: Int = MAX_STRING_CHARS): JsonPrimitive = JsonPrimitive(clamp(value, maxChars))

    fun clamp(value: String?, maxChars: Int = MAX_STRING_CHARS): String? {
        if (value == null || value.length <= maxChars) return value
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(value[end - 1])) end--
        return value.substring(0, end)
    }

    /**
     * [clamp] to [maxChars], then shortened further until the JSON-encoded string body (without quotes, after escaping)
     * is at most [maxBytes] UTF-8 bytes. Bounds a mandatory code by bytes so its worst case is provable.
     */
    fun clampEncoded(value: String?, maxChars: Int, maxBytes: Int): String? {
        var s = clamp(value, maxChars) ?: return null
        while (bytes(JsonPrimitive(s).toString()) - 2 > maxBytes) s = clamp(s, s.length - 1)!!
        return s
    }

    /** A real as an integer in thousandths; non-finite values become null. */
    fun milli(value: Double?): Long? = value?.takeIf { it.isFinite() }?.let { (it * 1000).roundToLong() }

    fun bytes(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    fun encode(draft: PayloadDraft): String = encode(draft, emptyList(), null)

    /**
     * [encode] where, after optional trimming, the mandatory fields [nullable] (key to loss bit) are set to JSON `null` in
     * order until the payload fits, each OR-ing its bit into the integer field [lossKey] (#165 Phase B `session_start`
     * v2). With a non-empty [nullable] the shortening loop is unreachable by contract: still not fitting throws.
     */
    fun encode(draft: PayloadDraft, nullable: List<Pair<String, Int>>, lossKey: String?): String {
        val fields = LinkedHashMap<String, JsonElement>()
        draft.fields.forEach { fields[it.key] = it.value }
        val full = JsonObject(fields).toString()
        if (bytes(full) <= MAX_PAYLOAD_BYTES) return full
        val truncated = { JsonObject(fields + (TRUNCATED_KEY to JsonPrimitive(true))).toString() }
        val fits = { bytes(truncated()) <= MAX_PAYLOAD_BYTES }
        draft.fields.filter { it.rank > 0 }.sortedBy { it.rank }.forEach { field ->
            if (fits() || trimArray(fields, field, fits)) return truncated()
            fields.remove(field.key)
        }
        if (nullable.isNotEmpty()) {
            nullUntilFits(fields, nullable, requireNotNull(lossKey) { "nullable fields need a loss key" }, fits)
            check(fits()) { "payload exceeds $MAX_PAYLOAD_BYTES bytes after nulling provenance" }
            return truncated()
        }
        while (!fits()) {
            val key = fields.keys.maxByOrNull { longestString(fields.getValue(it)) }
            if (key == null || longestString(fields.getValue(key)) == 0) break
            fields[key] = shortenLongest(fields.getValue(key))
        }
        return truncated()
    }

    /** Sets each non-null [nullable] field to JSON `null` in order, OR-ing its bit into [lossKey], until [fits]. */
    private fun nullUntilFits(
        fields: MutableMap<String, JsonElement>,
        nullable: List<Pair<String, Int>>,
        lossKey: String,
        fits: () -> Boolean,
    ) {
        nullable.filter { (name, _) -> fields[name] != null && fields[name] != JsonNull }.forEach { (name, bit) ->
            if (fits()) return
            fields[name] = JsonNull
            val loss = (fields[lossKey] as? JsonPrimitive)?.content?.toInt() ?: 0
            fields[lossKey] = JsonPrimitive(loss or bit)
        }
    }

    /** Shortens an optional array field one element at a time (keeping at least one); true once the payload fits. */
    private fun trimArray(fields: MutableMap<String, JsonElement>, field: PayloadDraft.Field, fits: () -> Boolean): Boolean {
        val value = field.value as? JsonArray ?: return false
        for (keep in value.size - 1 downTo 1) {
            fields[field.key] = JsonArray(value.subList(0, keep))
            if (fits()) return true
        }
        return false
    }

    private fun longestString(element: JsonElement): Int = when (element) {
        is JsonPrimitive -> if (element.isString) element.content.length else 0
        is JsonArray -> element.maxOfOrNull { longestString(it) } ?: 0
        is JsonObject -> element.values.maxOfOrNull { longestString(it) } ?: 0
        JsonNull -> 0
    }

    private fun shortenLongest(element: JsonElement): JsonElement {
        val target = longestString(element)
        var done = false
        fun visit(e: JsonElement): JsonElement = when {
            done -> e
            e is JsonPrimitive && e.isString && e.content.length == target -> {
                done = true
                JsonPrimitive(clamp(e.content, e.content.length / 2))
            }
            e is JsonArray -> JsonArray(e.map { visit(it) })
            e is JsonObject -> JsonObject(e.mapValues { visit(it.value) })
            else -> e
        }
        return visit(element)
    }
}
