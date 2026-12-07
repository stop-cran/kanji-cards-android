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
    fun maximalAsciiSessionStartKeepsEveryMandatoryValue() {
        val json = maximalSessionStart().encode()
        fits(json)
        val o = obj(json)
        assertEquals(s(64), o["src"]!!.jsonPrimitive.content)
        assertEquals(s(48), o["br"]!!.jsonPrimitive.content)
        assertEquals(s(40), o["cv"]!!.jsonPrimitive.content)
        assertEquals(s(40), o["rev"]!!.jsonPrimitive.content)
        assertEquals("targeted", o["rt"]!!.jsonPrimitive.content)
        assertEquals(s(32), o["stk"]!!.jsonPrimitive.content)
        assertEquals(s(24), o["md"]!!.jsonPrimitive.content)
        assertEquals(SchedulingPolicy.QUEUE, o["pol"]!!.jsonObject["q"]!!.jsonPrimitive.content)
        assertEquals(SchedulingPolicy.PACING, o["pol"]!!.jsonObject["p"]!!.jsonPrimitive.content)
        assertEquals(true, o[PayloadEncoder.TRUNCATED_KEY]!!.jsonPrimitive.content.toBoolean())
        assertNull("reservations are dropped before the allowance snapshot", o["rs"])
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
