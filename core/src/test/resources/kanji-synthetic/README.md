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
