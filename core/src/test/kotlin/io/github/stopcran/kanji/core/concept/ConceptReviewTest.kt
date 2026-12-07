package io.github.stopcran.kanji.core.concept

import io.github.stopcran.kanji.core.content.ContentParser
import io.github.stopcran.kanji.core.content.CounterCard
import io.github.stopcran.kanji.core.content.CounterFile
import io.github.stopcran.kanji.core.content.CounterReverse
import io.github.stopcran.kanji.core.content.DomainEvidence
import io.github.stopcran.kanji.core.content.DomainFingerprint
import io.github.stopcran.kanji.core.content.Manifest
import io.github.stopcran.kanji.core.content.ParsedContent
import io.github.stopcran.kanji.core.grammarFixture
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ConceptReviewTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val pen = CounterCard(
        id = "hon-pen-1", text = "ペンが三{}あります。", en = "Three pens.", noun = "ペン", phrase = "三本", reading = "さんぼん",
        good = listOf("本", "三本"), kana = listOf("さんぼん"), distractors = listOf("匹", "冊", "回"),
    )
    private val hon = CounterFile(1, "hon", "本", "ほん", "long things", cards = listOf(pen, pen.copy(id = "hon-bag-1")),
        reverse = listOf(CounterReverse("hon-noun-1", "hon-pen-1", listOf("hon-pen-1", "hon-bag-1"))))
    private val hiki = CounterFile(1, "hiki", "匹", "ひき", "animals", cards = listOf(pen.copy(id = "hiki-cat-1", phrase = "二匹")))
    private val counters = parsed(counters = listOf(hon, hiki))
    private val inventory = ConceptReview.inventory(counters, DomainFingerprint.COUNTERS)
    private val cardModes = listOf("CounterChoose", "CounterType", "CounterReading")

    @Test
    fun inventoryUsesCounterIndexModesInCanonicalOrder() {
        assertEquals(listOf("hiki-cat-1", "hon-bag-1", "hon-noun-1", "hon-pen-1"), inventory.items.map { it.item })
        assertEquals(cardModes, inventory.items.first { it.item == "hon-pen-1" }.modes)
        assertEquals(listOf("CounterNoun"), inventory.items.first { it.item == "hon-noun-1" }.modes)
        val grammar = ConceptReview.inventory(parsed(grammar = listOf(grammarFixture("beta", 1), grammarFixture("alpha", 1))), "g")
        assertEquals(listOf("alpha-a-0", "alpha-b-0", "beta-a-0", "beta-b-0"), grammar.items.map { it.item })
        assertTrue(grammar.items.all { it.modes == listOf("Grammar") && !it.ambiguous })
    }

    @Test
    fun authoringUsesOnlyExplicitAssociationsWithDeclarationOrderCounters() {
        val authored = ConceptReview.author(proposal(), inventory, "0", setOf("counters/hon.json"))
        val artifact = authored.artifact
        assertEquals(listOf("0" to "Long", "1" to "Animals"), artifact.concepts.map { it.cid to it.name })
        assertEquals(listOf("hon-bag-1", "hon-pen-1"), artifact.concepts[0].items.map { it.item })
        assertEquals(cardModes, artifact.concepts[0].items[0].modes)
        assertEquals(listOf("0", "1"), artifact.contexts.map { it.cx })
        assertEquals(listOf("hon-noun-1"), authored.unmapped)
        assertEquals(listOf("hon-noun-1"), ConceptReview.unmapped(artifact, inventory))
        assertTrue(ConceptReview.validate(artifact, inventory).isEmpty())
        val again = ConceptReview.author(proposal(), inventory, "0", setOf("counters/hon.json")).artifact
        assertEquals(encode(artifact), encode(again))
        assertEquals(KeyResolution.Unmapped, ConceptIndex(artifact).resolve(SrsKey("counters", "hon-noun-1", "CounterNoun")))
    }

    @Test
    fun nothingIsInferredAndProposalErrorsAreRejected() {
        val p = proposal()
        rejects("neither mapped nor explicitly unmapped", p.copy(unmapped = emptyList()))
        rejects("absent or ambiguous", p.copy(unmapped = p.unmapped + "nope"))
        rejects("is not in the content", p.copy(items = p.items + ProposedItem("nope", "long", "pens")))
        rejects("differ from content", p.copy(items = p.items.map { it.copy(modes = listOf("CounterChoose")) }))
        rejects("named more than once", p.copy(unmapped = p.unmapped + "hon-pen-1"))
        rejects("undeclared concept", p.copy(items = p.items.map { it.copy(concept = "other") }))
        rejects("has no items", p.copy(contexts = p.contexts + ProposedContext("spare", "Spare")))
        rejects("duplicate concept key", p.copy(concepts = p.concepts + p.concepts.first()))
        rejects("is not in the content", p.copy(concepts = p.concepts.map { it.copy(paths = listOf("counters/zzz.json")) }))
        rejects("proposal domain", p.copy(domain = "g"))
        rejects("needs a key and a name", p.copy(concepts = p.concepts.map { it.copy(name = " ") }))
    }

    @Test
    fun ambiguousItemsAreComputedAndCannotBeMappedOrUnmapped() {
        val clash = parsed(counters = listOf(hon, hiki.copy(cards = hiki.cards + pen)))
        val inv = ConceptReview.inventory(clash, "c")
        val item = inv.items.single { it.ambiguous }
        assertEquals("hon-pen-1", item.item)
        assertEquals(listOf(Origin("hiki", "card"), Origin("hon", "card")), item.origins)
        val p = proposal()
        rejects("is ambiguous", p, inv)
        val withoutPen = p.copy(items = p.items.filter { it.item != "hon-pen-1" })
        rejects("absent or ambiguous", withoutPen.copy(unmapped = withoutPen.unmapped + "hon-pen-1"), inv)
        val artifact = ConceptReview.author(withoutPen, inv, "0", setOf("counters/hon.json")).artifact
        assertEquals(cardModes.map { SrsKey("counters", "hon-pen-1", it) }, artifact.ambiguous)
        assertEquals(KeyResolution.Ambiguous, ConceptIndex(artifact).resolve(SrsKey("counters", "hon-pen-1", "CounterType")))
    }

    @Test
    fun validationRejectsModeAndAmbiguityDrift() {
        val artifact = ConceptReview.author(proposal(), inventory, "0", setOf("counters/hon.json")).artifact
        val drift = artifact.copy(concepts = artifact.concepts.map { c -> c.copy(items = c.items.map { it.copy(modes = it.modes.take(1)) }) })
        assertTrue(ConceptReview.validate(drift, inventory).any { "differ from content" in it })
        val changed = ConceptReview.inventory(parsed(counters = listOf(hon, hiki.copy(cards = hiki.cards + pen))), "c")
        val problems = ConceptReview.validate(artifact, changed)
        assertTrue(problems.any { "ambiguous and cannot be mapped" in it })
        assertTrue(problems.any { "ambiguous keys" in it })
        assertTrue(ConceptReview.validate(artifact, ConceptReview.inventory(parsed(counters = listOf(hon)), "c"))
            .any { "hiki-cat-1 is not in the content" in it })
    }

    @Test
    fun mvAndIdsAreOpaqueCountersWithExhaustion() {
        assertEquals("0", ConceptReview.nextMv(RegistryFile()))
        val registered = RegistryFile(listOf("9", "a").map { RegisteredArtifact(it, "o/r", "c", "x", "0".repeat(64)) })
        assertEquals("b", ConceptReview.nextMv(registered))
        assertEquals("zzzzzz", ConceptReview.id(2_176_782_335L))
        assertThrows(ReviewException::class.java) { ConceptReview.id(2_176_782_336L) }
    }

    @Test
    fun listingFingerprintIsProductionF1AndFailsClosed() {
        val files = contentFiles(counterJson("count", "count-1"), counterJson("other", "other-1"))
        val parsed = ContentParser.parse(files)
        val listing = ConceptReview.listing(parsed, "c", Provenance("o/r", "main"))
        val rows = parsed.counters.mapIndexed { i, c -> DomainFingerprint.jsonRow("o/r", c.id, Json.encodeToString(CounterFile.serializer(), c), i) }
        assertEquals(DomainFingerprint.forDomain("c", "o/r", "main", parsed.counterEvidence, rows), listing.fp)
        assertNotNull(listing.fp)
        assertEquals(listOf("count", "other"), listing.rows.map { it.id })
        assertEquals(listOf("count-1/CounterChoose", "count-1/CounterType", "count-1/CounterReading"), listing.rows[0].keys)
        assertTrue(listing.fp != ConceptReview.listing(parsed, "c", Provenance("o/r", "ru-pilot-a")).fp)

        val clash = ContentParser.parse(contentFiles(counterJson("count", "count-1"), counterJson("other", "count-1")))
        val dropped = ConceptReview.listing(clash, "c", Provenance("o/r", "main"))
        assertNull(dropped.fp)
        assertTrue(dropped.dropped && dropped.domainProblems.isNotEmpty())

        val edited = ContentParser.parse(contentFiles(counterJson("count", "count-1", "Edited"), counterJson("other", "other-1")))
        val changes = ConceptReview.changes(ConceptReview.listing(edited, "c", Provenance("o/r", "main")), listing)
        assertEquals(listOf("count"), changes.changedRows)
        assertEquals(listOf("count-1/CounterChoose", "count-1/CounterReading", "count-1/CounterType"), changes.keys)
        assertTrue(ConceptReview.changes(listing, null).firstApproval)
    }

    @Test
    fun cliIsDeterministicBindsBranchAncestryAndNeverOverwrites() {
        val repo = temp.newFolder("content")
        val files = contentFiles(counterJson("count", "count-1"))
        files.forEach { (path, bytes) -> File(repo, path).apply { parentFile.mkdirs() }.writeBytes(bytes) }
        git(repo, "init", "-q", "-b", "main")
        git(repo, "add", ".")
        git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "c")
        val first = git(repo, "rev-parse", "HEAD")
        File(repo, "README.md").writeText("x")
        git(repo, "add", ".")
        git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "d")
        git(repo, "checkout", "-q", "-b", "side", first)
        File(repo, "SIDE.md").writeText("y")
        git(repo, "add", ".")
        git(repo, "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false", "commit", "-q", "-m", "e")
        val side = git(repo, "rev-parse", "HEAD")
        val gitDir = File(repo, ".git").path
        git(repo, "config", "remote.origin.url", "https://token@github.com/O/r.git")
        git(repo, "update-ref", "refs/remotes/origin/main", "main")

        fun run(out: File, commit: String, vararg extra: String) = ConceptReviewCli.run(listOf("listing", "--git-dir", gitDir,
            "--source", "o/r", "--branch", "main", "--commit", commit, "--domain", "c", "--out", out.path) + extra)
        val a = run(File(temp.root, "a"), first).single()
        val b = run(File(temp.root, "b"), first).single()
        assertArrayEquals(Files.readAllBytes(a), Files.readAllBytes(b))
        val listing = Json.decodeFromString(Listing.serializer(), Files.readString(a))
        assertEquals(false, listing.provenance.commitIsBranchHead)
        assertEquals("https://github.com/O/r.git", listing.provenance.remote)
        assertNotNull(listing.fp)
        assertThrows(ReviewException::class.java) { run(File(temp.root, "a"), first) }
        assertThrows(ReviewException::class.java) { run(File(temp.root, "c"), side) }
        // A local-only branch of a non-bare clone is not published; neither is another repository's remote.
        assertThrows(ReviewException::class.java) {
            ConceptReviewCli.load(File(gitDir), "o/r", "side", side)
        }
        git(repo, "config", "remote.origin.url", "git@github.com:o/other.git")
        assertThrows(ReviewException::class.java) { run(File(temp.root, "d"), first) }
    }

    @Test
    fun droppedParserEvidenceMakesTheKeySetIncomplete() {
        val clash = ContentParser.parse(contentFiles(counterJson("count", "count-1"), counterJson("other", "count-1")))
        val inv = ConceptReview.inventory(clash, "c")
        assertTrue(inv.dropped && inv.incomplete().isNotEmpty())
        assertThrows(ReviewException::class.java) { ConceptReview.author(proposal(), inv, "0", setOf("counters/hon.json")) }
        val clean = ConceptReview.inventory(ContentParser.parse(contentFiles(counterJson("count", "count-1"))), "c")
        assertTrue(!clean.dropped && clean.incomplete().isEmpty())
        assertEquals("o/r", ConceptReviewCli.repository("git@github.com:O/r.git"))
        assertEquals("o/r", ConceptReviewCli.repository("https://github.com/o/r"))
    }

    /** Opt-in pinned check: set KANJI_CARDS_CONCEPT_REVIEW_GIT to a content clone containing the pinned commit. */
    @Test
    fun pinnedContentListingIsDeterministicAndComplete() {
        val gitDir = System.getenv("KANJI_CARDS_CONCEPT_REVIEW_GIT")
        assumeTrue(gitDir != null && File(gitDir).exists())
        for (domain in listOf("g", "c")) {
            val outputs = (1..2).map { n ->
                ConceptReviewCli.run(listOf("listing", "--git-dir", gitDir!!, "--source", "stop-cran/learning-japanese",
                    "--branch", "main", "--commit", PINNED, "--domain", domain, "--out", File(temp.root, "$domain$n").path)).single()
            }
            assertArrayEquals(Files.readAllBytes(outputs[0]), Files.readAllBytes(outputs[1]))
            val listing = Json.decodeFromString(Listing.serializer(), Files.readString(outputs[0]))
            assertNotNull(listing.fp)
            val content = ConceptReviewCli.load(File(gitDir!!), "stop-cran/learning-japanese", "main", PINNED)
            val inv = ConceptReview.inventory(content.parsed, domain)
            assertEquals(inv.items.sumOf { it.modes.size * it.origins.size }, listing.rows.sumOf { it.keys.size })
        }
    }

    private fun rejects(fragment: String, proposal: ReviewProposal, inv: Inventory = inventory) {
        val error = assertThrows(ReviewException::class.java) { ConceptReview.author(proposal, inv, "0", setOf("counters/hon.json")) }
        assertTrue("expected '$fragment' in ${error.problems}", error.problems.any { fragment in it })
    }

    private fun proposal() = ReviewProposal(
        source = "o/r", domain = "c",
        concepts = listOf(ProposedConcept("long", "Long", listOf("counters/hon.json")), ProposedConcept("animal", "Animals")),
        contexts = listOf(ProposedContext("pens", "Pen sentence"), ProposedContext("cats", "Cat sentence")),
        items = listOf(
            ProposedItem("hon-pen-1", "long", "pens", cardModes), ProposedItem("hon-bag-1", "long", "pens"),
            ProposedItem("hiki-cat-1", "animal", "cats"),
        ),
        unmapped = listOf("hon-noun-1"),
    )

    private fun encode(artifact: ConceptArtifact) = Json.encodeToString(ConceptArtifact.serializer(), artifact)

    private fun parsed(counters: List<CounterFile> = emptyList(), grammar: List<io.github.stopcran.kanji.core.content.GrammarSet> = emptyList()) =
        ParsedContent(Manifest(1, "v", emptyMap()), emptyList(), emptyList(), emptyList(), emptyMap(), emptyList(),
            counters = counters, grammar = grammar, grammarEvidence = DomainEvidence(), counterEvidence = DomainEvidence())

    private fun counterJson(id: String, cardId: String, en: String = "one book") = "counters/$id.json" to """
        {"schemaVersion":1,"id":"$id","counter":"本","reading":"ほん","title":"Long objects",
         "cards":[{"id":"$cardId","text":"本を{}","en":"$en",
          "noun":"本","phrase":"一本","reading":"いっぽん","good":["本"],
          "distractors":["枚","人","個"]}]}
    """.trimIndent().toByteArray()

    private fun contentFiles(vararg extra: Pair<String, ByteArray>): Map<String, ByteArray> {
        val files = mapOf(*extra)
        val entries = files.entries.joinToString(",") { (path, bytes) -> "\"$path\":\"${ContentParser.sha256(bytes)}\"" }
        return files + ("manifest.json" to """{"schemaVersion":1,"contentVersion":"v1","files":{$entries}}""".toByteArray())
    }

    private fun git(dir: File, vararg args: String): String {
        val process = ProcessBuilder(listOf("git", "-C", dir.path) + args).redirectErrorStream(true).start()
        val out = process.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        check(process.waitFor() == 0) { "git ${args.toList()}: $out" }
        return out
    }

    private companion object {
        const val PINNED = "5bb77c76a45629d2f11dc3ac1ba9dcf2b7f90873"
    }
}
