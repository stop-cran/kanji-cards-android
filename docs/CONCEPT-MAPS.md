# Shared concept mapping registry

This is the append-only registry for the reviewed mapping artifacts used by
[C2-POLICIES.md](C2-POLICIES.md). The owner-approved `c7d0` policy is for shadow use only;
this document does not establish that Phase B is implemented or ready for a live trial.

**Registry status: empty.** No production mapping artifact, mapping version, artifact digest, or
content semantic review is registered here. Synthetic test fixtures are not production approvals.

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

No entries are approved or registered yet. Future entries must add the real artifact and its
review record before adding a row; do not populate this table with placeholders.
