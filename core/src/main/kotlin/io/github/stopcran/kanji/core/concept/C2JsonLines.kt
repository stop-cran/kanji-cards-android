package io.github.stopcran.kanji.core.concept

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Run with -PcoreOnly :core:c2Eval -Pin=<input.jsonl> -Pout=<output.jsonl>.
 * One [DecisionInput] object per nonempty UTF-8 line; one [Decision] object per output line,
 * including default values and explicit nulls. Invalid input fails the process; it is never skipped.
 */
object C2JsonLines {
    private val json = Json { encodeDefaults = true }

    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2) { "Usage: C2JsonLines <input.jsonl> <output.jsonl>" }
        val input = Path.of(args[0]).toAbsolutePath().normalize()
        val output = Path.of(args[1]).toAbsolutePath().normalize()
        require(input != output && (!Files.exists(output) || !Files.isSameFile(input, output))) {
            "Input and output must be different files"
        }
        val evaluator = C2Evaluator()
        Files.newBufferedReader(input, Charsets.UTF_8).use { reader ->
            Files.newBufferedWriter(output, Charsets.UTF_8).use { writer ->
                reader.lineSequence().forEachIndexed { index, line ->
                    require(line.isNotBlank()) { "Empty input at line ${index + 1}" }
                    val decoded = json.decodeFromString<DecisionInput>(line)
                    require(decoded.replay?.let(evaluator::replayEvaluable) != false) {
                        "Inconclusive G2 replay at line ${index + 1}"
                    }
                    val decision = evaluator.decide(decoded)
                    writer.write(json.encodeToString(decision))
                    writer.newLine()
                }
            }
        }
    }
}
