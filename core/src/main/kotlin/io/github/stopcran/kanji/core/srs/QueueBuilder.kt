package io.github.stopcran.kanji.core.srs

import io.github.stopcran.kanji.core.telemetry.QueueOrigin
import java.time.Duration
import java.time.Instant
import kotlin.math.ln
import kotlin.random.Random

enum class StudyMode {
    Quiz, Draw, WordJpEn, WordEnJp, WordReading, WordType, KanjiOn, KanjiKun, CounterChoose, CounterType, CounterNoun,
    WordPicture, Grammar, WordToPicture, Listening, CounterExpression, CounterReading, ReadingOpenBook, ReadingClosedBook,
}

/** [origin] says which queue group selected the item (#165 telemetry); it never affects order or grading. */
data class QueueItem(
    val kanji: String,
    val state: SrsState,
    val isNew: Boolean,
    val origin: QueueOrigin = if (isNew) QueueOrigin.New else QueueOrigin.Due,
)

/**
 * A queue build with a deferral rule's view of it (#164). [heldDue]/[heldNew] are the candidates the rule held, in their
 * sorted order; [conserved] says the held due reviews were served because nothing else was affordable; [baseline] names the
 * items the same build would have served (due and new for an ordinary build, the whole limited queue for extra practice)
 * without the rule. Use [omitted] for held items the rule actually kept out of this session.
 */
class QueuePlan(
    val queue: List<QueueItem>,
    val heldDue: List<QueueItem> = emptyList(),
    val heldNew: List<QueueItem> = emptyList(),
    val conserved: Boolean = false,
    private val baseline: Set<String> = emptySet(),
) {
    private val served = queue.mapTo(HashSet()) { it.kanji }

    fun isServed(id: String) = id in served

    /** A held item this build would have served without the rule but did not serve. */
    fun omitted(item: QueueItem): Boolean = item.kanji !in served && item.kanji in baseline
}

/**
 * Due cards first, then new cards. Order inside each group is "mostly by urgency" with noise, so sessions do not
 * repeat the same sequence and neighbouring cards do not become cues for each other. Urgency is how overdue a card is
 * relative to its own interval, jittered by [noise] (0 = strict order, 0.3 = about a third of an interval).
 * New cards are drawn at random from the unseen pool and mixed into the due cards.
 */
object QueueBuilder {
    @Suppress("LongParameterList")
    fun build(
        allKanji: List<String>,
        states: Map<String, SrsState>,
        now: Instant,
        newCardsRemainingToday: Int,
        limit: Int = Int.MAX_VALUE,
        noise: Double = DEFAULT_NOISE,
        rnd: Random = Random.Default,
        newEligible: Set<String>? = null,
        urgencyFactor: (String) -> Double = { 1.0 },
    ): List<QueueItem> = plan(allKanji, states, now, newCardsRemainingToday, limit, noise, rnd, newEligible, urgencyFactor).queue

    /**
     * [build] with an optional deferral rule (#164). [hold] is asked once per due and per fresh candidate after the noise sort and
     * the shuffle, and must not draw from [rnd]. Held items are stable-partitioned to the end of their list before `take(budget)`
     * and the interleave: held new items follow the others within the same allowance; held due reviews are served only when no
     * other due review and no affordable new item remains (work conservation), and are otherwise omitted. Without held items
     * the queue and the draw sequence equal [build]'s.
     * [freshWeight] optionally biases the unseen shuffle without replacement, before holds and budgets. Weights must be
     * positive and finite. Null or uniform weights preserve the original draw sequence; noise=0 ignores weighting.
     */
    @Suppress("LongParameterList")
    fun plan(
        allKanji: List<String>,
        states: Map<String, SrsState>,
        now: Instant,
        newCardsRemainingToday: Int,
        limit: Int = Int.MAX_VALUE,
        noise: Double = DEFAULT_NOISE,
        rnd: Random = Random.Default,
        newEligible: Set<String>? = null,
        urgencyFactor: (String) -> Double = { 1.0 },
        hold: ((QueueItem) -> Boolean)? = null,
        freshWeight: ((String) -> Double)? = null,
    ): QueuePlan {
        val due = byUrgency(dueItems(allKanji, states, now), now, noise, rnd, urgencyFactor)
        val budget = maxOf(0, newCardsRemainingToday)
        val fresh = freshItems(allKanji, states, newEligible).let { if (noise > 0) it.shuffled(rnd) else it }
            .let { if (noise > 0) weightedFresh(it, freshWeight, rnd) else it }
            .map { QueueItem(it, states[it] ?: SrsState(), true) }
        val (heldDue, keptDue) = split(due, hold)
        val (heldNew, keptNew) = split(fresh, hold)
        val conserved = heldDue.isNotEmpty() && keptDue.isEmpty() && keptNew.take(budget).isEmpty()
        val served = if (conserved) heldDue else keptDue
        val new = (keptNew + heldNew).take(budget)
        val queue = (if (noise > 0) interleave(served, new, rnd) else served + new).take(limit)
        return QueuePlan(queue, heldDue, heldNew, conserved, (due + fresh.take(budget)).mapTo(HashSet()) { it.kanji })
    }

    private fun dueItems(allKanji: List<String>, states: Map<String, SrsState>, now: Instant): List<QueueItem> = allKanji.mapNotNull { k ->
        val s = states[k] ?: return@mapNotNull null
        if (s.phase != CardPhase.New && !s.due.isAfter(now)) QueueItem(k, s, false, dueOrigin(s)) else null
    }

    private fun freshItems(allKanji: List<String>, states: Map<String, SrsState>, newEligible: Set<String>?): List<String> =
        allKanji.filter { (newEligible == null || it in newEligible) && states[it]?.phase.let { p -> p == null || p == CardPhase.New } }

    private fun weightedFresh(items: List<String>, weight: ((String) -> Double)?, rnd: Random): List<String> {
        if (weight == null) return items
        val weighted = items.map { id ->
            val value = weight(id)
            require(value.isFinite() && value > 0.0) { "Fresh-item weight must be positive and finite: $id" }
            id to value
        }
        if (weighted.map { it.second }.distinct().size <= 1) return items
        // Independent exponential clocks give a weighted ordering without replacement.
        return weighted.map { (id, value) -> id to -ln(1.0 - rnd.nextDouble()) / value }
            .sortedBy { it.second }.map { it.first }
    }

    /** Extra practice when nothing is due: overdue, then unseen, then the soonest-due cards. Early reviews simply go through FSRS. */
    @Suppress("LongParameterList")
    fun extra(
        allKanji: List<String>,
        states: Map<String, SrsState>,
        now: Instant,
        limit: Int = 10,
        noise: Double = DEFAULT_NOISE,
        rnd: Random = Random.Default,
        newEligible: Set<String>? = null,
        newCardsLimit: Int = Int.MAX_VALUE,
    ): List<QueueItem> = extraPlan(allKanji, states, now, limit, noise, rnd, newEligible, newCardsLimit).queue

    /**
     * [extra] with an optional deferral rule (#164), mirroring [plan]: held overdue reviews go after the upcoming group unless no
     * other overdue or affordable fresh item exists (then they are served as overdue); held fresh items follow the other fresh
     * items; the upcoming group is never partitioned. `take(limit)` may leave held reviews unserved; they stay due.
     */
    @Suppress("LongParameterList")
    fun extraPlan(
        allKanji: List<String>,
        states: Map<String, SrsState>,
        now: Instant,
        limit: Int = 10,
        noise: Double = DEFAULT_NOISE,
        rnd: Random = Random.Default,
        newEligible: Set<String>? = null,
        newCardsLimit: Int = Int.MAX_VALUE,
        hold: ((QueueItem) -> Boolean)? = null,
    ): QueuePlan {
        val seen = allKanji.mapNotNull { k -> states[k]?.takeIf { it.phase != CardPhase.New }?.let { k to it } }
        val seenIds = seen.mapTo(HashSet()) { it.first }
        val overdue = byUrgency(
            seen.filter { !it.second.due.isAfter(now) }.map { QueueItem(it.first, it.second, false, QueueOrigin.ExtraOverdue) }, now, noise, rnd,
        )
        val freshLimit = maxOf(0, newCardsLimit)
        val fresh = allKanji.filter { k -> (newEligible == null || k in newEligible) && k !in seenIds }
            .let { if (noise > 0) it.shuffled(rnd) else it }
            .map { QueueItem(it, states[it] ?: SrsState(), true, QueueOrigin.ExtraFresh) }
        val upcoming = byUrgency(
            seen.filter { it.second.due.isAfter(now) }.map { QueueItem(it.first, it.second, false, QueueOrigin.ExtraUpcoming) }, now, noise, rnd,
        )
        val (heldDue, keptDue) = split(overdue, hold)
        val (heldNew, keptNew) = split(fresh, hold)
        val conserved = heldDue.isNotEmpty() && keptDue.isEmpty() && keptNew.take(freshLimit).isEmpty()
        val queue = if (conserved) {
            heldDue + (keptNew + heldNew).take(freshLimit) + upcoming
        } else {
            keptDue + (keptNew + heldNew).take(freshLimit) + upcoming + heldDue
        }.take(limit)
        val baseline = (overdue + fresh.take(freshLimit) + upcoming).take(limit).mapTo(HashSet()) { it.kanji }
        return QueuePlan(queue, heldDue, heldNew, conserved, baseline)
    }

    /** Held items first, then kept ones, each in their original order; no randomness. */
    private fun split(items: List<QueueItem>, hold: ((QueueItem) -> Boolean)?): Pair<List<QueueItem>, List<QueueItem>> =
        if (hold == null) emptyList<QueueItem>() to items else items.partition(hold)

    const val DEFAULT_NOISE = 0.3

    private fun dueOrigin(s: SrsState) = if (s.phase == CardPhase.Learning) QueueOrigin.Relearn else QueueOrigin.Due

    private fun byUrgency(items: List<QueueItem>, now: Instant, noise: Double, rnd: Random, factor: (String) -> Double = { 1.0 }): List<QueueItem> =
        items.map { it to urgency(it.state, now).let { u -> if (u > 0) u * factor(it.kanji) else u } + noise * (rnd.nextDouble() * 2 - 1) }
            .sortedByDescending { it.second }
            .map { it.first }

    /** Time overdue as a fraction of the card's own interval; negative when not yet due. */
    internal fun urgency(s: SrsState, now: Instant): Double {
        val interval = Duration.between(s.lastReview ?: s.due, s.due).seconds.coerceAtLeast(3600L)
        return Duration.between(s.due, now).seconds.toDouble() / interval
    }

    /** Random merge that keeps the relative order inside each list. */
    private fun interleave(a: List<QueueItem>, b: List<QueueItem>, rnd: Random): List<QueueItem> {
        val out = ArrayList<QueueItem>(a.size + b.size)
        var i = 0
        var j = 0
        while (i < a.size || j < b.size) {
            val takeA = if (i >= a.size) false else if (j >= b.size) true else rnd.nextInt(a.size - i + b.size - j) < a.size - i
            out += if (takeA) a[i++] else b[j++]
        }
        return out
    }
}
