---
name: learning-timeline-experiment
description: Evaluate scheduling, shared-allowance or queue-policy changes with a seeded prospective learning-timeline simulation built from a private progress export, plus learner-readable timelines reviewed by hand.
---

# Learning-timeline experiment

Use this before changing how sections share the daily new-item allowance, how queues order or space items, or how
concept/group evidence affects intake (#156, #160, #163, #164, #166). The tools only model the app; they never prove
learning outcomes. Every number they print is MODELLED unless it was counted directly from the export.

## Goal, deliverable and boundaries

- Goal: decide whether a candidate scheduling policy is worth proposing, by comparing it with the current policy
  on the same modelled learner, and show what a learner would notice.
- Deliverable: a run report (see "Run report and feedback") with a pass/revise/inconclusive verdict per question,
  posted as aggregates to the issue that asked the question.
- Boundaries: the export, worlds and timelines stay private; every simulated number is labelled MODELLED; the
  owner (stop-cran) decides on policies and on proposed changes to this skill. You recommend, never approve.

## Default route

This is the default; if you deviate (another horizon, seed count, input or metric), say so in the report and why.
A missing instruction is not a prohibition: use judgment where the skill is silent, and report what you chose.
The C2/c7d0 sections further down are needed only when the candidate involves C2.

1. Pre-register before any comparison (copy and fill in; keep it with the results):

   ```text
   Question: does P2 (share 0.1, d0 4) bring Counters' introductions earlier without costing total intake?
   Arms: P0 = {"allowance":{"policy":"P0"}}; CAND = {"allowance":{"policy":"P2","share":0.1,"d0":4}}
   Primary metric: counters.gap_mean (days), lower is better.   Secondary: counters.intro (count, horizon end).
   Guardrails: as in Procedure step 5.   Affected answer groups: counters, grammar.
   ```

2. Tools green and a synthetic dry run (no learner data). Every run uses a fresh directory; the tools refuse to
   overwrite a file (`--overwrite`) or to write inside a Git work tree (`--allow-repo-output`, synthetic only); the
   check resolves junctions and symbolic links first, so a link into the repository is refused too, and an
   existing target with more than one hard link is refused even with `--overwrite`.

   ```powershell
   $env:PYTHONIOENCODING = 'utf-8'; $env:PYTHONDONTWRITEBYTECODE = '1'; cd tools
   $fx = Join-Path $env:TEMP ("ltfx-" + [guid]::NewGuid().ToString('N').Substring(0, 8)); "outputs: $fx"
   python -m unittest test_learning_timeline test_c2_shadow test_c2_export_check test_c2_jvm_xcheck
   python test_learning_timeline.py --write-fixture $fx
   python learning_timeline_export.py $fx\export $fx\content $fx\world.json --utc-offset-min 0   # fixture only
   '{"allowance": {"policy": "P0"}}' | Set-Content $fx\p0.json
   '{"allowance": {"policy": "P2", "share": 0.1, "d0": 4}}' | Set-Content $fx\cand.json
   python learning_timeline_sim.py $fx\world.json --policy "P0=@$fx\p0.json" --policy "CAND=@$fx\cand.json" `
       --seeds 20 --jobs 4 --observed --timeline $fx\tl
   ```

   Without a private export, stop here: the result is a harness check, never a policy verdict (all fixture fits
   are `sparse`, so every fixture comparison is inconclusive by rule).
3. Private run: export, simulate and write timelines from the unzipped export, with every output in a new directory
   under the session's private files directory ("Privacy"), for example
   `python learning_timeline_export.py <export> <content> <private>\world.json --tz <IANA zone>`, then the
   simulator command above with `<private>\world.json` and `--timeline <private>\tl`. Pass the learner's zone, `--tz <IANA zone>` or the true
   `--utc-offset-min N`; offset 0 is for the fixture only (the release hour and local days depend on it: on the
   fixture, P2's `grammar.held_share` delta is +0.367 at offset 0 and 0 at +540). Check the exporter's provenance,
   `counter group` and `answer fit` lines ("Tools").
4. Sanity check, sensitivities, timelines and the report ("Procedure", steps 2 and 4–7).
5. If the candidate involves c7d0 (C2), cross-check the Python reference against the production evaluator
   (`c2_jvm_xcheck.py`, see "c7d0 reference evaluator and export checker").

Each sensitivity is the same pair of arms with the same override added to both, for example
`'{"allowance": {"policy": "P0"}, "answers": "M3"}'` and `'{"allowance": {"policy": "P2", "share": 0.1, "d0": 4},
"answers": "M3"}'`. A Python driver reading from stdin (`python -`) must use `jobs=1`: Windows `multiprocessing`
workers cannot re-import it, and the run hangs. Use a driver file with an `if __name__ == "__main__":` guard
for more jobs.

## When something fails

- A tool test fails: stop; the engine and the tests disagree. Fix the defect (or the test, if the test encodes a
  superseded rule) before any policy run, and mention it in the report.
- The exporter raises on an unknown Words stack or Grammar scope: do not guess the scope. Report it as a missing
  adapter feature, or extend the adapter with a test.
- The exporter prints an `answer fit` line for a group the policy affects (any fit other than `ok`): the
  comparison for that group is inconclusive. With sparse fits, M2 equals M1, so the M1 sensitivity is a no-op;
  say so rather than counting it as agreement.
- A tool prints a Python traceback on a private run: do not paste it anywhere. Tracebacks can quote item IDs,
  dates or file contents; summarise the exception type and the code location instead.
- `c2_jvm_xcheck.py` exits 1: localise the first mismatching row before trusting either side. A converter defect
  is fixed in the tool with a test; an evaluator difference is reported to the evaluator's owner, and the
  simulation counts only as evidence for decisions both evaluators agree on. Exit 2 means the run itself failed.
- `c2_export_check.py` exits 1 (check failures) or 3 (inconclusive): report the error codes and do not claim
  qualification; a status of `pass_upper_bound` only ever comes with exit 0.
- The timeline shows an empty session: compare it with the baseline timeline first. A session the candidate's
  hold emptied (`held_empty` > 0) or one that is empty only in the candidate is a policy defect (failing test, then
  fix). A session empty in both arms because nothing was eligible or due is the baseline's state: note it, it is
  not a regression. Other visible regressions (a section starved of new items, a repeated prompt) are defects too.
- You cannot finish a step (a missing tool, an unwritable file): say so in the report, continue with the remaining
  steps where that is still meaningful, and never present a partial run as a verdict.

## Run report and feedback

- Report: the question; exact merged policy JSON per arm; input provenance (export format and date, content
  commit, zone handling); OBSERVED numbers separate from MODELLED ones; verdict against the pre-registered rubric
  with seed counts; sensitivities; deviations from the default route and why; the limits below; telemetry that
  would have removed an assumption. Mark hypotheses as such.
- Problems with this skill or its tools: write each as observed → expected → proposed change with an evidence
  anchor (file:line, command and exit status, or commit), and append it to `docs/skill-lessons.md`. The owner
  records the decision there; an applied change cites its commit and test. If you may not edit the repository,
  put the entries in your report under "not saved to skill-lessons.md".
- The report contains aggregates only. Per-item, per-date or per-session details of a learner stay in the private
  report next to the world. Post to an issue only with the owner's consent, and from the owner's account.

## Privacy

- A progress export is the learner's private history. Copy it read-only (phone `Download` over MTP with Windows Shell
  COM, as in the `android-crash-triage` skill) into the session's private files directory, never into the repository.
  Never modify or delete the phone's copy.
- Worlds, results, timelines and any per-item, per-date or per-session numbers derived from an export stay private.
  Only aggregate deltas and policy specifications may go into issues, comments or commits. Check `git status` before
  committing; the repository holds only the data-free tools and the synthetic fixture.

## Tools

- Future input: the app's `scheduling_events.json` telemetry (#165) would record queue choices, holds, deferrals
  and reservations that the current export lacks. The exporter has no reader for it yet (only `c2_export_check.py`
  reads it), and the app currently writes export format 8, without it; adding that adapter is its own change.
- `tools/learning_timeline_export.py EXPORT_DIR CONTENT_DIR world.json [--window-days 28] [--tz ZONE |
  --utc-offset-min N] [--horizon-days 120]` reads the unzipped
  export (`settings.json`, `review_log.json`, `review_state.json`, `study_sessions.json`, optional
  `grammar_responses.json`) and a content checkout (`kanji/`, `words/`, `grammar/`, `counters/`). It writes a
  "world": decks of all selected-repository sections that draw on the shared allowance, the states at the cutoff,
  the planned attendance (the sessions of the last window, cycled), the allowance settings and the fitted answer
  models. Use the content commit the export was made against, or disclose the difference.
  - The cutoff (`start_ms`) is the selected source's last logged answer, not the export time: sessions that
    started after it (for example an empty session opened just before exporting) are ignored, both for the
    attendance plan and for a section's last session day.
  - Scopes are derived from the exported settings, never hard-coded: Words stacks are the session stacks starting
    with `words-` plus `wordStack` (`words-nN` cumulative by explicit `jlpt`, else the lowest level among the
    word's authored `kanji` list, as in the app, with no level when the list is empty; `words-all`;
    `words-onomatopoeia` by tag), Grammar new items follow `grammarNew:<repo>` (cumulative level,
    `unclassified`, default `all`) and Counters follow `counterScope:<repo>` (default N5). An unknown Words stack
    or Grammar scope raises before any content is read, so even an empty content checkout cannot hide it; an
    unknown `counterScope` value falls back to N5, as the app's Settings do. The Counters Home group filter
    (Everyday/Time/All) is UI saved state only, not in the export: the world models All and records that
    assumption in `counter_group` (printed by the exporter). A learner known to use a narrower group makes
    Counter comparisons inconclusive.
  - Started items the modelled content selection misses stay review-only, except items the app excludes:
    kana-only `WordReading` words and Counter states missing from the mode's deck (deleted cards, or an all-kana
    phrase in `CounterReading`) keep their state but are never served: Counter decks already hold every
    mode-eligible card of every level, so the exclusion is per mode, not by card ID.
  - Non-New states of other repository sections the simulator does not serve (for example Reading's
    `ReadingOpenBook`; Listening excluded, as in the app's `dueCount` call) are kept as `backlog_dues`, so they
    count in the shared backlog factor. The model never answers them, so their count is held at most at its value at
    the export cutoff (an assumption: the learner keeps that section's backlog steady), and the unrounded mean
    answers of unserved sections per study day of the window (local days holding a non-Listening answer after the
    same window instant; `unserved_daily`)
    are added to later simulated study days' capacity, as the app's capacity counts them. Rest days stay at zero
    and out of the median, as in `Pacing.capacity`. The metric `ext_backlog_days` counts days on which this external
    backlog alone lowered the rounded allowance total (Off days never count); when it is positive, a comparison
    that depends on intake is inconclusive.
  - Introduction charges and last-introduction dates are derived from each log row's identity (as
    `ReviewDao.itemsIntroducedSince` groups them), even for items no deck serves any more (deleted or
    mode-ineligible Counter cards); `--observed` intake counts them too (`intro_events`).
  - History rows carry the logged grade (1..4); answer fits replay it with FSRS-5's Hard/Easy factors (`W[15]`,
    `W[16]`). The cutoff day's earlier charged introductions, external ones included, are in `charged_today` and
    consume that day's allowance in the simulation.
  - The world is written with sorted keys and sorted iteration, so its bytes do not depend on `PYTHONHASHSEED`.
  - Replayed external charges (Listening, Listening tasks, Reading) use the app's shared-introduction key: one
    Reading text answered in two modes charges once.
  - Local days and the 18:00 release hour need the learner's zone, which the export does not contain. `--tz`
    (IANA name; needs Python's `zoneinfo` data, on Windows `pip install tzdata` in a private environment) models DST
    transitions at their exact instants (an hourly scan, then bisection to the second, so half-hour transitions such
    as Lord Howe's are not delayed); otherwise one fixed offset is used (`--utc-offset-min`, else this machine's) and the
    exporter prints a disclosure. State which one you used.
  - `fit_answers` reports `fit` per answer group: `ok`, `sparse` (fewer than 30 observations), `unstable` (the
    Newton fit did not converge in step and gradient, produced a non-finite value or a coefficient beyond ±20) or
    `default`. Non-`ok` groups fall back to M1 (`a = 0`, `b = 1`) and the exporter lists unstable groups; an unstable
    fit in a group a policy affects makes that comparison inconclusive.
  - `--observed` on the simulator prints OBSERVED metrics with the same definitions (per-section intake, reviews,
    introduction gaps, stale days, single-section days, Counter cross-mode rates) over the window before the
    cutoff. Lapses, lateness and backlog are not observable from the export.
- `tools/learning_timeline_sim.py world.json --policy NAME=JSON|NAME=@file.json ... --seeds 20 --jobs 4
  --timeline PREFIX` runs each policy over the same seeds (the first is the paired baseline) and prints means,
  ranges and paired deltas. In PowerShell, prefer `NAME=@policy.json` or a small private Python driver that calls
  `run_world`, `summarize`, `paired` and `timeline`; inline JSON is mangled by native argument quoting. `--jobs` uses `multiprocessing`: on Windows a driver must
  call `run_world` under `if __name__ == "__main__":`, or every worker re-imports and re-runs the driver.
- `tools/test_learning_timeline.py` builds a synthetic export and content in a temporary directory and checks the
  invariants. Run `cd tools; python -m unittest test_learning_timeline` after every engine change.
  `python test_learning_timeline.py --write-fixture DIR` writes the fixture for a manual end-to-end run.

## What the model contains

- Allowance: `total = round(base × weekday factor × backlog factor)` (half up, as the app's `roundToInt`; `ceil` on
  light days), where the
  backlog factor is `clamp(2 − due/capacity, 0, 1)` and capacity comes from the observed sessions. Ordinary
  sessions take at most the remaining allowance. Extra practice is exempt from the limit, but its new items still
  charge the day's introductions, as in the app. Kana stays separate. Listening, Listening-task and Reading
  reservations are not modelled as sections: their observed charges are replayed at their logged times
  (`external_intros`) and count against the same day's allowance.
- Gates: Kanji reading/draw cards after the meaning card is learned, Kanji level advancement (`advance`, an
  assumption: the export lacks the history of stack switches), Word modes after a solid prerequisite mode, Counter
  Type after a solid Choose card. Grammar uses only the exported level scope; its group readiness and guided
  locks are not modelled.
- Answers: new items and reviews less than one day after the last answer always use the group's observed `new`
  and `same_day` rates. For older reviews, M1 = raw FSRS retrievability; M2 (default) = per-group logistic
  calibration of observed answers against retrievability (falls back to M1 unless its fit is `ok`); M3 = M2
  shifted by concept evidence (`ctau`). Seeds use label-derived streams so that paired policies share draws
  where their queues agree.
- Attendance: A1 (default) replays the observed answered caps per session; A2 empties the queues (an upper bound).
- Horizon: `cycles` × window (2 × 28 = 56 days by default; use 4 for 112 days as a sensitivity).
- The baseline differs from the #160 baseline by design: #160 replayed or proxied other sections' allowance use,
  while all four allowance sections are now modelled. Compare policies only within one world and engine version
  (`POLICY_VERSION`, printed in the CLI header; ltsim-3 changed the session clock, allowance rounding, Reading
  charges, the cutoff and Words levels; ltsim-4 replays Hard grades, seeds the cutoff day's charges, processes
  external charges and probes in time order between answers, expires concept evidence by instant and requires
  D+1 for C2 qualification; ltsim-5 counts unserved sections' dues in the backlog; ltsim-6 caps that backlog at its
  cutoff count, adds unserved answers to capacity and charges deleted items from the log; ltsim-7 adds them only to
  study days, per study day, and counts `ext_backlog_days` by the rounded allowance, so earlier baselines are
  not comparable).
- Event order: external charges and retention probes are processed in time order before each session start and
  before each answer (externals first on ties), so a session delayed by its predecessor sees every earlier charge and
  a probe never sees a later answer. Concept evidence is cached per local day but expires at the instant its oldest
  answer leaves the 21-day window.

## Policy keys

Every key has an explicit default in `DEFAULT_POLICY` (including `"advance": false`). `merged` fills and validates
the nested keys too: missing P1/P2 parameters from `P2_DEFAULTS` (`share` 0.2, `release_hour` 18, `d0` 4,
`protect` null, `floor` 0); `deferral` needs `section` and `hours` and defaults `override` 0.5 and
`max_late_days` null; `c7d0` defaults to `{"arm": "shadow", "legacy_verified": false}`, and `"arm": "applied"`
requires `"fuzz": true`. `evidence` accepts only `E` and `D` (missing ones keep their defaults), `c2_shadow` needs
exactly `E`, `D`, `m` and `addcap`, and `concept` is null or `"C1"`. Unknown keys at any level, non-object nested
values, unknown `protect` sections and unsound combinations raise, and so do invalid values: flags (`advance`,
`fuzz`, `legacy_verified`) must be booleans, numbers finite, `share` in (0, 1], `release_hour` an integer 0–23,
counts (`E`, `D`, `floor`, `cycles`) integers in range, `deferral.section` an allowance section with positive
`hours` and `override`; under `P0` the only allowance key is `policy`. Record the merged
policy (the CLI prints it after `##`), not the input. Policy names that are equal ignoring case are rejected (their timeline files would alias on Windows).

- `allowance`: `{"policy": "P0"}` current; `P1` soft hold-back; `P2` deficit priority with `share`,
  `release_hour`, `d0`. Before `release_hour` (local time), an ordinary session in section S holds, for every
  other section W that was active within 7 days, has no introduction today, has chargeable fresh items eligible
  and (P2 only) whose days since its last introduction exceed S's and are at least `d0`,
  `min(max(1, floor(share × total)), eligibleFresh(W))` slots. After the release hour nothing is held, so a
  single-section day remains possible. Extra practice is never held.
  - "Active" means a session of W (any kind, including extra practice and empty sessions) started today or on one
    of the previous 7 local dates: `0 ≤ today − lastSessionDay(W) ≤ 7`.
  - A section that never introduced anything has an infinite gap. A never-introduced W is therefore protected
    when S has introduced something, but not when S has never introduced either (equal gaps).
  - `eligibleFresh(W)` is the number of distinct uncharged charge keys among W's currently eligible fresh items in
    its used decks, computed once per session (items sharing a charge, such as one kanji's Quiz and Draw cards,
    count once).
  - `protect`: the sections W that may be protected (`null` = every other allowance section). Names outside
    `allowance_sections` raise in `merged`, before any run. S itself can be any section.
  - `floor`: when the hold would leave an ordinary session with eligible fresh items completely empty (nothing due
    either), serve `min(remaining, floor)` fresh items instead (`0` = off). Metric `held_empty` counts ordinary
    sessions that the hold emptied: held, no answer, and the hold took slots that were left; sessions with an
    answer cap of 0 are excluded, as they are empty in every arm. The rubric's "no session is emptied" guardrail
    requires it to be zero.
- `deferral`: `{"section": "counters", "hours": H, "override": o, "max_late_days": c}`. An item answered in another
  mode of the same section within H hours is held, unless its urgency (`overdue / interval`) reaches `o` or (when
  `max_late_days` is set) it is already at least c days overdue. The override and cap apply in extra practice too.
  - Ordinary sessions: held new items go after the kept new items (inside the budget). Held due reviews are served
    when the queue, as built, has no kept due review and no affordable kept new item (work conservation, decided
    once when the queue is built); otherwise they are omitted and stay due.
  - Extra practice: the queue is kept due, kept fresh, held fresh, upcoming (not partitioned), held due, then
    `take(limit)`. Exception (work conservation): with no kept due review and no kept fresh item, the held due
    reviews come first. Truncation can leave held items unserved, and they stay due.
  - Per session, `info.deferred` counts the items finally omitted because they were held: a held due review not in
    the queue, or a held new item not in the queue that would have fitted the budget without the hold. Held items
    served later in the same session are not deferrals.
  - Run metrics follow the omitted due reviews only (omitted new items stay unintroduced): `deferred_n` is the
    number of them eventually answered, `deferred_late_*` their lateness at that answer, and `deferred_unresolved`
    those still unanswered at the end.
- `concept: "C1"`: concept-ordered intake (established/progressing concepts first, at most two new items per
  concept before others). `c2_shadow`: record what an interval extension would have done, never apply it; the
  applied schedule must be identical to the same policy without it (tested).
- `c7d0: {"arm": "shadow"|"applied", "legacy_verified": false}` (ltsim-2): the approved #162 C2 interval decision
  (`tools/c2_shadow.py`). `shadow` records the decision on every Grammar/Counters Good review and must leave the
  schedule byte-identical to the baseline (the driver must check this per seed). `applied` moves the due date by `dc`
  on `el` decisions; it is a TEST-ONLY counterfactual, never an app policy, because the app stays shadow-only.
  `legacy_verified: true` treats pre-telemetry history as verified (G2/O7 forbid this in the app): use it only as
  a sensitivity bound. `fuzz: true` uses the app's FSRS interval fuzz (`fuzzed`, needed for `bd`/`dc` parity);
  `applied` requires it, because `dc` is computed from fuzzed intervals and an unfuzzed run would move dues by a
  different amount than the reported `dc`.
  Metrics: status/reason distributions, mean `dc`/`ef`, `concept_repeat`, modelled qualification (`qual_dates`,
  `eval_rows`, `eval_el`, `o6_day`; a date qualifies only when its UTC window through D+1 lies inside the modelled
  run; the model has no ledger gaps, overflow or zone changes, so it is an upper
  bound), and telemetry events/bytes per day with a session, against the 40 000-event retention. The bytes count
  `shadow_capture`, `shadow_concept` and `session_start` rows only, not `answered_attempt`: a lower bound.
  C2 decision dates are UTC dates and spacing is elapsed time (>= 24 h), never the learner's local day (owner
  decision, #165 comment 7489844620); learner-facing daily limits keep the local day. Qualification uses UTC dates
  too (owner decision, 2026-12-09): the model groups answers by the UTC date of their instant, and
  `c2_export_check.py` groups rows by the UTC date of `atMs` and checks the local-dated ledger conservatively (below).
  Concept mapping in the world: one
  Counter concept per counter file; one Grammar concept per introduction group, with `FACET_SPLIT_GROUPS`
  (`ofm-scenes`) split into `<group>#<facetId>`; exercises outside every group are unmapped (`u`). This approximates
  the reviewed `:core:conceptReview` artifact; disclose any difference.
- Sanity metrics (all MODELLED):
  - `backlog_mean`: mean, over the simulated days *with a session*, of overdue started items at the day's first
    session (per section and total); days without a session are not sampled. Use it, not `backlog_end`, as the
    backlog guardrail: a policy that pushes dues past the horizon lowers `backlog_end` without lowering the work
    carried during the run (tested). `backlog_end` and `due_next28` (started items due in the 28 days after it,
    the workload a postponement defers) are measured at the nominal horizon (cutoff + cycles × window), or at the
    last event if a cycled session ran past it.
  - `probeN` (per section) and `gc.probeN` (Grammar+Counters, item-weighted): fixed-time retention probes at cutoff
    + 28, 56, ... days. The cohort (items started at the cutoff) and the probe times are policy-independent; each
    value is 100 × the mean modelled P(correct) from the item's state at that time, without an answer or a state
    change, and without M3's concept shift. It is a model output, not a measured retention.
  - `repetitive` (Grammar+Counters; per section `rep24`, `rep_est`): `rep24` counts recorded review answers of an
    item already answered in the previous 24 h (same-session re-asks) plus unrecorded same-session confirmations;
    `rep_est` counts the other recorded review answers whose concept is already established (`est`) at answer time
    under the run's `evidence` (default E 3, D 2, the #160 thresholds). Compare `rep_est` only between arms with
    equal `evidence`. Lower is better.
  - Other definitions: `intro`/`intro_total` count the modelled sections' charged introductions, not the replayed
    external charges; `lapse_exp` is Σ(1 − p) over review answers at least one day after the previous answer (an
    expected count, not FSRS lapses); `single_section_days` counts days on which exactly one modelled section
    introduced something (other sections may still have reviewed).
  - `gap_mean`/`stale7_days`: a section's gaps run from its last introduction before the cutoff, or from the first
    simulated session day when it has none, so complete starvation shows growing gaps rather than 0;
    `never_intro` = 1 flags a section with no introduction before or during the run (observed: in the window).
    A candidate that raises a section's `never_intro` fails the starvation check whatever its `gap_mean`.
  - Timelines list same-session confirmations, which the app does not record, as `=label` at their position;
    the session header counts recorded answers and confirmations separately.
  - Timelines mark `↔` when the same item ID was answered under a different state key within 48 h. Grammar Choose
    and Type share one key, and the prompt type is not recorded, so `↔` cannot show Grammar's mode repeats.
- `advance`, `answers`, `ctau`, `attendance`, `cycles`: model assumptions; vary them as sensitivities, not as
  candidate app policies.

## c7d0 reference evaluator and export checker

- `tools/c2_shadow.py --in rows.jsonl --out decisions.jsonl` is a Python reference port of the c2s-7 decision. It
  reproduces the specification vectors (`test_c2_shadow`), but it is not implementation proof. Cross-check it
  against the production `:core` evaluator (`.\gradlew.bat -PcoreOnly :core:c2Eval -Pin=... -Pout=...`) on the
  same input rows; report every mismatch, and treat a simulation as evidence only for decisions both agree on.
  The two formats differ: the JVM driver takes integer phases (0 New, 1 Learning, 2 Review), `asOf` objects
  `{key:{stack,item,mode}, cx, atMs, id, grade, mode, production, verified}`, `targetHistory` objects
  `{mode, atMs, grade, promptType, detailOk}`, a non-null `mv` unless the mapping is unknown (an unmapped item
  under a known mapping is `u`, not `v`) and an `ambiguous` flag. Both evaluators use UTC dates and ignore `zone`
  (JVM since commit 6779d23; use an evaluator at or after it). `tools/c2_jvm_xcheck.py` captures the simulator's
  rows under the candidate's exact merged policy (`--policy @FILE`, the same JSON as the simulation arm, with its
  `c7d0` key replaced by `--arm`; omitted, a fixed `BASE_POLICY` is used, which is not your candidate). It prints
  that effective policy and the evaluator revision, converts the rows, runs the Gradle task and compares every
  decision field strictly: a missing field differs from null, a boolean from a number, and only numbers compare
  across int/float:
  `python c2_jvm_xcheck.py WORLD.json --android ANDROID_CHECKOUT [--policy @FILE] [--arm shadow|applied]
  [--seeds 0 1 2] [--zone +09:00|null] [--legacy-verified]`, with `JAVA_HOME` set to JDK 17 and `ANDROID_CHECKOUT`
  a checkout (for example a temporary `git worktree add --detach`) of the evaluator commit under test. It prints
  counts, failing fields, the first mismatching row index and the reason distribution only, so its output is safe
  to quote; exit 0 = no mismatch, 1 = mismatches, 2 = the run failed (unreadable world or policy, a world the
  simulator cannot replay, Gradle or JVM failure, a missing or non-fresh `--work` directory or checkout; JVM output rows that are not objects; the error
  names only its exception type or a fixed message, never a path or value). Run it with a non-UTC zone and with
  `null` to show the result does not depend on `zone`. `c2_shadow.py` exits 2 with only the exception type when its
  input is unreadable, a row is malformed or the output cannot be written, leaving no output file; it refuses an existing `--out` (including the input), and
  `c2_jvm_xcheck.py --work DIR` refuses existing `c2_in.jsonl`/`c2_out.jsonl` and repository paths; use a fresh
  private directory.
  `test_c2_jvm_xcheck` covers capture, conversion and the comparison rules without a JVM; the end-to-end
  comparison needs the JVM and is not part of the unit tests.
- `tools/c2_export_check.py EXPORT_DIR [--json]` checks a format-10 export: the manifest (`eventsTruncated`,
  `truncatedBeforeId`), `shadow_capture`/`shadow_concept` payload ranges and byte bounds, one concept row per
  covered Grammar/Counters review (duplicates block every date they touch), pair and session sequencing (rows
  without a `sessionId` fail), attribution of each row to its review's source/domain and the capture's `mv`, ledger
  row types (invalid or repeated dates are never clean), exact integer types, and per-source, per-domain
  qualification from `scheduling_ledger.json`. It prints aggregates, enum fields, ordinals and fixed error codes
  only, never raw payload values, source names or paths (strata are numbered `s1..sN`, with `p1`/`m1` ordinals for
  `pv`/`mv`), so its output is safe to quote. Qualification is an upper
  bound (`replay_unchecked`): it does not replay decisions. It groups rows by the UTC date of their `atMs`
  (`date_basis: utc`); because the ledger records local dates, a UTC date D qualifies only if the ledger dates
  [D-24, D+2] are all clean (the UTC window [D-23, D+1] under any zone within ±14 h), and a row or covered
  review without a valid instant is a check failure. After truncation, D qualifies only if its UTC window starts
  at or after the first retained event. Exit 0 = no check failure (status `pass_upper_bound` or `fail`), 1 = check
  failures (never a pass; a manifest failure is a check failure), 3 = inconclusive without check failures (missing
  ledger file, no evaluable rows, or truncation that removed the windows that could have qualified), 2 = usage
  (including an EXPORT_DIR that is not a directory).
  Duplicate review ids, duplicate events, non-integer ids/sequences/grades, rows whose attempt, concept and review
  instants fall on different UTC dates or name different sessions, events (of any kind) without a valid instant, and
  inverted ledger gaps are check failures, as are ledger date rows whose optional `ls`/`lb`/`tl` are not counts.
  An unreadable or wrongly shaped file prints only `input failure:` with a fixed code (`input.unreadable`,
  `input.shape`, also for a present file holding JSON null, `input.ledger` for a present ledger of another shape, `input.ledger_state` unless both
  `coverageStart` and `prunedThrough` are present and each is null or an ISO date, or `input.malformed` plus an
  exception type name), never a value, traceback or path, and exits 1. Run it on synthetic emulator exports first;
  on a learner export, keep the export private and quote only the aggregates. The ledger layout it reads
  (`{state: {coverageStart, prunedThrough}, rows: [...]}`) is documented in its docstring and must match the app's
  `scheduling_ledger.json`; `tools/test_c2_export_check.py` covers it with synthetic exports.
- Learner exports older than format 10 have no shadow telemetry: real-history qualification and G2 are then
  impossible, and only modelled qualification can be reported. The app currently writes format 8, so every
  format-10 check so far used synthetic exports.

## Stable ties and seeds

Paired arms must make identical choices wherever their queues agree. Plan events are sorted by (time, kind) with
external charges first; due lists by (due, key); queue ordering is a stable sort on urgency plus seeded noise; C1
ties use `h01("tie", seed, key, id)`; the fresh shuffle uses `Rng("queue", seed, session)`; answers use
`h01("ans", seed, key, id, ordinal)`; held sections are visited in `allowance_sections` order. Do not introduce
unseeded randomness, set iteration or dictionary order into choices. Session streams are indexed by event (external
charges included) and answer draws by the item's answer ordinal, so arms whose queues diverge and later reconverge
need not draw the same outcomes again.

## Procedure

1. State the question, the candidate policies with exact parameters, and the hard constraints (for example: the
   total allowance formula, reservations, gates and extra-practice exceptions unchanged).
2. Build the world; sanity-check deck counts, the sections present, and that the baseline's first days resemble the
   observed history (intake per section, session sizes). Fix adapter defects before comparing policies.
3. Run 20 paired seeds. Report means with paired ranges and how many seeds moved in the bad direction. Metrics:
   per-section `intro`, `intro_extra`, `zero_share`, `held_share`, `held_empty`, `stale7_days`, `gap_mean`, `backlog_end`,
   `late_mean`, `lapse_exp` (modelled), `single_section_days`, `unused_per_day`; for deferral also `within24/48/72`,
   `deferred_n`, `deferred_late_mean/max`, `deferred_unresolved`. `deferred_late_*` is measured from the original
   due date at the eventual answer, so it includes later capacity delays and can exceed `max_late_days`; compare it
   with the section's `late_mean`.
   Keep each arm's effective policy JSON with its results (the CLI prints it after `##`; a custom driver must
   store it too) and quote numbers only from an arm whose recorded configuration matches the proposed
   specification. Settings passed through environment variables or defaults are not evidence of what ran.
4. Sensitivities, each the same pair of arms with one override added to both: `"advance": true` (the default is
   false), `"answers": "M1"` and `"M3"`, `"attendance": "A2"`, `"cycles": 4` (112 days). With sparse fits M2
   equals M1, so that sensitivity is a no-op: report it as not informative, not as agreement.
5. Verdict, with the primary metric and guardrails fixed before running (state when they were not). Apply the
   first rule that matches:
   1. Inconclusive: an affected answer group's fit is not `ok`; or fewer than 16 of 20 paired seeds improve the
      primary metric (a tie is not an improvement); or its sign (of the difference of arm means) flips in two or
      more informative sensitivities.
   2. Revise: its sign flips in exactly one informative sensitivity, or any guardrail fails.
   3. Pass: otherwise.

   Guardrails, each on the difference of arm means relative to the baseline mean (a baseline of 0 requires the
   candidate to be 0 too): total intake (`intro_total`) drops by at most 2 %; each section's `lapse_exp` rises by
   at most 5 %; `backlog_mean` rises by at most 10 % (`backlog_end` alone can hide postponed work); the candidate
   still has `single_section_days` > 0 when the baseline does; and `held_empty` is 0 in every seed.
6. Write timelines for the baseline and the chosen combination (`--timeline` or `timeline(Sim(...).run(), name)`)
   and read them yourself. Look for repeated items, the same item in several modes (`↔`, see its limit above),
   empty sessions, sections that stop receiving new items, and what a learner would notice. Treat an empty session
   or another visible regression as an engine or policy defect: add a failing test, then fix it.
7. Report observed versus modelled separately, exact policy specifications marked as exploratory, the
   limits below and the telemetry that would have removed an assumption.

## Limits to disclose

Export settings and content are export-time hints, not historical snapshots. Random queue choices, some
successful confirmations, reservations and stack switches are not logged, so the historical queue cannot be
reconstructed; the simulation is prospective from the export cutoff. Lapses and intake are modelled. Grammar
readiness gates are absent, so Grammar intake is an upper bound. Results depend on the replayed attendance;
real attendance reacts to the schedule.
