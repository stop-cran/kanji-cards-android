package io.github.stopcran.kanji.core.telemetry

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SchedulingTelemetryTest {
    private fun s(n: Int, c: Char = 'x') = c.toString().repeat(n)
    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private fun fits(json: String) = assertTrue("${PayloadEncoder.bytes(json)} bytes: $json", PayloadEncoder.bytes(json) <= PayloadEncoder.MAX_PAYLOAD_BYTES)

    private val maxSections = List(20) { CompetingSection(s(30, 'a' + it), true, 999, 9999, 99999, true, 999) }
    private val maxReservations = List(9) { Reservation(s(40, 'r'), 99999) }

    private fun maximalSessionStart(c: Char = 'x') = SessionStartPayload(
        Provenance(s(100, c), s(100, c), s(100, c), s(100, c)), SessionRoute.Targeted, s(100, c), s(100, c),
        AllowanceSnapshot(99999, s(30), 0.123456, 99999, 99999, 99999, 99999, 99999), maxReservations,
    )

    private fun maximalAttempt(c: Char = 'x') =
        AnsweredAttemptPayload(s(100, c), s(100, c), s(100, c), 4, true, QueueOrigin.ExtraUpcoming, Int.MAX_VALUE, s(100, c), true)

    private fun maximalCandidate(c: Char = 'x') = QueueDecisionCandidate(
        s(100, c), SessionRoute.Ordinary, s(100, c), s(100, c), QueueDecisionAction.ServedWorkConservation, true, Long.MAX_VALUE,
        123456.789, 99999.999, 48.0, 0.5, 99999, s(100, c), Long.MAX_VALUE,
    )

    private fun maximalAllowance(c: Char = 'x') = AllowanceDecisionPayload(
        s(100, c), s(100, c), s(100, c), s(100, c), 99999, 0.1, 23, 99999, 99999, 99999, 99999, s(100, c), s(100, c), maxSections, maxReservations,
    )

    @Test
    fun overLimitProvenanceIsNullNeverClampedAndCountedInLn() {
        val json = maximalSessionStart().encode()
        fits(json)
        val o = obj(json)
        listOf("src", "br", "cv", "rev").forEach { assertEquals(it, JsonNull, o[it]) }
        assertEquals(15, o["ln"]!!.jsonPrimitive.content.toInt())
        assertEquals("targeted", o["rt"]!!.jsonPrimitive.content)
        assertEquals(s(32), o["stk"]!!.jsonPrimitive.content)
        assertEquals(s(24), o["md"]!!.jsonPrimitive.content)
        assertEquals(SchedulingPolicy.QUEUE, o["pol"]!!.jsonObject["q"]!!.jsonPrimitive.content)
        assertEquals(SchedulingPolicy.PACING, o["pol"]!!.jsonObject["p"]!!.jsonPrimitive.content)
        assertEquals(15, SessionStartPayload.loss(json))
    }

    private val counterPolicies = SchedulingPolicy.withAllocation(SchedulingPolicy.counterVersions())
    private val rev40 = "0123456789abcdef0123456789abcdef01234567"

    private fun counterStart(src: String?, br: String?, cv: String?, rev: String?, allowance: AllowanceSnapshot? = null) = SessionStartPayload(
        Provenance(src, br, cv, rev), SessionRoute.Ordinary, "counters", "CounterExpression", allowance, emptyList(), counterPolicies,
    )

    @Test
    fun longSourceAndBranchAreNullWithLn3() {
        val o = obj(counterStart(s(140), s(100), "v1", rev40).encode())
        assertEquals(JsonNull, o["src"])
        assertEquals(JsonNull, o["br"])
        assertEquals("v1", o["cv"]!!.jsonPrimitive.content)
        assertEquals(rev40, o["rev"]!!.jsonPrimitive.content)
        assertEquals(3, o["ln"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun cjkVersionAtTheLimitIsExactAndOneUnitOverIsNull() {
        val exact = obj(counterStart("o/r", "main", s(40, '語'), rev40).encode())
        assertEquals(s(40, '語'), exact["cv"]!!.jsonPrimitive.content)
        assertEquals(0, exact["ln"]!!.jsonPrimitive.content.toInt())
        val over = obj(counterStart("o/r", "main", s(41, '語'), rev40).encode())
        assertEquals(JsonNull, over["cv"])
        assertEquals(4, over["ln"]!!.jsonPrimitive.content.toInt())
        assertEquals(8, obj(counterStart("o/r", "main", "v", "ABC").encode())["ln"]!!.jsonPrimitive.content.toInt())
    }

    private val fixtureAllowance = AllowanceSnapshot(20, "Normal", 0.5, 100, 50, 5, 20, 15, held = 2, available = 13)

    /**
     * docs/C2-POLICIES.md §9.5 item 6: the committed 352-byte fixture through the real v2 encoder: 64-char `src`, 48-char
     * `br`, 40-CJK `cv` (nulled by the budget, `ln` = 4), 40-hex `rev`, Counter `CounterExpression` with the Counter `pol`
     * map; the optional `rs` and allowance are trimmed (`truncated`).
     */
    @Test
    fun budgetNullsCvFirstInTheCommitted352ByteFixture() {
        val json = counterStart(s(64), s(48), s(40, '語'), rev40, fixtureAllowance).encode()
        val o = obj(json)
        assertEquals(352, PayloadEncoder.bytes(json))
        assertEquals(JsonNull, o["cv"])
        assertEquals(4, o["ln"]!!.jsonPrimitive.content.toInt())
        assertEquals(s(64), o["src"]!!.jsonPrimitive.content)
        assertEquals(s(48), o["br"]!!.jsonPrimitive.content)
        assertEquals(rev40, o["rev"]!!.jsonPrimitive.content)
        assertEquals(true, o[PayloadEncoder.TRUNCATED_KEY]!!.jsonPrimitive.content.toBoolean())
    }

    @Test
    fun budgetNullingFollowsCvBrRevSrcOrder() {
        val long = SessionStartPayload(
            Provenance(s(64, 'é'), s(48, 'é'), s(40, '語'), rev40), SessionRoute.Targeted, s(32, '語'), s(24, '語'),
            fixtureAllowance, emptyList(), counterPolicies,
        )
        val o = obj(long.encode().also(::fits))
        val ln = o["ln"]!!.jsonPrimitive.content.toInt()
        // Nulling stops as soon as the payload fits, and each nulled field precedes every kept one in the fixed order.
        val order = listOf("cv" to 4, "br" to 2, "rev" to 8, "src" to 1)
        val nulled = order.map { (k, bit) -> (o[k] == JsonNull).also { assertEquals(k, it, ln and bit != 0) } }
        assertEquals(nulled.sortedDescending(), nulled)
        assertTrue(nulled[0] && nulled[1])
    }

    @Test
    fun allNullV2SessionStartWithMaximalCodesFitsWithoutShortening() {
        val policies = (1..6).associate { "k${it}x" to s(20, '語') }
        val json = SessionStartPayload(
            Provenance(s(65), s(49), s(41), "x"), SessionRoute.Targeted, s(32, '語'), s(24, '語'),
            AllowanceSnapshot(99999, s(24), 0.123456, 99999, 99999, 99999, 99999, 99999, 99999, 99999), maxReservations, policies,
        ).encode()
        fits(json)
        val o = obj(json)
        // Codes are bounded by encoded bytes: 32 B for `stk` and 24 B for `md`, i.e. 10 and 8 CJK characters.
        assertEquals(s(10, '語'), o["stk"]!!.jsonPrimitive.content)
        assertEquals(s(8, '語'), o["md"]!!.jsonPrimitive.content)
        assertFalse(o.containsKey("rs"))
        assertEquals(15, o["ln"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun smallSessionStartIsCompleteAndUntruncated() {
        val json = SessionStartPayload(
            Provenance("stop-cran/learning-japanese", "main", "abc", null), SessionRoute.Ordinary, "kanji-jlpt", "Quiz",
            AllowanceSnapshot(10, "F", 0.75, 40, 12, 3, 8, 5), listOf(Reservation("reading", 1)),
        ).encode()
        val o = obj(json)
        assertNull(o[PayloadEncoder.TRUNCATED_KEY])
        assertEquals(JsonNull, o["rev"])
        assertEquals(750, o["al"]!!.jsonObject["bf"]!!.jsonPrimitive.content.toInt())
        assertEquals("reading", o["rs"]!!.jsonArray[0].jsonObject["k"]!!.jsonPrimitive.content)
    }

    @Test
    fun maximalAsciiAttemptCandidateSummaryAndAllowanceKeepMandatoryFields() {
        val attempt = obj(maximalAttempt().encode().also(::fits))
        listOf("it", "md", "rd", "g", "can", "og", "pos", "own", "chg").forEach { assertTrue(it, it in attempt) }
        assertEquals(s(64), attempt["rd"]!!.jsonPrimitive.content)
        assertEquals("extra-upcoming", attempt["og"]!!.jsonPrimitive.content)

        val candidate = obj(maximalCandidate().encode().also(::fits))
        listOf("t", "pol", "rt", "it", "md", "act", "nw", "du", "urg", "od", "h", "ovr", "mld", "om", "oa").forEach { assertTrue(it, it in candidate) }
        assertEquals(s(64), candidate["it"]!!.jsonPrimitive.content)
        assertEquals(48_000L, candidate["h"]!!.jsonPrimitive.content.toLong())

        val counts = QueueDecisionAction.entries.associateWith { 99999 }
        val summary = obj(QueueDecisionSummary(s(100), SessionRoute.Extra, s(100), 99999, 50, 99949, 99999, counts).encode().also(::fits))
        listOf("t", "pol", "rt", "md", "n", "w", "ov", "q").forEach { assertTrue(it, it in summary) }

        val allowance = obj(maximalAllowance().encode().also(::fits))
        listOf("pol", "pl", "src", "sec", "d0", "sh", "rh", "tot", "rem", "hld", "av", "rsn", "ovr").forEach { assertTrue(it, it in allowance) }
        assertEquals(s(64), allowance["src"]!!.jsonPrimitive.content)
        assertEquals(true, allowance[PayloadEncoder.TRUNCATED_KEY]!!.jsonPrimitive.content.toBoolean())
        assertNull("sections are dropped before reservations", allowance["w"])
    }

    @Test
    fun allowanceSectionsAreTrimmedFromTheTailBeforeBeingDropped() {
        val small = maximalAllowance().copy(
            policy = "alloc-p2-v1", pool = "repo", sourceId = "o/r", section = "kanji", reason = "ok", override = null, reservations = emptyList(),
        )
        val sections = obj(small.encode())["w"]!!.jsonArray
        assertTrue(small.encode(), sections.size in 2 until SchedulingPayload.MAX_SECTIONS)
        assertEquals(s(16, 'a'), sections[0].jsonArray[0].jsonPrimitive.content)
        assertEquals(s(16, 'a' + sections.size - 1), sections.last().jsonArray[0].jsonPrimitive.content)
        val few = small.copy(sections = maxSections.take(2).map { it.copy(section = "kanji") }, reservations = listOf(Reservation("listening", 2)))
        val o = obj(few.encode())
        assertNull(o[PayloadEncoder.TRUNCATED_KEY])
        assertEquals(2, o["w"]!!.jsonArray.size)
        val never = obj(few.copy(sections = listOf(maxSections[0].copy(section = "grammar", daysSinceLastIntroduction = null))).encode())
        assertEquals(JsonNull, never["w"]!!.jsonArray[0].jsonArray[3])
    }

    @Test
    fun multiByteMandatoryStringsAreShortenedButNeverRemoved() {
        listOf(maximalSessionStart('語').encode(), maximalAttempt('語').encode(), maximalCandidate('\u0001').encode(), maximalAllowance('語').encode())
            .forEach { json ->
                fits(json)
                assertEquals(true, obj(json)[PayloadEncoder.TRUNCATED_KEY]!!.jsonPrimitive.content.toBoolean())
            }
        val attempt = obj(maximalAttempt('語').encode())
        listOf("it", "md", "rd", "g", "can", "og", "pos", "own", "chg").forEach { assertTrue(it, it in attempt) }
    }

    @Test
    fun clampNeverSplitsASurrogatePair() {
        val text = "a" + "𠮷".repeat(40)
        val clamped = PayloadEncoder.clamp(text, 4)!!
        assertEquals("a𠮷", clamped)
        assertFalse(Character.isHighSurrogate(clamped.last()))
    }

    @Test
    fun candidateRowsAreLimitedAndTheRestCountedInTheSummary() {
        val all = List(60) {
            val action = if (it % 2 == 0) QueueDecisionAction.Deferred else QueueDecisionAction.OverrideUrgency
            maximalCandidate().copy(item = "k$it", action = action)
        }
        val (kept, summary) = QueueDecisionSummary.limit("counter-xmode-v1", SessionRoute.Ordinary, "CounterChoose", all, 20)
        assertEquals(50, kept.size)
        assertEquals(listOf("k0", "k49"), listOf(kept.first().item, kept.last().item))
        assertEquals(60, summary.considered)
        assertEquals(10, summary.overflow)
        assertEquals(mapOf(QueueDecisionAction.Deferred to 30, QueueDecisionAction.OverrideUrgency to 30), summary.actionCounts)
        val empty = QueueDecisionSummary.limit("q", SessionRoute.Ordinary, "Quiz", emptyList(), 0)
        assertEquals(0, empty.first.size)
        assertEquals("""{"t":"s","pol":"q","rt":"ordinary","md":"Quiz","n":0,"w":0,"ov":0,"q":0,"ac":{}}""", empty.second.encode())
    }

    @Test
    fun maximalExportRowsStayWithinTheRowLimit() {
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        val zone = s(SchedulingRetention.MAX_ZONE_CHARS, 'z')
        fun row(kind: String, payload: String, decisionId: String?, reviewLogId: Long?) =
            SchedulingEventRow(999_999_999_999, uuid, decisionId, 9_999_999, 9_999_999_999_999, "2026-12-07", zone, kind, reviewLogId, 1, payload)
        listOf(
            row(SchedulingEventKind.SESSION_START, maximalSessionStart('語').encode(), uuid, null),
            row(SchedulingEventKind.ALLOWANCE_DECISION, maximalAllowance('語').encode(), uuid, null),
            row(SchedulingEventKind.QUEUE_DECISION, maximalCandidate('語').encode(), uuid, null),
            row(SchedulingEventKind.ANSWERED_ATTEMPT, maximalAttempt('語').encode(), null, 999_999_999_999),
            row(SchedulingEventKind.ANSWERED_ATTEMPT, maximalAttempt('語').encode(), uuid, 999_999_999_999),
        ).forEach {
            val encoded = it.toExportJson().toString()
            assertTrue("${PayloadEncoder.bytes(encoded)}: $encoded", PayloadEncoder.bytes(encoded) <= SchedulingEventRow.MAX_EXPORT_ROW_BYTES)
            assertTrue(it.toExportJson()["payload"] is JsonObject)
        }
    }

    @Test
    fun rateCapAdmitsUpToTheDayCapAndDecisionSubLimit() {
        assertTrue(SchedulingRateCap.admits(SchedulingEventKind.ANSWERED_ATTEMPT, SchedulingRateCap.DayCounts(1_499, 400)))
        assertFalse(SchedulingRateCap.admits(SchedulingEventKind.ANSWERED_ATTEMPT, SchedulingRateCap.DayCounts(1_500, 0)))
        assertFalse(SchedulingRateCap.admits(SchedulingEventKind.QUEUE_DECISION, SchedulingRateCap.DayCounts(400, 400)))
        assertTrue(SchedulingRateCap.admits(SchedulingEventKind.ALLOWANCE_DECISION, SchedulingRateCap.DayCounts(400, 399)))
        assertFalse(SchedulingRateCap.admits(SchedulingEventKind.OVERFLOW, SchedulingRateCap.DayCounts(0, 0)))
    }

    /** Simulates one device day: several sources share the cap, 5,000 attempts plus 60 queue decisions per session. */
    @Test
    fun aBusyDayKeepsTheCapsAndCountsEveryDroppedRow() {
        var counts = SchedulingRateCap.DayCounts(0, 0)
        var overflow = OverflowPayload.EMPTY
        val written = mutableMapOf<String, Int>()
        fun offer(kind: String, session: String?) {
            if (SchedulingRateCap.admits(kind, counts)) {
                counts = SchedulingRateCap.DayCounts(counts.events + 1, counts.decisions + if (kind in SchedulingEventKind.DECISIONS) 1 else 0)
                written.merge(kind, 1, Int::plus)
            } else {
                overflow = OverflowPayload.decode(overflow.add(kind, session).encode())
            }
        }
        val sources = listOf("a/one", "b/two", "c/three")
        repeat(10) { n ->
            val session = "${sources[n % 3]}-session-$n"
            offer(SchedulingEventKind.SESSION_START, session)
            repeat(60) { offer(SchedulingEventKind.QUEUE_DECISION, session) }
        }
        repeat(5) { offer(SchedulingEventKind.ALLOWANCE_DECISION, null) }
        repeat(5_000) { offer(SchedulingEventKind.ANSWERED_ATTEMPT, "${sources[it % 3]}-session-${it % 10}") }

        assertEquals(SchedulingRateCap.DECISION_SUBCAP, written.getValue(SchedulingEventKind.QUEUE_DECISION))
        assertEquals(null, written[SchedulingEventKind.ALLOWANCE_DECISION])
        assertEquals(SchedulingRateCap.DAY_CAP, written.values.sum())
        assertEquals(10, written.getValue(SchedulingEventKind.SESSION_START))
        val offered = 10 + 600 + 5 + 5_000
        assertEquals(offered - SchedulingRateCap.DAY_CAP, overflow.total)
        assertEquals(200, overflow.byKind[SchedulingEventKind.QUEUE_DECISION])
        assertEquals(5, overflow.byKind[SchedulingEventKind.ALLOWANCE_DECISION])
        assertEquals(5_000 - 1_090, overflow.byKind[SchedulingEventKind.ANSWERED_ATTEMPT])
        val stored = overflow.encode()
        fits(stored)
        assertEquals(overflow.total, obj(stored)["n"]!!.jsonPrimitive.content.toInt())
    }

    @Test
    fun overflowDecodeIsTolerantAndRoundTrips() {
        assertEquals(OverflowPayload.EMPTY, OverflowPayload.decode("not json"))
        assertEquals(OverflowPayload.EMPTY, OverflowPayload.decode(null))
        val p = OverflowPayload.EMPTY.add(SchedulingEventKind.ANSWERED_ATTEMPT, "s1").add(SchedulingEventKind.ALLOWANCE_DECISION, null)
        assertEquals(p, OverflowPayload.decode(p.encode()))
        val sessions = obj(p.encode())["s"] as JsonArray
        assertTrue(sessions.any { (it as JsonArray)[0] is JsonNull })
    }
}
