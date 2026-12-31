# Skill lessons

Durable log of lessons from actual use of repo instructions, skills, review profiles and tools. Append one entry per
substantive finding; never put private learner data or private transcripts here. The repository owner decides.

Entry fields:

- **Skill**: the skill name.
- **Observed → expected → proposed**: what happened, what should have happened, the proposed change.
- **Evidence**: file:line, command with exit status, or commit.
- **Decision**: owner decision and reason (`accepted`, `rejected`, `deferred`, or `pending`).
- **Outcome**: commit and test for an applied change; otherwise the current state.
- **Later effect**: what changed in later runs, or `unknown` until observed. A merge or a static review is not a later run.

## Triage and follow-up

A worker's handoff includes feedback alongside the main result, even when nothing was observed. The coordinator asks what
was actually used, what helped or misled, and what architecture, test or development friction occurred. Separate direct
observation from read-only concerns and hypotheses; use a sanitized issue, PR, commit, or reproducible command/file anchor.
Preserve substantive reports (or a missing-report note) on the originating issue or PR before archiving the session.

- If guidance was ignored, improve compliance; don't duplicate the rule. If a tool breaks its contract, prefer a fix and
  regression test. A correct refusal is not a defect. Note transient trouble without codifying it as policy. Add, simplify
  or remove a rule in proportion to evidence and impact, not just because a worker proposed it.
- Route app architecture and testing debt to linked issues; accumulate lessons about AI assets here and batch related
  improvements in a separate issue/PR with the normal review gate. Feedback proposes; the maintainer decides. A pending
  improvement doesn't block an unrelated product PR or waive an existing boundary.
- Preserve the owner decision/reason, the actual applied or not-applied outcome, and later effect separately. At the next
  relevant real use, check earlier entries for recurrence or improvement and record the evidence; leave unknowns explicit.

Reference: [ai-knowledge skill methodology](https://github.com/stop-cran/ai-knowledge/blob/ea31327dbcb2778fabc83073bf674391a27a6285/.github/skills/skill-methodology/SKILL.md)
and [MD Reader's closeout](https://github.com/stop-cran/md-reader-android/blob/e1da21dd63054f5edef8c907ad47d80164f10920/.github/skills/coordinator/SKILL.md).

## 2026-12-12 android-emulator: TalkBack Actions control and dump-path reuse (#199)

- **Observed → expected → proposed**: #199 had to reach TalkBack's Actions control on the emulator. The skill gives no
  gesture recipe for it. Sending each pointer's movement in a separate console frame opened TalkBack's search UI instead;
  grouped console frames (all pointers in each `event send`) did. Separately, removing a shared `/sdcard` hierarchy
  dump failed with permission denied. The skill's
  dump example (`SKILL.md:38`) also pulls the file without checking for the `UI hierchary dumped to:` success line, so a
  stale file can be read. Expected the skill to route both cases. Proposed: a short TalkBack-gesture subsection with
  console transport, scaled coordinates, the grouped-frame requirement and select/activate steps; and a dump example
  that uses a unique path and checks the success line.
- **Evidence**:
  - On TalkBack 15.0.0.639625893 (API 35, AVD `M199_Pixel_7`), the private session logs
    `recheck-557738c2-three-down-*.log` and `custom-actions-open-actions-control-second-pass.log` record the Actions
    cycle.
  - `custom-actions-after-threefinger.log:37-39` (repeated in `custom-actions-after-pointer-release.log:25-27`) shows
    TalkBack recognizing a three-finger tap-and-hold and opening screen search. The log does not show how the frames
    were sent; the per-pointer-frame cause comes from the #199 task record.
  - `adb-17976.log:56` records `rm: /sdcard/m199.xml: Permission denied`.
- **Decision**: `pending`; no owner decision yet. The #199 implementer left the skill unchanged because changing it needs
  [the skill review route](../.github/instructions/skill-review.instructions.md) and is outside #199's scope.
- **Outcome**: interim notes in `.github/copilot-instructions.md` (the `/data/local/tmp` dump fallback and the #199
  Markdown note). The skill is unchanged.
- **Later effect**: unknown.

## 2026-12-09 drawing-export-review: reference-only Kanji grading sweep (#180, #187)

- **Observed → expected → proposed**: #180 used only sections 5–6 because it had no learner data. Three gaps:
  1. The skill never states the grading frame. The first sweep scaled references into canvas pixels, which
     invalidated every verdict; the learning-facet review caught it (recorded in #180 comment `7548454674`),
     not the skill.
  2. No step for reading control failures. Exact-reference controls exposed 幼/琉 `MissingHook` (#183) after
     the frame fix (in `615ad48`); in the wrong-frame run all 2117 controls were Clean (private session summary,
     not published). Exact-copy controls are not a frame check; the `午|lookalike:牛` guard checks one pair's
     expected matcher/gate behavior when 午 is swept and 牛 is in the corpus.
  3. No pointer from the skill to the sweep procedure, its definition of erroneous Clean (by candidate mode),
     or its report shape.
  Expected the skill to prevent the frame error and route a corpus sweep. Proposed a short section 5 addition
  (frame, frame check, controls before counts, production path, README link), a sweep entry point and a report
  line. The procedure stays in the README. No separate skill: the README `#broad-sweep` owns the procedure and
  the sweep frame, DESIGN section 6 the schema units; the skill only routes to them and adds what an agent must
  check before trusting counts.
- **Evidence**: #180 comments `7548454674` and `7551685124`; `KanjiGradingSweepTest` (commit `615ad48`).
- **Decision**: accepted by the owner to prevent a repeat of the #180 frame error and make the sweep route
  discoverable; see [the reconciliation plan on #187](https://github.com/stop-cran/kanji-cards-android/issues/187#issuecomment-7555693735).
- **Outcome**: skill guidance in [#188](https://github.com/stop-cran/kanji-cards-android/pull/188); no changes
  to the sweep or replay tools. The reviewed revision and usage evidence are recorded on #187.
- **Later effect**: unknown beyond the review run until the next independent synthetic sweep.

## 2026-12-09 drawing-export-review: paired replay review (#182)

- **Observed → expected → proposed**: #176 selected and inspected 53 newly clean cases manually.
  Expected a repeatable queue that also surfaces newly flagged drawings, attribution changes and known errors
  that should stay flagged. Proposed matching replay manifests, private paired sheets and explicit adjudication.
- **Evidence**: #176 comment `7530723401`; `ComparisonTest` uses synthetic inputs only.
- **Decision**: owner approved the paired comparison and independent review. No historical gate reconstruction.
- **Outcome**: `compare_replays.py` and the skill's paired workflow are implemented without changing grading.
  Independent clarity review found that a missing shell variable could silently omit the export; the example
  now sets/guards its ZIP and the CLI labels synthetic-only runs. Reference versus operational refusals are distinct.
  Linux CI exposed a font-dependent exact-RGB assertion in the new caption check. It now renders with Pillow's
  fallback font and checks caption hue after antialiasing, rather than assuming a fully covered glyph pixel.
- **Later effect**: unknown until a subsequent grading audit.

## 2026-12-09 android-emulator: shared-host validation contention (#181)

- **Observed -> expected -> proposed**: an API 35 instrumentation batch exited before any test completed
  with a startup ANR; an API 29 batch had readiness/playback timeouts and was stopped before completion.
  Several independent Gradle builds and two emulators were active, with about 0.6 GB host memory free.
  Expected attributable native results, not a successful ADB exit mistaken for test success.
  Proposed coordinating shared build/device ownership and rerunning one emulator at a time after heavy builds,
  retaining the failed runs and checking each selected test's raw status.
- **Evidence**: #181 review/validation comments; private `api35-green.txt`, `api35-system-log.txt` and
  `api29-green.txt` session artifacts. The log establishes startup ANR, not its root cause.
  The earlier unchanged-production red case completed and found the unwanted numbered label.
- **Serial-run finding**: the existing API 35 per-app locale was `[ru]`, so English selectors failed.
  After recording it and selecting `[en]` for the English harness, the three new/changed label-boundary
  cases passed; five neighboring flows reached obsolete ASCII-hyphen expectations while their resources
  used an em dash. `api35-serial.txt` and `api35-serial-en.txt` retain both failed batches.
  Use the actual resource templates for those selectors, verify the expected test locale before execution,
  and restore the original platform locale afterward; do not change production copy to match stale tests.
- **Decision**: serialize this task's reruns without changing production behavior or test timeouts;
  correct the affected harness selectors. Permanent skill guidance remains pending owner review.
- **Outcome**: failed/incomplete batches excluded from acceptance; rerun results belong to #181.
- **Later effect**: unknown until the serialized runs complete.

## 2026-12-08 drawing-export-review: recognizer precedence in gate diagnostics (#176)

- **Observed -> expected -> proposed**: final review found that Kanji replay omitted saved candidates when calling
  the updated lookalike gate. The grader still protected a target top-1 outcome, but the overlay could name a
  competitor that live checking suppressed. Expected both grade and diagnostic parity; pass the saved candidates.
- **Evidence**: `scripts/replay-src/Replay.kt` and `ReplayChecks.checkKanji` under the skill; #176 review outcome.
- **Decision**: accepted under #176's existing owner-approved target-top-1 requirement; no new grading policy.
- **Outcome**: applied with synthetic top-1, lower-ranked, null and empty-candidate checks.
  `:core:drawingReplayCheck` passes; a matcher-clean empty candidate list remains Clean when the gate is disabled.
- **Later effect**: the final 1,093-record replay retained every outcome and removed one stale competitor diagnostic.
  Historical gate membership remains unavailable.

## 2026-12-08 drawing-export-review: Kanji replay coverage (#177)

- **Observed -> expected -> proposed**: Kanji analysis required a private ad hoc harness while the reusable adapter
  skipped those records. Expected captured-reference or disclosed current-content replay, with saved candidates and
  optional LookalikeGate, not a matcher-only verdict presented as app parity. Proposed a Kanji mode and outcome aggregates.
- **Evidence**: #177; `scripts/replay-src/Replay.kt` and `ReplayChecks.kt` under the skill; `RealDrawingsTest`.
- **Decision**: accepted by the owner through the coordinator; make the repeated analysis reusable without changing grading.
- **Outcome**: implemented with captured/current provenance, explicit missing-asset gaps, nullable/empty-candidate
  parity tests and gate-only rejection. Private validation replayed 1,093 Kanji records; all six changed outcomes
  individually match existing `RealDrawingsTest` anchors. Historical gate pools and order variants remain unavailable.
  Independent output review verified all transitions and exposed ambiguous filter totals: 111 synthetic and 45 export
  exclusions had been combined. Skipped/noted totals now name their origin, with a mixed-origin regression.
- **Later effect**: unknown until a subsequent use; #176 is the next consumer.

## 2026-12-08 drawing-export-review: empty renderer annotation (#177)

- **Observed -> expected -> proposed**: `extra.splitlines()[0]` raised IndexError when an otherwise renderable record
  had no annotation (including gate-only rejection). Expected a complete tile without optional annotation.
  Proposed handling the empty list and an end-to-end rendering regression.
- **Evidence**: `RenderTest.test_empty_extra_renders_gate_only_verdict` reaches IndexError against the original renderer.
- **Decision**: accepted by the owner; fix the defective helper rather than require fabricated annotations.
- **Outcome**: applied in `scripts/render_overlay.py` with the regression in `scripts/test_tools.py`.
- **Later effect**: unknown until a subsequent use.

## 2026-12-08 drawing-export-review: synthetic routes and experiment isolation (#177)

- **Observed -> expected -> proposed**: the skill described only isolated Kana generation; Kanji used programmatic
  perturbations of vendored references. Analysis also temporarily edited the review worktree's matcher (reverted).
  Expected both evidence routes to be explicit and experimental edits isolated from the reviewed snapshot.
  Proposed a Kanji route, scratch-copy-only experiments and an aggregate report contract.
- **Evidence**: #177 records the incidents; SKILL sections 5, 6 and Failures and report contain the revised route.
- **Decision**: accepted by the owner to keep analysis separate from approved implementation and make reports repeatable.
- **Outcome**: instructions applied, including adapter-only versus runtime/device validation and synthetic evidence limits.
  Scratch-copy isolation is an operator boundary, not a tool-enforced sandbox.
- **Later effect**: unknown until a subsequent use.

## 2026-12-08 drawing-export-review: output guard checked a different path

- **Observed -> expected -> proposed**: three independent skill reviews reproduced relative replay paths writing
  inside the checkout. The guard and JavaExec resolved the same string against different working directories.
  Expected: privacy refusal before any write. Proposed: require an absolute path, resolve it once (including existing
  junctions), reject ancestors containing `.git`, pass that exact path to the writer, and test the original failure.
- **Evidence**: reviewed commit `4ae825106a08567ae2e1a6041fd8e61923d004e3`,
  `scripts/replay.init.gradle`; `ReplayGuardTest.test_relative_output_is_refused_before_writing` failed there because
  the task exited 0 and wrote 111 synthetic replays to `core/build`, then passed with the fix. No private input was used.
- **Decision**: confirmed Major; fix under the owner's instruction to reconcile reviews before merging.
  Protect other Git checkouts too; a synthetic temporary Git checkout verifies that previously unverified route.
- **Outcome**: applied in the skill's init script and renderer; `ReplayGuardTest` and `RenderTest` cover refusal.
- **Later effect**: both independent delta reviews of tree `201ae6c` found the original privacy fix sound;
  reviewer B independently ran all six adapter checks successfully from a disposable archive. #177 reran the expanded
  seven-case adapter suite, including relative/own/other-worktree and overwrite refusals, successfully.

## 2026-12-08 drawing-export-review: commands and prerequisites

- **Observed -> expected -> proposed**: angle-bracket examples were invalid PowerShell, paths were unquoted, and
  the renderer's Python/Pillow requirements and JDK discovery were missing. Expected a usable Windows route.
  Proposed: quoted variables, a real synthetic ID, JDK discovery, import preflight and dependency instructions.
- **Evidence**: clarity review of `SKILL.md` replay example at `4ae8251`; PowerShell parser errors and successful
  quoted-variable replay; renderer imports Pillow.
- **Decision**: confirmed Minor; apply under the owner's review-reconciliation instruction.
- **Outcome**: applied in `SKILL.md`; renderer requirements declared in `scripts/requirements.txt`.
- **Later effect**: delta reviews of tree `201ae6c` found the revised commands/prerequisites clear; reviewer B
  independently ran the adapter/renderer checks successfully. Phone acquisition was not exercised.

## 2026-12-08 drawing-export-review: reference and matcher scope

- **Observed -> expected -> proposed**: "exact reference" did not distinguish current from captured references;
  "raw points" could forbid the matcher's own regularisation. Matcher verdicts could be mistaken for saved
  `DrawGrader` outcomes. Expected precise evidence limits. Proposed explicit provenance and preprocessing language.
- **Evidence**: `Replay.kt` composes current references and calls the matcher, not ML Kit; DESIGN section 6.
- **Decision**: confirmed Minor; clarify without changing grading under the owner's reconciliation instruction.
- **Outcome**: applied in `SKILL.md` and typed overlay provenance; `ReplayChecks` compares against the core matcher.
  Historical-reference, ML Kit and native-renderer parity remain unclaimed.
- **Later effect**: delta reviews of tree `201ae6c` confirmed the clarified provenance and scope distinctions.
  #177 extends Kanji replay but explicitly labels its all-strokes gate experiment: accepted-card membership and
  historical cache/order-variant parity remain unclaimed.

## 2026-12-08 drawing-export-review: inventory, schema failures and adapter drift

- **Observed -> expected -> proposed**: inventory/aggregate reporting needed ad hoc code; missing strokes aborted
  the run without an ID, unknown fields/filters went unnoticed, and the adapter was not compiled in CI.
  Expected repeatable basic triage and explicit exclusions, not silent clean evidence.
  Proposed inventory/cross-tabs, typed current issues, named malformed records and warnings, core-parity checks in CI.
- **Evidence**: usage-value and methodology probes of `Replay.kt` at `4ae8251`; `ReplayChecks` synthetic ZIP cases.
- **Decision**: confirmed Minor; apply bounded diagnostic checks under the owner's reconciliation instruction.
  A complete schema validator and Kanji replay remain deferred, explicitly outside the helper's supported scope.
- **Outcome**: applied in replay and CI; `ReplayChecks` covers trace, legacy, malformed, unknown fields/IDs and core
  verdict parity. Asset loading drops empty glyphs like the app; no Android asset-loader parity is claimed.
- **Later effect**: delta reviews of tree `201ae6c` found two remaining Minor edges: unknown synthetic-only filters
  did not warn, and a duplicate ZIP basename entered aggregate totals before rejection. Both were fixed with
  `ReplayChecks` regressions: unknown-only and mixed synthetic selections, and a duplicate basename contributing
  no additional matcher-comparison row/count. The follow-up found that rejected records still inflated
  "replayed" note counts; notes now increment only after successful replay, with exact count assertions.

## 2026-12-08 drawing-export-review: overwritten outputs and unreadable sheets

- **Observed -> expected -> proposed**: replay/PNG files were silently replaced; captions and outlying geometry
  overlapped neighbouring tiles. Expected a fresh output and attributable, complete comparisons.
  Proposed overwrite refusal, measured caption wrapping, independent tiles and a labelled expanded view.
- **Evidence**: all three reviews of renderer/replay at `4ae8251`; `RenderTest` long-ID/feedback and refusal cases.
- **Decision**: confirmed Minor; apply under the owner's reconciliation instruction.
- **Outcome**: exclusive file creation, preflight refusal, complete wrapped verdicts and uniformly expanded outlier
  views applied. The drawn/reference relationship is preserved; placement errors are not fitted away.
- **Later effect**: reviewer B independently passed overwrite/caption tests on tree `201ae6c`; native/image
  equivalence remains unclaimed.

## 2026-12-08 drawing-export-review: route, run report and durable feedback

- **Observed -> expected -> proposed**: no default-route/deviation statement, failure/report contract, owner decision
  pointer or `later_effect` field. Expected a reusable handoff rather than author-session knowledge.
  Proposed short route, report/failure and feedback clauses; simplify MTP prose rather than invent a new transfer tool.
- **Evidence**: methodology/clarity review of `SKILL.md` at `4ae8251`; this log's field contract.
- **Decision**: confirmed Minor; apply under the owner's reconciliation instruction.
- **Outcome**: applied in the skill. Unknown failures remain observations; correct refusals require changed inputs,
  not weakened guards. Reports keep private record IDs/rows out of public comments.
- **Later effect**: delta review A read this log through the documented instruction/skill route and verified the
  decision, application and later-effect fields; no Major report/feedback contract defect remained.

## 2026-12-08 learning-timeline-experiment: stale JVM zone instruction

- **Observed → expected → proposed**: the skill said to pass `UTC` as the JVM zone "until the JVM evaluator also
  uses UTC dates", but the evaluator already did (commit 6779d23), so the instruction would hide a zone regression.
  It should say both evaluators ignore `zone` and show this with a non-UTC zone and `null`. Proposed: a reusable,
  data-free cross-check tool and an updated instruction.
- **Evidence**: `SKILL.md` "c7d0 reference evaluator" section before this change; JVM test
  `datesAreUtcAndZoneIsIgnoredIncludingNull` at 6779d23.
- **Decision**: accepted by the owner ("please implement necessary changes").
- **Outcome**: applied with `tools/c2_jvm_xcheck.py` and `tools/test_c2_jvm_xcheck.py`. Its first end-to-end
  run found a converter defect (unmapped rows were sent with `mv = null`, so the JVM reported `v` where the
  reference reported `u`); fixed, with the regression test `test_unmapped_rows_keep_a_known_mapping_version`.
- **Later effect**: unknown.

## 2026-12-08 learning-timeline-experiment: route and feedback destination missing

- **Observed → expected → proposed**: the runnable route started after extensive reference material, and the skill
  named no place for findings or decisions. Following the repository's skill methodology, it should state its goal,
  deliverable, boundaries and default route first, then define failure handling and the run report. Proposed: add
  those sections and this log.
- **Evidence**: `SKILL.md` "Procedure" section, previously the first actionable section.
- **Decision**: accepted by the owner.
- **Outcome**: applied in the same change; the default route was executed literally on the synthetic fixture.
- **Later effect**: unknown.

## 2026-12-09 learning-timeline-experiment: independent review of 902d23d (five facets)

Five read-only nested reviews of commit 902d23d: A and B broad (methodology and engine), C usability (literal
execution by an agent), D accuracy (each skill claim against code and tests, with synthetic probes), E privacy.
Each applied fix below has a regression test that failed before the fix. Decision for all applied entries:
accepted by the owner ("please implement necessary changes"). Outcome: applied in the commit that adds this
entry. Later effect: unknown.

### A/B methodology and engine

- **Observed → expected → proposed**: paired results reported only arm means, so a few extreme seeds could carry a
  verdict; the c2 shadow noninterference check compared aggregates of one seed; allowance rounding was half-even
  (Python `round`) where the app rounds half up; sessions could start before the previous one ended; observed gaps
  lost the last introduction before the window; out-of-scope Counter reviews were served. Expected: an
  app-equivalent baseline and per-seed evidence. Applied: `paired` reports sign counts and the relative change of
  means, per-seed byte identity of shadow runs, half-up rounding, a monotonic session clock, the pre-window
  introduction, scoped decks; engine version `ltsim-3` in the CLI header.
- **Evidence**: tests `test_paired_reports_sign_counts_and_relative_change_of_means`,
  `test_shadow_identity_is_checked_per_seed`, `test_full_day_allowance_rounds_half_up_like_kotlin`,
  `test_sessions_never_start_before_the_previous_one_ended`,
  `test_observed_gap_uses_the_last_introduction_before_the_window`,
  `test_out_of_scope_counter_reviews_are_not_served` (`tools/test_learning_timeline.py`).
- **Caveat**: these fixes shift a real-world baseline (clock, rounding, Reading charges, cutoff, Words levels,
  nominal horizon). Results from earlier engine versions are not comparable; the skill now says so.

### B zone sensitivity

- **Observed → expected → proposed**: on the synthetic fixture, P2's `grammar.held_share` delta is +0.367 at UTC
  offset 0 and 0 at +540, and `single_section_days` changes too: the release hour and local days depend on the
  zone, which the export does not contain. Expected: the zone is an explicit, disclosed input. Applied: the default
  route requires `--tz` or the true offset on private runs and quotes this example.
- **Evidence**: default route on the fixture at both offsets (exit 0; re-run after all fixes, same values).

### C usability (literal execution)

- **Observed → expected → proposed**: an agent following the skill literally found no default route, inline JSON
  mangled by PowerShell, a `python -` driver hanging with `jobs > 1`, a "no advance" sensitivity that repeated the
  default (byte-identical output), and a guardrail whose relative change depended on the method (Grammar lapse
  +5.02 % by arm means versus +6.44 % by the mean of per-seed changes; counters.intro equal in 20/20 seeds,
  gap_mean lower in 15/20). Expected: one runnable route and unambiguous rules. Applied: a pre-registration
  template, the default route with `@file` policies, the `jobs=1` rule for stdin drivers, sensitivities named by
  their actual override (`"advance": true`), guardrails on the difference of arm means, an ordered verdict rubric.
- **Evidence**: synthetic fixture runs (20 seeds); `SKILL.md` "Default route" and "Procedure" steps 4–5.

### D accuracy

- **Observed → expected → proposed**: 15 findings, reproduced with synthetic probes. Applied:
  - simulator: activity requires `0 ≤ today − last ≤ 7` (a future session counted as active); `held_empty`
    excludes answer-cap-0 sessions; `backlog_end`/`due_next28` at the nominal horizon; `merged` materializes and
    validates nested defaults, rejects unknown `protect` sections and `applied` without `fuzz` (an unfuzzed
    applied run moved a due by 25 days while reporting `dc` 24);
  - exporter: one Reading text in two modes charges once; sessions after the last answer are ignored; an unknown
    Words stack raises before content is read; Words levels use the authored `kanji` list;
  - `c2_jvm_xcheck.py`: runs the candidate's own merged policy (`--policy`), prints it and the evaluator revision,
    compares fields strictly (missing ≠ null, boolean ≠ number) and exits 2, not 1, when the run itself fails.
    The strict rerun exposed a real defect in the Python reference: a history row with an invalid prompt type must
    yield `tu` (spec §5.2). Fixed; seeds 0–4, both arms, zone `+09:00` and `null`: 329 rows, 0 mismatches;
  - `c2_export_check.py`: requires captures, never passes with check failures, numbers strata `s1..sN` so distinct
    sources no longer overwrite each other, and reports truncation that prevents qualification as inconclusive;
  - skill text: M1/M2/M3 apply to older reviews only; definitions of `deferred_*`, `intro_total`, `lapse_exp`,
    `single_section_days`, `backlog_mean`, `rep_est` (depends on `evidence`) and `↔` (item ID, not sentence); the
    extra-practice deferral exception; export-format and telemetry-adapter status; an ordered rubric.
- **Evidence**: tests `test_sessions_after_the_cutoff_are_not_activity`,
  `test_held_empty_counts_only_sessions_that_would_have_answered`, `test_end_metrics_use_the_nominal_horizon`,
  `test_merged_records_nested_defaults_and_rejects_unsound_combinations`,
  `test_reading_texts_in_two_modes_charge_once`, `test_word_level_fallback_uses_the_authored_kanji_list`,
  `test_unknown_word_stack_raises_without_word_content`, `test_history_without_a_valid_prompt_type_is_unknown`,
  `test_compare_requires_present_fields_of_the_same_type`, `test_unreadable_inputs_exit_2_not_1`,
  `test_main_runs_and_reports_the_given_policy`, `test_concept_rows_need_one_valid_capture`,
  `test_failures_never_pass`, `test_distinct_sources_are_distinct_strata_without_naming_them`,
  `test_truncation_that_prevents_qualification_is_inconclusive`.
- **Owner decision (2026-12-09, accepted: "Also agree with the decision")**: qualification uses UTC dates like C2
  decisions. Outcome: the simulator groups c7d0 qualification by the UTC day of each answer; `c2_export_check.py`
  groups by the UTC date of `atMs` (`date_basis: utc`), requires clean local ledger dates [D-24, D+2] for a UTC
  date D (conservative for zones within ±14 h; one blocked local date now blocks 27 instead of 25 candidate dates),
  and counts rows without a valid instant as failures. Tests: `test_c7d0_qualification_groups_by_utc_day_of_the_answer`,
  `test_qualification_groups_by_utc_date_of_the_instant`, `test_midnight_crossing_answer_lands_on_its_utc_date`,
  `test_row_without_a_valid_instant_is_a_failure_not_a_date`, `test_overflow_or_zone_change_blocks_window`.

### E privacy

- **Observed → expected → proposed**: the export checker could echo unvalidated payload values and arbitrary
  `kind` strings; the JVM cross-check could relay child-process output; the tools could overwrite files or write
  derived worlds inside the repository; tracebacks can quote item IDs. Expected: output that is safe to quote by
  construction. Applied: whitelisted kinds and validated fields only, no child output on JVM failure,
  `--overwrite`/`--allow-repo-output` guards, and a skill rule to summarise rather than paste tracebacks.
- **Evidence**: tests `test_unvalidated_values_are_not_echoed`,
  `test_payload_and_sequence_violations_are_codes_not_values`, `test_jvm_failure_does_not_echo_child_output`,
  `test_outputs_refuse_overwrites_and_the_repository`.

## 2026-12-09 learning-timeline-experiment: final pre-merge review of b5b519f

Two read-only nested reviews of commit b5b519f with synthetic probes: the C2 tools, and the timeline simulator with
its exporter. Decision: accepted by the owner ("please reconcile all remaining reviews, continue review cycles until
the PR is ready for merge"). Outcome: applied in the commit that adds this entry; each item has a regression test,
and those for the simulator and exporter failed against b5b519f's code (except the guard, duplicate-name, probe,
shadow-comparison and never-introducing tests, which were not shown to fail first). Later effect: unknown.

### C2 tools

- **Observed → expected → proposed**: `c2_export_check.py` passed a ledger without counts or with duplicate dates,
  counted a duplicate concept row on another UTC date, attributed Grammar captures to Counters or another source,
  pooled coverage of two sources, skipped invalid instants and unbound (`sessionId` null) rows, compared the UTC
  truncation cutoff with a local ledger date, echoed `mv` values in stratum names and accepted booleans or floats
  as integers; `c2_shadow.py --in X --out X` truncated its input; `c2_jvm_xcheck.py` echoed paths and overwrote
  `--work` files. Expected: missing or ambiguous evidence is never clean, and output is safe to quote. Applied:
  complete ledger schema, duplicates block every touched date, source/domain/`mv` attribution, per-(source, domain)
  coverage, all instants validated, unbound rows fail, truncation against the UTC window, ordinal names, exact
  integer types, refusal of existing outputs, fixed error codes.
- **Evidence**: `tools/test_c2_export_check.py` (`test_incomplete_ledger_rows_are_failures_not_clean_dates`,
  `test_duplicate_concept_row_is_a_failure_and_blocks_every_date_it_touches`,
  `test_capture_must_match_its_review_and_concept`, `test_coverage_is_isolated_per_source`,
  `test_every_covered_instant_is_validated`, `test_unbound_concept_and_attempt_rows_are_failures`,
  `test_truncation_cutoff_is_compared_with_the_utc_window`,
  `test_valid_payload_values_are_not_echoed_in_strata_names`, `test_numeric_fields_need_exact_types`),
  `test_c2_shadow.test_output_never_replaces_its_input_or_an_existing_file`,
  `test_c2_jvm_xcheck.test_existing_work_files_are_not_overwritten`.

### Timeline simulator and exporter

- **Observed → expected → proposed**: a junction into the work tree passed the output guard (privacy blocker);
  the cutoff day's earlier introductions did not consume its allowance; a delayed session ran before an earlier
  external charge; retention probes used states after later answers; concept evidence stayed cached past its
  21-day window; Hard answers were replayed as Good; excluded items (kana-only `WordReading`, deleted counters)
  returned as active reviews; the Counters group was silently All; a never-introducing section reported gap 0;
  C2 qualification ignored D+1; the shadow comparison also removed an applied c7d0 arm; nested policy keys were
  not validated; duplicate policy names overwrote timelines; timelines omitted confirmations; scopes were checked
  after malformed content; DST transitions were found to the hour; world bytes depended on `PYTHONHASHSEED`.
  Expected: an app-equivalent, chronological and reproducible model. Applied: engine version `ltsim-4` with each
  fix; `counter_group` disclosed in the world; `never_intro` metric and gaps from the first simulated day.
- **Evidence**: `tools/test_learning_timeline.py` (`test_guard_follows_junctions_into_the_work_tree`,
  `test_cutoff_day_charges_consume_the_first_days_allowance`, `test_external_charges_precede_a_delayed_session`,
  `test_fallback_keeps_excluded_states_out_of_active_decks`, `test_world_discloses_the_assumed_counter_group`,
  `test_evidence_expires_by_instant_within_a_day`, `test_probes_use_the_state_at_the_probe_instant`,
  `test_shadow_comparison_keeps_an_applied_c7d0_arm`, `test_nested_policy_keys_and_values_are_validated`,
  `test_hard_grades_use_fsrs_hard_factors`, `test_never_introducing_section_is_flagged`,
  `test_exact_dst_transition_instant` (needs `tzdata`), `test_duplicate_policy_names_are_rejected`,
  `test_timelines_list_unrecorded_confirmations`, `test_scopes_are_validated_before_content_is_read`,
  `test_world_bytes_do_not_depend_on_the_hash_seed`).
- **Caveat**: ltsim-4 changes baselines (Hard grades, cutoff-day charges, event order); earlier results are not
  comparable. The Counters group remains an assumption until the export records it.
## Re-review of 761d30c (PR #167)

### C2 export checker and JVM cross-check

- **Observed → expected → proposed**: duplicate review ids collapsed silently; bool/float values passed as integer
  ids, sequences, grades and `truncatedBeforeId`; a concept row's instant was never compared with its attempt and
  review; a covered review with a non-string `sourceId` blocked nothing; duplicate events and inverted ledger gaps
  were accepted; review sessions were not compared; `c2_jvm_xcheck` printed paths and exited 1 for work-directory
  and launch failures. Expected: each is a check failure, and launch failures exit 2 without paths. Applied as such;
  the skill's exit-code text now says a manifest failure is a check failure (exit 1).
- **Evidence**: `tools/test_c2_export_check.py` (duplicate ids, exact integer types, instant and session mismatches,
  non-string source, duplicate events, inverted gap), `tools/test_c2_jvm_xcheck.py`
  (`test_existing_work_files_are_not_overwritten`, `test_missing_work_or_android_exits_2_without_paths`).

### Timeline simulator and exporter

- **Observed → expected → proposed**: a hard-linked existing output let `--overwrite` write into the repository
  (privacy blocker); Reading (`ReadingOpenBook`) dues, which the app's `ReviewDao.dueCount` counts, were dropped
  from the shared backlog; the Counter fallback revived mode-ineligible states (all-kana `CounterReading`); nested
  policy values (unknown deferral section, negative share or evidence, string flags) were accepted. Applied:
  multi-link targets are refused; unserved sections' dues are kept as `backlog_dues` (engine `ltsim-5`); a missing
  Counter state is never served; `merged` validates values.
- **Evidence**: `tools/test_learning_timeline.py` (`test_guard_refuses_hard_linked_outputs`,
  `test_unserved_section_states_count_in_the_shared_backlog`, `test_fallback_skips_mode_ineligible_counter_reviews`,
  `test_nested_policy_values_are_validated`).
- **Caveat**: ltsim-5 changes baselines for learners with Reading backlog; `backlog_dues` are never answered in the
  model, so that backlog is an upper bound, identical across arms.

## Re-review of d015fe9 (PR #167)

### C2 export checker

- **Observed → expected → proposed**: an invalid `answered_attempt` (or `session_start`/`shadow_capture`) instant
  still qualified, because the date comparison skipped `None`; malformed input (an invalid `coverageStart`, a file
  replaced by a directory, non-object rows, a list `sessionId`) crashed with tracebacks that quoted values or paths.
  Expected: check failures and code-only output. Applied: every event's instant is validated (`<kind>.at_ms`); file
  loads and shapes raise fixed `input.*` codes; `main` prints only the code or exception type and exits 1.
- **Evidence**: `tools/test_c2_export_check.py` (`test_invalid_event_instants_never_qualify`,
  `test_malformed_input_prints_only_a_code`).

### Timeline simulator and exporter

- **Observed → expected → proposed**: the never-answered Reading backlog grew until the backlog factor was zero in
  every arm, and simulated capacity lost Reading answers, so comparisons read "no difference"; answers of deleted or
  mode-ineligible Counter cards lost their charges and last-introduction dates; `CounterReading` eligibility lacked
  the app's NFKC normalisation; P0 accepted unvalidated hold parameters. Applied (engine `ltsim-6`): the external
  backlog is held at its cutoff count, `unserved_daily` joins capacity, `ext_backlog_days` flags days the external
  backlog alone lowered the factor (inconclusive when positive); charges come from log identities; NFKC kana check;
  P0 rejects other allowance keys.
- **Evidence**: `tools/test_learning_timeline.py` (`test_unserved_backlog_is_held_at_its_cutoff_count`,
  `test_unserved_answers_count_in_later_capacity`, `test_answers_of_deleted_counters_still_charge`,
  `test_counter_reading_normalizes_kana_like_the_app`, `test_p0_rejects_hold_parameters`).
- **Caveat**: holding the external backlog at its cutoff count is an assumption; it is disclosed and flagged rather
  than modelled.

## Re-review of 9a37497 (PR #167)

### C2 tools

- **Observed → expected → proposed**: a falsy or missing `prunedThrough` read as "no pruning" and still gave
  `pass_upper_bound`; a present but malformed ledger (bad state date, string row, invalid date, list) exited 3 as
  "missing" although the docs promised `input failure:` and exit 1; ledger `ls`/`lb`/`tl` were never type-checked;
  `c2_jvm_xcheck` replayed the world outside its redacted boundary (a traceback quoted the world `format`; a list
  `--policy` gave a TypeError traceback, exit 1); `c2_shadow` printed input paths and row values in tracebacks.
  Applied: both ledger state keys are required and each is null or an ISO date (`input.ledger_state`); a present
  ledger of another shape is `input.ledger`, exit 1; exit 3 is only for a missing ledger file; a non-directory
  EXPORT_DIR is a usage error (exit 2); `ls`/`lb`/`tl` must be counts (`ledger.row`); `c2_jvm_xcheck` and
  `c2_shadow` print only exception types and exit 2, and `c2_shadow` writes no output on failure.
- **Evidence**: `tools/test_c2_export_check.py` (`test_malformed_input_prints_only_a_code`),
  `tools/test_c2_jvm_xcheck.py` (`test_unreplayable_world_exits_2_with_the_type_only`),
  `tools/test_c2_shadow.py` (`test_io_and_row_errors_print_the_type_only`).
- **Open**: whether lossy-session or target dates (`ls`/`lb`/`tl`) should block qualification is not specified;
  they are type-checked only.

### Timeline simulator and exporter

- **Observed → expected → proposed**: unserved answers were added to every simulated day, so rest days entered the
  capacity median and lowered it; the exporter divided them by calendar days and rounded half-to-even to an
  integer, so a light Reading habit vanished; `ext_backlog_days` flagged Off days and days whose rounded total did
  not change; the kana check stripped U+0085, which Kotlin does not treat as whitespace. Applied (engine
  `ltsim-7`): unrounded answers per study day, added only to simulated study days; the metric compares rounded
  totals and skips Off days; whitespace follows Kotlin `Char.isWhitespace`.
- **Evidence**: `tools/test_learning_timeline.py` (`test_unserved_answers_never_lower_capacity`,
  `test_ext_backlog_days_count_only_a_changed_allowance`, `test_counter_reading_whitespace_follows_kotlin`).

## Re-review of d8b9301 (PR #167)

### C2 tools

- **Observed → expected → proposed**: a present input file holding JSON `null` read as a missing file (ledger exit 3,
  events or review log empty); JVM output rows that were not objects escaped the redacted boundary with a traceback;
  `c2_shadow` wrote rows one by one, so a failed write left a partial output file; the export checker's docstring
  still said exit 3 covers an unrecognised ledger. Applied: a present `null` file is `input.shape`, exit 1;
  non-object JVM rows exit 2 with a fixed message; `c2_shadow` encodes everything first and removes only a file it
  created when the write fails; docstring aligned.
- **Evidence**: `tools/test_c2_export_check.py` (`test_malformed_input_prints_only_a_code`),
  `tools/test_c2_jvm_xcheck.py` (`test_non_object_jvm_rows_exit_2_without_a_traceback`),
  `tools/test_c2_shadow.py` (`test_a_failed_write_leaves_no_partial_output`).

### Timeline simulator and exporter

- **Observed → expected → proposed**: `unserved_daily` counted answers after the window instant but excluded the
  whole boundary local day from its study-day denominator, so one boundary-day answer over two study days gave 1.0
  instead of 0.5; it was still rounded to three decimals despite the docs; policy names differing only in case
  aliased one timeline file on Windows. Applied: the denominator is the set of local days of the same
  instant-filtered non-Listening answers, the mean is unrounded, and names are compared case-insensitively.
- **Evidence**: `tools/test_learning_timeline.py` (`test_unserved_daily_uses_the_same_window_for_days_and_answers`,
  `test_policy_names_differing_only_in_case_are_rejected`).
- **Not changed**: the exporter and simulator CLIs still let exception messages (scope names, paths) reach the
  terminal; SKILL.md tells operators not to repost tracebacks. Hardening them like the C2 tools is optional.
