package io.github.stopcran.kanji.core.concept

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ConceptRegistryTest {
    private val source = "stop-cran/learning-japanese"
    private val fp = "a".repeat(64)

    private fun artifact(vararg concepts: MappedConcept, contexts: List<String> = listOf("x1", "x2", "x3"), ambiguous: List<SrsKey> = emptyList()) =
        ConceptArtifact("m1", source, "g", concepts.toList(), contexts.map { MappedContext(it, "ctx $it") }, ambiguous)

    private fun item(id: String, cx: String) = MappedItem("grammar", id, listOf("Grammar"), cx)

    @Test
    fun bundledRegistryApprovesTheReviewedGrammarAndCounterMappingsOnMainOnly() {
        val registry = ConceptRegistry.bundled
        assertEquals(emptyList<String>(), registry.problems())
        assertEquals(1, registry.ar)
        assertEquals(setOf(1), registry.file.approvals.map { it.n }.toSet())
        val g = "0f9a1c71ceaca776cb5faeb25d8c63456242cd0d56552f9f5baab0dee11a678b"
        val c = "8b062b5e696b09bf9aa124f38342dccc511d754668b93ec4bb5d0758522e6b6c"
        assertEquals("0", registry.resolve(source, "g", "main", g).mv)
        assertEquals("1", registry.resolve(source, "c", "main", c).mv)
        assertNull(registry.resolve(source, "g", "ru-pilot-a", g).mv)
        assertNull(registry.resolve(source, "c", "main", g).mv)
        assertNull(registry.resolve(source, "g", "main", fp).mv)
        assertEquals(1, registry.resolve(source, "g", "main", fp).ar)
    }

    @Test
    fun everyApprovalHasACommittedReviewCoveringItsWholeListing() {
        val docs = listOf(File("../docs"), File("docs")).first { it.isDirectory }
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val bundled = ConceptRegistry.bundled.file
        bundled.approvals.forEach { a ->
            val artifact = bundled.artifacts.single { it.mv == a.mv }
            val dir = File(docs, "concept-reviews/n${a.n}-${a.domain}-mv${a.mv}")
            val listing = json.parseToJsonElement(File(dir, "listing-${a.domain}.json").readText()).jsonObject
            assertEquals(a.fp, listing.getValue("fp").jsonPrimitive.content)
            assertEquals(a.domain, listing.getValue("domain").jsonPrimitive.content)
            assertEquals("false", listing.getValue("dropped").jsonPrimitive.content)
            val review = File(dir, "review-${a.domain}-${a.mv}.md").readText()
            assertTrue("review names artifact ${a.mv}", "Artifact SHA-256: `${artifact.sha256}`" in review)
            assertTrue("review names fp ${a.fp}", "`${a.fp}`" in review)
            val items = listing.getValue("rows").jsonArray.flatMap { row ->
                row.jsonObject.getValue("keys").jsonArray.map { it.jsonPrimitive.content.substringBeforeLast('/') }
            }.toSet()
            assertTrue(items.isNotEmpty())
            val missing = items.filterNot { "`$it`" in review }
            assertEquals("items of n=${a.n} missing from its review", emptyList<String>(), missing)
        }
    }

    @Test
    fun documentedRegistriesMatchTheBundledResource() {
        val docs = listOf(File("../docs"), File("docs")).first { it.isDirectory }
        val maps = tableRows(File(docs, "CONCEPT-MAPS.md"), "## Registered artifacts")
        val approvals = tableRows(File(docs, "CONCEPT-FP.md"), "## Approved entries")
        val bundled = ConceptRegistry.bundled.file
        assertEquals(bundled.artifacts.map { listOf(it.mv, it.source, it.domain, it.resource, it.sha256) }, maps.map { it.take(5) })
        assertEquals(bundled.approvals.map { listOf(it.n.toString(), it.mv, it.source, it.domain, it.branch, it.fp) }, approvals)
        bundled.artifacts.forEach { a ->
            val bytes = requireNotNull(javaClass.classLoader.getResourceAsStream(a.resource)) { "Missing ${a.resource}" }.use { it.readBytes() }
            assertEquals("Registered artifact ${a.mv} changed", a.sha256, ConceptRegistry.sha256(bytes))
        }
    }

    private fun tableRows(file: File, heading: String): List<List<String>> =
        file.readLines().dropWhile { it.trim() != heading }.drop(1).dropWhile { !it.startsWith("|") }
            .takeWhile { it.startsWith("|") }.drop(2)
            .map { row -> row.trim('|').split('|').map { it.trim().trim('`') } }

    @Test
    fun validatorRejectsEverySection21Violation() {
        val bad = ConceptArtifact(
            "M1", "Owner/Repo", "x",
            listOf(
                MappedConcept("c1", "a", items = listOf(item("e1", "x1"), item("e1", "x2"), item("e2", "zz"))),
                MappedConcept("c1", "b", items = listOf(MappedItem("grammar", "e1", listOf("Grammar"), "x1"), MappedItem("grammar", "e3", emptyList(), "x1"))),
            ),
            listOf(MappedContext("x1", "a"), MappedContext("x1", "b"), MappedContext("x2", "c")),
            listOf(SrsKey("grammar", "e2", "Grammar")),
        )
        val problems = bad.problems()
        listOf(
            "invalid mv", "invalid domain", "invalid source", "duplicate cid c1", "duplicate cx x1", "missing cx for grammar/e2",
            "no modes for grammar/e3", "item grammar/e1 has two cx", "key grammar/e1/Grammar mapped twice", "ambiguous key grammar/e2/Grammar is mapped",
        ).forEach { assertTrue("$it in $problems", it in problems) }
        val big = artifact(MappedConcept("c1", "a", items = (1..201).map { item("e$it", "x1") }))
        assertTrue(big.problems().contains("concept c1 has 201 items"))
    }

    @Test
    fun sharedContextIsAllowedAndAmbiguousKeysNeverResolve() {
        val a = artifact(
            MappedConcept("c1", "a", items = listOf(item("e1", "x1"), item("e2", "x1"), item("e3", "x2"))),
            ambiguous = listOf(SrsKey("grammar", "e9", "Grammar")),
        )
        assertEquals(emptyList<String>(), a.problems())
        val index = ConceptIndex(a)
        assertEquals(KeyResolution.Mapped("c1", "x1", listOf("x1", "x2")), index.resolve(SrsKey("grammar", "e2", "Grammar")))
        assertSame(KeyResolution.Ambiguous, index.resolve(SrsKey("grammar", "e9", "Grammar")))
        assertSame(KeyResolution.Unmapped, index.resolve(SrsKey("grammar", "e1", "Choose")))
    }

    @Test
    fun resolutionRequiresApprovalAtArAndAnIntactArtifact() {
        val bytes = kotlinx.serialization.json.Json.encodeToString(ConceptArtifact.serializer(), artifact(
            MappedConcept("c1", "a", items = listOf(item("e1", "x1"))),
        )).encodeToByteArray()
        val sha = ConceptRegistry.sha256(bytes)
        fun registry(data: ByteArray?, vararg approvals: ApprovalEntry) = ConceptRegistry(
            RegistryFile(listOf(RegisteredArtifact("m1", source, "g", "concept/m1.json", sha)), approvals.toList()),
        ) { data }
        val first = ApprovalEntry(1, "m1", source, "g", "main", fp)
        val other = ApprovalEntry(2, "m1", source, "g", "main", "b".repeat(64))
        val ok = registry(bytes, first, other)
        assertEquals(emptyList<String>(), ok.problems())
        assertEquals("m1", ok.resolve(source, "g", "main", fp).mv)
        assertEquals(2, ok.resolve(source, "g", "main", fp).ar)
        assertNull(ok.resolve(source, "g", "dev", fp).mv)
        assertNull(ok.resolve(source, "c", "main", fp).mv)
        assertNull(ok.resolve(source, "g", "main", null).mv)
        assertNull(ok.resolveAt(1, source, "g", "main", "b".repeat(64)).mv)
        assertEquals("m1", ok.resolveAt(2, source, "g", "main", "b".repeat(64)).mv)
        assertNull(registry(bytes + 1, first).resolve(source, "g", "main", fp).mv)
        assertNull(registry(null, first).resolve(source, "g", "main", fp).mv)
        assertEquals(1, registry(null, first).resolve(source, "g", "main", fp).ar)
    }

    @Test
    fun registryRejectsDecreasingRepeatedAndDanglingApprovals() {
        val r = ConceptRegistry(
            RegistryFile(
                listOf(RegisteredArtifact("m1", source, "g", "p", "0".repeat(64)), RegisteredArtifact("m2", source, "g", "q", "0".repeat(64))),
                listOf(
                    ApprovalEntry(2, "m1", source, "g", "main", fp), ApprovalEntry(2, "m3", source, "g", "main", fp),
                    ApprovalEntry(1, "m1", source, "c", "main", fp),
                ),
            ),
        ) { null }
        val problems = r.problems()
        assertTrue("approval n decreasing" in problems)
        assertTrue("approval 2 repeats a source/domain/branch" in problems)
        assertTrue("approval 2 names an unregistered artifact" in problems)
        assertTrue("two active mv for $source/g" in problems)
    }

    @Test
    fun oneApprovalRevisionMayApproveSeveralDomains() {
        val r = ConceptRegistry(
            RegistryFile(
                listOf(RegisteredArtifact("m1", source, "g", "p", "0".repeat(64)), RegisteredArtifact("m2", source, "c", "q", "0".repeat(64))),
                listOf(ApprovalEntry(1, "m1", source, "g", "main", fp), ApprovalEntry(1, "m2", source, "c", "main", fp)),
            ),
        ) { null }
        assertEquals(emptyList<String>(), r.problems())
        assertEquals(1, r.ar)
    }

    @Test
    fun tzdbReadsTheJvmRulesVersionForRegionsAndNullForOffsetsOrUnprovenRuntimes() {
        assertTrue(Regex("^[0-9a-z]{1,8}$").matches(ShadowCaptures.tzdb("Europe/Budapest")!!))
        assertNull(ShadowCaptures.tzdb("+01:00"))
        assertNull(ShadowCaptures.NOT_PROVEN("Europe/Budapest"))
    }
}
