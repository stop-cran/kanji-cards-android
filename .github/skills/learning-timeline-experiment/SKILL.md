---
name: learning-timeline-experiment
description: Evaluate scheduling, shared-allowance or queue-policy changes with a seeded prospective learning-timeline simulation built from a private progress export, plus learner-readable timelines reviewed by hand.
---

# Learning-timeline experiment

Use this before changing how sections share the daily new-item allowance, how queues order or space items, or how
concept/group evidence affects intake (#156, #160, #163, #164, #166). The tools only model the app; they never prove
learning outcomes. Every number they print is MODELLED unless it was counted directly from the export.

## Privacy

- A progress export is the learner's private history. Copy it read-only (phone `Download` over MTP with Windows Shell
  COM, as in the `android-crash-triage` skill) into the session's private files directory, never into the repository.
  Never modify or delete the phone's copy.
- Worlds, results, timelines and any per-item, per-date or per-session numbers derived from an export stay private.
  Only aggregate deltas and policy specifications may go into issues, comments or commits. Check `git status` before
  committing; the repository holds only the data-free tools and the synthetic fixture.

## Tools

- `tools/learning_timeline_export.py EXPORT_DIR CONTENT_DIR world.json [--window-days 28]` reads the unzipped
  export (`settings.json`, `review_log.json`, `review_state.json`, `study_sessions.json`, `grammar_responses.json`)
  and a content checkout (`kanji/`, `words/`, `grammar/`, `counters/`). It writes a "world": decks of all
  selected-repository sections that draw on the shared allowance, the states at the export cutoff, the planned
  attendance (the sessions of the last window, cycled), the allowance settings and the fitted answer models.
  Use the content commit the export was made against, or disclose the difference.
- `tools/learning_timeline_sim.py world.json --policy NAME=JSON|NAME=@file.json ... --seeds 20 --jobs 4
  --timeline PREFIX` runs each policy over the same seeds (the first is the paired baseline) and prints means,
  ranges and paired deltas. In PowerShell, prefer `NAME=@policy.json` or a small private Python driver that calls
  `run_world`, `summarize`, `paired` and `timeline`; inline JSON is mangled by native argument quoting.
- `tools/test_learning_timeline.py` builds a synthetic export and content in a temporary directory and checks the
  invariants. Run `cd tools; python -m unittest test_learning_timeline` after every engine change.
  `python test_learning_timeline.py --write-fixture DIR` writes the fixture for a manual end-to-end run.

## What the model contains

- Allowance: `total = round(base × weekday factor × backlog factor)` (`ceil` on light days), where the
  backlog factor is `clamp(2 − due/capacity, 0, 1)` and capacity comes from the observed sessions. Ordinary
  sessions take at most the remaining allowance. Extra practice is exempt from the limit, but its new items still
  charge the day's introductions, as in the app. Kana stays separate. Pending reservations
  (Listening/Reading) are modelled as 0 unless the export shows them.
- Gates: Kanji reading/draw cards after the meaning card is learned, Kanji level advancement (`advance`, an
  assumption: the export lacks the history of stack switches), Word modes after a solid prerequisite mode, Counter
  Type after a solid Choose card. Grammar uses only the exported level scope; its group readiness and guided
  locks are not modelled.
- Answers: M1 = raw FSRS retrievability; M2 (default) = per-group logistic calibration of observed answers
  against retrievability (falls back to M1 with fewer than 30 observations); M3 = M2 shifted by concept evidence
  (`ctau`). Seeds use label-derived streams so that paired policies share draws where their queues agree.
- Attendance: A1 (default) replays the observed answered caps per session; A2 empties the queues (an upper bound).
- Horizon: `cycles` × window (2 × 28 = 56 days by default; use 4 for 112 days as a sensitivity).

## Policy keys

- `allowance`: `{"policy": "P0"}` current; `P1` soft hold-back; `P2` deficit priority with `share`,
  `release_hour`, `d0`. Before `release_hour` (local time), an ordinary session in section S holds, for every
  other section W that was active within 7 days, has no introduction today, has charged fresh items eligible
  and (P2 only) whose days since its last introduction exceed S's and are at least `d0`,
  `min(max(1, floor(share × total)), eligible fresh in W)` slots. After the release hour nothing is held, so a
  single-section day remains possible. Extra practice is never held.
- `deferral`: `{"section": "counters", "hours": H, "override": o, "max_late_days": c}`. An item answered in another
  mode of the same section within H hours is deferred, unless its urgency (`overdue / interval`) reaches `o` or (when
  `max_late_days` is set) it is already at least c days overdue. Deferred new items go
  last. Deferred due reviews are served when no other due review or affordable new item remains (work
  conservation), and otherwise in extra practice through `upcoming`.
- `concept: "C1"`: concept-ordered intake (established/progressing concepts first, at most two new items per
  concept before others). `c2_shadow`: record what an interval extension would have done, never apply it; the
  applied schedule must be identical to the same policy without it (tested).
- `advance`, `answers`, `ctau`, `attendance`, `cycles`: model assumptions; vary them as sensitivities, not as
  candidate app policies.

## Procedure

1. State the question, the candidate policies with exact parameters, and the hard constraints (for example: the
   total allowance formula, reservations, gates and extra-practice exceptions unchanged).
2. Build the world; sanity-check deck counts, the sections present, and that the baseline's first days resemble the
   observed history (intake per section, session sizes). Fix adapter defects before comparing policies.
3. Run 20 paired seeds. Report means with paired ranges and how many seeds moved in the bad direction. Metrics:
   per-section `intro`, `intro_extra`, `zero_share`, `held_share`, `stale7_days`, `gap_mean`, `backlog_end`,
   `late_mean`, `lapse_exp` (modelled), `single_section_days`, `unused_per_day`; for deferral also `within24/48/72`,
   `deferred_n`, `deferred_late_mean/max`, `deferred_unresolved`. `deferred_late_*` is measured from the original
   due date at the eventual answer, so it includes later capacity delays and can exceed `max_late_days`; compare it
   with the section's `late_mean`.
   Keep each arm's effective policy JSON with its results (the CLI prints it after `##`; a custom driver must
   store it too) and quote numbers only from an arm whose recorded configuration matches the proposed
   specification. Settings passed through environment variables or defaults are not evidence of what ran.
4. Sensitivities: no `advance`, M1 and M3 answers, A2 attendance, 112 days. A choice should keep its sign
   across them; otherwise call the result inconclusive.
5. Write timelines for the baseline and the chosen combination (`--timeline` or `timeline(Sim(...).run(), name)`)
   and read them yourself. Look for repeated items, the same sentence in several modes (`↔`), empty sessions,
   sections that stop receiving new items, and what a learner would notice. Treat an empty session or another
   visible regression as an engine or policy defect: add a failing test, then fix it.
6. Report observed versus modelled separately, exact policy specifications marked as exploratory, the
   limits below and the telemetry that would have removed an assumption.

## Limits to disclose

Export settings and content are export-time hints, not historical snapshots. Random queue choices, some
successful confirmations, reservations and stack switches are not logged, so the historical queue cannot be
reconstructed; the simulation is prospective from the export cutoff. Lapses and intake are modelled. Grammar
readiness gates are absent, so Grammar intake is an upper bound. Results depend on the replayed attendance;
real attendance reacts to the schedule.
