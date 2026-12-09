# Synthetic Kanji regression set

`synthetic.json` contains 22 programmatically transformed drawings on a 300 x 300 y-down canvas.
They contain no learner handwriting. Run `python gen.py` to reproduce them deterministically.
`expect` is `acceptable` or `mistake`; every mistake has a `mistake` tag.
`drawnAs` names the public reference used for a lookalike. Expectations are asserted by
`KanjiSyntheticMatchTest` without a sibling content checkout.

The recipes originated in an isolated chat given only the target list, canvas/record format and
general-handwriting-only instructions: no tools, repository, web or learner data. The maintainer
verified component ranges against the public references and increased the component compression
to exercise assignment ambiguity. See Android issue #176 for the review and measured results.

## Public reference provenance and license

`references/*.json` are unmodified stroke files from `stop-cran/learning-japanese` commit
`fb885c1ec36d13ae2655dcaf86e75862e503a9b5`, `strokes/<character>.json`, renamed to hexadecimal
Unicode filenames. Each retains its KanjiVG attribution and source revision
`70a0b7ae0c18ceb5cb358274b029cce0234a43bc`.

KanjiVG: https://kanjivg.tagaini.net/ (copyright Ulrich Apel and contributors),
Creative Commons Attribution-ShareAlike 3.0:
https://creativecommons.org/licenses/by-sa/3.0/
The transformed synthetic drawings are derivatives under the same license.

These are geometric regressions, not recognition-model or human handwriting-quality evidence.
Lookalike cases check the actual gate as well as matcher rejection; target top-1 is explicitly
tested separately and is never overruled.

## Broad sweep

`KanjiGradingSweepTest` (#180) is an opt-in sweep over every Kanji reference in a content checkout. It
uses no learner data and commits no generated drawings. It is skipped unless both paths are set:

```powershell
$env:KANJI_CARDS_SWEEP_CONTENT = 'C:\abs\learning-japanese'   # clean checkout of the exact content commit
$env:KANJI_CARDS_SWEEP_OUT = 'C:\abs\outside-the-repo\sweep'   # refused inside the repository
.\gradlew.bat -PcoreOnly :core:cleanTest :core:test --tests '*KanjiGradingSweepTest*'
```

Optional `KANJI_CARDS_SWEEP_LIMIT=N` sweeps only the first N kanji. Check
`core/build/test-results/test/TEST-io.github.stopcran.kanji.core.KanjiGradingSweepTest.xml` for `skipped="0"`.
`summary.md` records the content and app commits, suffixed `(dirty)`, `(status unknown)` or replaced by `unknown`
when they cannot be confirmed clean; compare runs only when both revisions carry no suffix, except a documented
older-commit replay, which is `(dirty)` by construction (record its adapter change on the issue). On Windows, clone the
content repository with `core.longpaths=true`, or its checkout fails with "Filename too long". The sweep is a useful
check after Kanji matcher or lookalike-gate changes.

- **Inputs:** `PublishableContentFixture` + `ContentParser` give every kanji card with stroke data and its
  `orderVariants`. As in `DrawViewModel`, references stay in 109 units and only the drawing is mapped onto a
  300 px canvas (`gen.py`'s frame).
- **Generator, per kanji:** a plain-reference control; each stroke missing; an extra corner tick, offset duplicate
  of stroke 1 and long diagonal; adjacent and first/last swaps (exact declared `orderVariants` become
  `declared-order` and are excluded); each stroke reversed; each adjacent pair joined; and every other
  same-stroke-count kanji's plain reference drawn for it (`lookalike`). The recipe is the variant ID, e.g.
  `午|joined:2+3`.
- **Grader path:** `KanjiGradingSweepAdapter` mirrors `DrawViewModel.check` (matcher with order variants,
  `LookalikeGate` over same-count references for every matcher-clean drawing, `DrawGrader.outcome`). Each variant
  is graded with candidates `null` (recogniser unavailable), empty and the target on top; lookalike variants also
  with the lookalike on top.
  An erroneous Clean is one with candidates `null`, empty or the lookalike on top, excluding `control` and
  `declared-order` variants. Target-on-top Clean is excluded: #176 lets the recognizer's top choice bypass
  the lookalike gate.
  To replay on an older commit, copy both files there and adapt only the adapter.
- **Ambiguity buckets** are reported separately rather than excluded: missing/reversed strokes shorter than
  14 units, reversals of near-closed strokes, swaps whose strokes are close (mean point distance under 0.17 of
  the box; a heuristic), and joins whose ends touch (under 3 units).
- **Outputs:** `variants.tsv` (one verdict row per variant) and `summary.md` (counts by category and mode, every
  erroneous Clean, controls not graded Clean, closest lookalike rows). `pass null` counts Clean or Mistakes (both
  pass the card) with the recogniser unavailable. When 午 is swept and 牛 exists, a guard requires
  `午|lookalike:牛` to be matcher-clean and gated by 牛.

Limitations: variants are exact reference geometry with one structural edit, so they cannot find escapes that need
hand noise or component compression (those stay in `synthetic.json`); recogniser answers are simulated, not
ML Kit; nothing was run on a device.

Results from the harness before it recorded the app revision and the `pass null` column (pass-null counts derived
from each run's `variants.tsv` `null` column), at content `stop-cran/learning-japanese@2529b6d6` (2117 kanji, 0 declared order variants, 424,262 variants), on `7bbbc02` (after #176)
and on its parent `ca4a207` (adapter without candidates):

- No erroneous variant was Clean on either commit, in any ambiguity bucket.
- Lookalikes: 50 matcher-clean pairs after #176 (48 before; 扶/択 and 甲/申 became clean), all caught by the
  gate. Target-on-top Clean changed from 0 to 50 by design; other modes stayed NotRecognized.
- With the recogniser unavailable, the matcher-only fallback passes (as Mistakes) 191,858 of 329,888 lookalike
  drawings after #176 (219,297 before), as well as 6,345 of 6,351 extra and 19,971 of 20,038 missing variants. This
  is the `match.recognizable` fallback in `DrawGrader`, not a Clean false accept; whether that rate is acceptable is
  left to the owner. When the target is not among the candidates (empty or lookalike on top) these are rejected.
- Two exact-reference controls, 幼 and 琉, are not graded Clean (`MissingHook`; Mistakes when recognised) on both commits
  (#183). The reference end hook is measured on raw geometry and the drawing's on Douglas-Peucker-simplified
  geometry; #183 records the measured angles.
