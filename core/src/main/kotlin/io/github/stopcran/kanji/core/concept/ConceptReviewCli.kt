package io.github.stopcran.kanji.core.concept

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.DomainFingerprint
import io.github.stopcran.kanji.core.content.ParsedContent
import io.github.stopcran.kanji.core.content.SafeZip
import io.github.stopcran.kanji.core.content.StrictJson
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Run with `-PcoreOnly :core:conceptReview -Pargs="<command> <options>"` (docs/CONCEPT-MAPS.md "Review tooling").
 * Content is read from a Git commit with `git archive`, as the published archive, and parsed by [ContentParser].
 * Outputs are new files in `--out`; existing files, including inputs, are never overwritten. Nothing is registered.
 */
object ConceptReviewCli {
    private val json = Json { prettyPrint = true; encodeDefaults = true }
    private const val GIT_TIMEOUT_MINUTES = 5L

    /** Per-file limits stay production's; only whole-archive totals are raised for an offline review of a large corpus. */
    val ARCHIVE_LIMITS = SafeZip.Limits(maxEntries = 200_000, maxTotalBytes = 2L shl 30, maxInflatedBytes = 4L shl 30)

    private const val USAGE = """Usage: <inventory|listing|author|validate> --git-dir <repo> --source <owner/repo>
  --branch <name> --commit <sha> --domain <g|c> --out <dir>
  [--proposal <file>] (author)  [--registry <registry.json>] (author)  [--artifact <file>] (validate)
  [--previous <listing.json>] (listing)"""

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            run(args.toList())
        } catch (e: ReviewException) {
            System.err.println(e.problems.joinToString("\n", prefix = "Rejected:\n"))
            exitProcess(2)
        } catch (e: IllegalArgumentException) {
            System.err.println(e.message)
            exitProcess(1)
        }
    }

    /** Returns the written files; throws [ReviewException] when the input is rejected. */
    fun run(args: List<String>): List<Path> {
        require(args.isNotEmpty()) { USAGE }
        val command = args.first()
        val options = options(args.drop(1))
        val domain = options.required("domain")
        ConceptReview.stack(domain)
        val out = Path.of(options.required("out")).toAbsolutePath().normalize()
        val inputs = listOf("proposal", "artifact", "registry", "previous").mapNotNull { options[it] }
            .map { Path.of(it).toAbsolutePath().normalize() }
        val content = load(File(options.required("git-dir")), options.required("source"), options.required("branch"),
            options.required("commit"))
        val writer = Writer(out, inputs)
        when (command) {
            "inventory" -> inventory(content, domain, writer)
            "listing" -> listing(content, domain, options["previous"], writer)
            "author" -> author(content, domain, options.required("proposal"), options["registry"], writer)
            "validate" -> validate(content, domain, options.required("artifact"), writer)
            else -> throw IllegalArgumentException(USAGE)
        }
        return writer.written
    }

    data class Content(val parsed: ParsedContent, val provenance: Provenance, val files: Set<String>)

    private fun inventory(content: Content, domain: String, writer: Writer) {
        val inventory = ConceptReview.inventory(content.parsed, domain)
        writer.write("inventory-$domain.json", InventoryReport.serializer(), InventoryReport(
            ConceptReview.TOOL_VERSION, domain, inventory.stack, content.provenance, ConceptReview.modeOrder(domain),
            inventory.items.size, inventory.ambiguousKeys().size, inventory.incomplete(), inventory.items,
        ))
    }

    private fun listing(content: Content, domain: String, previous: String?, writer: Writer) {
        val listing = ConceptReview.listing(content.parsed, domain, content.provenance)
        writer.write("listing-$domain.json", Listing.serializer(), listing)
        if (previous != null) {
            val old = Json.decodeFromString(Listing.serializer(), Files.readString(Path.of(previous)))
            writer.write("changes-$domain.json", Changes.serializer(), ConceptReview.changes(listing, old))
        }
    }

    private fun author(content: Content, domain: String, proposalPath: String, registryPath: String?, writer: Writer) {
        val proposal = strict(Path.of(proposalPath), ReviewProposal.serializer())
        if (proposal.source != content.provenance.source) {
            throw ReviewException(listOf("proposal source ${proposal.source} is not ${content.provenance.source}"))
        }
        val registry = registryPath?.let { strict(Path.of(it), RegistryFile.serializer()) } ?: ConceptRegistry.bundled.file
        val inventory = ConceptReview.inventory(content.parsed, domain)
        val mv = ConceptReview.nextMv(registry)
        val authored = ConceptReview.author(proposal, inventory, mv, content.files)
        val listing = ConceptReview.listing(content.parsed, domain, content.provenance)
        val artifactFile = writer.write("artifact-$domain-$mv.json", ConceptArtifact.serializer(), authored.artifact)
        writer.write("listing-$domain.json", Listing.serializer(), listing)
        writer.text("review-$domain-$mv.md", ConceptReviewReport.markdown(authored, inventory, listing,
            ConceptRegistry.sha256(Files.readAllBytes(artifactFile))))
    }

    private fun validate(content: Content, domain: String, artifactPath: String, writer: Writer) {
        val artifact = strict(Path.of(artifactPath), ConceptArtifact.serializer())
        val inventory = ConceptReview.inventory(content.parsed, domain)
        val problems = artifact.problems() + ConceptReview.validate(artifact, inventory) +
            listOfNotNull("artifact source ${artifact.source} is not ${content.provenance.source}"
                .takeIf { artifact.source != content.provenance.source })
        val listing = ConceptReview.listing(content.parsed, domain, content.provenance)
        writer.write("validation-$domain-${artifact.mv}.json", Validation.serializer(), Validation(
            ConceptReview.TOOL_VERSION, artifact.mv, ConceptRegistry.sha256(Files.readAllBytes(Path.of(artifactPath))),
            content.provenance, listing.fp, problems, ConceptReview.unmapped(artifact, inventory),
            artifact.ambiguous.map { "${it.item}/${it.mode}" },
        ))
        if (problems.isNotEmpty()) throw ReviewException(problems)
    }

    /** Duplicate keys at any depth and unknown keys are rejected; nothing in a proposal is defaulted from content. */
    private fun <T> strict(path: Path, serializer: KSerializer<T>): T {
        val bytes = Files.readAllBytes(path)
        StrictJson.parse(bytes, path.fileName.toString())
        return Json.decodeFromString(serializer, bytes.toString(Charsets.UTF_8))
    }

    /**
     * The commit must be the published branch head or one of its ancestors (a historical head); `fp` binds the branch
     * name, so a commit that was never on the branch cannot be listed under it. The branch is read from the
     * remote-tracking ref, or from the heads of a bare clone; `remote.origin.url` must name [source].
     */
    fun load(gitDir: File, source: String, branch: String, commit: String): Content {
        if (!ConceptIds.SOURCE.matches(source)) reject("source must be lower-case owner/repo: $source")
        val remote = git(gitDir, "config", "--get", "remote.origin.url", check = false).takeIf { it.exit == 0 }?.text()?.trim()
            ?.replace(Regex("^([a-zA-Z][a-zA-Z0-9+.-]*://)[^/@]*@"), "$1")
        if (remote == null || repository(remote) != source) reject("remote.origin.url $remote is not $source")
        val sha = git(gitDir, "rev-parse", "--verify", "--end-of-options", "$commit^{commit}").text().trim()
        val bare = git(gitDir, "rev-parse", "--is-bare-repository").text().trim() == "true"
        val ref = listOfNotNull("refs/remotes/origin/$branch", "refs/heads/$branch".takeIf { bare }).firstOrNull {
            git(gitDir, "show-ref", "--verify", "--quiet", it, check = false).exit == 0
        } ?: reject("branch $branch has no remote-tracking ref in $gitDir")
        val head = git(gitDir, "rev-parse", "--verify", "$ref^{commit}").text().trim()
        if (head != sha && git(gitDir, "merge-base", "--is-ancestor", sha, head, check = false).exit != 0) {
            reject("commit $sha is not on $ref ($head)")
        }
        val archive = git(gitDir, "-c", "core.autocrlf=false", "archive", "--format=zip", "--prefix=repository/", sha).bytes
        val files = SafeZip.read(ByteArrayInputStream(archive), ARCHIVE_LIMITS)
        return Content(
            ContentParser.parse(files),
            Provenance(source, branch, sha, ref, head, head == sha, remote, ConceptRegistry.sha256(archive)),
            files.keys,
        )
    }

    /** Lower-case `owner/repo` of a GitHub-style remote URL (`https://host/owner/repo(.git)` or `git@host:owner/repo.git`). */
    internal fun repository(url: String): String? =
        Regex("""[/:]([^/:]+)/([^/]+?)(?:\.git)?/?$""").find(url)?.let { "${it.groupValues[1]}/${it.groupValues[2]}".lowercase() }

    private fun reject(problem: String): Nothing = throw ReviewException(listOf(problem))

    private class Result(val exit: Int, val bytes: ByteArray) {
        fun text() = bytes.toString(Charsets.UTF_8)
    }

    private fun git(gitDir: File, vararg args: String, check: Boolean = true): Result {
        val process = ProcessBuilder(listOf("git", "--git-dir=${gitDir.absolutePath}") + args)
            .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        process.outputStream.close()
        val bytes = process.inputStream.use { it.readBytes() }
        if (!process.waitFor(GIT_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            throw ReviewException(listOf("git ${args.first()} timed out"))
        }
        val exit = process.exitValue()
        if (check && exit != 0) throw ReviewException(listOf("git ${args.joinToString(" ")} failed ($exit)"))
        return Result(exit, bytes)
    }

    private fun options(args: List<String>): Map<String, String> {
        require(args.size % 2 == 0 && args.chunked(2).all { it[0].startsWith("--") }) { USAGE }
        val pairs = args.chunked(2).map { it[0].removePrefix("--") to it[1] }
        val known = setOf("git-dir", "source", "branch", "commit", "domain", "out", "proposal", "registry", "artifact", "previous")
        require(pairs.all { it.first in known } && pairs.map { it.first }.distinct().size == pairs.size) { USAGE }
        return pairs.toMap()
    }

    private fun Map<String, String>.required(name: String) = this[name] ?: throw IllegalArgumentException("Missing --$name\n$USAGE")

    /** Writes new LF-terminated UTF-8 files only; refuses to replace any existing file or an input. */
    private class Writer(private val dir: Path, private val inputs: List<Path>) {
        val written = mutableListOf<Path>()

        fun <T> write(name: String, serializer: KSerializer<T>, value: T): Path = text(name, json.encodeToString(serializer, value) + "\n")

        fun text(name: String, text: String): Path {
            val path = dir.resolve(name)
            if (path in inputs || Files.exists(path)) throw ReviewException(listOf("refusing to overwrite $path"))
            Files.createDirectories(dir)
            Files.write(path, text.replace("\r\n", "\n").toByteArray(Charsets.UTF_8), java.nio.file.StandardOpenOption.CREATE_NEW)
            written.add(path)
            return path
        }
    }
}

@Serializable
data class InventoryReport(
    val tool: String,
    val domain: String,
    val stack: String,
    val provenance: Provenance,
    val modeOrder: List<String>,
    val itemCount: Int,
    val ambiguousKeyCount: Int,
    val incomplete: List<String>,
    val items: List<InventoryItem>,
)

@Serializable
data class Validation(
    val tool: String,
    val mv: String,
    val artifactSha256: String,
    val provenance: Provenance,
    val fp: String?,
    val problems: List<String>,
    val unmapped: List<String>,
    val ambiguous: List<String>,
)

/** Human review sheet for one authored artifact; it records what a reviewer must approve, it approves nothing. */
object ConceptReviewReport {
    fun markdown(authored: Authored, inventory: Inventory, listing: Listing, artifactSha256: String): String = buildString {
        val a = authored.artifact
        val byItem = inventory.items.associateBy { it.item }
        val p = listing.provenance
        appendLine("# Concept mapping review: ${a.source} ${a.domain} mv ${a.mv}")
        appendLine()
        appendLine("UNAPPROVED CANDIDATE. Nothing here is registered; approval needs a human semantic review (docs/C2-POLICIES.md §2.2).")
        appendLine()
        appendLine("- Artifact SHA-256: `$artifactSha256`")
        appendLine("- Content: branch `${p.branch}`, commit `${p.commit}` (branch head `${p.branchHead}`, is head: ${p.commitIsBranchHead})")
        appendLine("- Effective-content fp (${listing.fv}, epochs ${listing.epochs}): `${listing.fp ?: "null: domain dropped content"}`")
        appendLine("- Items: ${inventory.items.size}; mapped ${a.concepts.sumOf { it.items.size }}; explicitly unmapped " +
            "${authored.unmapped.size}; ambiguous ${inventory.items.count { it.ambiguous }} (${a.ambiguous.size} keys)")
        appendLine()
        appendLine("## Concepts")
        val keyOf = authored.concepts.associate { it.id to it.key }
        val cxKey = authored.contexts.associate { it.id to it.key }
        val cxLabel = a.contexts.associate { it.cx to it.label }
        a.concepts.forEach { c ->
            appendLine()
            appendLine("### cid `${c.cid}` (proposal key `${keyOf[c.cid]}`): ${c.name}")
            if (c.paths.isNotEmpty()) appendLine("Paths: ${c.paths.joinToString { "`$it`" }}")
            appendLine()
            appendLine("| Item | Modes | cx | Context | Rows |")
            appendLine("|---|---|---|---|---|")
            c.items.forEach { i ->
                val rows = byItem.getValue(i.item).origins.joinToString { "${it.row} (${it.kind})" }
                appendLine("| `${i.item}` | ${i.modes.joinToString(" ")} | `${i.cx}` (`${cxKey[i.cx]}`) | ${cell(cxLabel[i.cx].orEmpty())} | ${cell(rows)} |")
            }
        }
        appendLine()
        appendLine("## Explicitly unmapped (${authored.unmapped.size})")
        authored.unmapped.forEach { appendLine("- `$it` (${byItem.getValue(it).modes.joinToString(" ")})") }
        appendLine()
        appendLine("## Ambiguous (computed from content, never mapped)")
        inventory.items.filter { it.ambiguous }.forEach { i ->
            appendLine("- `${i.item}` (${i.modes.joinToString(" ")}): ${i.origins.joinToString { "${it.row} (${it.kind})" }}")
        }
        appendLine()
        appendLine("## Rows (${listing.rows.size}) and dependencies (${listing.dependencies.size})")
        appendLine("Full row JSON is in the listing; review it against the mapping before approving this fp.")
        appendLine()
        listing.rows.forEach { appendLine("- row `${it.id}` position ${it.position}, JSON SHA-256 `${it.jsonSha256}`, ${it.keys.size} keys") }
        listing.dependencies.forEach { appendLine("- dependency ${it.kind} `${it.id}` resolved=${it.resolved}") }
        if (listing.domainProblems.isNotEmpty()) {
            appendLine()
            appendLine("## Domain problems")
            listing.domainProblems.forEach { appendLine("- ${cell(it)}") }
        }
    }

    private fun cell(text: String) = text.replace("|", "&#124;").replace("\n", " ")
}
