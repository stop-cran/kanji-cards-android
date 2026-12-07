package io.github.stopcran.kanji.core.srs

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.floor
import kotlin.random.Random

/**
 * The sections that compete for the selected repository's shared new-item allowance (#163). Kana has its own pool; Reading and
 * Listening only reserve slots before the sections compete. [code] is the telemetry wire value.
 */
enum class AllowanceSection(val code: String, val modes: Set<StudyMode>) {
    Kanji("kanji", setOf(StudyMode.Quiz, StudyMode.Draw, StudyMode.KanjiOn, StudyMode.KanjiKun)),
    Words(
        "words",
        setOf(
            StudyMode.WordJpEn, StudyMode.WordEnJp, StudyMode.WordReading, StudyMode.WordType, StudyMode.WordPicture,
            StudyMode.WordToPicture,
        ),
    ),
    Grammar("grammar", setOf(StudyMode.Grammar)),
    Counters(
        "counters",
        setOf(StudyMode.CounterChoose, StudyMode.CounterType, StudyMode.CounterNoun, StudyMode.CounterExpression, StudyMode.CounterReading),
    ),
    ;

    companion object {
        /** The section owning a stored mode name, or null for Kana-only, Reading and Listening modes and unknown names. */
        fun ofMode(mode: String): AllowanceSection? = entries.firstOrNull { section -> section.modes.any { it.name == mode } }
    }
}

/** Deficit-priority sharing P2 (#163), as approved on 2026-12-07. */
data class AllowancePolicy(
    val share: Double = 0.1,
    val d0: Int = 4,
    val releaseHour: Int = 18,
    val protect: Set<AllowanceSection> = setOf(AllowanceSection.Grammar, AllowanceSection.Counters),
    val floor: Int = 1,
) {
    val releaseAt: LocalTime get() = LocalTime.of(releaseHour, 0)

    /** What one protected section keeps back: a [share] of the day's total, at least one item. */
    fun perSection(total: Int): Int = maxOf(1, floor(share * total).toInt())

    companion object {
        val P2 = AllowancePolicy()
    }
}

/**
 * One section's evidence for a hold, read in the allowance snapshot: first-time introductions today and the local date of the
 * latest one (null = never), and the local date of its latest `study_sessions` row (null = none in the activity window).
 */
data class SectionActivity(val introducedToday: Int = 0, val lastIntroduced: LocalDate? = null, val lastStarted: LocalDate? = null)

/** How one competing section W was judged; [eligibleFresh] is null when it was not needed to decide. */
data class SectionHold(
    val section: AllowanceSection,
    val active: Boolean,
    val introducedToday: Int,
    val daysSinceIntroduction: Int?,
    val eligibleFresh: Int?,
    val protected: Boolean,
    val held: Int,
)

/** The requesting [section]'s share of the allowance: [available] = max(0, [remaining] − [held]). */
data class AllowanceHold(
    val section: AllowanceSection,
    val total: Int,
    val remaining: Int,
    val held: Int,
    val available: Int,
    val released: Boolean,
    val releaseAt: LocalTime,
    val others: List<SectionHold>,
    val policy: AllowancePolicy = AllowancePolicy.P2,
) {
    val protectedSections: List<AllowanceSection> get() = others.filter { it.protected }.map { it.section }

    /** The hold reduced what this start may introduce, so the learner is told why. */
    val limitsNewItems: Boolean get() = held > 0 && remaining > 0

    /** Telemetry reason code (`rsn`). */
    val reason: String get() = when {
        released -> "released"
        held > 0 -> "held"
        else -> "none"
    }

    /** The budget an otherwise empty ordinary start is rebuilt with, or null when the floor does not apply. */
    val floorBudget: Int? get() = if (held > 0 && remaining > available) minOf(remaining, policy.floor).takeIf { it > available } else null
}

/** A queue built under a hold: [budget] is the new-item budget actually used, [floorApplied] says the floor produced [queue]. */
data class HeldBuild<T>(val queue: List<T>, val budget: Int, val floorApplied: Boolean)

/** Deficit-priority sharing of the shared new-item allowance (#163). Pure: inputs come from one snapshot and one clock instant. */
object AllowanceHolds {
    /** A section is active with a session started on one of the last [ACTIVE_DAYS] + 1 local dates (today included). */
    const val ACTIVE_DAYS = 7L

    /** The local date and time of [now] in [zone], as every hold input is evaluated. */
    fun localAt(now: Instant, zone: ZoneId): LocalDateTime = now.atZone(zone).toLocalDateTime()

    /**
     * Per-section activity from per-mode evidence: [introductions] maps a stored mode name to the latest first charge it made
     * and how many of its first charges fall on today's local date; [starts] maps a mode name to its latest session start.
     * Modes outside the sections (Kana, Reading, Listening) are ignored.
     */
    fun activity(
        introductions: Map<String, Pair<Long, Int>>,
        starts: Map<String, Long>,
        zone: ZoneId,
    ): Map<AllowanceSection, SectionActivity> {
        fun date(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        val out = HashMap<AllowanceSection, SectionActivity>()
        introductions.forEach { (mode, value) ->
            val section = AllowanceSection.ofMode(mode) ?: return@forEach
            val old = out[section] ?: SectionActivity()
            val last = date(value.first)
            out[section] = old.copy(
                introducedToday = old.introducedToday + value.second,
                lastIntroduced = listOfNotNull(old.lastIntroduced, last).max(),
            )
        }
        starts.forEach { (mode, ms) ->
            val section = AllowanceSection.ofMode(mode) ?: return@forEach
            val old = out[section] ?: SectionActivity()
            out[section] = old.copy(lastStarted = listOfNotNull(old.lastStarted, date(ms)).max())
        }
        return out
    }

    fun active(activity: SectionActivity?, today: LocalDate): Boolean =
        activity?.lastStarted?.let { !it.isBefore(today.minusDays(ACTIVE_DAYS)) } == true

    private fun days(activity: SectionActivity?, today: LocalDate): Long? =
        activity?.lastIntroduced?.let { ChronoUnit.DAYS.between(it, today) }

    /**
     * Sections whose `eligibleFresh` decides whether they are protected for a start of [section] at [at]: every other condition
     * holds. Callers count only these, so a start does not pay for eligibility it cannot use.
     */
    fun candidates(
        section: AllowanceSection,
        at: LocalDateTime,
        activity: Map<AllowanceSection, SectionActivity>,
        policy: AllowancePolicy = AllowancePolicy.P2,
    ): Set<AllowanceSection> {
        if (at.toLocalTime() >= policy.releaseAt) return emptySet()
        val today = at.toLocalDate()
        val mine = days(activity[section], today)
        return AllowanceSection.entries.filterTo(LinkedHashSet()) { w ->
            val a = activity[w]
            val theirs = days(a, today)
            w != section && w in policy.protect && active(a, today) && (a?.introducedToday ?: 0) == 0 &&
                (theirs == null || theirs >= policy.d0) && longer(theirs, mine)
        }
    }

    /** `days(W) > days(S)` with never = +∞; ∞ is not longer than ∞. */
    private fun longer(theirs: Long?, mine: Long?): Boolean = when {
        theirs == null -> mine != null
        mine == null -> false
        else -> theirs > mine
    }

    /**
     * [section]'s available allowance. [remaining] already excludes Reading/Listening reservations; [eligibleFresh] holds the
     * counts of [candidates] (a missing count is treated as 0).
     */
    @Suppress("LongParameterList")
    fun evaluate(
        section: AllowanceSection,
        total: Int,
        remaining: Int,
        at: LocalDateTime,
        activity: Map<AllowanceSection, SectionActivity>,
        eligibleFresh: Map<AllowanceSection, Int>,
        policy: AllowancePolicy = AllowancePolicy.P2,
    ): AllowanceHold {
        val today = at.toLocalDate()
        val released = at.toLocalTime() >= policy.releaseAt
        val candidates = candidates(section, at, activity, policy)
        val per = policy.perSection(total)
        val others = AllowanceSection.entries.filter { it != section }.map { w ->
            val a = activity[w]
            val fresh = if (w in candidates) eligibleFresh[w] ?: 0 else null
            val protected = fresh != null && fresh > 0
            SectionHold(
                w, active(a, today), a?.introducedToday ?: 0, days(a, today)?.toInt(), fresh, protected,
                if (protected) minOf(per, fresh!!) else 0,
            )
        }
        val held = others.sumOf { it.held }
        val left = maxOf(0, remaining)
        return AllowanceHold(section, total, left, held, maxOf(0, left - held), released, policy.releaseAt, others, policy)
    }

    /**
     * Builds an ordinary start's queue under [hold] (null = not held). An empty build with the available budget is rebuilt with
     * the floor budget and the same seed, so the hold never empties a start that `remaining` would fill. Without a hold the
     * build uses [rnd] directly, exactly as before.
     */
    inline fun <T> build(
        hold: AllowanceHold?,
        remaining: Int,
        rnd: Random = Random.Default,
        build: (budget: Int, rnd: Random) -> List<T>,
    ): HeldBuild<T> {
        if (hold == null || hold.held == 0) return HeldBuild(build(remaining, rnd), remaining, false)
        val seed = rnd.nextLong()
        val queue = build(hold.available, Random(seed))
        val floor = hold.floorBudget
        if (queue.isNotEmpty() || floor == null) return HeldBuild(queue, hold.available, false)
        val floored = build(floor, Random(seed))
        return HeldBuild(floored, floor, floored.isNotEmpty())
    }
}
