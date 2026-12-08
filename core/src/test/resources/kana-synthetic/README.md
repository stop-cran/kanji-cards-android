# Synthetic kana drawings (knowledge-only, #174)

These are not real handwriting. `drawings.json` holds 111 kana drawings on a 300x300 y-down canvas. 55 are acceptable
variations and 56 contain one typical human mistake each (`mistake` tag). An isolated agent generated them from general
knowledge of kana shapes, stroke order and direction. Its prompt told it not to read this repository, its stroke assets
or the web; isolation was by prompt, and the prompt and tools are recorded on #174. That keeps the drawings independent
of the reference they are graded against.

This README defines the format: a 300x300 y-down canvas, `expect` is `acceptable` or `mistake`, and every mistake carries
a `mistake` tag that `KanaComponentMatchTest.EXPECTED` maps to the issue it must raise.

`gen.py` (seed 20261208) regenerates `drawings.json` and preview PNGs into the directory it runs from.
Run a copy from a scratch directory so the previews are not added here.

Each skeleton is a handful of control points per stroke. The pipeline applies:
- per-point and per-stroke jitter;
- Catmull-Rom smoothing;
- a small rotation;
- resampling;
- low-frequency wobble and noise.

Acceptable drawings vary:
- the voicing-mark angle (12-44 degrees from vertical);
- the mark length, gap and offset;
- the base tilt.

Known weaknesses, listed as exceptions in `KanaComponentMatchTest`:
- Hooks of き/さ/は are omitted, and the matcher rightly asks for them.
- The ふ and ゃ skeletons are crude.
- む stroke 2 is drawn further right than the reference.
- One キ mistake (`キ-bad-1`) is too subtle to be caught.

Known misnamed mistakes (`MISNAMED`: verdict right, wrong issue named): ギョ-bad-1, キュ-bad-1, じゅ-bad-1, ギュ-bad-1 and
ぎゃ-bad-2 attribute a small-kana fault to the wrong glyph. Small-kana ownership is a follow-up (#174).

Real learner drawings are private and are not stored here.
