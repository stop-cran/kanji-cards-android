# Shared concept mapping registry

This is the append-only registry for the reviewed mapping artifacts used by
[C2-POLICIES.md](C2-POLICIES.md). `c7d0` runs in shadow only; the conditional applied
mode of C2-POLICIES §11.2 is not implemented.

**Registry status: two artifacts.** The owner approved the reviewed Grammar and Counters mapping
on 2026-12-07 ([decision](https://github.com/stop-cran/kanji-cards-android/issues/165#issuecomment-7489844620)), with the review guide's corrections: one Counter concept per
counter file, Grammar `ofm-scenes` split into its authored facets, and exercises without a
concept left unmapped. Synthetic test fixtures are not production approvals.

## Artifact contract

Each immutable mapping version `mv` identifies one JSON artifact bundled as a `:core` resource.
The registry records the exact resource path, source, domain, and SHA-256 of the artifact bytes.
An `mv` is unique across all historical artifacts, and each build has at most one active `mv`
per `(source, domain)`. Artifacts and registered rows are never modified or removed; CI must
fail if a registered artifact is missing or its digest changes.

The artifact binds the canonical lower-case `owner/repo` source and domain. Its IDs are opaque
`[a-z0-9]{1,6}` strings assigned by the reviewed authoring tool from counters, never by hashing
or truncating labels. `cid` identifies a concept and `cx` identifies a reviewed logical context;
both are unique within the `mv`. A context ID is defined once and may be referenced by multiple
items in that same context. The reverse map records concept names and source paths, and context
labels and their items.

The artifact contains full, untruncated SRS keys `(stack, item, modes)` and the `cx` for each
item, together with an explicit ambiguous-key list. A key cannot belong to two concepts, an
item cannot have two contexts, a context cannot be omitted, and a concept has at most 200 items.
Duplicate definitions, key collisions, missing contexts, and exhaustion of any six-character ID
namespace are errors, not opportunities to merge or reuse IDs.

## Domain adapters and review

- **Grammar:** an exercise ID with mode `Grammar` is one SRS key for both choose and type.
  The concept is a reviewed introduction group or safe facet. Exercises based on the same
  reviewed example share a context.
- **Counters:** use the actual `CounterIndex.ids(mode)` output: forward card IDs in Choose and
  Type, plus Reading when `canRead`; reverse IDs in Noun; expression IDs in Expression, plus
  Reading when `canRead`. Forward, reverse, and expression items share a context only where the
  review records the correspondence.

The authoring and validation tool (`ConceptReview`, run as `:core:conceptReview`; see
[CONCEPT-FP.md](CONCEPT-FP.md#review-tool)) checks the complete `(stack, item, mode)` set
against the bound content commit. If two files or kinds produce one ID, the key is explicitly
ambiguous rather than merged. Associations must be semantically reviewed; labels, filenames,
or matching IDs alone do not prove a concept or context.

For each real artifact, commit a review record identifying the source, domain, resource and
digest; the reviewed concept and context associations, including Counter ownership and relevant
Grammar construction associations; ambiguous keys; and the reviewer and content evidence used.
The record must permit another reviewer to trace every mapping without private learner history.
An artifact is not usable merely because this document describes its required format: a
matching effective-content approval must also exist in [CONCEPT-FP.md](CONCEPT-FP.md).

## Registered artifacts

| `mv` | Source | Domain | Resource path | SHA-256 | Review record |
| --- | --- | --- | --- | --- | --- |
| `0` | `stop-cran/learning-japanese` | `g` | `concept/artifact-g-0.json` | `228ab5414fefcff74e142acf77fbb31ccf2e31408f6b799d0e1b42eee5c812d6` | [n1-g-mv0](concept-reviews/n1-g-mv0/review-g-0.md) |
| `1` | `stop-cran/learning-japanese` | `c` | `concept/artifact-c-1.json` | `2041ddd536ed87c10770753b72804c62b0f7be4dab6566abedfe06d40538a1bd` | [n1-c-mv1](concept-reviews/n1-c-mv1/review-c-1.md) |

Mapping decisions recorded in the proposals (`proposal-<d>.json` next to each review sheet):

- **Grammar (`mv` 0):** a concept is an authored introduction group; `ofm-scenes` is split
  into one concept per authored facet (adverb, suru, modifier, state, result, noun). Exercises
  sharing an authored `exampleKey` share a `cx`. The 112 exercises outside any introduction
  group are explicitly unmapped and resolve as `u`.
- **Counters (`mv` 1):** one concept per counter file (`counters/<id>.json`), so dates and
  durations, 台 vehicles and price bands, 度 occurrences and temperatures, 12- and 24-hour 時,
  and the approximation files are separate concepts. Every item has its own `cx`: no forward,
  reverse or expression correspondence is asserted, so such variants count as independent
  evidence. Counter files with fewer than three items form concepts that always answer `s`.
