# Effective-content fingerprint approval registry

This append-only registry is the approval authority for mapping artifacts in
[CONCEPT-MAPS.md](CONCEPT-MAPS.md). The encoding, snapshot, replay, and failure rules are
specified in [C2-POLICIES.md](C2-POLICIES.md), especially sections 2.3, 2.4, and 9.2.

**Registry status: empty.** No production content fingerprint or semantic review has been
approved. No bundled approval resource or fingerprint authoring/checking tool is established
by this document. Test-only mappings and fingerprints must never be treated as real approvals.

## Approval contract

Every entry has the tuple `(n, mv, source, domain, branch, fp)`:

- `n` is a strictly increasing global approval revision, in `1..999999`;
- `mv` is an existing immutable mapping artifact from `CONCEPT-MAPS.md`;
- `source` is the canonical lower-case repository, `domain` is Grammar (`g`) or Counters (`c`),
  and `branch` is the full selected branch;
- `fp` is the 64-lower-hex SHA-256 of the effective domain encoding, not the repository head
  or a claimed hash of files that the parser did not retain.

Entries are append-only and must also be bundled for the implementation. A capture records
`ar`, the build's largest approval `n`; replay uses only entries with `n <= ar`. The current
empty registry has no largest `n` and therefore cannot supply the specified non-null `ar`.
Do not fabricate an approval or a sentinel value: omit `shadow_capture` and use the existing
unverified-session path. A first production capture requires a genuine registry revision, or a
separately approved policy/schema change. With a genuine `ar` but an unapproved fingerprint,
the capture instead records `mv = null` and remains unverified.

The cache holds one fingerprint per `(source, domain)`, with branch in the fingerprint input.
An accepted replacement must update content rows and the fingerprints together. The `f1`
encoding includes the source, branch, parser epochs, dependency resolution, persisted domain
rows and their position in the exact order defined by `C2-POLICIES.md`. A parser drop in the
domain, an unproven branch association, a missing fingerprint, or an unapproved tuple must
fail closed. Existing caches are ineligible until their next accepted replacement; no forced
reimport is authorized by O4-a.

## Tooling and semantic evidence required for an entry

The future JVM authoring tool must parse the effective content, encode it as specified, compute
the actual fingerprint, and validate the mapping's key/mode set. For the first approval under
an `mv`, it lists every relevant row and dependency. For later approvals under that `mv`, it
lists every domain row and dependency whose canonical bytes differ from the previously approved
fingerprint. The listing must be committed with the approval's review record.

For every listed key, a human review must establish the approved concept, `cx`, Counter
ownership, and context association. For subsequent approvals it must confirm that these
associations are unchanged; the first approval establishes the reviewed baseline. A changed
or ambiguous association cannot be approved under that `mv`; use a newly reviewed mapping
version. The record identifies the reviewer, the source/domain/branch and mapping, the actual
fingerprint, the listing, and the reviewed content evidence. Never add private progress history.

CI must check that every key in the **committed listing** is covered by the review record,
that entries are append-only, and that registered artifacts retain their hashes. CI does not
recompute the changed-key listing from pinned content commits. Its correctness, including that
the listing belongs to the content represented by the fingerprint, is part of the human review.
This is an explicitly accepted limitation, not automated proof of semantic equivalence.

The implementation must publish synthetic `f1` encoding vectors and compare JVM, Robolectric,
and API 29/35 results. It must also exercise clean and partial imports, branch changes, atomic
replacement, mapping changes, and approval-revision replay as specified in `C2-POLICIES.md`.

## Approved entries

| `n` | `mv` | Source | Domain | Branch | `fp` |
| --- | --- | --- | --- | --- | --- |

No entries are approved yet. Add only genuine tuples accompanied by the committed listing,
semantic review, and bundled registry update; do not insert placeholder fingerprints.
