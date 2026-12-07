# Shared concept evidence and C2 shadow policy

## 0. Status and authority

The owner approved `c7d0` for shadow-only Phase B and the full #165 amendment on
2026-12-07 ([decision](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7482441259)).
This document consolidates the independently reviewed
[`c2s-7`](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7481855240),
[r1](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7481966122),
[r2](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7482012411),
[erratum](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7482050810),
[r3](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7482061665),
and [final O6 disclosure](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7482098094).
References to the Phase A implementation use
`09e6d04e27ffd15b52cdc034e3d35d83678a2c03`; this document itself does not implement Phase B.

- `c7d0` is approved for implementation and shadow observation. Existing eligibility,
  allowances, scheduling and extra-practice behavior remain unchanged by default.
- **Owner decisions of 2026-12-07** ([decision](https://github.com/stop-cran/kanji-cards-android/issues/165#issuecomment-7489844620)):
  - **Mapping approved.** The reviewed Grammar and Counters candidate, with the review-guide
    corrections (one Counter concept per counter file; Grammar `ofm-scenes` split into facets;
    exercises without a concept left unmapped), is the first genuine approval. It was authored
    with [`ConceptReview`](CONCEPT-FP.md#review-tool) bound to `stop-cran/learning-japanese@main`
    and is registered in [CONCEPT-MAPS.md](CONCEPT-MAPS.md) and [CONCEPT-FP.md](CONCEPT-FP.md).
  - **Time basis: UTC and elapsed time** (§8.3). C2 evidence, qualification and replay use UTC
    instants and UTC dates; spacing uses elapsed time (≥ 24 h) or UTC dates. No time-zone rules
    are needed, so `tz = null` no longer makes replay inconclusive. Learner-facing daily limits
    and reminders keep the device's local day.
  - **Acceptance bar: sanity, not proven efficacy** (§11.1). `c7d0` is worth trying if, in
    modelled runs, it reduces repetitive Grammar/Counter reviews without breaching the
    guardrails (time-averaged backlog, lapses, retention at fixed probe times). Simulation
    results are not evidence that it helps real learners.
  - **Opt-in applied mode, conditional** (§11.2). Only if the sanity bar passes would `c7d0` ship
    as an applied mode, off by default, for the owner's own trial. **The modelled sanity run
    ([PR #167 at `960b146`](https://github.com/stop-cran/kanji-cards-android/pull/167)) did not pass**, so no applied mode is implemented. On 2026-12-08 the owner dropped the applied/opt-in setting for now (too many settings; [#165](https://github.com/stop-cran/kanji-cards-android/issues/165)); a later revisit might instead detect mechanical versus conceptual memory per learner.
- Independent implementation review, observed shadow qualification and #160 calibration remain
  outstanding.
- C1 remains separate: Grammar may adopt it (#157), Counters defaults to off (#158); it never
  changes existing allowance, eligibility, scope or extra-practice gates.

The synthetic arithmetic, byte bounds and FSRS vectors below are not learner observations.
No private learner history is contained in this policy.

## 1. Scope and invariants
- **Shadow only.** A decision never changes any of the following: a due date, FSRS state, queue, grade, allowance, gate, readiness or familiarity, guided focus, per-facet quota, targeted or extra-practice behaviour, or any `Random` draw.
- The concept signal is derived. It is never written into a sibling's state, and unseen items get no state or score.
- **Required outputs.** Phase B will write one `shadow_capture` per eligible session start when a genuine approval revision exists, one `shadow_concept` per covered answer (§10.1), and `scheduling_ledger` updates (§10.4). With an empty approval registry, omit the capture and use the unverified path (§2.3). It will extend `session_start` with snapshot provenance. These are implementation requirements, not a claim that the rows already exist.

## 2. Mapping artifact and capture (Phase B prerequisite, O4)
### 2.1 Artifact identity and IDs
- **Artifact.** One immutable JSON artifact per mapping version `mv`.
  - It ships in `:core` resources, registered with its SHA-256 in `docs/CONCEPT-MAPS.md` (like `docs/DB-VERSIONS.md`).
  - CI must fail if a registered artifact changes or disappears, and artifacts are never deleted.
  - Each build has at most one active `mv` per (source, domain).
- **IDs** are opaque `[a-z0-9]{1,6}` strings, assigned by the reviewed authoring tool from counters. They are never hashed, truncated or deduplicated into an accepted map.
  - `mv`: next unused value in the registry; unique across all historical `mv`.
  - `cid`: unique within its `mv`.
  - `cx`: one per reviewed **logical context** (for example, one example sentence); unique within its `mv` and shared by every item of that context.
  - The artifact carries a reverse map (`cid` → concept name and source paths, `cx` → context label and its items).
- **CI rejects:**
  - a duplicate `cid` or `cx`, even on disjoint keys;
  - a key in two concepts, or an item with two `cx`;
  - a concept with more than 200 items;
  - a missing `cx`;
  - ID exhaustion (36⁶ = 2 176 782 336 values per namespace).
  - Intentional `cx` sharing within a context is allowed.
- **Contents.** Concepts with full, untruncated SRS keys `(stack, item, modes)`, each item with its `cx`, and an explicit `ambiguous` key list. Binding: `sourceId` and domain. Approved fingerprints are **not** in the artifact; they are in the append-only approval registry (§2.4).
### 2.2 Adapters (reviewed, never inferred from labels or file names)
- **Grammar.**
  - Item = exercise ID; mode = `Grammar`. Choose and type share this **one** SRS key; the presentation comes only from the detail row.
  - Concept = the reviewed introduction group or safe facet.
  - Exercises built on one example share a `cx`.
- **Counters,** per `CounterIndex.ids(mode)` (Counters.kt:32–65):
  - forward card IDs in `Choose` and `Type`, plus `Reading` when `canRead`;
  - reverse IDs in `Noun`;
  - expression IDs in `Expression`, plus `Reading` when `canRead`.
  - A forward card and a reverse or expression question share a `cx` only where the review records that correspondence.
- **CI validation** against the bound content fixture:
  - The artifact's `(stack, item, mode)` set must equal the index output for every mapped item.
  - An ID produced by two files or two kinds is listed as `ambiguous`, never merged.
### 2.3 Capture (in the snapshot's own transaction)
- **What is read.** Inside the transaction that captures questions and state (Grammar ordinary 219–232 and targeted 153–174, and the Counter snapshot), the capture reads:
  - `sourceId`, branch, `contentVersion` and the cached revision;
  - the current-cache domain `fp` with its `fv` (§2.4) and the bundled approval-registry revision `ar`;
  - the informational `tz` label (§8.3; always null on Android, never read);
  - and resolves `mv`, set only if a registry entry with `n ≤ ar` approves (`mv`, source, domain, selected branch, `fp`).
- **Capture branch.** `shadow_capture.br` is the selected branch when it is ≤ 17 characters, and otherwise an explicit `null` counted in the ledger's `lb`. It is never an empty string or a prefix.
  - The selected branch is the durable `accepted_source` branch of the same source. It is not `SchedulingWiring.provenance()`'s head-matched branch, because ordinary sync never records an accepted head; an intentional default selection (`head = ""`) left every default-source capture at `mv = null`. This is found on the API 35 emulator. The gate is unchanged: `fp` hashes the branch the cache was replaced from.
- This capture is stored in the VM snapshot and carried unchanged through restoration.
- **`session_start`** is written from this capture, not from `SchedulingWiring.provenance()` at `activate()` (GrammarQuizViewModel.kt:281). A source longer than 64 or a branch longer than 48 UTF-16 units is written as explicit `null`, never clamped, and counted in the ledger's `ls` (§9.5 item 6). Shadow verification never reads these fields.
- **`shadow_capture`** (§9.2) is written once in the same session-row transaction, after
  `session_start` and its decision rows, when the registry supplies a genuine `ar`.
- **Unverifiable capture.** A source not matching `^[a-z0-9._-]{1,39}/[a-z0-9._-]{1,100}$`, a revision that is not 40 lower-hex characters, an absent `fp`, an `fp` not approved for the selected branch at `ar`, or a missing or hash-failing artifact → the capture records `mv = null`. Its answers get `st = v`, and the reason is the first matching §6 row (`up` unless rows 0–2 fire).
- **Empty approval registry / missing `shadow_capture`.** An empty registry has no valid `ar`:
  omit the capture rather than invent a sentinel or an approval, and treat the session as
  unverified. Older starts, a dropped row, and restoration without the in-memory capture also
  use this path. Its answers get `st = v` under the normal reason precedence (§6). When a genuine
  `ar` exists but the current mapping or fingerprint is unapproved, record that valid `ar` with
  `mv = null` instead; it is likewise unverified. Consequently no row qualifies until the first
  genuine approval revision.
### 2.4 Domain fingerprint and approval registry (new cache prerequisite)
- **Why new metadata is needed.** At `09e6d04`, `CounterEntity`/`GrammarEntity` store reserialized model JSON with no per-file hashes, and `SyncMetaEntity` has no fingerprint (Database.kt:90–94, 199; ContentSync.kt:99–132, 577).
  - A partial import can skip a missing or corrupt file under the same head SHA.
  - `ContentParser` drops a Counter reverse item whose referenced file is missing (ContentParser.kt:122–150, 459–477).
  - So neither the head SHA nor the file hashes identify the effective domain.
- **Authority.** The cache is keyed and replaced per source (Database.kt:364–368, 451–470).
  - The authoritative value is one `fp` per **(source, domain)** for the current cache, held in new sync-metadata columns `fv`, `fpg` and `fpc`.
  - It must be written in the same `replaceContent` transaction as the rows, on every path that writes or deletes domain rows: ordinary sync, a row-rewriting unchanged-head refresh or migration, and candidate acceptance.
  - Changing domain rows without rewriting both values is a defect, and a test fails on it.
  - The branch is not a key. It is an input of `fp`, so a cache last replaced from branch B can never present A's value, and an unproven branch association fails closed.
- **Canonical bytes (`fv = f1`).** `fp = SHA-256(E)`.
  - **Encoding:** every field in `E` is an 8-byte big-endian length followed by its UTF-8 bytes, and every list is an 8-byte big-endian count followed by its elements. Integers are decimal-ASCII fields.
  - **Order:**
    1. `"f1"`;
    2. the domain, `"g"` or `"c"`;
    3. the canonical lower-case source;
    4. the branch selected for that replacement;
    5. the domain's parser epochs, in a fixed order;
    6. the dependency list;
    7. the row list.
  - **Dependencies:** a deduplicated list of triples (kind, referenced ID, `"1"` if resolved or `"0"` if not), sorted by unsigned UTF-8 bytes.
    - Counters: linked article IDs and Counter-card references (ContentParser.kt:130–150, 459–477).
    - Grammar: linked article IDs and word IDs.
    - Referenced bodies are excluded.
    - **Parser drops (`c2s-6`, fail closed).** `ContentParser` must report every drop for the domain (a skipped missing or corrupt file, a dropped Counter reverse item, an item removed because a reference is unresolved) at the point of the drop, in its parse result. If the accepted import has any drop record for the domain, its stored `fp` is `null` → `v`. Unresolved references that remove nothing stay as `resolved = 0` triples. Disclosed: a partially broken domain stays `v` until a clean import.
  - **Rows:** every accepted domain row, sorted by primary key as unsigned UTF-8 bytes. A row is the list of **all** its persisted columns in entity-declaration order, **including `position`**, because reads order by it and `CounterIndex` resolves by iteration order. Each column is a one-byte type tag followed by its field:
    - `N`: null, with no field;
    - `S`: string;
    - `I`: integer;
    - `B`: `"0"` or `"1"`;
    - `R`: 16 lower-hex IEEE-754 bits.
    - Stored model JSON is hashed byte for byte, so a serializer change must bump `fv` or the epoch.
  - The tags and the prefixes make the encoding injective; collision resistance rests on SHA-256.
  - **Vectors:** Phase B must commit a synthetic fixture publishing `E` as hex and its `fp`. The JVM, Robolectric and instrumented API 29/35 results must match; any difference blocks Phase B.
- **Approval registry.** The registry is `docs/CONCEPT-FP.md` plus a bundled resource. It is an append-only list of entries `(n, mv, source, domain, branch, fp)`, with `n` non-decreasing. One approval revision `n` may approve several tuples, but at most one entry per (source, domain, branch); the owner's first approval ([#165 comment 7489844620](https://github.com/stop-cran/kanji-cards-android/issues/165#issuecomment-7489844620)) is revision 1 for both Grammar and Counters. CI rejects edits or removals.
  - **Meaning:** an entry asserts that the `mv` artifact's §2.2 validation passed against the effective content with that `fp`. The JVM tool ([`ConceptReview`](CONCEPT-FP.md#review-tool)) must run the same parser and encoder on a clean checkout.
  - **Semantic re-review (`c2s-7`).** §2.2 checks only the key/mode set, so every entry also needs a committed review record.
    - The tool lists every domain row and dependency whose canonical bytes (§2.4) differ from the previous approved `fp` for that `mv`; for the first approval, it lists all of them.
    - For each listed key, the record establishes its approved concept, `cx`, Counter ownership
      and contexts on first approval, or confirms those associations are unchanged on later approvals.
    - CI rejects an entry whose record does not cover every key in the tool's **committed listing**. CI does not regenerate the listing from pinned content commits. A human reviewer must verify that it was produced from the content represented by that `fp` and that the semantic record is correct.
    - A changed or ambiguous association gets **no** entry: the `fp` stays `v` until a new `mv` is used.
    - Disclosed: CI checks the review record against the committed listing, not the listing's correctness or the meaning of the review. Those are human-review responsibilities.
  - **Capture:** `ar` = the build's largest `n`, recorded in the capture (§9.2). Replay uses the archived registry restricted to `n ≤ ar`. The empty registry has no largest `n`; it cannot produce the required non-null `ar`. Omit the capture and use the unverified path (§2.3); do not invent an approval or sentinel.
  - **Consequence:** an edit with unchanged semantics needs a new entry and a build carrying it, **not** a new `mv`. Lookback under `fp` A stays verified for a target under `fp` B when both are approved for that `mv` (§3.4).
  - **Disclosed costs:**
    - An edit that needs a new `mv` lapses lookback for up to 21 dates.
    - An unapproved `fp` is `v` until a build carries its approval.
    - A branch switch changes `fp`.
- **Existing caches** (no domain `fp`, so capture `fv = null`) → `v` until the next accepted replacement; never a rollback for null fingerprint metadata (§9.2). O4-a does not force a reimport.
- **Coverage monitoring** (aggregate analysis only; it never changes app behaviour).
  - It runs per (source, domain, `pv`) and per **observed** date: any date with at least one covered answer, from the ledger and the rows, whatever its `mv`. `mv = null` rows are in the denominator.
  - Reported:
    - the `v` share;
    - the `nx > 0` share;
    - the `id-lossy` lookback rows and units;
    - `tl` (target-lossy at write time, §3.4) and, separately, `ta` (target links unavailable at replay);
    - decisions made non-evaluable only by these;
    - the evaluable count.
  - **Maintenance trigger:** on 3 consecutive observed dates, any of these: a `v` share above 20%, an `nx > 0` share above 20%, or **zero evaluable rows**; and on any single date, an unattributed (`?`) overflow or `tl` count > 0 (§10.4). The trigger never depends on dates qualifying.

## 3. Evidence
### 3.1 Source and as-of set
- Only canonical `review_log` rows are evidence. Practice-only confirmations, `scheduling_events`, prior shadow results and due dates are never evidence.
- **Frozen inputs.** Instant `T` (ms); `D` = the **UTC date** of `T` (§8.3). The zone `Z` is recorded for the ledger only and never affects a decision. `HW` = the largest `review_log.id` visible before the target insert.
- **As-of set:** rows with all of the following:
  - the same `sourceId` and stack;
  - a key in the target's concept;
  - `id ≤ HW` and `atMs ≤ T`;
  - a UTC date in `[D−21, D−1]`, i.e. 21 **UTC dates**.
  - Rows are ordered by `(atMs, id)`.
- **ID invariant.** Room's `autoGenerate` yields positive IDs, but SQLite does not enforce positivity.
  - `HW` = `COALESCE(MAX(id), 0)`; an empty table gives the valid `HW = 0`.
  - `HW < 0` → row 0 (§6).
  - If `HW ≥ 0` and any target or mapped-concept row with `id ≤ HW` has `id ≤ 0`, the status is `v` (all counts 0).
  - So `0 ≤ ne ≤ hw` always holds.
### 3.2 Units (O2: context/day)
- One unit per **(context `cx`, UTC date)** among the remaining rows.
- Outcome = the worst over all of that context's rows that day: failure if any Again, else Hard if any Hard, else success.
- A success unit is production if any of its rows was production (Counter Type, Expression, Reading; Grammar `type`).
- **Per-date success cap (O2 default, `k = 3`).**
  - On each UTC date, at most 3 verified success units are **counted**: production first, then by `cx` bytes.
  - Failure, Hard and unverified units are never capped.
  - `ns`, `nc`, `np` and `nd` use counted units only, so `ns ≤ 63`.
  - Burst check: 197 different-context Goods on D−10, plus one Good and one Again on D−11 → `ns` = 3 + 1 = 4, `nf` = 1 → 80% → `p`. Uncapped, this would be 198/199 = 99.5% → `e`.
- Counterexample check:
  - 100 A-items in one `cx` with Good on D−10;
  - B and C (their own contexts) with Good on D−11 and Again on D−10;
  - → successes A/D−10, B/D−11, C/D−11 and failures B/D−10, C/D−10 → 3/5 = 60% → `w` (unaffected by the cap).
### 3.3 Context exclusion (O2-a)
- Exclude every row of every item sharing the target's `cx`, in every mode and presentation, including the target itself.
- `nk` = distinct mapped contexts of the concept other than the target's `cx`. `nk < 3` → status `s`.
### 3.4 Verification of a row
A lookback row is verified iff all of the following hold:
1. **Log.** `ReviewLogEntity.sessionId` (Database.kt:150–161) is non-null.
2. **Attempt.** Exactly one `answered_attempt` has `reviewLogId` = row ID, and:
   - its session equals the log's `sessionId`;
   - `can = true`;
   - its mode and grade equal the row's;
   - `rd` is null or empty.
   - The payload has no `truncated` key and its item is exactly equal to the row's item.
   - Otherwise (an item clamped at 64 UTF-16 units, or 63 when a surrogate pair crosses the boundary, or shortened by the 384-B loop) the row is **unverified** (`id-lossy`). No prefix match is accepted.
3. **Capture.** That session has exactly one `shadow_capture` with:
   - non-null `mv` equal to the target's `mv`;
   - `src` equal to the row's `sourceId`;
   - `dm` equal to the row's domain.
   - Its `fp` was approved at its own `ar`, which is checked at capture.
4. **Grammar detail.** Exactly one `grammar_responses` row has `reviewLogId` = row ID, with:
   - `sourceId`/`stack`/`exerciseId` equal to the row's;
   - `correct ⇔ grade ≥ 2`;
   - `promptType ∈ {choose, type}`.

A success unit is verified iff every row in it is verified. Unverified success units are excluded from the numerator and the denominator and counted in `nx`. Failure and Hard units always count (fail-closed).

**The target itself.** Its rows do not exist yet when the decision is made.
- In the decision transaction, the attempt payload is pre-encoded **before the decision** (§8.1 step 4a). If `clamp(item, 64) ≠ item`, or the encoded attempt carries `truncated`, then `st = v`; the reason follows §6 precedence (rows 0–9 can fire first, otherwise row 10 `up`). It is counted as `tl` in the ledger, never in `nx`.
- At replay and qualification, the target's own log session, attempt, capture and (for Grammar) detail must pass items 1–4. A failing target is non-evaluable and counted by the analyzer as `ta` (target links unavailable at replay), not `tl`, which is the write-time ledger count.
### 3.5 Counts (exact; none saturates)
All counts are over the as-of rows remaining after exclusion:
- `ne`: those rows (`≤ hw`);
- `ni`: distinct items (≤ 200);
- `na`: distinct UTC dates, any outcome (≤ 21);
- `nm`: distinct modes (≤ 5);
- `ns`, `nh`, `nf`, `nx`: verified-success, Hard, failure and unverified-success units (each ≤ 200 × 21). `nu = ns+nh+nf+nx` (counted units after the §3.2 cap) is derived by readers, not logged;
- `nc`: distinct contexts with ≥ 1 verified success unit;
- `np`: the same, for production;
- `nd`: distinct dates with ≥ 1 verified success unit;
- `nk` (§3.3).

Ratio `r = ns/(ns+nh+nf)`, compared by integer cross-multiplication.

## 4. Concept status (computed whenever row 0 does not fire)
First match wins:
1. `v`: unknown provenance (§2.3, §3.1 ID invariant).
2. `u`: unmapped.
3. `a`: target key ambiguous.
4. `s`: `nk < 3`.
5. `n`: `ns+nh+nf = 0`.
6. `w`: a failure unit on `D−7 … D−1`, or `10·ns < 8·(ns+nh+nf)`.
7. `e`: `10·ns ≥ 9·(ns+nh+nf)`, `nc ≥ 3`, `nd ≥ 2`, and `np ≥ 2` for a production target. A production target is a Counter Type, Expression or Reading target, or a Grammar target whose **queued** `promptType` is `type` (§8.1).
8. `p`: otherwise.

For `v`/`u`/`a`, all counts are 0 and `cid` is null.

## 5. Target history (gates only, never evidence)
### 5.1 Query
Target rows:
- the target item in **any** mode or presentation;
- the same source and stack;
- `id ≤ HW`, `atMs ≤ T`;
- all dates including `D`;
- ordered `(atMs, id)`;
- never the new row.
### 5.2 Gates
- **G2 (`few-reps`, O7 default):** fewer than 2 prior **verified** rows of the **same key** with grade ≥ 3. Verified means the row passes **all of §3.4 items 1–4**: in particular its capture has `src` and `dm` equal to the row's, a **non-null `mv` equal to the target's `mv`**, and an `fp` approved for that `mv` at the capture's own `ar` (replay restricts the archived registry to `n ≤ ar`).
  - **Compatibility rule:** same `mv` only. `mv` artifacts are immutable, so equal `mv` fixes the item→`cid`/`cx` semantics; no cross-`mv` compatibility is claimed, so a new `mv` lapses G2 history as it lapses lookback (O4/O7).
  - Successes under an unapproved capture (`mv = null`), an unapproved `fp`, or another `mv` (including a reused item ID under a changed mapping) never count.
  - Unverified successes, including all pre-Phase-B history, never count. A legacy item therefore needs two Phase-B-era verified successes before it can be `el` (disclosed in O7).
  - Grammar choose and type share one key, so both successes may be choose presentations, possibly on one day.
  - **Retained telemetry (`c2s-7`).** Links (`answered_attempt`, `shadow_capture`) are pruned after 180 days or 40 000 events, while `review_log` persists.
    - At decision time, a success whose links are not retained is absent, which fails closed toward `fr`.
    - **Gate replay** must reproduce G2. No G2 count is logged; adding one would exceed the 384-B capture.
      - For a row past row 5, replay must find ≥ 2 verified same-key successes.
      - For an `fr` row, classify each prior same-key grade ≥ 3 canonical `review_log` row
        with `id ≤ HW` and `atMs ≤ T`, in this order:
        1. `sessionId` null, or `coverageStart` null: **never-written**, excluded.
        2. `sessionId` non-null, but its `study_sessions` row is missing: **unresolvable**;
           the decision is inconclusive.
        3. Session row exists, but its `startedAtMs` has a UTC date before
           `coverageStart − 2`: **pre-coverage**, excluded as never-written.
        4. Otherwise: **anchored**.
      - If any prior success is unresolvable, the row is inconclusive. Otherwise, when the
        anchor set is empty the `fr` gate is evaluable; when nonempty let `s₀` be the minimum
        `study_sessions.startedAtMs` of its anchored sessions. The gate is evaluable only if:
        - `prunedThrough` is null or < (UTC date of `s₀`) − 2; and
        - `eventsTruncated = false`, or the `atMs` of the `truncatedBeforeId` row is < `s₀`.
        An absent, inconsistent or unavailable export marker/row is inconclusive (§10.4).
      - If **any retained** `session_start`, capture or attempt link of an anchored session
        has `atMs < s₀`, the row is inconclusive. Session starts can precede reviews by days,
        and attempts use a wall clock that can move backwards. For correctly ordered links the
        pruning proof uses the ±2-date bound; truncation is compared by instant, not date.
      - If either condition fails, the row is **inconclusive** (non-evaluable, §10.3), never a mismatch.
    - **O6/O7 disclosure:** G2 uses retained verified telemetry, not a permanent achievement.
      A long-interval revisit after pruning can return to `fr`; lost proof makes replay
      inconclusive. Backward-dated links lost to pruning or truncation are not detectable
      (rare undetectable writer over-count).
- **Typed rule** (Grammar only, full history). The queued `promptType` must be `choose` or `type`, otherwise `tu`.
  - If **any** target row in the full history has unknown detail (§3.4 item 4 failing: missing, duplicate or malformed detail, invalid `promptType`, or `correct`/grade mismatch) → `tu`, whatever its position (`c2s-7`).
  - Otherwise let `L` be the latest target row with a `type` presentation; `L` with grade ≠ Good → `tw` (O3-a).

## 6. Decision: total precedence (exactly one reason; first match wins)
| # | `rs` | Condition |
|---|---|---|
| 0 | `tr` | Representability: `T ∉ [0, 9 996 846 399 999]`; `HW < 0`; or persisted `lastReview ∉ [0, 9 999 999 999 999]`; or (`c2s-7`) the **precomputed actual due `bd`** (§7.1) `∉ [0, 9 999 999 999 999]`. The row-0 payload is defined in §9.1. **ID exhaustion is not a row-0 case (`c2s-6`):** inserted IDs are asserted ≤ 2⁵³−1, and if the new `review_log` ID or either new `scheduling_events` ID would exceed it (including `HW ≥ 2⁵³−1`, or an AUTOINCREMENT sequence ahead of `MAX(id)`), the assertion throws and the whole review rolls back (#165 commit-or-fail; release-blocking, practically unreachable). Genuine INT64 exhaustion is SQLite's own insert failure → rollback. |
| 1 | `pm` | `pm = 2` (§8.2) |
| 2 | `ck` | A raw query, run **before** any as-of filter, finds a target or mapped-concept row with `id ≤ HW` and `atMs > T`; or `pl > T`. |
| 3 | `gr` | grade ≠ Good |
| 4 | `nr` | `pm = 0`, or the persisted pre-phase ≠ Review |
| 5 | `fr` | G2 (§5.2) |
| 6 | `sd` | `pl = null`, **or** `T − pl < 86 400 000`, **or** the UTC date of `pl` ≥ `D` |
| 7 | `if` | any Again on the target item, any mode, UTC-dated `D−21 … D` |
| 8 | `tu` | §5.2 |
| 9 | `tw` | §5.2 |
| 10 | `up` / `um` / `am` / `sm` | `st` = `v` / `u` / `a` / `s` |
| 11 | `ne` | `st ∈ {n, w, p}` (a reason value, not the count key) |
| 12 | `si` | the post-answer phase is not Review on the day path (then `b = fb = null`), or `b < 3` |
| 13 | `cg` | `a ≤ b` or `fa ≤ fb` |
| 14 | `fc` | O1-a only: `10·fa > 13·fb` |
| 15 | `el` | otherwise |

- Rows 1–15 always compute the status and counts.
- Row 0 does not: it logs `st = v`, counts 0 and `ef = 1000`, with the nulls listed in §9.1.
- Hard and Easy answers carry `gr` unless rows 0–2 fire first.

## 7. Interval arithmetic (integer, portable)
### 7.1 Base
- `b = fsrs.intervalDays(newStability)` and `fb = fsrs.fuzzed(b, sd)`, both from the same `Fsrs` instance that produced the actual due. Phase B exposes `maxIntervalDays`.
- `bd` = the precomputed due in ms, taken from the queued FSRS output on **every** path. On the day path, `bd = T + fb·86 400 000`.
- **Representability (`c2s-7`):** an out-of-range `bd` is row 0 (§6), so the `T` bound alone is not relied on: at `T = 9 996 846 399 999`, a 37-day interval gives `bd` = 10 000 043 199 999 → row 0. The derived `counterfactualDueMs` ≤ `bd` + 36 499 days < 1.32×10¹³ < 2⁵³. A global `T ≤ 6 846 399 999 999` was rejected as needlessly broad. The check only reads the queued value; the actual due is untouched.
### 7.2 Counterfactual
- Initial values: `dc := 0`, `da := 0`, `ef := 1000`, `rf := 1300`.
- Adjusted interval:
  - O1-a (approved `c7d0`): `a = min(⌊13b/10⌋, b+30, 365, maxIntervalDays)`.
  - O1-b (unapproved comparison): `a = min(⌊(13b+5)/10⌋, b+30, 365, maxIntervalDays)`.
- `fa = fsrs.fuzzed(a, sd)`.
- Only when `rs = el`: `dc = fa − fb` and `ef = ⌊(2000a + b)/(2b)⌋`. #165's `counterfactualDueMs = bd + dc·86 400 000` and `appliedDueMs = bd + da`.
  - Shadow: `da = 0`, so `appliedDueMs = bd` and the review keeps its base due. The
    conditional applied mode (§11.2) is not implemented.
### 7.3 Frozen algorithms and known-answer vectors
- **`fz = f1` (seed and fuzz):**
  - `seed = Java String.hashCode("$item|$modeName|$vr")` over UTF-16 code units, as a signed int32 widened to Long.
  - `fuzzed(d, s)`: `d` if `d < 3`; spread 0.10 below 7 days, else 0.05; `unit = ((s·−7046029254386353131) mod 2⁶⁴ >>> 11)/2⁵³`; `roundToLong(d·(1+spread·(2unit−1)))`, clamped to `[2, 36500]`.
  - Seed vectors: `synthetic0|CounterChoose|2` → −1602349800 (`fuzzed(100)` = 102); `…|3` → −1602349799 (99); `synthetic6|CounterChoose|2` → −2072426210 (6→5, 7→7, 8→8); `é|Grammar|0` → 73713064; `𠮷x|Grammar|1` → −1782490205.
- **`fc = c1` (FSRS config):** the FSRS-5 weights, retention 0.9, `maxIntervalDays` 36500, Again step 10 min, exactly as in Fsrs.kt at `09e6d04`.
  - Known-answer vectors, produced by the real `Fsrs.review`. Common inputs: `T0 = 1767225600000`; `R` = Review, S=10.0, D=5.0, last=`T0`, due=`T0`+10 d, reps 3, lapses 0.

| # | Pre-state | Grade, now, cap | Seed | Output (S, D as raw double bits) |
|---|---|---|---|---|
| K1 | New | Good, `T0`, none | `synthetic0\|CounterChoose\|0` = −1602349802 | Review, S `0x4009624dd2f1a9fc`, D `0x401521367d3c7fc6`, b=fb=3, due 1767484800000, reps 1 |
| K2 | New | Good, `T0`, cap 1.0 | same | Review, S 1.0, D as K1, b=fb=1, due 1767312000000 |
| K3 | `R` | Good, `T0`+10 d | `g-ex-1\|Grammar\|3` = −781457665 | S `0x40407a25528faa90`, D `0x4013f7a2fe440474`, b=33, fb=32, due 1770854400000, reps 4 |
| K4 | `R` | Hard, `T0`+10 d | same | S `0x402ea0b916b11124`, D `0x4017329ecd5cdbdc`, b=fb=15, due 1769385600000 |
| K5 | `R` | Easy, `T0`+10 d | same | S `0x4053a83bf0cbf6a7`, D `0x4010bca72f2b2d0d`, b=79, fb=77, due 1774742400000 |
| K6 | `R` | Again, `T0`+10 d | same | Learning, S `0x4000dc8fdb050631`, D `0x401a6d9a9c75b343`, due 1768090200000, lapses 1 |
| K7 | `R` | Good, `T0`+2 h (short-term) | same | S `0x402c27c9e2f6f56a`, D as K3, b=fb=14, due 1768442400000 |
| K8 | Review, S=300, D=3, last=`T0`, reps 9, lapses 1 | Good, `T0`+300 d | `synthetic6\|CounterType\|9` = −608119352 | S `0x408c811e000bbe5b`, D `0x4008021d6fa10538`, b=912, fb=889, due 1869955200000, reps 10 |

- Any change bumps `fz`/`fc`. An unknown ID makes decision replay inconclusive.
### 7.4 Disclosed ranges (arithmetic properties of a uniform `unit` grid, not learner-event rates)
- **O1-a**, grid b = 3…365 × 1 000 midpoints `(i+0.5)/1000` (363 000 combinations):
  - `cg` 2 180: all of b=3 (a=3) and b=365 (a=365), i.e. 2 000, plus 180 fuzz-equal;
  - `fc` 17 211 = **4.7413%**. Excluding b=3 and b=365, the share is 17 211/361 000 = 4.7676%.
  - Pre-fuzz `ef` ≤ 1300; post-fuzz `fa/fb` ≤ 1.3 by the `fc` gate.
  - Examples: b=6 with the `synthetic6` seed gives fb=5, fa=7 → `fc`; b=100 gives fb=95, fa=124 → `fc`.
- **O1-b**, grid b = 3…364 × 2 001 endpoints `i/2000` (724 362 combinations):
  - `cg` 25 (fuzz-equal). Adding b=365 would add 2 001 `cg` with `a = b`.
  - Half-up maps b=3→4 (ef 1333), 5→7 (1400), 6→8 (1333), 10→13.
  - Pre-fuzz `ef` ≤ 1400; post-fuzz ratio up to 1.6 (b=6: fb=5, fa=8).
- **Upper cap.** b=500 → a=365 → `cg`, `dc = 0`.
### 7.5 Policy/config registry
- `pv` (`[a-z0-9]{4}`) identifies an immutable registered configuration. A change to a
  selection, threshold, `fz`, or `fc` requires a new `pv`; unknown values are skipped-unknown.
- **Approved `c7d0`:** O1-a (floor and `fc`); O2-a (exclude the entire target context,
  context/day units, at most three counted verified success units per date); O3-a
  (Hard is denominator-only, fails the current Good gate, and typed weakness blocks);
  O4-a (effective-content fingerprint and human-reviewed approval registry, no forced import);
  O5 (shadow-only; the conditional applied mode of §11.2 is not implemented); O6-a (at least 28 qualifying dates, not
  necessarily consecutive, ≥ 200 evaluable and ≥ 30 `el` rows per stratum on those dates);
  O7 (≥ 2 retained, verified same-key successes with the same approved `mv`); O8
  (review/state and telemetry commit or fail together). `fz = f1` and `fc = c1` (§7.3);
  all other thresholds are those in this document.
- `c7h0` is the separately identified **unapproved comparison candidate**, identical except
  for O1-b. Its existence does not authorize implementation, use, or a live trial.

## 8. Transaction, provenance and replay
### 8.1 Mandatory sequence (one outer Room transaction)
The queued write carries:
- the VM pre-FSRS snapshot (or null) and the precomputed FSRS output;
- `T`, `Z`, grade, item, mode, `vr`, `sd`;
- for Grammar, the pending `GrammarResponseEntity.promptType`;
- the session ID and its in-memory capture;
- the VM's own `source` and `domain`, and the writing build's registered `pv` (a build constant), used for ledger attribution (§10.4, `c2s-7`); a restored session rebuilds them from its restored snapshot and the current build;
- the reserved seqs.

Steps, in order:
1. Read the persisted pre-state.
2. Read `HW`.
3. Read the session's `shadow_capture` and compare it with the queued capture; any difference → `v`.
4. Run the raw skew query, then the as-of evidence, target history, links and detail rows.
   - 4a. Pre-encode the target's `answered_attempt` payload (pure and deterministic) and determine whether it is lossy (§3.4).
5. Compute the decision (read-only), including `st = v` for a lossy target with the §6 reason precedence.
6. Write the precomputed state unchanged, then the canonical log and detail, then the `answered_attempt` (the bytes from step 4a)/`shadow_concept` pair, then the ledger update (§10.4).
   - The detail's `promptType` must equal the queued value; a mismatch is unexpected → rollback.

Error handling:
- Expected states are reasons or statuses.
- Unexpected exceptions roll the whole review back, as #165 requires.
- `CancellationException` is rethrown.
- The actual FSRS state is never recomputed or changed.
### 8.2 Pre-state comparison
- `pm = 0`: no persisted row and a null VM snapshot.
- `pm = 1`: both present and equal at Room ms precision on phase, stability and difficulty bits, reps, lapses, `lastReview` and `due`.
- `pm = 2`: anything else, including a VM snapshot with no persisted row, or a persisted row with no VM snapshot. Equality does not prove bit-identical VM input.
- `ph`, `pl` come from the persisted row. They are null when there is no persisted row, and `pl` is also null when `lastReview` is null.
- `vr` = the VM's seed reps (`state?.reps ?: 0`, int32) and `sd` = its int32 seed. Both are lossless.
### 8.3 Clocks and time basis (owner decision of 2026-12-07)
- `T` is the VM's FSRS `now`, floored to ms. `Z` is frozen with it and passed to the writer, which uses it only for the ledger's writer-local date (§10.4) and the envelope.
- `Z.id` must be at most 40 characters. Every `ZoneId.of` result for tzdb regions (longest 32) or offsets is at most 40. A release-blocking test asserts this over `ZoneId.getAvailableZoneIds()`. Any other zone is unexpected → rollback.
- **UTC basis.** Every C2 evidence, gate, qualification and replay date is the **UTC date** of an instant; spacing uses elapsed time (≥ 24 h) or UTC dates. No time-zone rules are needed to reproduce a decision.
- **`tz` is informational.** The capture keeps the `tz` field, but Android cannot prove which rules provider `ZonedDateTime` uses (hidden-API policy on API 29 and 35), so it is always `null`. A `null` (or any) `tz` neither gates verification nor makes replay inconclusive.
- Learner-facing daily limits, allowances and reminders are outside C2 and keep the device's local day.
### 8.4 Two replays
- **Evidence replay:** from canonical rows (`id ≤ HW`), the registered artifact, links and `T`, it reproduces `st` and the counts using UTC dates. It is inconclusive if any needed row, link or artifact is unavailable.
- **Decision replay:** it also uses the persisted target detail's `promptType`, and checks `sd = hash(item|mode|vr)`, `fb`, the gates from `pm`/`ph`/`pl`, and `a`, `fa`, `ef`, `dc`. Rows with `pm = 2` and row-0 rows are excluded from counterfactual analysis.

## 9. Schemas
### 9.1 `shadow_concept` payload (all keys always present; ASCII `[a-z0-9]` strings; no item IDs or user text)
| Key | Meaning | Range | Null when |
|---|---|---|---|
| `sv` | kind schema (#165 `shadowSchema`) | `1` | never |
| `pv` | registered config (§7.5) | `[a-z0-9]{4}` | never |
| `mv` | mapping version | `[a-z0-9]{1,6}` | none bound |
| `cid` | concept | `[a-z0-9]{1,6}` | `st ∈ {v,u,a}` |
| `st` | status | `v u a s n w e p` | never (`v` on row 0) |
| `rs` | reason | §6 | never |
| `hw` | high-water ID | 0 … 2⁵³−2 (a larger `HW` rolls back, §6) | row 0 when `HW < 0` |
| `pm` | comparison | 0, 1, 2 | never |
| `ph` | persisted phase | 0 New, 1 Learning, 2 Review | no persisted row |
| `pl` | persisted lastReview ms | 0 … 9 999 999 999 999 | no persisted row, null lastReview, or out of range (then row 0) |
| `vr` | VM seed reps | int32 | never |
| `sd` | VM seed | int32 | never |
| `bd` | `baseDueMs` | 0 … 9 999 999 999 999 | row 0 |
| `dc` | (`counterfactualDueMs` − `bd`) / 86 400 000 | 0 … 36 499 (non-zero only for `el`) | row 0 |
| `da` | `appliedDueMs` − `bd` | `0` (shadow); any other value throws | row 0 |
| `b`, `fb` | base days, fuzzed | 1 … 36 500 | no day interval, or row 0 |
| `a`, `fa` | adjusted days, fuzzed | 1 … 36 500 | before row 13, or row 0 |
| `rf` | `requestedFactor` ×1000 | `1300` | never |
| `ef` | `effectiveFactor` ×1000 | 1000 … 1400 | never |
| `ne ni na nm` | #165 totals: events, items, local days, modes | §3.5 | never (0 for `v/u/a` and row 0) |
| `ns nh nf nx` | units (`ns ≤ 63` under the cap; the byte proof keeps 4200) | 0 … 4200 | never (0 likewise) |
| `nc np nk` | contexts | 0 … 200 | never (0 likewise) |
| `nd` | success dates | 0 … 21 | never (0 likewise) |
### 9.2 `shadow_capture` payload (one per session; strict, lossless)
| Key | Meaning | Range | Null when |
|---|---|---|---|
| `sv` | kind schema | `1` | never |
| `src` | source ID | ≤ 140 chars, §2.3 regex | not canonical → `v` |
| `rev` | content revision | 40 lower-hex | not valid → `v` |
| `dm` | domain | `g` or `c` | never |
| `fv` | fingerprint version | `"f1"` | exactly when `fp` is null (cache not yet fingerprinted, e.g. migrated; `c2s-7`; same 4 bytes) |
| `fp` | domain fingerprint | 64 lower-hex | absent → `v` |
| `mv` | mapping version | `[a-z0-9]{1,6}` | none bound |
| `fz` | fuzz algorithm | `"f1"` | never |
| `fc` | FSRS config | `"c1"` | never |
| `tz` | informational time-zone rules label (§8.3) | `[0-9a-z]{1,8}` | always on Android; never gates verification or replay |
| `ar` | approval-registry revision (§2.4) | 1 … 999 999 | never (empty registry → no capture row, §2.3) |
| `br` | selected branch (`c2s-5r1`) | ≤ 17 ASCII chars, RepoSource branch rule | longer than 17 → explicit `null`, counted in `lb`; never `""` or a prefix |

- `br` is informational. Verification uses `fp`, and the branch is an input of `fp`. When `mv` is bound, the approval entry (§2.4) records the full branch, so replay recovers it losslessly. When `br` and `mv` are both null, the branch is unknown and the row is already `v`.
- Worst case: **384 B** payload (0 B margin; 140-char `src`, 17-char `br`, 999 999 `ar`), **683 B** exported row. A 100-char `br` would be 467 B, which is why longer branches are `null`.
### 9.3 Byte proof (compact JSON; per field, the longer of its maximal value and `null`; script-computed)
- **`shadow_concept`, rows 1–15:** **383 B** payload (1 B margin) with this worst case:
  - `hw`, `ne` = 2⁵³−1;
  - `vr`, `sd` = −2147483648;
  - 13-digit `bd`/`pl`;
  - `dc` 36499;
  - every count at its maximum;
  - 6-char `mv`/`cid`;
  - `ph` null;
  - `ef` 1400.
  - Exported row: 299 B envelope + 383 = **682 B**.
  - This is a **componentwise** bound: it uses `da` = `null`, which is valid only on row 0. The real maximum for a non-row-0 row (`da` = `0`) is **380 B / 679 B**.
- **Envelope bounds** (SchedulingRateCap.kt:51–66):
  - `id`, `reviewLogId` ≤ 2⁵³−1;
  - 36-char UUID;
  - `decisionId` always null;
  - `seq` ≤ 2³¹−1;
  - `atMs` 13 digits;
  - `localDate` 10;
  - `zone` ≤ 40;
  - `kind` ≤ 14;
  - `payloadVersion` ≤ 2³¹−1.
- **Row 0** (all keys; listed fields null; counts 0): 328 B payload. Its envelope can carry `atMs` up to 20 chars and a `localDate` up to 16 (`+292278994-08-17`), so 312 B. Total row **640 B**.
- **Encoder.** One strict path for both shadow kinds: it never clamps, drops or shortens, and never emits `truncated`/`idsTruncated`. Out-of-range or over-384-B output throws → rollback. Row 0 makes every expected out-of-range input representable first.
### 9.4 Analyzer round-trip
`tools/analyze_grammar_progress.py` must do all of the following:
- accept `payloadVersion` {1, 2}, with `SCHEDULING_KINDS` per version (v2 adds both shadow kinds);
- validate §9.1 and §9.2 strictly, including per-reason nulls and row 0;
- count unknown `sv`/`pv` as `skipped_unknown_shadow_schema`;
- never print payload values.

Tests must export maximal, row-0 and all-null rows and round-trip them.
### 9.5 Owner-approved #165 Phase B amendment
The owner approved all items below with O1 and O8. They are required future implementation, not changes already made by this documentation. Reserve a Room version in [DB-VERSIONS.md](DB-VERSIONS.md) before changing or exporting the schema.
1. **Statuses.** `e/w/p/n/u/a` = #165's six statuses; **added** `v` (unknown provenance) and `s` (small concept).
2. **Evidence IDs.** Optional evidence IDs and `idsTruncated` are not emitted. Reconstruction is possible only while the canonical rows, the artifact, the registry and the links remain available; otherwise replay is inconclusive.
3. **Mandatory fields encoded as derived values:**
   - `counterfactualDueMs = bd + dc·86 400 000`;
   - `appliedDueMs = bd + da`;
   - evidence totals = `ne`/`ni`/`na`/`nm` (days = any-outcome UTC dates);
   - `requestedFactor = rf`.
4. **Row 0.** An explicit no-boost variant with all keys present, where the time fields `bd`/`dc`/`da`/`b`/`fb`/`a`/`fa` (and `hw` when out of range) are null.
5. **Versioning.** New kinds under global `payloadVersion = 2`, each with its own `sv`. Under v2, `session_start` follows item 6; all other existing kinds are unchanged. Analyzer per §9.4.
6. **`session_start` provenance (v2, `c2s-6`)** is taken from the snapshot capture (§2.3).
   - The provenance fields `src`, `br`, `cv`, `rev` are each **exact or explicit JSON `null`**: never clamped, never `""`, never a prefix, and never passed to the mandatory-string shortening loop. ContentParser's 40-unit `cv` clamp is not used for this field.
   - **Limits:** `src` ≤ 64, `br` ≤ 48, `cv` ≤ 40 UTF-16 units, `rev` 40 lower-hex; a value outside its limit is `null`.
   - **Byte budget:** the existing optional-field trimming runs first (marked `truncated`, as in Phase A). If the payload still exceeds 384 B, provenance fields are nulled in the fixed order `cv`, `br`, `rev`, `src` until it fits.
   - **Loss accounting:** a new mandatory key `ln` (bit set: 1 `src`, 2 `br`, 4 `cv`, 8 `rev`; 0 = lossless) records every nulled field, whether by limit or by budget; each row with `ln > 0` increments the ledger's `ls` once.
   - With all four null, the remaining mandatory fields are bounded codes; a release test must prove their maximum fits 384 B, so the shortening loop is unreachable for v2 `session_start`, and reaching it throws → rollback.
   - Example: 64-char ASCII `src`, 48-char ASCII `br`, 40-CJK-char `cv`, 40-hex `rev`, the Counter `pol` map, and an allowance. The mandatory fields are 446 B; adding `ln` and `rs: []` gives 461 B; adding `truncated` (the allowance is trimmed) gives 470 B. Then `cv` = `null` (−122 + 4) with `ln` = 4 gives **352 B**; `src`/`br` stay exact. Phase B must commit the fixture and test the **real v2 encoder**, asserting 352 B exactly; this document does not claim that test has been implemented.
   - `shadow_capture.br` follows §9.2: ≤ 17 characters stored, otherwise explicit `null` counted in `lb`.
   - The analyzer reads `null` as unknown.
   - Tests: a 140-char source and a 100-char branch (`ln` = 3); the 352-B example (real encoder); an under-limit 40-unit CJK `cv` that fits (exact, `ln` = 0); a 41-unit `cv` (`null`, `ln` = 4); the budget nulling order; round-trip and byte bound.
7. **Storage, export, retention and migration** (beyond #165's single added table):
   - a. **Fingerprint columns** `fv`/`fpg`/`fpc` on the per-source sync metadata (§2.4). The migration adds them as null → `v`.
   - b. **One new table, `scheduling_ledger`** (§10.4): one row per writer local date plus one state row.
   - c. **Overflow.** Exact per-(receiving ledger date, kind) overflow counts live in the ledger;
     a late write without its own date row is deliberately misdated (§10.4). Phase A's per-session
     `OverflowPayload` array is **explicitly lossy** detail: it may be trimmed to 384 B and is never
     used for qualification.
   - d. **Export.** The ledger, including its `gap(from, to)` range rows, is exported in full as `scheduling_ledger.json`, outside the 40 000-row event cutoff. Export `formatVersion` 10 adds a **mandatory** boolean `eventsTruncated` to `export_manifest.json`; `truncatedBeforeId` (the first exported ID) is present iff it is `true`. Today's format 9 omits the marker when nothing was omitted (ProgressExport.kt:50–52, 64–84), which is indistinguishable from a missing marker; format 10 removes that ambiguity.
   - e. **Retention / watermark.** Phase A's pruner uses bare per-batch DAO deletes, by UTC
     cutoff or oldest-by-count, and can delete only part of a date. In Phase B each batch must
     wrap all of the following in one `db.withTransaction`:
     1. `SELECT MAX(localDate)` over the envelope rows selected for that batch;
     2. delete that batch;
     3. set `prunedThrough := max(prunedThrough, max envelope localDate of the rows deleted
        in that batch)`, delete ledger date rows at or before `prunedThrough`, and apply
        the range rule (§10.4).
     A partial-date prune therefore invalidates that entire date. The state row is never
     pruned. Budget: at most one row per retained local date, plus 1; a range counts as one.
   - f. **Migration.** It creates the ledger and its state row with `coverageStart = null`
     and `prunedThrough = null` (no pruning since coverage start). The **first** ledger write
     sets `coverageStart` to its writer date atomically; while it is null, no date qualifies.
     The first ledger write happens no later than the first `shadow_capture`, since the capture
     and its ledger write share the session-start transaction. Thus `coverageStart` is at or
     before the first capture's local date; this is required for the §5.2 pre-coverage rule.

## 10. Coverage, cap and qualification
### 10.1 Coverage
- One `shadow_concept` for every canonical Grammar or Counters answer with grade ≥ 2.
- Again and practice-only confirmations get none.
### 10.2 Sequencing and cap
- **Session start.** `session_start` and its decision rows come first, then `shadow_capture`
  when the registry supplies a genuine `ar`. When the capture is written, the producer
  initialises the first answer's seq after it; an empty registry omits the capture (§2.3).
- **Per answer.** At enqueue, the producer reserves `n` (`answered_attempt`) and `n+1` (`shadow_concept`) for covered answers, advancing by 2 (by 1 otherwise).
- **Pair admission.** The writer admits both rows if `events + 2 ≤ 1 500`. Otherwise it writes neither. It records each dropped row exactly once in the receiving ledger date's per-kind overflow, and, as lossy detail, in Phase A's per-session overflow payload. A late write without its own date row is deliberately misdated (§10.4). Rollback undoes rows and counts together.
- **Tests:**
  - 1 498 (admitted), 1 499 and 1 500;
  - concurrent pairs;
  - Again and practice-only rows;
  - following attempts' seqs;
  - restoration after process death, with seqs continuing after the capture.
### 10.3 Evaluable decision and stratum
- **Stratum** = (source, domain, `pv`, `mv`, `fz`, `fc`).
- A row is **evaluable** iff all of the following hold:
  - not row 0, and `rs ∉ {pm, ck}`;
  - `st ∉ {v, u, a}` and `nx = 0`;
  - its capture and every lookback link resolve at replay exactly as at decision time;
  - the target itself passes §3.4 (not write-time `tl`, nor replay-time `ta`);
  - the G2 gate replay succeeds (§5.2).
- Evaluable counts are kept per stratum, separately from coverage (`v`-share, `nx > 0` share, overflow, `id-lossy`, `tl`).
### 10.4 Ledger, qualifying date and window (per stratum; no pooling)
- **Ledger rows.** `scheduling_ledger` has one row per writer local date, updated in the writer's transaction for every write, including drops. Each row holds:
  - `zone`: the first zone of the date (`null` on gap-filled idle rows and range rows);
  - `zc`: set when any write uses another zone, or a zone different from the **last non-null zone** in date order, which is carried across idle and range rows;
  - `ev`: admitted events;
  - `of`: per-kind overflow, with attribution subject to folding as described below;
  - `late`;
  - `idle`;
  - `ls`: lossy `session_start` (§9.5 item 6);
  - `lb`: `shadow_capture` rows with `br` = `null` (§9.2);
  - `tl`: target-lossy (§3.4), per attribution.
  - **Attribution (`c2s-7`):** `of` and `tl` are keyed by `source|domain|pv` from the **queued operation** (§8.1): the VM's source and domain plus the writing build's `pv`, which is the value its `shadow_concept` row carries. Nothing is persisted for it, so the capture's byte proof is unchanged.
    - Restoration rebuilds the queued writes from the restored snapshot. After a policy upgrade, the new build's `pv` is used, as in that build's rows.
    - `?` is used only when a write has no queued source/domain.
    - At most 8 keys per date; further keys fold into `?`. Per-attribution counts are exact only for those 8 keys. Per-kind counts in the receiving ledger row remain exact, but when a late write has no own date row they are deliberately misdated as described below.
    - Ledger `tl` is **write-time** (target lossy when encoded). A target whose links are unavailable at replay is counted by the analyzer as `ta` and never written to the ledger. `tr` remains the distinct row-0 reason (§6).
    - Qualification ignores attribution (any `of > 0` on a date blocks every stratum); monitoring alerts on any `?` count > 0.
- **Gap-filling (bounded).** The first write after a gap does one of the following, in the same transaction:
  - **≤ 60 skipped dates:** insert one idle **date row** per skipped date (`zone = null`, `idle = true`, `zc = false`, zero counts), plus the writer's own date row. At most **61** inserts.
  - **≥ 61 skipped dates:** insert **one** range row `gap(from, to)` covering exactly the skipped dates (`zone = null`), plus the writer's own date row. **2** inserts; a 250-year clock jump writes 2 rows.
  - Dates inside a range row are **never** filled later. The range row is their complete and final representation, and every date in it is permanently **inconclusive**: it never qualifies, and it is not counted as failed.
  - A write onto an existing idle date row sets its `zone` if that is null, clears `idle` and counts as late.
  - **No date row.** If a write's own date is inside a range row or already pruned, all its counts (`ev`, `of`, `tl`, `ls`, `lb`) are recorded on the **latest date row**, and `late` is incremented there. The range is unchanged. Counts are recorded once, but are **misdated** rather than exact by original writer date. This accounting loss was approved with O1 / §9.5 item 7. The latest date has `late > 0` and is non-qualifying, and range dates are inconclusive, so qualification is unaffected.
  - Pruning deletes a range row when `to ≤ prunedThrough`. A range that straddles the cutoff has its `from` raised to `prunedThrough + 1` in the prune transaction. The retention budget counts a range row as one row.
  - Dates after the latest ledger row are unknown.
- **Late writes.** A write whose writer date is before the latest ledger date increments `late` on both its own date row (when it exists) and the latest date row.
- **State row:** `coverageStart` and `prunedThrough` (null means no pruning since coverage start).
- **Qualifying date.** A **UTC date** `D` qualifies for stratum S iff (decisions and canonical rows are dated by UTC; ledger rows by writer-local date):
  1. S has ≥ 1 evaluable row on `D`;
  2. every grade-≥2 canonical row of S's domain on `D` has exactly one admitted pair;
  3. a **date row** exists for **every** date in `[D−23, D+1]` (idle date rows allowed; a date covered only by a range row does not count), with no `of > 0`, `zc` or `late > 0` (the ±2-date margin covers every `ZoneOffset`, −18 h … +18 h);
  4. there is no `ck` row;
  5. `coverageStart` is non-null, `D−23 ≥ coverageStart`, and `prunedThrough` is null or before `D−23`; no date in `[D−23, D+1]` lies in a `gap` range;
  6. **export completeness:** the export has `formatVersion ≥ 10` and a boolean `eventsTruncated`. `false` → complete. `true` → `D−23` must be strictly after the local date of the row `truncatedBeforeId`.
  - A missing ledger or state row, a format below 10, a missing or non-boolean `eventsTruncated`, or a `truncatedBeforeId` inconsistent with it → inconclusive. The absence of an overflow row proves nothing.
- **Why ±2 dates suffice.** Every `ZoneOffset` lies in −18 h … +18 h, so a writer-local date and the UTC date of one instant differ by at most 1, and two zones' local dates by at most 2.
  - Lower side: an evidence instant has a UTC date ≥ `D−21`, so its writer date in any zone is ≥ `D−22`, inside the range.
  - Upper side: an evidence row has `atMs ≤ T`. If it were written on a writer date > `D+1`, the latest ledger date would exceed `D` before the decision's own write on `D`, making that write late (`late > 0` on `D`) → `D` does not qualify.
  - Inside the range, no `zc` means one zone throughout, so dates map exactly. Idle rows have no writes and so no zone of their own. Because `zc` compares with the last non-null zone carried across them, a change hidden behind an idle stretch sets `zc` on the next written date. If that date is in the range, `D` does not qualify.
  - Cross-zone tests: UTC−12 ↔ UTC+14 and UTC−18 ↔ UTC+18 switches at `D−24`, `D−23`, `D+1` and `D+2`, each giving the predicted qualify/inconclusive result.
- **Disclosure.** The export holds the newest 40 000 events, while an O6-a window plus its lookback spans **at least** 52 dates (28 consecutive + 23 + 1; a non-consecutive window spans more). Above about 769 retained events per date on average, no single export can prove the window; it is then **inconclusive**, not failed. Merging exports is not proposed.
- **Window.** **Within one stratum**, the O6 date rule (O6-a or O6-b) must be met and the O6 minimums must be met by that stratum's evaluable rows on those dates. Zero evaluable rows never qualify. Any pooling across strata needs an owner amendment.

### 10.5 Non-interference
- Compare `NoOpSchedulingEventWriter` with the enabled writer on identical scripted input and order: queues, grades, state and due, `Random` streams, two-route races, failure and rollback.
- The claim is limited to "identical given successful writes and unchanged input/order".

## 11. Rationale, feedback and modelled evidence
- The 21-UTC-date window is a hard expiry, not a continuous-decay formula; recent Again units
  also block strong evidence. The target's whole context is excluded, and the per-date cap limits
  a same-day burst. A no-decay comparator remains an offline calibration question, not an
  approved production policy.
- In shadow mode the candidate never changes a due date. With successful writes and identical
  inputs/order, it does not change the later review sequence; a telemetry failure can still
  prevent the whole review from committing and must be surfaced (§10.5). A future live
  adjustment could delay a genuine review, indirectly changing later FSRS state, concept evidence,
  backlog and the shared allowance. Keeping the concept signal separate from item state does
  not eliminate that feedback. The separate O5 decision requires a compounding guard and
  evaluation of this effect.
- For this policy draft, only the §7.3 vectors, the §7.4 grids and the §9.3 bounds were computed.
- No learner data was used. The `c2s-1` simulator numbers remain withdrawn.
- Calibration needs two things:
  - a committed, data-free harness implementing a registered `pv` with paired-state assertions;
  - the owner-authorized private local replay (#160), if an authorized export is available. Do not commit, upload, attach to issues, or copy raw learner exports or timelines to another repository. This calibration has not been performed for this policy; an unavailable export is a disclosed limitation, not synthetic learner evidence.
### 11.1 Acceptance bar (owner decision of 2026-12-07): sanity, not efficacy
- In modelled runs, `c7d0` applied must reduce repetitive Grammar/Counter reviews compared with
  the base scheduler, without breaching any guardrail: time-averaged backlog, lapses, and
  retention at fixed probe times.
- Passing this bar shows only that the mechanism is sane in the model. It is not a claim that it
  helps real learners, and no efficacy claim is made.
- The legacy-history-as-verified variant (`A_lv`) caused a Grammar bunching wave in those runs
  and is **not** permitted: only verified, retained, same-`mv` evidence counts (O7, §3.4).
- **Result (MODELLED, [PR #167 at `960b146`](https://github.com/stop-cran/kanji-cards-android/pull/167)):** the bar was **not** met. Repetitive Grammar/Counter reviews
  changed by +0.1% at 56 days (10/20 seeds improved) and −1.0% at 112 days (12/20 seeds),
  against a pass bar of 16/20 seeds. All guardrails held.
### 11.2 Opt-in applied mode (conditional; not implemented; dropped for now)
- The owner's condition: only if §11.1 passes, add a learner setting, **off by default**, for the
  owner's own trial. §11.1 did not pass, so no setting, applied due or non-zero `da` exists.
  On 2026-12-08 the owner dropped the applied/opt-in setting for now (too many settings; #165); a possible
  future revisit is automatic per-learner detection of mechanical versus conceptual memory, not a manual
  toggle. Shadow telemetry is unaffected.
- Design notes, should the owner later approve it: an `el` decision would write
  `due = bd + dc` days and `da = dc·86 400 000`, which needs a re-proof of the §9.3 byte bound and
  the `da` validators; after an extension, a same-session re-ask compares a persisted `due` that
  differs from the VM snapshot (`pm = 2`, never `el`).

## 12. Owner decisions and disclosed alternatives

The [owner's decision](https://github.com/stop-cran/kanji-cards-android/issues/162#issuecomment-7482441259)
approves the following defaults. Alternatives remain unapproved; O5 was later given a conditional amendment (§11.2).

| Decision | Approved `c7d0` selection |
|---|---|
| O1 | O1-a: bounded floor and post-fuzz `fc` no-boost gate; full §9.5 amendment, including strict bounded encoding, commit-or-fail, ledger and disclosed misdating. Base due is unchanged. |
| O2 | O2-a: exclude the target's whole context; context/day units; cap of three counted verified success units per date. |
| O3 | O3-a: Hard counts only in the denominator, fails the current-answer Good gate, and typed weakness blocks the Grammar boost. |
| O4 | O4-a: effective-content fingerprint and append-only approval registry with documented human semantic review; no forced reimport. CI checks the review against the committed listing, not the correctness of that listing or the review. |
| O5 | Originally no production/live trial. **Conditionally amended by the owner on 2026-12-07:** if the §11.1 sanity bar passes, ship an opt-in applied mode, off by default, for the owner's own trial (§11.2). The bar did not pass; nothing is applied, and on 2026-12-08 the owner dropped the setting for now. No default-on learner rollout. |
| O6 | O6-a: ≥ 28 qualifying dates, not necessarily consecutive, and ≥ 200 evaluable plus ≥ 30 `el` rows on those dates in each stratum. Clock, retention, truncation and misdating limitations are disclosed in §§5.2 and 10.4. |
| O7 | At least two verified, same-key successes under the same approved `mv` and retained telemetry. Legacy, unverified, pruned and other-`mv` history cannot provide permanent proof. |
| O8 | Review/state writes and shadow telemetry commit or fail together, preserving the surfaced failed-write path. |

Review context: the unapproved O1-b (`c7h0`) half-up comparison can reach ×1.40 pre-fuzz
and ×1.60 post-fuzz (§7.4). O2-b would exclude only the target item, counting its context in
`nk` if a sibling remains; O2-c would use item/day instead of context/day. Under the six-day
residual example, capped item/day yields 18/20 = 90% while context/day gives 8/10 = 80%.
Without the cap, a one-day burst can yield 198/199 = 99.5% despite a failure (§3.2).
O3-b would allow an earlier typed Good to override a later typed Hard; O4-a+ would force a
reimport; O6-b would require consecutive qualifying dates. For O7, stable-ID-only history is
unverified, while a cross-mode alternative could qualify a Counter Type target from Choose
successes alone. These are comparison/disclosure cases, not approved choices.

## 13. Validation still required
The owner decision and targeted policy re-review are recorded above; they do not prove implementation, actual content mapping, semantic approval, telemetry coverage, or the live gate. Phase B needs genuine mapping/fingerprint artifacts, independent implementation review, and the following tests:
- **Fingerprint (§2.4):**
  - a full import vs a partial import under the same SHA (a missing or corrupt file, a dropped reverse item) → the partial import records a parser drop → `fp` null → `v`;
  - migration and unchanged-head refresh;
  - candidate acceptance;
  - a sync race between capture and answer;
  - `fp` persisted atomically with the rows;
  - an existing cache without `fp` → `v`;
  - an empty approval registry → no `shadow_capture`, no fabricated `ar`, and unverified
    answers (`st = v`) with normal reason precedence; a nonempty registry with an unapproved
    fingerprint → valid `ar`, null `mv` and `v`;
  - A→B with an unchanged mapping, where B is approved for the same `mv`: lookback under A stays verified;
  - A-full → B-partial at the same SHA → select A before reimport → `v` (the cache value names B);
  - `position` reordering changes `fp`;
  - JVM/Robolectric/API 29/35 vectors are equal;
  - registry append-only CI, and replay restricted to `n ≤ ar`;
  - semantic re-review (`c2s-7`): a same-ID Grammar exercise retargeted to another construction and a same-ID Counter item moved to another counter are both listed; an entry without a covering record fails CI; marked changed → new `mv` required.
- **Units (§3.2):** the dominance counterexample (60% → `w`); the burst example (80% → `p`; uncapped 99.5% → `e`); cap ordering with production first; same context and date with mixed items; production flag.
- **IDs (§2.1):** collisions, including a duplicate `cid` on disjoint keys; exhaustion; intentional `cx` sharing accepted; reverse map present.
- **Links (§3.4):**
  - duplicate or missing `answered_attempt` or `grammar_responses`;
  - `correct`/grade mismatch;
  - a 64-char ASCII Grammar ID (verified when all else matches) vs a 65-char ID (unverified `id-lossy`, `nx` incremented, decision non-evaluable, coverage counts incremented);
  - a 65-char ID whose attempt prefix matches is still unverified;
  - an ID of ≥ 65 UTF-16 units with a surrogate pair at units 64–65 (clamped to 63) is unverified;
  - a ≤ 64-unit multibyte ID shortened by the 384-B loop (`truncated`) is unverified;
  - session join: an A/B substitution of the log's `sessionId` or the attempt's session, a null `sessionId`, `can = false`, a non-empty `rd`, a capture `src`/`dm` mismatch → unverified;
  - a lossy **target** (65 units, or `truncated`) → `v` and `tl`, not `nx`; replay re-verifies the target's own pair;
  - G2 ignores unverified prior successes (pre-Phase-B rows → `fr`); also an unapproved historical capture (`mv` null), a historical `fp` not approved at its `ar`, and a reused item ID under a changed `mv` → not counted; equal `mv` across approved `fp` A→B → counted;
  - typed rule: a missing, duplicate, malformed, invalid-`promptType` or `correct`/grade-mismatched detail anywhere in the target's full history → `tu`, both before and after a later typed Good;
  - G2 retained telemetry: a link dropped or never written before the decision → `fr`,
    evaluable with no relevant pruning; a link pruned before the decision → `fr`, inconclusive
    when the watermark reaches the anchored start-date margin; a link pruned after an `el`
    decision → inconclusive; a long-interval revisit after pruning → `fr`, inconclusive;
  - legacy history: a null session ID or pre-coverage session → `fr`, evaluable even after
    pruning; a non-null session ID with a missing session row → inconclusive; a mixed anchored
    and pre-coverage set computes `s₀` only from the anchored session;
  - a long-open session with start days before review and `prunedThrough` at or beyond
    start-date − 2 but before review-date − 2 → inconclusive;
  - truncation: first-kept `atMs < s₀` → evaluable, `atMs ≥ s₀` → inconclusive, with and
    without a zone change; a retained anchor-session link with `atMs < s₀` → inconclusive;
  - `ta` is separate from write-time `tl` and the row-0 reason `tr`;
  - a lossy target whose earlier rows fire (e.g. `gr`) keeps that reason; otherwise `up`, with the step-4a bytes written unchanged;
  - Grammar identical inputs except queued `promptType` choose vs type: `e` vs `p` when `np < 2`; an invalid `promptType` → `tu`; a detail mismatch → rollback;
  - snapshot provenance reaching `session_start` under a sync barrier (ordinary and targeted Grammar; Counters).
- **Representable states:**
  - no persisted row with a VM snapshot (`pm 2`, `ph`/`pl` null);
  - persisted Review with null `lastReview` → `sd`;
  - `vr = 2³¹−1` and negative values, replaying `sd`;
  - `T = 9 996 846 399 999` with a short interval (eligible path fits) vs `T + 1` → row 0;
  - **`bd` representability (`c2s-7`):** a 37-day interval at `T = 9 996 846 399 999` → `bd` = 10 000 043 199 999 → row 0 (no rollback); `bd` = 9 999 999 999 999 → rows 1–15; `bd` + 1 → row 0; a normal commit; the actual `due` is identical with the enabled and the no-op writer;
  - a migrated cache (`fv`, `fp` null) through session start, review commit (`v`, no rollback) and a later import (`fv = "f1"`);
  - `HW = −1` (only IDs −2 and −1) → row 0 with `hw` null; `HW = 0` on an empty table → valid;
  - **ID exhaustion → rollback (`c2s-6`):** `HW = 2⁵³−1` or `2⁵³`, a `review_log` sequence ahead of `MAX(id)` at 2⁵³−1, or a `scheduling_events` sequence at 2⁵³−2 → the envelope assertion throws, the whole review rolls back and nothing is written; an INT64-exhausted fake → rollback with SQLite's own error, distinguishable from the assertion; `HW = 2⁵³−2` with the event sequence ≤ 2⁵³−4 → a normal row;
  - `getVersions` empty or throwing, or a `ZoneOffset` → `tz` null, no rollback; `tz` null never makes a row unverified or replay inconclusive (§8.3);
  - a nonpositive ID → `v`;
  - an ambiguous key → `cid` null.
- **Arithmetic:** the K1–K8 vectors and seed vectors (§7.3); the §7.4 grids reproduced exactly.
- **Sizes:** componentwise 383/682 (real non-row-0 380/679), row 0 328/640, capture 384/683 with a 17-char `br`; capture `br` of 18 and 100 characters → explicit `null` (369/668), `lb`+1, verification and replay unchanged; a `session_start` with a 140-char source and a 100-char branch → explicit `null` fields within the bound, `ls`+1; no empty string in any case; analyzer round-trip.
- **Qualification (§10.4):**
  - a fresh unpruned install (`coverageStart` null until the first write sets it; `prunedThrough` null; dates qualify from `coverageStart + 23`); with a genuine registry revision, the first session-start transaction writes the ledger and first capture together, with `coverageStart` equal to that capture's local date;
  - export markers: format 10 with `eventsTruncated = false` (qualifies), `true` with a valid `truncatedBeforeId`, the key missing, an inconsistent pair, and format 9 → inconclusive;
  - gaps of 60 dates (60 idle rows + own row, `zone` null), 61 dates and a 250-year jump (one `gap` row + own row; every date inside it inconclusive, never filled later);
  - zone A → idle dates → zone B and zone A → `gap` → zone B (`zc` set on B's first date);
  - a late write onto an idle date (zone set, `idle` cleared, `late`) and into a range (range unchanged, still inconclusive);
  - pruning across a range (deleted when `to ≤ prunedThrough`, otherwise `from` raised); a partial-date batch advances the watermark and deletes that date's ledger row; injecting a fault after the delete rolls back both event deletion and state/ledger updates;
  - attribution (`c2s-7`): from the queued operation for a dropped pair, a lossy target, a missing capture (still attributed), a restored session and a `pv` upgrade between start and answer; `?` only without queued source/domain (alert); 9 keys on one date (the ninth folds into `?`, totals exact);
  - a late write with no date row: write on date 0, jump to 62 (gap 1–61), write on date 30 → its counts and `late` on date 62, range unchanged; the same after pruning;
  - the ±2-date cross-zone switches of §10.4;
  - idle dates gap-filled;
  - a zone change within `[D−23, D+1]`;
  - more than 40 000 rows before pruning (`eventsTruncated = true`, early dates inconclusive);
  - late and out-of-order times;
  - pruning across the lookback;
  - two strata on mixed dates never pooled;
  - a genuinely qualifying synthetic window;
  - more than 7 sessions with overflow: ledger counts exact, session detail lossy, through upserts and restoration;
  - monitoring includes `mv = null` rows and alerts on zero-evaluable dates.
- **Additional earlier cases:**
  - sync barriers between capture and activation for ordinary/targeted Grammar and Counters;
    questions of revision A retain A, and a missing capture is `v`;
  - absent state, stale VM repetitions, sub-millisecond due/last-review values and consecutive reviews;
  - `b = 3, 5, 6`, fuzz bands at 6/7 days, first-success and `b = 500` cap, fuzz-equal
    `cg`, `fc` vectors, and min/max clamp;
  - compute/encode/insert errors roll back the whole review and cancellation is rethrown;
  - missing/pruned lookback links, mixed zones and lookback overflow are not evaluable;
  - Counter forward-card Reading and cross-file/kind ID collisions;
  - future-dated target Again and sibling after a clock rollback → `ck`;
  - analyzer reads v1/v2, counts unknown schemas and never prints payload values.

The owner authorized private local calibration under #160; it has not been performed here.
Synthetic/native test exports and modeled outcomes are not evidence of actual learner benefit
or retention. An unavailable private export remains an explicit limitation.
