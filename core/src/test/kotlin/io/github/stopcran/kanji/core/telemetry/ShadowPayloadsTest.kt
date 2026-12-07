package io.github.stopcran.kanji.core.telemetry

import io.github.stopcran.kanji.core.concept.Decision
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

/** docs/C2-POLICIES.md §9.1–§9.3: strict shadow payloads, their key order and byte bounds. */
class ShadowPayloadsTest {
    private val maxTs = 9_999_999_999_999L

    private val maxDecision = Decision(
        st = "s", rs = "el", cid = "zzzzzz", ne = 9_007_199_254_740_991L, ni = 200, na = 21, nm = 5,
        ns = 4200, nh = 4200, nf = 4200, nx = 4200, nc = 200, np = 200, nd = 21, nk = 200,
        b = 36_500, fb = 36_500, a = 36_500, fa = 36_500, dc = 36_499, ef = 1400, da = 0,
    )

    private fun concept(d: Decision = maxDecision, hw: Long? = ShadowConceptPayload.MAX_HW, bd: Long? = maxTs) =
        ShadowConceptPayload("zzzzzz", d, hw, 2, null, maxTs, Int.MIN_VALUE, Int.MIN_VALUE, bd)

    private val row0 = Decision(st = "v", rs = "tr", cid = null, dc = null, da = null)

    @Test
    fun realMaximumNonRowZeroIs380BytesInSpecKeyOrder() {
        val json = concept().encode()
        assertEquals(380, PayloadEncoder.bytes(json))
        val keys = Json.parseToJsonElement(json).jsonObject.keys.toList()
        assertEquals(
            "sv pv mv cid st rs hw pm ph pl vr sd bd dc da b fb a fa rf ef ne ni na nm ns nh nf nx nc np nk nd".split(' '),
            keys,
        )
        assertFalse(json.contains(PayloadEncoder.TRUNCATED_KEY))
    }

    @Test
    fun rowZeroKeepsEveryKeyWithItsListedNulls() {
        val json = ShadowConceptPayload("zzzzzz", row0, ShadowConceptPayload.MAX_HW, 2, null, maxTs, Int.MIN_VALUE, Int.MIN_VALUE, maxTs).encode()
        val o = Json.parseToJsonElement(json).jsonObject
        listOf("cid", "ph", "bd", "dc", "da", "b", "fb", "a", "fa").forEach { assertEquals(it, JsonNull, o[it]) }
        assertEquals("1300", o["rf"]!!.jsonPrimitive.content)
        assertEquals(33, o.size)
        assertEquals(328, PayloadEncoder.bytes(json))
    }

    @Test
    fun outOfRangeValuesThrowInsteadOfBeingClamped() {
        assertThrows(IllegalArgumentException::class.java) { concept(hw = ShadowConceptPayload.MAX_HW + 1).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(maxDecision.copy(da = 1)).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(maxDecision.copy(dc = 36_500)).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(maxDecision.copy(ef = 1401)).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(maxDecision.copy(nm = 6)).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(maxDecision.copy(st = "v")).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(maxDecision.copy(rs = "zz")).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(bd = null).encode() }
        assertThrows(IllegalArgumentException::class.java) { concept(row0.copy(b = 1)).encode() }
    }

    private val hex40 = "0123456789abcdef0123456789abcdef01234567"
    private val hex64 = "0123456789abcdef".repeat(4)
    private val src140 = "a".repeat(39) + "/" + "b".repeat(100)

    @Test
    fun captureWorstCaseIsExactly384Bytes() {
        val payload = ShadowCapturePayload(src140, hex40, "g", hex64, "zzzzzz", "2026zzzz", 999_999, "a".repeat(17))
        val json = payload.encode()
        assertEquals(384, PayloadEncoder.bytes(json))
        assertEquals("sv src rev dm fv fp mv fz fc tz ar br".split(' '), Json.parseToJsonElement(json).jsonObject.keys.toList())
        assertFalse(payload.branchLost)
    }

    @Test
    fun longBranchIsExplicitNullAndCountedLost() {
        val payload = ShadowCapturePayload("o/r", hex40, "c", null, null, null, 1, "b".repeat(18))
        val o = Json.parseToJsonElement(payload.encode()).jsonObject
        assertEquals(JsonNull, o["br"])
        assertEquals(JsonNull, o["fv"])
        assertEquals(true, payload.branchLost)
    }

    @Test
    fun captureRejectsUnrepresentableValues() {
        val ok = ShadowCapturePayload("o/r", hex40, "g", hex64, "m1", "2026a", 1, "main")
        ok.encode()
        assertThrows(IllegalArgumentException::class.java) { ok.copy(ar = 0).encode() }
        assertThrows(IllegalArgumentException::class.java) { ok.copy(ar = 1_000_000).encode() }
        assertThrows(IllegalArgumentException::class.java) { ok.copy(src = "Owner/Repo").encode() }
        assertThrows(IllegalArgumentException::class.java) { ok.copy(dm = "k").encode() }
        assertThrows(IllegalArgumentException::class.java) { ok.copy(fp = hex40).encode() }
    }
}
