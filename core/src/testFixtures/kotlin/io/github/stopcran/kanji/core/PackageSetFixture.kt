package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.ManifestInventory
import io.github.stopcran.kanji.core.content.PackageIndex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A content package set in the v1 format of the content repository's `docs/content-packages.md` (#68), written for
 * tests: STORED entries whose local headers carry sizes (as the reference builder's archives do), an index with the
 * contract's exact fields and `<id>-<sha256[:16]>.zip` archive names. File bodies are produced on demand so large sets
 * never need to be held in memory.
 */
class PackageSetFixture private constructor(
    val directory: File,
    val manifest: ByteArray,
    val indexBytes: ByteArray,
    /** Archive file name to file. */
    val archives: Map<String, File>,
) {
    val inventory: ManifestInventory get() = ManifestInventory.of(manifest)
    val index: PackageIndex get() = PackageIndex.parse(indexBytes)

    fun bound(repository: String = REPOSITORY, commit: String = COMMIT): PackageIndex.Bound =
        index.bind(repository, commit, inventory)

    fun archive(p: PackageIndex.Package): File = archives.getValue(p.archive)

    class Body(val path: String, val bytes: () -> ByteArray)

    companion object {
        const val REPOSITORY = "owner/content"
        const val COMMIT = "0123456789abcdef0123456789abcdef01234567"
        private const val FIXED_TIME = 1_262_304_000_000L

        /** One package per kind (core, images, audio), taking each path's kind from [files]' own `manifest.json`. */
        fun write(directory: File, files: Map<String, ByteArray>, repository: String = REPOSITORY, commit: String = COMMIT): PackageSetFixture {
            val manifest = files.getValue(ManifestInventory.MANIFEST)
            val inventory = ManifestInventory.of(manifest)
            val byKind = files.keys.filter { it != ManifestInventory.MANIFEST }
                .groupBy { inventory.entries[it]?.kind ?: PackageIndex.Kind.Core }
            val packages = PackageIndex.Kind.entries.mapNotNull { kind ->
                val paths = byKind[kind].orEmpty()
                if (kind != PackageIndex.Kind.Core && paths.isEmpty()) null
                else "${kind.wire}-01" to paths.map { path -> Body(path) { files.getValue(path) } }
            }
            return write(directory, manifest, packages, repository, commit)
        }

        /** [packages]: package id (`core-01`) to its files; `manifest.json` is added to the first core package. */
        fun write(
            directory: File,
            manifest: ByteArray,
            packages: List<Pair<String, List<Body>>>,
            repository: String = REPOSITORY,
            commit: String = COMMIT,
        ): PackageSetFixture {
            directory.mkdirs()
            val contentVersion = ManifestInventory.of(manifest).contentVersion
            val firstCore = packages.first { it.first.startsWith("core-") }.first
            val archives = LinkedHashMap<String, File>()
            val entries = packages.map { (id, bodies) ->
                val all = if (id == firstCore) listOf(Body(ManifestInventory.MANIFEST) { manifest }) + bodies else bodies
                val (file, listed) = writeArchive(directory, id, all)
                val sha = sha256(file.readBytes())
                val name = "$id-${sha.take(16)}.zip"
                val target = File(directory, name)
                check(file.renameTo(target)) { "cannot rename $file" }
                archives[name] = target
                JsonObject(
                    linkedMapOf(
                        "id" to JsonPrimitive(id),
                        "kind" to JsonPrimitive(id.substringBefore('-')),
                        "archive" to JsonPrimitive(name),
                        "sha256" to JsonPrimitive(sha),
                        "compressedBytes" to JsonPrimitive(target.length()),
                        "inflatedBytes" to JsonPrimitive(listed.sumOf { it.second }),
                        "entryCount" to JsonPrimitive(listed.size),
                        "files" to JsonArray(
                            listed.map { (path, size, hash) ->
                                JsonObject(linkedMapOf("path" to JsonPrimitive(path), "sha256" to JsonPrimitive(hash), "bytes" to JsonPrimitive(size)))
                            },
                        ),
                    ),
                )
            }
            val index = JsonObject(
                linkedMapOf(
                    "format" to JsonPrimitive(PackageIndex.FORMAT),
                    "indexVersion" to JsonPrimitive(PackageIndex.INDEX_VERSION),
                    "generator" to JsonObject(linkedMapOf("name" to JsonPrimitive("kanji-cards-android-test"), "version" to JsonPrimitive(1))),
                    "source" to JsonObject(
                        linkedMapOf(
                            "repository" to JsonPrimitive(repository),
                            "commit" to JsonPrimitive(commit),
                            "contentVersion" to JsonPrimitive(contentVersion),
                            "manifestSha256" to JsonPrimitive(ContentParser.rawSha256(manifest)),
                            "manifestBytes" to JsonPrimitive(manifest.size),
                        ),
                    ),
                    "packages" to JsonArray(entries),
                ),
            ).toString().toByteArray()
            File(directory, PackageIndex.FILE_NAME).writeBytes(index)
            return PackageSetFixture(directory, manifest, index, archives)
        }

        private fun writeArchive(directory: File, id: String, bodies: List<Body>): Pair<File, List<Triple<String, Long, String>>> {
            val file = File(directory, "$id.partial")
            val listed = ArrayList<Triple<String, Long, String>>()
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                bodies.forEach { body ->
                    val bytes = body.bytes()
                    val crc = CRC32().apply { update(bytes) }
                    zip.putNextEntry(
                        ZipEntry(body.path).apply {
                            method = ZipEntry.STORED
                            size = bytes.size.toLong()
                            compressedSize = bytes.size.toLong()
                            this.crc = crc.value
                            // Fixed timestamps keep an unchanged package byte-identical across sets (blob reuse).
                            time = FIXED_TIME
                        },
                    )
                    zip.write(bytes)
                    zip.closeEntry()
                    listed += Triple(body.path, bytes.size.toLong(), sha256(bytes))
                }
            }
            return file to listed
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
