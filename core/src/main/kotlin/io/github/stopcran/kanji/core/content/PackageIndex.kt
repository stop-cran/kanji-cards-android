package io.github.stopcran.kanji.core.content

import java.text.Normalizer
import java.util.Locale

/**
 * A well-formed package index of another format version. Clients fall back to the legacy archive for it (#69), unlike
 * every other index failure, which keeps the last accepted content.
 */
class UnsupportedIndexVersionException(message: String) : ContentException(message)

/**
 * Untrusted `index.json` of a content package set (format v1, content repository #68 `docs/content-packages.md`).
 *
 * [parse] validates structure and the v1 hard limits only. Nothing here is trusted until [bind] has checked it against
 * the repository, the commit the client resolved and the `manifest.json` fetched at that commit.
 */
class PackageIndex private constructor(
    val repository: String,
    val commit: String,
    val contentVersion: String,
    val manifestSha256: String,
    val manifestBytes: Long,
    val packages: List<Package>,
) {
    enum class Kind(val wire: String, val maxFileBytes: Long) {
        Core("core", 2 * MIB),
        Images("images", 150 * KIB),
        Audio("audio", 512 * KIB),
        ;

        /** `manifest.json` is its own class (limited like the trusted manifest), not an ordinary core file. */
        fun maxFileBytes(path: String): Long = if (path == ManifestInventory.MANIFEST) MAX_MANIFEST_BYTES else maxFileBytes
    }

    data class FileEntry(val path: String, val sha256: String, val bytes: Long)

    /** Mirrors one `packages[]` object of the #68 wire schema, field for field. */
    @Suppress("LongParameterList")
    class Package internal constructor(
        val id: String,
        val kind: Kind,
        val archive: String,
        val sha256: String,
        val compressedBytes: Long,
        val inflatedBytes: Long,
        val files: List<FileEntry>,
    )

    /** An index whose source and inventory have been bound to a trusted manifest; only this can be staged. */
    class Bound internal constructor(val index: PackageIndex, val manifest: ManifestInventory)

    /**
     * Binds this index to trusted inputs: [repository] (compared case-insensitively, as GitHub resolves it), the 40-hex
     * [commit] the client resolved, and [manifest] fetched at that commit. Requires the inventories to cover the
     * manifest exactly, each path in the kind its manifest section maps to.
     */
    fun bind(repository: String, commit: String, manifest: ManifestInventory): Bound {
        reject(!this.repository.equals(repository, ignoreCase = true) || this.commit != commit) {
            "index is for a different repository or commit"
        }
        reject(manifest.manifestBytes.size.toLong() != manifestBytes || manifest.manifestSha256 != manifestSha256) {
            "index was built from a different manifest.json"
        }
        reject(manifest.contentVersion != contentVersion) { "index contentVersion does not match manifest.json" }
        val listed = HashMap<String, Kind>()
        packages.forEach { p -> p.files.forEach { listed[it.path] = p.kind } }
        val required = manifest.requiredPaths
        if (listed.keys != required) {
            val missing = (required - listed.keys).sorted().take(SAMPLE)
            val extra = (listed.keys - required).sorted().take(SAMPLE)
            throw ContentException("packages do not cover manifest.json exactly: missing ${quoted(missing)}, extra ${quoted(extra)}")
        }
        listed.forEach { (path, kind) ->
            val expected = if (path == ManifestInventory.MANIFEST) Kind.Core else manifest.entries.getValue(path).kind
            reject(expected != null && expected != kind) { "$path: belongs in a ${expected?.wire} package, not ${kind.wire}" }
        }
        return Bound(this, manifest)
    }

    companion object {
        const val FORMAT = "learning-japanese-content-packages"
        const val INDEX_VERSION = 1L
        const val FILE_NAME = "index.json"
        private const val KIB = 1024L
        private const val MIB = 1024L * KIB
        const val MAX_INDEX_BYTES = 24 * MIB
        const val MAX_MANIFEST_BYTES = 16 * MIB
        const val MAX_PACKAGES = 64
        const val PACKAGE_MAX_ENTRIES = 8_000
        const val PACKAGE_MAX_INFLATED = 40 * MIB
        const val PACKAGE_MAX_COMPRESSED = 40 * MIB
        const val SET_MAX_ENTRIES = 100_000
        const val SET_MAX_INFLATED = 512 * MIB
        const val SET_MAX_COMPRESSED = 512 * MIB
        private const val MAX_PATH_BYTES = 255
        private const val SAMPLE = 5
        private const val ARCHIVE_HASH_PREFIX = 16

        private val hex64 = Regex("[0-9a-f]{64}")
        private val commitPattern = Regex("[0-9a-f]{40}")
        private val repositoryPattern = Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")
        private val packageId = Regex("(core|images|audio)-(\\d{2})")
        private val folderPattern = Regex("[a-z][a-z0-9-]*")
        private val indexKeys = setOf("format", "indexVersion", "generator", "source", "packages")
        private val sourceKeys = setOf("repository", "commit", "contentVersion", "manifestSha256", "manifestBytes")
        private val packageKeys = setOf("id", "kind", "archive", "sha256", "compressedBytes", "inflatedBytes", "entryCount", "files")
        private val fileKeys = setOf("path", "sha256", "bytes")

        /** Structural validation of untrusted bytes; throws [ContentException] on any violation of the v1 contract. */
        @Suppress("ThrowsCount")
        fun parse(bytes: ByteArray): PackageIndex {
            reject(bytes.size > MAX_INDEX_BYTES) { "index exceeds the size limit" }
            val root = StrictJson.parse(bytes, FILE_NAME) as? StrictJson.Obj ?: throw ContentException("not a content package index")
            reject((root.fields["format"] as? StrictJson.Str)?.value != FORMAT) { "not a content package index" }
            val version = root.fields["indexVersion"]
            if ((version as? StrictJson.Num)?.integer != INDEX_VERSION) {
                throw UnsupportedIndexVersionException("unsupported indexVersion ${describe(version)}")
            }
            keys(root, indexKeys, "index")
            val generator = root.fields.getValue("generator") as? StrictJson.Obj
            reject(generator?.fields?.get("name") !is StrictJson.Str || (generator.fields["version"] as? StrictJson.Num)?.integer == null) {
                "index generator: expected name and integer version"
            }
            val source = keys(root.fields.getValue("source"), sourceKeys, "index source")
            val repository = string(source, "repository", repositoryPattern, "index source: invalid repository")
            val commit = string(source, "commit", commitPattern, "index source: commit must be 40 lowercase hex digits")
            val manifestSha = string(source, "manifestSha256", hex64, "index source: invalid manifestSha256")
            val contentVersion = (source.fields.getValue("contentVersion") as? StrictJson.Str)?.value
                ?: throw ContentException("index source: invalid contentVersion")
            val manifestBytes = count(source.fields.getValue("manifestBytes"), MAX_MANIFEST_BYTES, "index source manifestBytes")
            val list = (root.fields.getValue("packages") as? StrictJson.Arr)?.items
            reject(list == null || list.size !in 1..MAX_PACKAGES) { "index packages: expected 1 to $MAX_PACKAGES packages" }
            val seen = Seen()
            val packages = checkNotNull(list).map { parsePackage(it, seen) }
            reject(
                seen.paths.size > SET_MAX_ENTRIES || packages.sumOf { it.inflatedBytes } > SET_MAX_INFLATED ||
                    packages.sumOf { it.compressedBytes } > SET_MAX_COMPRESSED,
            ) { "index exceeds set limits" }
            return PackageIndex(repository, commit, contentVersion, manifestSha, manifestBytes, packages)
        }

        private class Seen {
            val ids = HashSet<String>()
            val archives = HashSet<String>()
            val paths = HashMap<String, String>()
        }

        private fun parsePackage(value: StrictJson.Value, seen: Seen): Package {
            val p = keys(value, packageKeys, "package")
            val id = (p.fields.getValue("id") as? StrictJson.Str)?.value
            val match = id?.let { packageId.matchEntire(it) }
            val kindName = (p.fields.getValue("kind") as? StrictJson.Str)?.value
            reject(match == null || match.groupValues[1] != kindName || match.groupValues[2] == "00" || !seen.ids.add(id)) {
                "package ${id ?: describe(p.fields["id"])}: invalid or duplicate id/kind"
            }
            val kind = Kind.entries.first { it.wire == kindName }
            val sha = string(p, "sha256", hex64, "package $id: invalid sha256")
            val archive = (p.fields.getValue("archive") as? StrictJson.Str)?.value
            reject(archive != "$id-${sha.take(ARCHIVE_HASH_PREFIX)}.zip" || !seen.archives.add(archive)) {
                "package $id: archive name must be <id>-<sha256[:16]>.zip"
            }
            val compressed = count(p.fields.getValue("compressedBytes"), PACKAGE_MAX_COMPRESSED, "package $id compressedBytes")
            val inflated = count(p.fields.getValue("inflatedBytes"), PACKAGE_MAX_INFLATED, "package $id inflatedBytes")
            val items = (p.fields.getValue("files") as? StrictJson.Arr)?.items
            reject(items == null || items.size !in 1..PACKAGE_MAX_ENTRIES) { "package $id: expected 1 to $PACKAGE_MAX_ENTRIES files" }
            val entryCount = count(p.fields.getValue("entryCount"), PACKAGE_MAX_ENTRIES.toLong(), "entryCount")
            reject(entryCount != checkNotNull(items).size.toLong()) { "package $id: entryCount does not match files" }
            val files = items.map { item ->
                val f = keys(item, fileKeys, "package $id file")
                val path = checkPath((f.fields.getValue("path") as? StrictJson.Str)?.value)
                seen.paths.put(collisionKey(path), path)?.let { throw ContentException("$path: listed more than once (also $it)") }
                val fileSha = string(f, "sha256", hex64, "$path: invalid sha256")
                FileEntry(path, fileSha, count(f.fields.getValue("bytes"), kind.maxFileBytes(path), "$path bytes"))
            }
            reject(files.sumOf { it.bytes } != inflated) { "package $id: inflatedBytes does not match its files" }
            return Package(checkNotNull(id), kind, checkNotNull(archive), sha, compressed, inflated, files)
        }

        /** `manifest.json` or exactly `folder/name`, safe on every target filesystem (contract "Paths"). */
        fun checkPath(path: String?): String {
            reject(path.isNullOrEmpty()) { "invalid path ${describePath(path)}" }
            if (path == ManifestInventory.MANIFEST) return path
            val parts = checkNotNull(path).split('/')
            reject(parts.size != 2 || !folderPattern.matches(parts[0])) { "'$path': expected manifest.json or folder/name" }
            val name = parts[1]
            reject(
                name == "" || name == "." || name == ".." || name != stripWhitespace(name) || name.endsWith('.') ||
                    name.any { it < ' ' || it == '\u007F' || it in "\\:*?\"<>|" },
            ) { "'$path': unsafe file name" }
            reject(Normalizer.normalize(path, Normalizer.Form.NFC) != path) { "'$path': path is not NFC-normalized" }
            reject(path.toByteArray(Charsets.UTF_8).size > MAX_PATH_BYTES) { "'$path': path exceeds $MAX_PATH_BYTES UTF-8 bytes" }
            return path
        }

        /** NFC plus full case folding (upper-then-lower folds expansions such as ß to ss, like Python's casefold). */
        fun collisionKey(path: String): String =
            Normalizer.normalize(path, Normalizer.Form.NFC).uppercase(Locale.ROOT).lowercase(Locale.ROOT)

        // Python's str.strip() also strips NEL, which Kotlin's whitespace test does not include.
        private fun stripWhitespace(s: String) = s.trim { it.isWhitespace() || it == '\u0085' || it in '\u001C'..'\u001F' }

        private fun describePath(path: String?) = if (path == null) "null" else "'$path'"

        /** Same list form as the reference consumer's messages: `['a', 'b']`. */
        private fun quoted(paths: List<String>) = paths.joinToString(", ", "[", "]") { "'$it'" }

        private fun describe(value: StrictJson.Value?): String = when (value) {
            null -> "missing"
            is StrictJson.Num -> value.text
            is StrictJson.Str -> "'${value.value}'"
            else -> value::class.simpleName.orEmpty()
        }

        private fun keys(value: StrictJson.Value, expected: Set<String>, what: String): StrictJson.Obj {
            val obj = value as? StrictJson.Obj
            reject(obj == null || obj.fields.keys != expected) { "$what: expected exactly the fields ${expected.sorted().joinToString()}" }
            return checkNotNull(obj)
        }

        private fun string(obj: StrictJson.Obj, key: String, pattern: Regex, message: String): String {
            val s = (obj.fields.getValue(key) as? StrictJson.Str)?.value
            reject(s == null || !pattern.matches(s)) { message }
            return checkNotNull(s)
        }

        private fun count(value: StrictJson.Value, limit: Long, what: String): Long {
            val n = (value as? StrictJson.Num)?.integer
            reject(n == null || n !in 0..limit) { "$what: expected an integer from 0 to $limit" }
            return checkNotNull(n)
        }

        private inline fun reject(condition: Boolean, message: () -> String) {
            if (condition) throw ContentException(message())
        }
    }
}
