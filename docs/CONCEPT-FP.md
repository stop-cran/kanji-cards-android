# Effective-content fingerprint approval registry

This append-only registry is the approval authority for mapping artifacts in
[CONCEPT-MAPS.md](CONCEPT-MAPS.md). The encoding, snapshot, replay, and failure rules are
specified in [C2-POLICIES.md](C2-POLICIES.md), especially sections 2.3, 2.4, and 9.2.

**Registry status: two approvals (`ar` = 2).** The owner approved the reviewed Grammar and
Counters mapping on 2026-12-07 ([decision](https://github.com/stop-cran/kanji-cards-android/issues/165#issuecomment-7489844620)). Entry `n` = 1 approves Grammar
(`mv` 0) and `n` = 2 approves Counters (`mv` 1), both for `stop-cran/learning-japanese@main` at
content commit `568514ee5241af6baf4a520466a109922f241b2e`. The schema requires a distinct,
strictly increasing `n` per entry, so the build's approval revision is 2, not 1. The committed
evidence is in [`concept-reviews/`](concept-reviews/). Test-only mappings and fingerprints must
never be treated as real approvals.

## Approval contract

Every entry has the tuple `(n, mv, source, domain, branch, fp)`:

- `n` is a strictly increasing global approval revision, in `1..999999`;
- `mv` is an existing immutable mapping artifact from `CONCEPT-MAPS.md`;
- `source` is the canonical lower-case repository, `domain` is Grammar (`g`) or Counters (`c`),
  and `branch` is the full selected branch;
- `fp` is the 64-lower-hex SHA-256 of the effective domain encoding, not the repository head
  or a claimed hash of files that the parser did not retain.

Entries are append-only and must also be bundled for the implementation. A capture records
`ar`, the build's largest approval `n`; replay uses only entries with `n <= ar`. An empty
registry has no largest `n`: it omits `shadow_capture` and uses the unverified-session path,
never a fabricated approval or sentinel. With a genuine `ar` but an unapproved fingerprint
(for example after a content change in the domain), the capture records `mv = null` and
remains unverified until a new entry approves the changed rows.

The cache holds one fingerprint per `(source, domain)`, with branch in the fingerprint input.
An accepted replacement must update content rows and the fingerprints together. The `f1`
encoding includes the source, branch, parser epochs, dependency resolution, persisted domain
rows and their position in the exact order defined by `C2-POLICIES.md`. A parser drop in the
domain, an unproven branch association, a missing fingerprint, or an unapproved tuple must
fail closed. Existing caches are ineligible until their next accepted replacement; no forced
reimport is authorized by O4-a.

## Tooling and semantic evidence required for an entry

The JVM authoring tool must parse the effective content, encode it as specified, compute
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

## Review tool

`ConceptReview` (`:core`, `io.github.stopcran.kanji.core.concept`) is the JVM tool for the
evidence above. It reads one content commit through `git archive` and the production
`SafeZip`/`ContentParser`, then reuses `CounterIndex.ids(mode)`, `ConceptArtifact` validation
and `DomainFingerprint.forDomain`. A Robolectric test checks that its listing equals the stored
`fpg`/`fpc` after an accepted sync. Run it from the repository root with JDK 17:

```
.\gradlew.bat -PcoreOnly :core:conceptReview -q "-Pargs=<command> --git-dir <content .git or bare clone>
  --source <owner/repo> --branch <branch> --commit <sha> --domain <g|c> --out <new dir> [...]"
```

`-Pargs` is split on whitespace, so paths must not contain spaces. Commands:

- `inventory`: every item with its modes in `CounterIndex`/Grammar order and its raw
  file/kind origins. More than one origin is a computed ambiguous item; the parser already drops a
  later colliding file, so the report's `incomplete` lists dropped domain evidence instead.
- `listing [--previous <listing.json>]`: the persisted domain rows with their keys, dependencies,
  epochs and actual `fp`, plus `changes-<d>.json` against an earlier listing.
- `author --proposal <file> [--registry <registry.json>]`: builds `artifact-<d>-<mv>.json`, its
  listing and a `review-<d>-<mv>.md` sheet marked UNAPPROVED CANDIDATE. The proposal names concepts,
  contexts and per-item associations explicitly. Every non-ambiguous item must be mapped or listed as
  unmapped; ambiguous items can be neither. Optional `modes` are an exact check only. Nothing
  is inferred from labels, filenames or counter strings. `mv` and `cid`/`cx` IDs are base-36
  counters (`mv` after the largest in `--registry`, by default the bundled registry; IDs in
  declaration order). Dropped domain evidence (an incomplete key set) is refused.
- `validate --artifact <file>`: rechecks an artifact against the commit's exact key/mode set
  and ambiguity, and writes `validation-<d>-<mv>.json`. Drift exits with status 2.

`remote.origin.url` must name the source. The branch is read from `refs/remotes/origin/<branch>`,
or from `refs/heads/<branch>` of a bare clone, never a local-only branch. The commit must be that
head or its ancestor; `commitIsBranchHead` records which. Outputs are
deterministic LF JSON/Markdown, and the tool never overwrites a file. Limitations: it reads the
Git archive rather than a published indexed package set, and it is no substitute for the human
review. Its output is candidate evidence; it never registers, bundles or approves anything.
## Approved entries

| `n` | `mv` | Source | Domain | Branch | `fp` |
| --- | --- | --- | --- | --- | --- |
| 1 | `0` | `stop-cran/learning-japanese` | `g` | `main` | `0f9a1c71ceaca776cb5faeb25d8c63456242cd0d56552f9f5baab0dee11a678b` |
| 2 | `1` | `stop-cran/learning-japanese` | `c` | `main` | `8b062b5e696b09bf9aa124f38342dccc511d754668b93ec4bb5d0758522e6b6c` |

Review records (first approval under each `mv`, so each lists every domain row and dependency):

- `n` = 1: [`concept-reviews/n1-g-mv0/`](concept-reviews/n1-g-mv0/): `proposal-g.json`,
  `listing-g.json` (119 rows, 424 dependencies), `review-g-0.md`, `validation-g-0.json`
  (0 problems). 3,539 items: 3,427 mapped into 455 concepts, 112 explicitly unmapped, 0 ambiguous.
- `n` = 2: [`concept-reviews/n2-c-mv1/`](concept-reviews/n2-c-mv1/): `proposal-c.json`,
  `listing-c.json` (140 rows, 68 dependencies), `review-c-1.md`, `validation-c-1.json`
  (0 problems). 689 items in 140 concepts (one per counter file), 0 unmapped, 0 ambiguous.

Reviewer and evidence: the owner approved the candidate and the corrections of its review guide
([decision](https://github.com/stop-cran/kanji-cards-android/issues/165#issuecomment-7489844620)). The guide sampled the listing; the owner did not sign off each row
individually, and the decision records that approval. The review sheets still carry the tool's
"UNAPPROVED CANDIDATE" banner because the tool never approves anything; this table is the approval.
Content evidence: `stop-cran/learning-japanese` commit `568514ee5241af6baf4a520466a109922f241b2e`
(branch head when authored). Its `grammar/`, `counters/` and `articles/` trees are identical to
`5bb77c76a45629d2f11dc3ac1ba9dcf2b7f90873`, the commit the review guide inspected.
