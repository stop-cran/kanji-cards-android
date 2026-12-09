package io.github.stopcran.kanji.core

import io.github.stopcran.kanji.core.draw.DrawGrader
import io.github.stopcran.kanji.core.draw.DrawOutcome
import io.github.stopcran.kanji.core.draw.LookalikeGate
import io.github.stopcran.kanji.core.draw.MatchResult
import io.github.stopcran.kanji.core.draw.Stroke
import io.github.stopcran.kanji.core.draw.StrokeMatcher

/**
 * The production Kanji grading calls of `DrawViewModel.check`, isolated so the sweep can be replayed unchanged on an
 * older commit by swapping only this file (before #176 the gate took no candidates).
 */
internal class KanjiGradingSweepAdapter(private val matcher: StrokeMatcher) {
    fun match(reference: List<Stroke>, orderVariants: List<List<Int>>, drawn: List<Stroke>): MatchResult =
        matcher.match(reference, drawn, orderVariants)

    /** Outcome and lookalike-gate hit for one simulated recogniser answer; [pool] holds same-stroke-count references. */
    fun outcome(
        target: String,
        match: MatchResult,
        drawn: List<Stroke>,
        pool: List<Pair<String, List<Stroke>>>,
        candidates: List<String>?,
    ): Pair<DrawOutcome, String?> {
        val gate = if (match.clean && match.drawnStrokes > 0) {
            LookalikeGate(matcher).find(target, match, drawn, pool, candidates)
        } else null
        return DrawGrader.outcome(candidates, target, match, strokeLookalike = gate) to gate
    }
}
