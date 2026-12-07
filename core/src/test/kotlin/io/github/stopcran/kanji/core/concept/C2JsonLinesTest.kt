package io.github.stopcran.kanji.core.concept

import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class C2JsonLinesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun driverRunsCommittedSampleWithCompleteDecisionShape() {
        val input = temporary.newFile("input.jsonl").toPath()
        val output = temporary.newFile("output.jsonl").toPath()
        val sample = checkNotNull(javaClass.getResourceAsStream("/concept/sample.jsonl")).use { it.readBytes() }
        Files.write(input, sample)
        C2JsonLines.main(arrayOf(input.toString(), output.toString()))
        val lines = Files.readAllLines(output)
        assertEquals(2, lines.size)
        val first = Json.decodeFromString<Decision>(lines[0])
        assertEquals(Decision("e", "el", "c1", 3, 3, 2, 1, 3, 0, 0, 0, 3, 0, 2, 3, 100, 99, 130, 128, 29, 1300, 0), first)
        assertEquals(Decision("v", "tr", null, dc = null, da = null), Json.decodeFromString<Decision>(lines[1]))
        assertEquals(
            setOf("st", "rs", "cid", "ne", "ni", "na", "nm", "ns", "nh", "nf", "nx", "nc", "np", "nd", "nk",
                "b", "fb", "a", "fa", "dc", "ef", "da"),
            Json.parseToJsonElement(lines[0]).jsonObject.keys,
        )
    }

    @Test
    fun invalidInputFailsInsteadOfBeingSkippedAndCannotOverwriteInput() {
        val input = temporary.newFile("invalid.jsonl").toPath()
        val output = temporary.newFile("output.jsonl").toPath()
        Files.writeString(input, "{}\n")
        assertThrows(IllegalArgumentException::class.java) { C2JsonLines.main(arrayOf(input.toString(), output.toString())) }
        assertThrows(IllegalArgumentException::class.java) { C2JsonLines.main(arrayOf(input.toString(), input.toString())) }
        assertEquals("{}\n", Files.readString(input))
    }

    @Test
    fun driverAcceptsReplayAnchorsAndRejectsInconclusiveRowsWithoutMismatchOutput() {
        val sample = checkNotNull(javaClass.getResourceAsStream("/concept/sample.jsonl")).bufferedReader().use { it.readLine() }
        val decoded = Json.decodeFromString<DecisionInput>(sample)
        val input = temporary.newFile("replay.jsonl").toPath()
        val output = temporary.newFile("replay-out.jsonl").toPath()
        val replay = G2ReplayInput("el", "UTC", 2, emptyList(), null, null, false)
        Files.writeString(input, Json.encodeToString(decoded.copy(replay = replay)))
        C2JsonLines.main(arrayOf(input.toString(), output.toString()))
        assertEquals("el", Json.decodeFromString<Decision>(Files.readString(output)).rs)
        Files.writeString(input, Json.encodeToString(decoded.copy(replay = replay.copy(verifiedSuccesses = 1))))
        val error = assertThrows(IllegalArgumentException::class.java) {
            C2JsonLines.main(arrayOf(input.toString(), output.toString()))
        }
        assertEquals("Inconclusive G2 replay at line 1", error.message)
        assertEquals("", Files.readString(output))
    }
}
