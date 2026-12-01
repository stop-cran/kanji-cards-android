package io.github.stopcran.kanji.core.content

import java.io.IOException

/**
 * Read-through view of verified media (#149): maps a key (a path or a content hash) to a file of a source map without
 * holding its bytes. Parsers verify each media file once and record only its source path and raw SHA-256 here, so a large
 * content set never becomes one in-memory byte map; Room insertion later reads one value at a time.
 *
 * Every read is re-checked against the verified hash. A file that has disappeared or changed since verification throws
 * [IOException] instead of yielding different bytes, so an import using a damaged staging directory fails as a whole.
 * Avoid [filterKeys]/[plus] on a view: they copy every value. Use [only] to narrow one without reading.
 */
class MediaView private constructor(
    private val source: Map<String, ByteArray>,
    private val refs: Map<String, Ref>,
) : AbstractMap<String, ByteArray>() {
    private class Ref(val path: String, val sha256: String)

    override val size: Int get() = refs.size
    override val keys: Set<String> get() = refs.keys
    override fun containsKey(key: String): Boolean = key in refs
    override fun get(key: String): ByteArray? = refs[key]?.let(::load)

    override val entries: Set<Map.Entry<String, ByteArray>>
        get() = object : AbstractSet<Map.Entry<String, ByteArray>>() {
            override val size: Int get() = refs.size
            override fun iterator(): Iterator<Map.Entry<String, ByteArray>> =
                refs.entries.asSequence().map { (key, ref) ->
                    object : Map.Entry<String, ByteArray> {
                        override val key = key
                        override val value: ByteArray get() = load(ref)
                    }
                }.iterator()
        }

    /** The same view restricted to [keep], without reading any file. */
    fun only(keep: Set<String>): MediaView = MediaView(source, refs.filterKeys { it in keep })

    private fun load(ref: Ref): ByteArray {
        val bytes = source[ref.path] ?: throw IOException("${ref.path} could not be read back after verification")
        if (ContentParser.rawSha256(bytes) != ref.sha256) throw IOException("${ref.path} changed after verification")
        return bytes
    }

    /** Collects verified media of one [source]; [put] after a file's checks have passed. */
    class Builder(private val source: Map<String, ByteArray>) {
        private val refs = LinkedHashMap<String, Ref>()

        val keys: Set<String> get() = refs.keys

        fun put(key: String, path: String, sha256: String) {
            refs[key] = Ref(path, sha256)
        }

        fun putAll(other: Builder) {
            check(other.source === source) { "Media views must share their source" }
            refs.putAll(other.refs)
        }

        operator fun contains(key: String) = key in refs

        fun build(): MediaView = MediaView(source, LinkedHashMap(refs))
    }
}
