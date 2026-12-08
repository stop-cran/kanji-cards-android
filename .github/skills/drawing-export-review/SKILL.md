---
name: drawing-export-review
description: Review exported Kana and Kanji drawings through the current matcher, optionally replay Kanji grading with saved candidates and LookalikeGate, render fitted overlays, triage the export schema, and balance private evidence with synthetic hands without leaking handwriting.
---

# Drawing export review

## Goal, deliverable and boundaries

- Goal: decide, per reported symptom, whether the matcher's verdict was right, and if not, what minimal change to the
  tolerance, reference or feedback fixes it without making another case too lax.
- Deliverable: an issue comment with aggregates (counts per target/issue type, before/after verdicts, named synthetic
  cases) plus a proposed change; private overlays are shown to the owner only on request.
  The helper replays Kana and Kanji; distinguish matcher verdicts from saved-candidate grading and gate coverage.
- Boundaries: raw learner drawings, renders and replay output are private. They never enter the repository, issues,
  PRs, commits or fixtures without the owner's (stop-cran) explicit approval. Synthetic drawings may be committed.

The numbered route below is a default, not an exhaustive list of permitted actions. A missing instruction is not a
prohibition: deviate within the boundaries when needed, and report what changed and why.
Use it for disputed grading, tolerance/reference/feedback changes, or export-format changes (#168, #174).
Read `docs/DESIGN.md` section 6 first; it owns the schema, grading rules and rationale.

## 1. Locate and unpack

1. The export is a ZIP from Settings > Handwriting data > Export saved drawings (`kanji-drawings-<date>.zip`). It is
   usually on the phone (`Internal storage\Download`) or already in `%USERPROFILE%\Downloads`.
   Copy it from the phone's Download folder; ask the owner if it is unavailable.
2. Copy it into the session's private `files/` directory (outside the Git work tree). Never unzip into the repository.
3. One JSON per attempt. Before inspecting individual drawings, read the replay's `EXPORT INVENTORY`
   (Kana context, trace, mode, outcome and target counts, before eligibility filtering). With `ONLY` unset it covers
   the full export; malformed JSON/records are named separately. These are basic diagnostics, not a complete schema validator.

## 2. Triage records against the schema

Schema (DESIGN section 6, `app/.../data/DrawingLog.kt`): legacy `kanji` holds the target (Kana too), `strokes` are raw
`[x, y, t]` canvas pixels/ms, `canvasPx`, `outcome`, `issues` (1-based `refStroke`/`drawnStroke`, `faults`, and since
#174 `part`, `component`), `candidates`, and in newer records the exact unjittered `reference` (`referenceBox` = 109),
`matcher` counts/fit cost and `kana` (script, kana, mode, trace). All new fields are additive and nullable.

- Older records may lack `reference` or `kana`: report each absence. Use the reference-selection rules below rather
  than guessing historical geometry or whether a context-free Kana attempt was traced.
- `kana.trace = true` is tracing over a guide, not unaided handwriting: exclude it from tolerance evidence and fixtures.
- An empty `reference` means a missing asset, not a perfect drawing: report it as a data problem.
- A saved verdict is what the app said at the time, not ground truth. Compare it with a replay through current code.
- Unknown fields or values can mean a newer export or malformed input: investigate/update the reader, not the data.
- For Kanji, a nonempty captured reference takes priority; an absent/null reference falls back to the current content
  repository's `strokes/<target>.json`. An explicitly empty captured reference is a missing-asset gap: it is not graded
  and does not fall back. Kana retains current composed-reference replay, noting historical differences.

## 3. Replay and render

Replay every non-trace Kana and Kanji record and the applicable synthetic set through the current matcher
(JDK 17; Python 3.9+ with Pillow for rendering). Set `$exportZip` to the actual copied filename:

```powershell
$jdk17 = Get-ChildItem 'C:\Program Files\Eclipse Adoptium' -Directory -Filter 'jdk-17*' |
    Sort-Object Name -Descending | Select-Object -First 1
if (-not $jdk17) { throw 'Set JAVA_HOME to an installed JDK 17 before continuing' }
$env:JAVA_HOME = $jdk17.FullName
[Console]::OutputEncoding = [Text.Encoding]::UTF8
$env:JAVA_TOOL_OPTIONS = '-Dfile.encoding=UTF-8'
python -c "import sys; assert sys.version_info >= (3, 9); import PIL; print(PIL.__version__)"
$privateDir = Join-Path $env:TEMP ("drawing-review-" + [guid]::NewGuid())
$exportZip = Join-Path $env:USERPROFILE 'Downloads\kanji-drawings-YYYYMMDD-HHMMSS.zip'
.\gradlew.bat -PcoreOnly -I .github\skills\drawing-export-review\scripts\replay.init.gradle :core:drawingReplay `
    "-PreplayOut=$privateDir" "-PreplayExport=$exportZip" "-PreplayMode=all" -q
Get-Content (Join-Path $privateDir 'replay.txt') -Encoding UTF8
$ids = @('が-ok-1') # Replace with actual labels from replay.txt.
python .github\skills\drawing-export-review\scripts\render_overlay.py "$privateDir" (Join-Path $privateDir 'sheet.png') @ids
```

If the import preflight reports missing Pillow, install it with
`python -m pip install -r .github\skills\drawing-export-review\scripts\requirements.txt`, then retry.
For another JDK location, set `JAVA_HOME` explicitly instead of the discovery lines.

- `replayMode` is `all` (default), `kana`, or `kanji`. All modes inventory selected export records before filtering.
  `replayContent` defaults to the sibling `..\learning-japanese` repository; pass `-PreplayContent=<path>` for another
  checkout. Record its commit and whether its strokes/card inventory matches the captured source. Missing content is
  allowed for captured-only replay without the gate; missing legacy references are counted as coverage gaps.
  An existing content path must have a valid strokes directory: content/configuration errors fail the run before
  record processing, rather than being misreported as malformed learner records.
- For Kana, `replay.txt` lists the saved issues, the legacy whole-drawing verdict and the component verdict
  (`matchComponents`), and flags a captured `reference` that differs from the current `KanaReference.compose`.
  Both Kana verdicts are **matcher-only**, not `DrawGrader` outcomes.
- Kanji use `StrokeMatcher.match` and `DrawGrader.outcome` with the saved candidates (absent/null means recognizer
  unavailable; `[]` means no recognized candidate). This does not rerun ML Kit. Add `-PreplayGate=true` to run
  `LookalikeGate` against the current content strokes pool; the default is false and every outcome labels that omission.
  Gate replay requires a nonempty content strokes directory. This is an **all-strokes experiment**, not production
  accepted-card membership: orphaned/unpublished stroke files can participate although the app would not consider them.
  The pool is also not the captured historical cache. Do not attribute a new rejection to production grading until
  the competing reference's accepted-card membership is verified. Current content order variants apply only when its reference matches the
  chosen reference; reference mismatches warn and do not borrow its variants. Order variants were not exported.
- Skipped: trace attempts, unknown targets, mode-filtered records, unsupported Kana context and malformed records.
  Only a single Han code point without Kana context enters Kanji replay.
  Replayed with a note: no Kana context (trace unknown), missing/empty captured reference, or reference mismatch.
  The empty-reference replay exception applies only to Kana; Kanji empty references are ungraded gaps as above.
  Unknown top-level/Kana keys and unknown outcomes produce warnings; review them before drawing conclusions.
- `ONLY` narrows the run: `$env:ONLY='id1,id2'`. Export IDs are ZIP entry basenames including `.json`; synthetic IDs
  and renderer IDs are labels at the start of `replay.txt` entries. Counts cover only selected IDs; unknown IDs warn.
  Clear the filter afterwards with `Remove-Item Env:ONLY`. Omit renderer IDs to render all (avoid for large exports).
- Replay output must be an absolute directory outside **every Git work tree**, including other checkouts.
  Replay and renderer refuse existing output files; choose a fresh run directory/PNG, never weaken the refusal.
- `overlay.json` holds the chosen Kanji reference or **current composed Kana reference**, and raw
  (not regularised) drawn strokes mapped through `MatchResult.fit`,
  which for kana is the main glyph's own base frame. The renderer draws the reference in grey and numbered, coloured
  drawn strokes with start dots. It approximates the app's aligned overlay on Mistakes (which shows regularised strokes);
  judge Placement verdicts in this glyph frame, where a misplaced mark or small kana stays visibly off.
  A Kana reference mismatch means its overlay cannot establish how the original reference graded the sample.
  Overlay coordinates are rounded to 0.1 reference units; matcher inputs are not rounded.
  Typed current issues (0-based indexes), matcher clean states and reference provenance accompany each overlay;
  Kanji also include the replayed outcome, gate state, explicit experimental pool label and stroke lookalike.
  `replay.txt` ends with Kana clean-state cross-tabs, Kanji saved-to-current outcome counts, reference-source counts and
  issue-occurrence totals; issues are not rejected-drawing counts.
  Skipped/noted totals are labelled `synthetic` or `export`: the default Kana synthetic set is filtered in Kanji-only
  runs and must not inflate excluded-export counts.
  The renderer wraps complete verdicts and IDs; outlying strokes expand the view uniformly with an explicit label,
  keeping the reference box visible rather than cropping a placement error or fitting it away.
- Look at the images yourself before concluding. Describe a position by an unambiguous reference ("the end of stroke 2
  sits right of the loop"), and check direction claims (left/right, up/down on a y-down screen) on a concrete point.

## 4. Classify each disputed verdict

For each record the learner or replay disputes, decide one of:

| Class | Meaning | Typical fix |
| --- | --- | --- |
| Too strict | Natural, readable handwriting flagged | Loosen the specific tolerance, ideally directionally |
| Too lax | A real mistake passed | Tighten, or add the missing check |
| Wrong attribution | Real mistake, wrong stroke/fault named | Assignment/ranking, not tolerance |
| Unactionable | Right verdict, but the learner cannot tell how to fix it | Wording (`describe()`, `StrokePart`) or display |
| Reference | The reference itself is off or composed wrongly | `kana-strokes.json` / `KanaReference` |
| Out of scope | Recognition (ML Kit) or a learner's legitimate variant | Record; do not tune the matcher for it |

Generalise from patterns, not single drawings: for voicing marks the rule is "outside edge of the glyph, usually
top-right" (exceptions such as ぐ and で follow from the reference marks), not an exact point.

## 5. Synthetic hands (balance strict with lax)

Private drawings cover what one learner did, mostly cases that felt too strict. Before tuning, make sure the opposite
direction is covered too:

For **Kana**, use an isolated human-knowledge route:

1. Spawn an isolated subagent (nested session) with only: the target list, the format defined by
   `core/src/test/resources/kana-synthetic/README.md` (the authority: 300x300 y-down canvas, `expect` = acceptable or
   mistake, a `mistake` tag required on every mistake), and the instruction to use general
   knowledge of handwriting only: no web search, no repository reading, no learner data. Ask for correct variants
   (natural variation in angle, gap, size and position) and human-likely mistakes (wrong order, reversed, joined, broken,
   missing or extra marks, misplaced marks, wrong shape of a named stroke). Record its prompt and tools on the issue:
   isolation is by prompt, so the record is the evidence.
2. Commit the generator (`gen.py`) with the data so the set is reproducible; review a rendered sheet for nonsense shapes.
3. Encode expectations in `KanaComponentMatchTest`: every acceptable drawing is clean, every mistake is flagged with the
   issue type (and fault) that `EXPECTED` maps its tag to; a new tag needs an `EXPECTED` entry (a test checks this).
   `KNOWN_GAPS` (verdict disagreements) and `MISNAMED` (flagged with the wrong issue) follow the rule in DESIGN
   section 6: each is exactly its set of failing cases, and matcher changes never add entries.

For **Kanji**, use programmatic perturbations of vendored public references (the #176 route), not learner drawings:
vendor only the needed reference strokes with their source commit/license, commit a deterministic generator, and
name each perturbation and expected verdict/issue. Include natural variation and deliberate wrong order/direction,
joined/broken/missing/extra strokes and lookalikes. Render and inspect the generated sheets; perturbations alone are
not independent proof of readable handwriting. Run the synthetic test suite that owns that set.
To replay a Kanji set through this adapter, pass `-PreplaySynthetic=<file>` with a JSON array of
`id`, `target`, `expect`, optional `mistake`, `strokes` (raw x/y points), and optional `reference` (109-unit points);
otherwise the target's current content reference is used. This is the adapter format, not a promise that every
generator emits it directly. With gate replay, use a content checkout containing the relevant comparison references.

## 6. Change, then re-measure

- During analysis/review, run matcher/tolerance/reference experiments only in a disposable scratch copy, never in the
  review worktree. Keep learner data and derived output outside that scratch Git tree too. An approved implementation
  is a separate step: bring back only the intentional code/reference changes, never private artifacts.

- Change one mechanism at a time; rerun the replay and the synthetic test after each. Record before/after counts of
  private verdicts (aggregates only) and of synthetic passes/known gaps. A change that fixes private cases but adds known
  gaps is not done.
- Pure logic lives in `core/draw` (`StrokeMatcher`, `ComponentMatcher`, `MarkJudge`, `ShapeDiagnosis`, `DrawGrader`);
  references in `core/kana/KanaReference` and `app/src/main/assets/kana-strokes.json`; app wording in EN/RU
  `strings.xml` and `DrawScreen.StrokeIssueText`; export fields in `DrawingLog`.
- For runtime grading/reference/feedback changes, run `.\gradlew.bat detekt -PcoreOnly` and `:core:test` while iterating, then the full CI command from the
  repository instructions, an emulator check of the answer screen (Mistakes outcome) on API 35 and API 29, and the
  review facets the change touches (core logic, `review-localization` for strings, `review-ui-state` for the screen).
- For diagnostic adapter/report/renderer or skill-only maintenance, run the adapter checks below and the repository's
  applicable CI gates; it does not by itself require answer-screen/device checks. Report those as not applicable,
  not passed. Any production grading or UI change still uses the runtime route above.

For an export-field change: update `DrawingLog`'s writer and replay's reader/known-key list together, keep an old
record without the field parsing in `DrawingLogTest` and `ReplayChecks`, add a new-record round-trip case,
document the meaning/default in DESIGN section 6, and review whether the field reveals additional private data.
Do not make an optional field required in old records.

## Invariants

- Pass raw points and the unjittered reference into the matcher. Matcher regularisation is part of grading;
  brush smoothing, jitter and overlay fitting are display only.
- Export changes are additive: never rename or repurpose a field (`kanji` stays the target for Kana too); new fields are
  nullable with defaults so old exports still parse. Update DESIGN section 6 and this skill with every schema change.
- Kana trace attempts never become unaided evidence or fixtures; voiced-mark reference strokes are kept.
- Component matching must not let order decide assignment: marks/base are chosen first, order is judged afterwards.
- Mark placement is relative to the glyph (uniform scale), never to the per-axis fit of the whole drawing.
- Tolerances change only with replay plus synthetic evidence; `KNOWN_GAPS`/`MISNAMED` follow DESIGN section 6 (matcher
  changes never add entries).
- Feedback names what to change in the learner's terms (stroke number, part, direction), in both EN and RU.
- Private drawings, renders and replay output stay outside the repository unless the owner approves a fixture.

## Lessons

Problems found while using this skill go to `docs/skill-lessons.md` (observed, expected, proposed, evidence anchor,
owner decision and reason, applied/pending outcome, and `later_effect`). The repository owner decides proposals;
the log is discoverable from `.github/copilot-instructions.md`. If you cannot write there, hand the entry to the
owner and say **not saved**.

## Failures and report

| Observation | Action |
| --- | --- |
| Correct privacy/overwrite refusal | Choose a fresh private destination; do not weaken the guard. |
| Malformed record or unknown schema warning | Keep its ID/reason in the private report; update the reader before using that record as evidence. |
| Missing asset or unsupported context | Report the coverage gap, not a clean verdict. |
| Unknown command/runtime failure | Preserve the command, exit status and observation; do not invent a cause or report success. |

The issue report separates verified results from hypotheses, names unperformed checks and deviations with reasons,
and gives observed -> expected -> proposed for each discrepancy. Anchor private details in the private replay rows/IDs;
public comments contain aggregates and code/test anchors only. Check all reported counts and examples against artifacts.
Use this aggregate report shape: export/selected/replayed/skipped counts (with trace and missing-reference counts),
reference-source counts and content commit, mode/gate/candidate limitations, saved -> current outcome counts (Kanji)
or clean-state cross-tabs (Kana), issue occurrences (not rejected drawings), and named synthetic cases with
pass/known-gap counts before -> after. State which regrades were already pinned, which are new, and which remain
unexplained; do not make a parity claim from a total alone. Keep IDs, raw candidates, per-record rows and overlays private.

Adapter checks: `python -m unittest discover -s .github\skills\drawing-export-review\scripts -p test_tools.py`
(also run in CI). `ReplayGuardTest` covers relative paths and another Git checkout.
`ReplayChecks` compares synthetic records with `StrokeMatcher.matchComponents`, `StrokeMatcher.match`,
`DrawGrader.outcome` and `LookalikeGate`, including null/empty candidates, captured/content/missing references,
gate-only rejection, legacy/trace/malformed/unknown-field/unknown-ID handling and overwrite refusal.
`RenderTest` checks output boundaries, caption widths and an empty-extra gate-only record.
Asset loading mirrors `KanaStudyViewModel.loadReferences` (including dropping empty glyphs); this is not Android
asset-loader, fresh ML Kit, historical gate-pool/order-variant, full-schema or on-device renderer parity.
