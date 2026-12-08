---
name: drawing-export-review
description: Review a learner's exported Kana drawings (Kanji records are triaged but not replayed), replay them through the current matcher, render fitted overlays, triage records against the export schema, generate synthetic hands, and tune drawing grading, feedback or references without leaking private handwriting.
---

# Drawing export review

Use this when a learner reports that drawing grading felt wrong or unhelpful (too strict, too lax, unclear feedback),
when changing `core/draw` tolerances or kana references, or when the export format changes (#168, #174). Read
`docs/DESIGN.md` section 6 first: it owns the schema, grading rules and their rationale.

## Goal, deliverable and boundaries

- Goal: decide, per reported symptom, whether the matcher's verdict was right, and if not, what minimal change to the
  tolerance, reference or feedback fixes it without making another case too lax.
- Deliverable: an issue comment with aggregates (counts per target/issue type, before/after verdicts, named synthetic
  cases) plus a proposed change; private overlays are shown to the owner only on request.
- Boundaries: raw learner drawings, renders and replay output are private. They never enter the repository, issues,
  PRs, commits or fixtures without the owner's (stop-cran) explicit approval. Synthetic drawings may be committed.

## 1. Locate and unpack

1. The export is a ZIP from Settings > Handwriting data > Export saved drawings (`kanji-drawings-<date>.zip`). It is
   usually on the phone (`Internal storage\Download`, Windows MTP: `Shell.Application` `NameSpace(17)`, the item whose
   Type is `Mobile Phone`, first storage, `Download`) or already in `%USERPROFILE%\Downloads`. Ask if neither has it.
2. Copy it into the session's private `files/` directory (outside the Git work tree). Never unzip into the repository.
3. One JSON per attempt. Count records by `kana` present/absent, `kana.trace`, `kana.mode`, `outcome` and target before
   reading any drawing, so you know what the export can and cannot say.

## 2. Triage records against the schema

Schema (DESIGN section 6, `app/.../data/DrawingLog.kt`): legacy `kanji` holds the target (Kana too), `strokes` are raw
`[x, y, t]` canvas pixels/ms, `canvasPx`, `outcome`, `issues` (1-based `refStroke`/`drawnStroke`, `faults`, and since
#174 `part`, `component`), `candidates`, and in newer records the exact unjittered `reference` (`referenceBox` = 109),
`matcher` counts/fit cost and `kana` (script, kana, mode, trace). All new fields are additive and nullable.

- Older records lack `reference`/`kana`: say so and replay them against the current reference instead of guessing.
- `kana.trace = true` is tracing over a guide, not unaided handwriting: exclude it from tolerance evidence and fixtures.
- An empty `reference` means a missing asset, not a perfect drawing: report it as a data problem.
- A saved verdict is what the app said at the time, not ground truth. Compare it with a replay through current code.
- Unknown fields or values mean the export is newer than your reader: update the reader, not the data.

## 3. Replay and render

Replay every non-trace Kana record and the committed synthetic set through the current matcher
(`$env:JAVA_HOME` = the JDK 17 path, see `docs/PLAN.md`):

```powershell
[Console]::OutputEncoding=[Text.Encoding]::UTF8; $env:JAVA_TOOL_OPTIONS='-Dfile.encoding=UTF-8'
.\gradlew.bat -PcoreOnly -I .github\skills\drawing-export-review\scripts\replay.init.gradle :core:drawingReplay `
    -PreplayOut=<private dir> -PreplayExport=<private dir>\kanji-drawings-<date>.zip -q
python .github\skills\drawing-export-review\scripts\render_overlay.py <private dir> <private dir>\sheet.png <id> <id> ...
```

- `replay.txt` lists, per drawing, the saved issues, the legacy whole-drawing verdict and the component verdict
  (`matchComponents`), and flags a captured `reference` that differs from the current `KanaReference.compose`. It ends
  with skip and note counts by reason (trace, Kanji target, no `kana` field but a Kana target (replayed, trace unknown),
  missing or empty captured reference, reference differs, no current reference). `$env:ONLY='id1,id2'` narrows the run
  (export ids are ZIP entry file names including `.json`; counts cover only the selected ids); clear it afterwards
  (`Remove-Item Env:ONLY`). The task refuses an output directory inside this work tree.
- `overlay.json` holds the exact reference and the raw (not regularised) drawn strokes mapped through `MatchResult.fit`,
  which for kana is the main glyph's own base frame. The renderer draws the reference in grey and numbered, coloured
  drawn strokes with start dots. It approximates the app's aligned overlay on Mistakes (which shows regularised strokes);
  judge Placement verdicts in this glyph frame, where a misplaced mark or small kana stays visibly off.
- Kanji records are skipped by the replay (their reference comes from the content repository). Replaying them with the
  captured `reference`, as `RealDrawingsTest` does, is a follow-up.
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

## 6. Change, then re-measure

- Change one mechanism at a time; rerun the replay and the synthetic test after each. Record before/after counts of
  private verdicts (aggregates only) and of synthetic passes/known gaps. A change that fixes private cases but adds known
  gaps is not done.
- Pure logic lives in `core/draw` (`StrokeMatcher`, `ComponentMatcher`, `MarkJudge`, `ShapeDiagnosis`, `DrawGrader`);
  references in `core/kana/KanaReference` and `app/src/main/assets/kana-strokes.json`; app wording in EN/RU
  `strings.xml` and `DrawScreen.StrokeIssueText`; export fields in `DrawingLog`.
- Run `.\gradlew.bat detekt -PcoreOnly` and `:core:test` while iterating, then the full CI command from the
  repository instructions, an emulator check of the answer screen (Mistakes outcome) on API 35 and API 29, and the
  review facets the change touches (core logic, `review-localization` for strings, `review-ui-state` for the screen).

## Invariants

- Grading uses raw points and the exact reference; display jitter, brush smoothing and the aligned overlay are display only.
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
owner decision, outcome).
