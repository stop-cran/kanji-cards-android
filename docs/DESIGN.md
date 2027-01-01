# Design: decisions, principles, invariants, evolution

Read this before changing behaviour. `PLAN.md` is the original plan, `CONTENT-SCHEMA.md` is the content format, and
`.github/copilot-instructions.md` lists build gotchas. This file records *why the app works the way it does*. Update it when a
decision changes (change the text, don't append a contradiction).

## 1. Purpose and principles

A personal kanji and vocabulary trainer for one learner who wants **depth tied to the cards**: every card links to articles about
usage, confusable kanji and word families, kept in a GitHub repo that the app pulls. Principles:

1. **Content is data, not code.** Cards, words, articles and stroke geometry live in the content repo (default `stop-cran/learning-japanese`,
   user-configurable). Fixing a card never needs an app release. The app must work with any fork that follows `CONTENT-SCHEMA.md`.
2. **Content is untrusted input.** Parse defensively, skip bad files and report them, never render raw HTML, cap archive sizes, allow only
   `https://` and repo-relative links into `kanji/`, `words/`, `articles/`. A bad sync must never destroy last-known-good content.
3. **Don't reinforce mistakes.** Drawing grading is strict about order, direction, joined/broken strokes and hooks, because wrong habits are
   the thing being avoided; it is lenient about shape, size and position, because hands vary. When in doubt relax shape, not order.
4. **Offline-first, private.** Studying works offline after the first sync; sync, the one-off ML Kit model download and external links need
   network. No accounts, analytics or uploads. Drawings are logged only if the user opts in, stay on the device and can be exported as a zip
   by the user. Android backup may copy app data (`data_extraction_rules.xml`). This keeps the Play data-safety form trivial (`PRIVACY.md`).
5. **Pure core.** Logic goes in `core/` (no Android imports, JVM unit tests); `data/` and `ui/` stay thin. A rule that can be tested in `core/`
   must live there.
6. **Never trust simulated tuning alone.** Matcher thresholds were first tuned on simulated hands; real exported drawings are fixtures
   (`RealDrawingsTest`). Prefer adding real fixtures over adjusting numbers blindly.

### Review ownership

The merge-policy code-review gate uses bounded read-only reviewers selected by changed behavior,
including cross-cutting effects. The [facet profiles and routing contract](../.github/agents/README.md)
own selection and handoff details; the maintainer adjudicates findings and records decisions on the
work item's issue. Profiles point to existing behavioral authorities instead of maintaining a second
set of invariants. Specialist review does not replace execution evidence or the other merge gates.

### Local crash reports

The main process installs a synchronous uncaught-exception handler in `Application.attachBaseContext`, before providers and normal
application initialization. It atomically stores up to three size-bounded reports in private, no-backup storage, then delegates to
Android's previous handler even if saving fails. For the immediate device diagnostic, Android 10+ also saves a copy to
`Download/Enso Nihongo/Crash reports` before termination, so it can be retrieved over MTP without a working app or USB debugging.
This shared folder can be read by the device user and apps with access to Downloads; reports contain a stack trace and device/build
metadata and may contain sensitive details. The app does not upload reports. There is no automatic dialog during this diagnostic; Settings can
open the latest private report for explicit Copy, Share or Dismiss if the app opens. Crashes before the handler is installed, native
crashes, force-kills and low-memory termination cannot be captured. Public export is best effort; private persistence remains independent
of a failure to write shared storage. Android 8–9 do not export to Downloads without a storage permission.

### EN/RU edition and repository-language binding

The [shared language/source design](https://github.com/stop-cran/learning-japanese-ru/blob/main/docs/DESIGN.md)
and [checkpoint plan](https://github.com/stop-cran/learning-japanese-ru/blob/main/docs/IMPLEMENTATION-PLAN.md)
govern [#28](https://github.com/stop-cran/kanji-cards-android/issues/28) and
[#127](https://github.com/stop-cran/kanji-cards-android/issues/127). The app now has System/English/Русский selection,
localized UI resources, Russian speech matching, repository-language metadata checks, and pending/accepted custom-source
transitions. On API 33+, Android per-app locales own the configuration; API 29–32 use a wrapped activity context and
recreation. New installs resolve System from the device locale, upgrades without a saved choice stay English, and returning
from Android Settings reconciles System only for built-in sources. A custom source is never replaced by a language default.

The transport contract is deliberately versioned: metadata-less packages are legacy EN/ja and schema 1; explicit EN/ja
uses schema 1; RU/ja requires explicit metadata and schema 2. The current reader accepts legacy EN cards and translated
counter fields, while the released EN reader must continue accepting new schema-1 EN packages and reject schema-2 RU
before import. Base language is bound to canonical owner/repository, not a branch, and cannot be changed by a later branch.
An accepted source stays active until its pending candidate has downloaded and passed parser, language, and integrity checks;
stale or cancelled validation cannot replace it. Invalid updates retain last-known-good content. Cache and review history
remain source-scoped, while built-in Kana history is independent of content repositories.

Candidate begin/cancel/validate/accept operations share the `ContentSync` mutex. Candidate cache replacement, the durable
accepted-source row (branch, language, revision and parser epochs), and Room content metadata commit in one Room transaction;
the existing SharedPreferences selection/sync hints are only mirrored afterward. A matching pending token lets startup replay
that mirror if the process stops after the Room commit. Do not clear pending state or mutate candidate selection outside the
serialized `ContentSync` APIs. Ordinary source-entry eligibility is separate from network/download eligibility: a cached RU
pilot does not open the gated RU `main` branch.

Language intent is also a durable selection, even when System and explicit English resolve to the same source, branch, and
effective language. Persist a fresh pending intent marker for every approved choice, mirror preferences, apply the platform
locale, then acknowledge only that exact marker while still serialized. Startup recovery must reapply the latest intent and,
on API 33+, force-align the platform locale (including clearing an explicit locale for System) before acknowledging it.
Repository/branch equality is not proof that the learner's latest language intent has already been applied.

The manifest language guard must inspect root-member names in the raw JSON before decoding to `JsonObject`, because JSON object
decoders collapse duplicate keys (including escaped spellings). For live exercises, only a route whose ViewModel has durably
started its study session may retain a language-mismatch exception; a fresh Practice More route is a new admission. Grammar
learner notices use typed message IDs at presentation boundaries, with raw parser/focus diagnostics retained separately.
Settings candidate busy-state cleanup is owned by a generation token, not by whether the failed candidate is still pending.

The ordinary RU default branch remains unavailable until its rollout gate is opened. `ru-pilot-a` is an explicit candidate
for bounded acceptance only. A UI/source mismatch shows a localized unavailable/retry state, never EN teaching fallback.
An ordinary exercise keeps its captured source while the learner finishes or leaves it; article links opened from a live
session also carry that source and locale exception, while ordinary browsing still enforces a language match. Such
session-bound article routes are discarded with ephemeral exercises after process death. Durable Listening encounters keep
their captured source and language when restored. These rules do not make a drift service a runtime dependency.

The corrected real RU pilot is covered by opt-in archive tests, including Russian reading-table headings, row dispositions,
ordinary four-choice size, symmetric `川`/`小川` exclusions, and preserved JLPT/stack gates. Core `ReadingCard` questions
come from the authored `onyomi`/`kunyomi` front matter; linked examples are explanatory text, not an implicit quiz filter.
Android/native pilot acceptance is a separate gate; archive parsing and resource tests alone are not device acceptance.

## 2. Content model

- Kanji card `kanji/<char>.md` (front matter: `kanji`, `title`, `jlpt`, `tags`, readings, `distractors`...). The file name is the identity;
  titles are editable and **must be unique** among kanji (duplicates are dropped with a problem report) because the meaning quiz offers titles
  as options.
- Optional kanji `quiz_exclusions` records direct semantic pairs by exact single-character IDs. Strict raw
  declarations reject malformed/shadowed or encoded/quoted/tagged/anchored aliases without tightening unrelated
  legacy kanji fields. References resolve against the accepted full corpus after duplicate-title removal,
  cascading rejected references, not against a selected quiz pool.
  Meaning options exclude either endpoint symmetrically against the target and every selected wrong choice,
  in curated and fallback paths, without transitive expansion. The target need not belong to the supplied pool.
  Preserve unique titles, curated/tag preference and legacy seeded randomness when exclusions are absent;
  never restore excluded choices to fill four slots (target-only is permitted, as for Words).
  Room 20 adds empty-default exclusions and a separate source-scoped accepted meaning parser epoch (1).
  Pending refresh bypasses unchanged HEAD/contentVersion at the next eligible check (or on manual sync); only accepted transactional
  replacement stamps it. Full/slim queries and normal/borrowed-padding Quiz mappings all carry the metadata.
  IDs, schedules/logs, readings and nullable reading curation remain intact. Migration 19→20 is shared with the
  frozen 17 client only after the structural 17→18→19 bridge; schema 18/19 identities must not be repurposed.
  Older readers ignore the field and remain unprotected; bounded upgraded owner testing does not certify
  installed older APKs, universal semantic uniqueness, physical devices or general release.
- Word `words/<word>.md` (`word`, `reading`, `title`, `type`, `kanji` list, `tags`, optional `jlpt`, `quiz_exclusions`, `quiz_distractors`,
  `typing_hint` and `typing_alternatives`).
  An explicit community vocabulary level takes precedence over kanji difficulty; only omission enables the legacy fallback (see §5).
  Word tags remain free-form: no JLPT tags are required or generated, and level metadata does not affect quiz tag scoring.
- `articles/*.md` free-form; `strokes/<char>.json` KanjiVG-derived geometry in a 109-unit box with optional `orderVariants`.
- `counters/<id>.json` keeps legacy v1 suffix/reverse cards alongside separate v2 whole-expression files.
  **Numbers & counters** owns units and full readings; Grammar owns sentence constructions.
  All / Everyday counts / Time & dates is a saved filter, not a new stack or progress identity.
  A source-persisted N5 (default), cumulative N4 (levels 4–5), cumulative N3 (levels 3–5), or All levels (1–5)
  choice intersects that group filter in one operation. Unknown saved choices still fall back to N5;
  adding N3 requires no parser epoch, schema or scheduling migration.
  Home summaries, all mode queues and reminder counts share the selected level, including already-started items;
  filtering never deletes progress, changes gates or divides the allowance. Reverse choices retain full-source reference
  data without admitting foreign items to the selected queue. Levels are provisional learning targets, not an official syllabus.
  New `cquiz:<timestamp>:<mode>:<group>:<scope>[:extra]` routes capture the choice for the entire session and continuation;
  old routes retain All levels. Article Back and rotation preserve the captured route; process death still abandons
  ordinary sessions under the existing navigation policy, while the source's saved level remains.
  Choose/Type/Noun keep their original gates and grading. Direct Write/Read modes use distinct
  `CounterExpression` / `CounterReading` keys in the existing `counters` stack and ordinary shared allowances.
  All five extra-practice modes disclose normal review-history and scheduling effects in their shared session chrome.
  This describes the existing mode, not an immediate save on entry/feedback or a separate record for every re-ask;
  selection, allowances and record-on-advance remain unchanged.
  Home uses the same "X due, Y new" summary as Kanji and Words: due reviews are summed across actionable modes,
  while eligible per-mode new opportunities are summed and capped by the remaining shared content allowance.
  Under a P2 hold (#163) each mode row uses Counters' available share with the one-item floor, and the summary cap is
  `max(available, floor budget)` so it agrees with the rows.
  This is not a count of unique exercises or a separate budget; detailed shared-limit guidance stays separate.
  Cross-mode spacing (#164, `counter-xmode-v1`, `core/counters/CounterSpacing.kt`): a sentence answered canonically in another
  Counter mode within H = 48 h (`atMs >= now - H`; exactly H ago still counts, H + 1 ms does not) is held, read with the
  states/budget/provenance in the start snapshot. Same-mode answers never count; an answer in any other mode, level or group does,
  and the rule runs after scope filtering and gates. A held due item is still served if its urgency is at least 0.5 or it is at
  least 2 days overdue. Ordinary builds stable-partition the noise-sorted due list and the shuffled fresh list before `take(budget)`
  and interleaving, so held new items come last within the same allowance and the decision draws no randomness (with nothing held
  the queue is identical). Held due items are served only when no other due item and no affordable new item remain (work
  conservation), otherwise omitted. Extra practice puts held overdue after the upcoming group (unless no other overdue or fresh
  exists) and held fresh after other fresh; upcoming is not partitioned. Home, reminder and waiting counts stay non-deferring FSRS
  counts; a Counters-page mode row adds a localized note only when its read-only ordinary build actually omits a due item.
  Started sessions write `queue_decision` rows and the `cx` policy key; projections never persist decisions.
  New writing uses exact authored NFKC/whitespace-normalized forms, not legacy numeral arithmetic;
  reading additionally folds kana script and grades a correct complete reading Good. Preserve small kana and vowels.
  Legacy `readingAnswers` describe only the canonical phrase, never every alternative counter in `kana`.
  Already-kana phrases are excluded from reading queues. Separate v2 files let old clients retain v1 content.
  Source-scoped counter parser epoch 2 reimports unchanged HEAD/contentVersion after upgrade and advances
  only after successful replacement. Article links and active quiz content stay source-pinned.
  Present levels must be unquoted integers 1-5 in both schemas; omitted legacy v1 levels still default to 5.
- `grammar/<id>.json` schema v1 holds constructions/answer classes, relationships and contextual exercises, linked to an article.
  The bounded formal-noun pilot has 401 reviewed exercises in 32 sets, including five mixed sets (content commit `c2a9844`).
  This is scoped coverage, not a claim to cover every use or all Japanese grammar. Accepted alternatives share one exercise identity;
  every literal completion must fit the visible task, and accepted equivalents must not become distractors.
  Optional `additionalCorrectOptions` explicitly authors alternative choice realizations with their own IDs, labels and rationales.
  Base `options` retains exactly one correct representative for old clients. Additional labels must be accepted typed forms;
  normalized labels are distinct across both lists, and declared malformed grading metadata rejects the set.
  Optional exercise `jlpt` is one strict integer 1-5; omission is unclassified, not a vocabulary-derived fallback or inferred easiest level.
- `manifest.json` maps path to SHA-256 over LF-normalised bytes; files failing the hash are skipped. The content repo's
  `tools/build_manifest.py` and `ContentParser.sha256` must stay in sync.
- Sync checks the branch head via `api.github.com`, then downloads the zip pinned to that commit SHA (`RepoSource.commitZipUrl`), so the
  archive cannot differ from the checked head. It is skipped when the head SHA equals the stored one, and the
  import is also skipped when `manifest.contentVersion` is unchanged, so **content changes must bump `contentVersion`** (`force` bypasses
  both). Pending parser epochs bypass the unchanged-head and unchanged-version shortcuts at the next eligible automatic check
  or on manual sync. An outstanding epoch does not bypass the interval for automatic checks. Ordinary sync still applies
  bad-content/shrink protection and the offline archive fallback limit.
  Current Grammar parser epoch 6 is recorded per source only after atomic replacement, retaining JLPT, groups, vocabulary, authored
  additional correct choices, optional chapters and foundation requirements. The capability thresholds stay at 1 for levels and 2 for groups. Epoch-0 caches permit only unguided All new
  intake; epoch 1 permits level-aware unguided intake; started reviews remain available throughout.
  If the head lookup fails and content exists, the branch archive is downloaded at most once per 6h per source/branch (persisted
  `fallback:` timestamp; throttled calls return a non-retryable failure so the worker does not loop); with no content it downloads at once.
  `SafeZip` counts all archive entries, including directories and skipped files, against a 20,000-entry cap.
  It drains skipped files too and caps total inflated bytes (100 MiB) besides the wanted-file cap.
- **Disk-backed staging (#148).** `ContentSync.downloadAndParse` streams the archive once through `SafeZip.scan` into
  `ContentStaging` under `noBackupFilesDir/content-staging`; every limit counts the actual inflated stream, never ZIP-declared sizes.
  Each attempt owns a fresh `attempt-<uuid>` directory of index-named `NNNNNN.bin` files (archive paths never become file names);
  its retained bytes are bounded by the 64 MiB wanted-data budget plus per-file caps. `StagedArchive.files` is a read-through
  path map, so `ContentParser` is unchanged; a staged file that disappears or changes size fails the whole import through
  `verifyReads()` rather than becoming a per-file content problem. Staging (either kind, see #149) stays open while the Room
  replacement transaction reads media lazily, and is closed after that transaction commits or fails; a candidate's staging
  spans validate→accept and is closed on accept, cancel, rejection or supersession. Room, not staging, is the active
  snapshot. Abandoned attempts from process death are swept before the next attempt under
  the `ContentSync` lock; the sweep removes only exact attempt directories holding only `NNNNNN.bin` regular files, does not
  follow links, and leaves anything unknown. Cancellation is checked after every chunk. `replaceContent` inserts media
  from the read-through map in bounded batches, so neither path builds a whole-content byte map.
- **Indexed packages (#149; format v1 from content #68 `docs/content-packages.md`, publishing #69).** `ContentFetcher` handles both
  transports. With a resolved head commit C it reads release asset `content-<C>/index.json` (≤ 24 MiB). A 404 or an `indexVersion`
  this client does not support selects the legacy ZIP of the same commit; any other failure after an index exists fails the sync
  and keeps the last-known-good cache (no ZIP fallback, so an attacker cannot downgrade a published set by breaking it). If the head
  lookup fails, only the throttled branch ZIP is used: indexed packages are never assembled without a pinned commit.
  Trust anchor: `manifest.json` read from `raw.githubusercontent.com/<repo>/<C>/manifest.json` (≤ 16 MiB). The index and archives
  are untrusted, mutable transport: the index must bind the repository, C, the manifest's exact byte length and raw SHA-256 and its
  `contentVersion`; the union of package inventories must equal the manifest paths plus `manifest.json` (strict JSON, kinds per section,
  path rules, no duplicates or casefold collisions); each archive's size and exact-byte SHA-256 must match the index, its entries must
  equal its list (stored/deflate only, no directories, declared = actual sizes, reads capped at size+1); every file must match both the
  exact-byte index hash and the manifest rule (LF-normalised text, raw binary), and the packaged `manifest.json` must be byte-identical.
  Unlike the ZIP path, one bad file rejects the whole snapshot. Limits (enforced on actual bytes): per package 8,000 entries,
  40 MiB inflated/compressed; per set 64 packages, 100,000 entries, 512 MiB inflated and 512 MiB compressed; per file core 2 MiB,
  `manifest.json` 16 MiB, images 150 KiB, audio 512 KiB. The monolithic ZIP caps (48 MiB download, 64 MiB `SafeZip.maxTotalBytes`,
  20,000 entries) apply to the ZIP path only and never cap an indexed snapshot.
  Downloads follow redirects generically (the CDN host is not pinned), require HTTPS on every hop including the final URL, send no
  auth headers and ignore Content-Type. `PackageBlobStore` (`content-staging/packages/<sha256>`) keeps at most the target set's archives:
  before downloading it drops blobs outside the target index, re-hashes every reused blob (deleting a corrupt one) and writes
  downloads through `tmp-*` files capped at the index size; reuse across revisions is therefore only a cache candidate re-verified
  against C's bound index and manifest. A disk preflight (missing archive bytes + 2× inflated bytes + 32 MiB) fails retryably before
  any package download. `IndexedSnapshotStore` streams every package entry by entry into one `indexed-<uuid>` directory and returns an
  offline-complete `Snapshot` only after all packages verified; its read-through `files` map feeds `ContentParser`, and closing deletes it.
  Bounded disk use: ≤ 512 MiB blobs + ≤ 512 MiB one staged snapshot + Room. Failure policy: `ContentException` (mismatch, missing
  asset or manifest) is non-retryable; `IOException` (network, disk, preflight) is retryable; cancellation deletes partial blobs and
  staging. `IndexedSnapshotImportTest` activates a 70.8 MiB indexed snapshot in a child JVM with a 32 MiB heap, and runs the #68/#69
  real-size sets when `KANJI_CARDS_PACKAGE_SET` is supplied; `IndexedPackageSyncTest` covers the app sync paths.
- Import is one Room `@Transaction` (`replaceContent`) that replaces the whole snapshot: readers never see a half-imported snapshot.
  Consequences: a *fatal* failure (exception, no valid kanji, unsafe zip entry or archive limits in `SafeZip`) keeps the previous content;
  a *successful partial* import (some manifest files skipped for hash/parse errors) replaces it, so a skipped file disappears until fixed.
  Only files listed in the manifest are imported. For duplicate kanji titles the first in sorted path order is kept.
- Only `replaceContent` may clear/insert content tables; the synced SHA is stored after it succeeds.
- Settings reports the stored totals after sync: kanji, words, Grammar exercises (not sets), and Listening packages
  across legacy passages and new tasks, including worked examples, plus accepted Reading texts. Unsupported task placeholders are excluded;
  if task import keeps an earlier catalog, its actual stored count is used rather than the rejected candidate count.
  Nonzero rejected-file counts are shown by type in the theme's red error colour. A malformed Grammar/counter
  file can contain an unknowable number of cards, so these are explicitly file counts; individually removed
  counter questions are counted separately. Optional metadata/media warnings are diagnostics, not rejected cards.
  Failed imports retain their rejection report when parsing completed, without presenting candidate totals as synced.
  Result text survives rotation; a cancelled in-flight Settings sync becomes an explicit retry message.
- **Substantial Reading texts (#138/#139):** `manifest.reading` and `readingImages` are independent optional namespaces,
  not kanji-reading drills, ordinary Markdown files or Word scenes. The schema and editorial contract are in
  [READING.md](READING.md). Invalid packages and malformed map entries are isolated and reported; a required invalid
  picture rejects its owning package. Room 22 atomically replaces source-keyed accepted texts/media and stamps Reading
  parser epoch 1, including an empty optional catalog. A failed import cannot advance that epoch or erase learner state.
  Opening a reader captures the exact package/hash, source/branch/revision, referenced word-card bodies and required media
  separately from the replaceable catalog. Persisted position, furigana and completion belong to that capture; later sync
  or source changes do not replace it. Ordinary fresh navigation still passes source/language admission. Only a retained
  route marked after successful capture can restore a locale exception; its source/text/hash and durable JSON are verified,
  including for onward reading-document routes. Merely having a saved text does not exempt a fresh route.
  Every reviewed occurrence opens its contextual gloss even without a card. New captures hide ruby by default to preserve
  reading flow; beginners can opt in using the persisted per-capture show/hide control. Existing saved choices are retained,
  not inferred from familiarity. Ruby covers Han runs only, using kana anchors in the reviewed occurrence reading; ambiguous
  splits stay plain with the complete reading in lookup. Compounds retain grouped readings. Captured word cards can open ordinary
  source-bound article routes, whose Back returns to the reader. Reader list state survives both its article panel and
  an intervening loading frame; serialized state writes preserve concurrent position, furigana and completion changes.
  Ruby reserves measured pixel dimensions as em relative to the paragraph's actual paint size; paragraph lines grow
  naturally around the tallest annotation. Inline content ends at its measured base baseline, with a lowered metric span
  reserving the base descent below it. Text-bottom alignment alone is insufficient when CJK fallback descent differs from
  the paragraph font; reserving the full box above the baseline raises the word. BasicText retains the measured style
  without inheriting a Material body line height. Converting those dimensions through sp is not reversible with Compose
  1.9.2's linear placeholder backend and Android's nonlinear large-font scaling. A fixed paragraph line height can
  also override the annotation's ascent. The reader puts its furigana action below the Back/title row, preserving
  a usable title width at enlarged text without changing list indices or hiding/scaling down typography.
  API-35 real-density regressions at normal and double font scale check actual child/glyph bounds, short and long
  readings, compact reserves, complete unellipsized text, tapping and the narrow reader header. Paragraph allocation
  width alone is not ink overflow; the actual native screenshots remain a separate visual acceptance gate.
  At enlarged text, a wrapped kana link's hit rectangle can intercept a neighbouring ruby word. Reader touch lookup
  resolves the actual placeholder/character geometry before link overlays; accessible link/inline actions remain intact.
  Tap cancellation still yields to scrolling, and hidden readings keep the same whole-occurrence lookup.
  Room 23 retains distinct source/text/branch/version captures rather than reusing obsolete text on fresh browser entry.
  Study-next persists a source/word intent; the next eligible Word quiz supplies its actual deck and direction.
  Selection preserves gates, new allowance and due rules, with visible deferrals and token-qualified consumption
  only in the confirmed-answer transaction. Failed picture admission may release its own reserved new slot, but
  cannot reinsert borrowed padding or reinterpret the borrowed state as current-stack eligibility.
  Room 24 stores each captured word body in its own source/text/capture/word row so a large
  vocabulary cannot overflow one Android CursorWindow row when reopening a reader or quiz.
  Migration 23→24 reads legacy aggregate JSON in bounded SQL slices before decoding, preserves
  snapshot order and content, and clears the retained aggregate column. Export reconstructs
  the same word-body array; source replacement never rewrites captured vocabulary.
  Room 23 also owns immutable comprehension captures and atomic quiz submission. The user chose
  open-/closed-book per quiz with one shared per-text unlock score. A completed quiz that includes the current highest tier
  and achieves at least 75% there unlocks the next tier for subsequent quizzes; no daily-credit gate is imposed.
  SRS scheduling stays separate from that unlock decision, with independent open-book and closed-book schedules.
  One completed passage quiz records one FSRS event, not one per correlated question.
  Explanations/evidence appear only after final submission. Starting the first quiz reserves one shared source-budget
  introduction for the text; completion converts it to a recorded introduction, while discard releases an unfinished
  reservation. Retakes and switching book modes do not consume another introduction.
  An unfinished closed-book quiz blocks passage-bearing readers and older results for that source/text until completion
  or explicit discard. Returning to a retained quiz reloads its durable cursor, including answers saved through a resumed
  navigation entry; rejected stale callbacks refresh rather than leaving an unanswerable old question.
  The reader's quiz action and the mode chooser share `ReadingQuizStore.availability` (#144), the same
  introduced-or-allowance predicate `create` admits with: an unfinished quiz offers Resume even at zero
  allowance, an exhausted allowance disables the reader action with the localized reason, and `create`
  remains authoritative for capture/completion. The observed availability refreshes on resume, on Room
  invalidation of every table `newAllowance` reads, on pacing settings and on the 60-second clock tick;
  it clears to loading before each fresh check, and a query failure is logged and shown with Retry.
- **Grammar curriculum contract (#59):** optional `curriculum/grammar.json` is hash-bound in the separate
  `manifest.curriculum` namespace. Older clients ignore it; it adds no fields to strict introduction-group objects.
  One mapped group has one chapter, while valid authored groups may remain deliberately unmapped. All real leaf prerequisites
  survive; chapter arrows contain only direct edges between different mapped chapters and retain their supporting group pairs.
  A leaf DAG can collapse into a chapter cycle, which invalidates only the roadmap, not the exercises or existing guided rules.
  Room v14 stores the catalog or its explicit diagnostic in the source's accepted `sync_meta` transaction. Epoch-5 refresh recovers
  previously ignored metadata at an unchanged revision. Pending refresh, absent catalog, invalid catalog and ready graph are distinct.
  The existing set list remains usable. New gates live in the versioned set-level `foundationRequirements` envelope:
  old clients ignore it and retain exercise access instead of acquiring rolling-window locks; epoch 6 imports effective leaf edges.
  Prerequisite-aware new intake waits for that capability. Unguided intake and started reviews remain unchanged.
  Room v15 stores source/group/facet/policy-version attainment, using the existing two-context/typed/24h-in-21-days threshold.
  Earned readiness survives age and later mistakes, avoiding cascades of re-locks; it is not a mastery claim.
  Recent evidence still drives freshness/recommendation/focus heuristics, and FSRS still responds to every recorded answer.
  Live milestones commit with answers, independent of focus tickets. Startup/sync maintenance backfills from indexed,
  paged canonical/detail history, preserves earned rows, rejects stale mapping writes and recovers missing derived state.
  Previews are read-only; chapter availability aggregates actual child eligibility and never requires whole upstream chapters.

## 3. Scheduling (FSRS-5)

- **Shared concept evidence (#162, #165):** the owner approved the `c7d0` contract in
  [C2-POLICIES.md](C2-POLICIES.md) for a future shadow-only Phase B, not a production interval
  boost. It derives evidence from reviewed, source-bound Grammar/Counter mappings and retained
  verified reviews, excluding the target context and preserving every existing gate and allowance.
  Mapping artifacts and effective-content fingerprints require the separate
  [mapping](CONCEPT-MAPS.md) and [approval](CONCEPT-FP.md) registries. The owner's 2026-12-07 decisions
  ([#165 comment](https://github.com/stop-cran/kanji-cards-android/issues/165#issuecomment-7489844620)) approved
  Grammar `mv` 0 and Counters `mv` 1 (one concept per counter file) together as approval revision n=1, bound to `main` at content
  `568514ee`, so `ar` = 1; review evidence is in `docs/concept-reviews/`. Changed Grammar/Counter content changes the
  fingerprint, and rows fall back to unverified until a new approval. The approved telemetry amendment requires durable
  coverage accounting and commit-or-fail semantics, including disclosed replay limitations.
  **Implemented shadow (Phase B):** `core.concept.C2Evaluator` decides §3–§7; `ShadowConceptEvaluator` writes one
  `shadow_concept` per canonical Grammar/Counter answer with grade ≥ 2 inside the answer transaction, and
  `shadowCapture` (`data/SchedulingWiring.kt`) adds one `shadow_capture` per Grammar/Counter session start only when the bundled registry has a genuine approval
  revision. Both encode strictly (§9.3) and roll back the answer on failure. Sync metadata stores the effective-content
  fingerprint (`fv`/`fpg`/`fpc`, Room v30); `scheduling_ledger` (Room v31) holds per-date coverage, overflow, lateness,
  idle/gap rows and the prune watermark, all updated in the writer's/pruner's transaction. The shadow never changes FSRS
  state, due dates, queues or grading (`SchedulingTelemetryWiringTest` compares intervals with and without it). With the
  approved registry, Grammar/Counter starts on the approved source/branch/fingerprint write a capture and their shadow rows
  can be evaluable; anything else stays `v`. No qualifying observation window is established yet.
  **UTC basis (2026-12-07 amendment):** C2 evidence dates, windows, distinct-day counts and spacing use UTC dates and
  ≥ 24 h elapsed time, matching the Python reference (`tools/c2_shadow.py`, PR #167); learner daily limits, allowance
  and reminders keep the device's local day. The ledger remains writer-local; G2 anchoring keeps its ±2-date margin.
  **Applied mode:** the owner made an opt-in applied `c7d0` conditional on a modelled sanity bar (fewer repetitive
  Grammar/Counter reviews in ≥ 16/20 seeds without guardrail breaches). It failed (12/20 at 112 days, PR #167 @ `960b146`),
  so it is not implemented: `da` stays 0 and live scheduling is unchanged. The owner then dropped the setting for now (too many
  settings; #165); a later revisit might detect mechanical versus conceptual memory per learner instead of a toggle.
  **Review tooling:** `core.concept.ConceptReview` (`:core:conceptReview`, [CONCEPT-FP.md](CONCEPT-FP.md#review-tool))
  lists a content commit's complete key/mode inventory, f1 rows/dependencies and actual `fp`, and authors or
  validates artifacts only from explicit proposals. Its output is unapproved candidate evidence, never a registry entry.
  The app records `tz = null` (`ShadowCaptures.NOT_PROVEN`; informational since the UTC amendment): no API 29/35 proof that a tzdb label identifies the
  rules in use exists, and Android's SDK lacks `ZoneRulesProvider` (R8 rejects a direct reference), so core reads it reflectively.
- Every recorded review goes through `Fsrs.review`; there is one `SrsState` per **(sourceId, stack, item, mode, reading)**. The key is never a title or
  position. `sourceId` is the lower-case `owner/repo`, so switching to a fork keeps separate progress.
- **Cumulative JLPT kanji (#135):** N5 through the selected level form the review and answer-option range; only cards of the selected
  level may be introduced, in Meaning, Drawing and each reading kind. This applies to normal and extra practice. A previously started
  lower-level mode/reading keeps its schedule, but an unseen lower-level mode/reading is not introduced. Higher levels are excluded.
  The JLPT selectors share the internal `kanji-jlpt` state identity, separately by source, mode and reading. `all` and `starter` retain
  their own schedules. Word stacks remain `words-n5`, `words-n4`, `words-all` and the tag stack `words-onomatopoeia`, with independent state.
  Room v21 moves old JLPT kanji states into the shared identity, choosing the most recently reviewed row per source/item/mode/reading;
  ties prefer a started row, then more repetitions, then stack ID. Review logs and sessions are not rewritten. Unlock and introduction
  queries logically combine the old JLPT log scopes with the shared scope, without merging unrelated sources or stacks.
- **Transition checks:** `KanjiTransitionChecks` holds explicit, symmetric look-alike pairs rather than treating every authored answer
  distractor as a confusion. On a first recorded introduction of a higher-level kanji in a skill (for readings, the first reading of
  each kind), at most one already-started related lower-level card in that same skill can be brought forward. Checks are at least two
  days after introduction and reserve at most two slots per UTC day across skills, persisted across sessions and restarts. A natural
  earlier due date or an existing pending check is never duplicated; the target's stability, difficulty, repetitions and lapses are
  unchanged until it is actually answered. An early answer completes its pending check, while the reserved slot stays counted for its
  original day. Targets must remain askable in the relevant cumulative pool, including current reading keys/options or drawing strokes.
  A content replacement cancels unavailable checks in the same transaction, restoring the natural due date only when its reservation
  still owns the due date; cancelled checks no longer occupy a slot. New review, log, check and due-date change commit together.
  A miss grades only the tested card. Separately, the existing wrong-option nudge can bring an explicitly mis-picked, already-started
  card's due date forward to two days from now without changing its score; "I don't know" does not nudge another card.
  Kanji session writes are ordered across routes, new sessions await pending writes, and shared JLPT reviews apply to the persisted state
  transactionally rather than overwriting it with an older session snapshot. Historical introductions are not retroactively checked.
- **Kanji/word modes** include `Quiz`, `Draw`, `WordJpEn`, `WordEnJp`, `WordReading`, `WordType`; these modes have independent state.
  **Grammar** deliberately treats choose/type as presentations of one exercise, not two modes: one state under
  `(sourceId, "grammar", exerciseId, "Grammar", "")`. Construction/relationship IDs are analytical labels, not extra schedules.
  Pilot-off new exercises are sampled randomly within the chosen JLPT scope and shared daily allowance. Opt-in focused introductions
  keep new material in one eligible group and use supported familiarity plus authored recommendations when choosing the next group.
  The [introduction contract](GRAMMAR-INTRODUCTIONS.md) specifies the implemented scope, focus, evidence and exploration rules;
  none creates another schedule or restricts existing due reviews.
- **Targeted Grammar practice (#60):** a source/selected-branch-bound group, set or chapter opens a read-only preview, not a session.
  Resolve actual stable membership; default new candidates use shared targeted eligibility, not whole-group guided coherence.
  Started reviews stay available. Disclose exact level/prerequisite exceptions before a session-local opt-in; missing/invalid
  metadata and grading are not overridable. Start resolves a new transactional snapshot and compares complete questions,
  membership and restrictions with the preview; a change requires a fresh preview and renewed approval.
  Reuse extra-practice ordering and the existing bounded initial size, never padding from other topics. Retries may exceed that
  initial count. Recorded answers retain ordinary FSRS, canonical/detail history, shared first-introduction accounting and
  legitimate readiness attainment, but carry no focus ticket and spend no ordinary activation quota/ordinal.
  Extra practice is explicitly outside the daily intake cap; choosing/overriding a topic grants no readiness.
  Active questions, vocabulary assistance and source remain pinned across sync, source switching, article navigation and rotation.
  The accepted cache is source-scoped; the captured selected branch is a change guard, not a claim that the cache has branch provenance.
  Same-topic continuation creates a new route/preview/session without inherited approval. Process-death restoration likewise replaces
  targeted routes with fresh interrupted previews, including underneath an open article; it does not resume answers or restore consent.
  A changed source/branch, missing target or malformed route is explained, never silently replaced by general practice.
  **Unified details (#62)** embed this preview in the topic page owned by the same `GrammarQuizViewModel`; successful Start goes
  directly to its first question, with no second authorization handoff. A transactional practice snapshot also projects browse
  progress and ordinary focus candidates; its actual queue still uses the extra-practice study without a focus ticket.
  Observable preview refreshes apply only to the still-current pending preview, including their error paths, never an active quiz.
  Returning from targeted practice replaces the current route with a fresh UUID and ends/cancels the old registered ViewModel.
  Detail page state uses stack position plus logical source/branch/kind/ID, while consent and question state use the session UUID.
  Thus article Back/rotation can retain an unchanged pending approval, but a new batch/process cannot inherit it. Route removal
  releases the large detail projection even though the Activity retains its route-keyed ViewModel.
- **Typed words** (`WordType`, `core/words/TypedAnswer.kt`): English prompt, free-text answer, no options. Gate is `WordDirection.gate` (established Review memory in EnToJp).
  Exact written form or a same-title/same-type synonym = Good; an explicitly authored `typing_alternatives` spelling is also Good for
  that prompt, without recording progress for the alternate word. Alternatives are exact, prompt-specific word IDs; no gloss inference,
  reciprocity or transitive closure. Kana reading of a kanji word = Hard (re-asked); else Again. Exception (#191): in a JLPT level
  deck, when every ideograph of the asked word is eligible for the JP→EN reading tip (unclassified or above the selected cumulative
  level, `WordKanjiHelp.allIdeographsHelped`), its own kana reading is Good (`KanaAccepted`) and the question says so instead of
  "Reading alone counts as partial recall". Mixed words, All and tag decks, and an alternative's reading keep Hard; the tip policy
  and SRS thresholds are unchanged. A borrowed padding word never gets this credit: it is recorded in its owner stack,
  where the selected deck's level scope does not apply. IME conversion is accepted as typed;
  kana-to-kanji recall is left to other modes. No first-success cap. Its new items share the daily `newBudget`.
  A content-supplied `typing_hint` (#153) appears only below the Type prompt (`WordTypingHint`), never in the shared `WordQuizPrompt`:
  EnToJp shows the same title/tags beside choices such as 搾る/絞る, so a hint or an ordinary tag there would reveal the answer.
  The hint does not change grading or make alternate spellings equivalent. Room v27 stores `words.typingHint`; Room v28 stores
  `words.typingAlternatives`. `sync_meta.wordParserEpoch` (`ContentParser.WORD_PARSER_EPOCH`) makes an upgraded client reimport an unchanged
  revision to pick up newly retained word metadata. A malformed alternative declaration rejects only its word; unresolved references
  reject that word with a path-specific diagnostic and cascade until no retained alternative points to a skipped word.
- Grades: wrong = Again (FSRS schedules it about 10 minutes later in a learning state; the quiz view models also re-insert it about 3 cards
  later in the same session, and that re-insert is session-only); right = Good; "I guessed" = Hard. Easy is never used (with 4 options a
  fast answer is often luck). Drawing: clean = Good, recognised with stroke mistakes = Hard, not recognised or given up = Again.
- Queue order (`QueueBuilder`): due cards by urgency (how overdue relative to the card's own interval) **plus noise** (default 0.3 of an
  interval), mixed with new cards drawn at random (uniform unless the Words preference below applies). Noise stops the same sequence acting
  as a cue. Whether a card is *due* never depends on noise.
- **Known-kanji word intake (#170):** ordinary fresh words in every word mode/deck (including All/tag decks) are sampled without replacement
  with weight `1 + 4 x known / total`, counting distinct written ideographs by Unicode code point. Known means meaning-unlocked by the
  selected source's existing `Unlock.kt` rule, not word metadata or another source's history. Kana-only words have weight 1.
  This partial preference reinforces learned kanji without excluding unaligned words; its benefit is modelled, not proven on learners.
  Reading-selected `preferred` items go first; the weight applies only to the remaining eligible fresh pool before budget/hold limits.
  Due order, gates, deck membership, allowances/holds, focus, stored state and other pools are unchanged. Extra practice (including
  padding) stays unweighted to preserve its overdue/fresh/upcoming policy. No setting or telemetry is added. Null or uniform weights
  preserve the original seeded draw sequence; noise=0 keeps deterministic input order for projections/tests. The deferred reverse
  direction (new kanji from known words) does not affect kanji intake.
- **Session-count presentation (#89):** queued practice modes show attempts remaining, including queued repeats,
  separately from daily new-item allowances. A nearby hint explicitly explains that the total may stay unchanged
  after an answer because it includes queued repeats, which follow other questions when available.
  Feedback uses neutral Next, including tracing (whose memory attempt is deferred), not a prediction about this answer's retry.
  Reinsertion/confirmation rules and the existing recording boundary remain unchanged; feedback/article navigation does not advance.
- **Pacing** (`core/srs/Pacing.kt`, `data/Pacing.kt`): one shared pool per source, with built-in Kana separate from the selected content repository.
  Repository modes count distinct stack+item whose first log entry is today (`itemsIntroducedSince`), combining legacy and shared JLPT
  kanji scopes before counting; Kana counts per-mode introductions as below. New reading logs record whether that individual reading
  was already started, so a first typed review of a migrated per-kind state does not consume another introduction. Historical typed
  logs lack that provenance and retain the prior counting behavior; their origin cannot be reconstructed reliably from blank older logs.
  Allowance = base (`dailyNewCards`) x weekday level (Full 1, Light 0.5, Rest 0; default Sat/Sun
  Light, editable in Settings) x backlog factor. Backlog factor is 1 while due reviews <= capacity and falls linearly to 0 at twice capacity;
  capacity = median reviews on active days of the last 14 days, at least 40. Reviews are never capped; the home page explains a reduced
  allowance and shows "This week: X of Y study days" (Y = non-rest days, max 5; a hint, not a streak: missing a day never resets anything). Settings offers commitment presets (Light 5, Steady 10, Intensive 20 new a day; the
  number field stays for custom values). Allowance is shared by every consumer through `AppDatabase.newAllowance`.
  Home and Settings expose optional daily-count help: mode/section new opportunities are not additive budgets.
  Counter summaries show eligible new opportunities capped by that allowance, not the raw allowance itself;
  locked modes add no opportunities, and due reviews remain uncapped.
  Listening additionally limits introductions/time and reserves repository slots before recorded introductions.
  Home's backlog notice is explicitly for content; expanded help shows each pool's remaining amount and reason separately.
- **Deficit-priority sharing (#163, P2, `alloc-p2-v1`, `core/srs/AllowanceHolds.kt`, `data/AllowanceHoldData.kt`):** the shared
  repository allowance is split between four sections: Kanji (every Kanji stack and mode), Words, Grammar and Counters. Kana, Reading
  and Listening are not sections and are never held; Reading/Listening admissions still reserve the pool and record a `not-section`
  `allowance_decision`. Approved policy: share 0.1, d0 = 4, release 18:00 local, protect {Grammar, Counters}, floor 1.
  For an ordinary start in section S before 18:00, another section W is protected iff W is in the protect set, active (a
  `study_sessions` row, ordinary or extra, including empty starts, on one of the last 8 local dates), introduced nothing today, has
  eligible fresh items (distinct uncharged items its ordinary queues could introduce under saved scope and gates), its last
  first-time charge is at least d0 local days ago, and that deficit is strictly longer than S's (never introduced = infinity; infinity is
  not longer than infinity). held = sum over protected W of min(max(1, floor(0.1 x total)), eligibleFresh(W));
  available(S) = max(0, remaining - held). All inputs come from one transaction with one instant and zone (`introductionsByMode`,
  `sessionStartsByMode`, `chargedItems`).
  Floor: a held ordinary build that is empty with `available` is rebuilt with the same seed and min(remaining, 1), so a hold never
  empties a start that `remaining` would fill; due reviews are never held. Extra practice, Practice more and the Grammar targeted
  start (an extra route without an allowance budget) are never held and keep charging the shared allowance as before.
  The same function feeds session starts, Home and Counter Home rows (floor evaluated per mode row) and reminders (each section's
  own `available`); projections never persist. Every held-evaluated ordinary start records an `allowance_decision` in its
  `session_start` transaction; a user-tapped Start that writes no session (blocked/no content) records one with a null session.
  When a hold limits a session, its new-item area (above the remaining-count line, or above the empty-session text) shows the
  localized note "New items are reserved for Counters until 6:00 PM" (`HeldAllowanceNotice`; section names joined by resources,
  release time in the composed locale's short format). Home rows show only the held counts, without the note; a section's
  summary caps its summed rows at that section's `available` (or the one-item floor), not the unheld shared remainder.
- **Weekly study days (#94):** the home indicator counts distinct local dates, Monday through Sunday, with
  persisted answers in built-in Kana or the selected repository. Overlapping modes/scripts/sources count once;
  unrelated repositories are excluded. It observes review history directly, including writes completing after
  Home opens, and rebinds on source/local-date/time-zone changes. The two daily allowance pools remain separate;
  opening questions or unrecorded practice confirmations do not add study days. No history migration is needed.
- Scheduling tweaks: a new card's first non-Again answer in a multiple-choice mode (meaning, words, readings) is capped at 1 day, because a lucky guess
  is possible (drawing keeps FSRS' default); intervals of 3+ days get deterministic fuzz (+-10%, +-5% from a week, seeded by item, mode and
  reps) so cards learned together spread out. `FsrsTest` checks a sequence against py-fsrs 5.1.0.
- Extra practice (`QueueBuilder.extra`) uses normal FSRS updates for recorded answers; successful practice-only confirmations remain
  unrecorded as described below. FSRS handles sub-day reviews with the short-term stability formula (don't remove it).
- Review state and its log entry are written in one transaction (`ReviewDao.record`). Reminders back off at growing gaps (1/2/4/7/14 days)
  and stop until the user studies again (`ReminderPolicy`).

## 4. Quiz mechanics

- **Architecture:** the Grammar, Quiz, Word, Reading and Draw session ViewModels share the pure `core/quiz/QuizSession` (queue, tallies, grade choice, `Relearn` reinsertion; Draw uses `confirm = false`). Factories supply dependencies instead of casting `Application`; legacy feature ViewModels still receive `Services`, while Counter uses narrow repository/session stores. Home uses a separate snapshot/producer boundary; the N4 offer remains the pure `shouldOfferN4`. Recognition and sync retain their own platform-error and cancellation policies.
- **Grammar questions:** a session starts with a shuffled choice question and alternates choose/type, including re-asks. Both show the
  complete Japanese prompt and authored English meaning or task instructions; checking reveals evidence, explanation and all option rationales.
  Answer instructions refer to the missing text, not exclusively a construction fragment: a whole sentence can fill one blank.
  Ordering/text-grammar tasks can put an answer-independent instruction in `translation` and the full translation in answer-side
  `explanation`; existing pre-answer translations remain unchanged. Choice recognizes a fitting order; typing constructs it.
  The article opens on
  the normal document stack and Back preserves the current question/answer. Grammar-only choices with authored alternatives independently
  show two correct options on 20% of eligible choice appearances, not 20% of all questions and not a session quota. One random alternative
  is appended to the primary and every original distractor, then shuffled. No frequency setting or spelling-derived choices are added.
  One tap on any displayed correct option is sufficient. The captured order/labels/rationales/correct-ID set governs grading and feedback;
  callbacks carry the originating presentation identity so reused IDs cannot grade a later question. After a mistake or give-up, both
  correct options have explicit checkmarks/labels and correct colors; a selected wrong option is separately marked. A correct alternate
  completes the answer-side prompt with its captured label. Counters and all other quiz modes are unchanged. Typing trims and NFKC-normalizes
  both input and all accepted answers, then requires exact membership (no script folding, transliteration or typo tolerance).
  Input is limited to 80 UTF-16 code units. Empty Check does nothing; "I don't know" is Again. Correct is Good, or Hard when a correct-choice user
  selects "I guessed"; choice first success is capped at one day, typing is not. Advancing a recorded answer atomically saves one state,
  one canonical review log and one linked response detail. A successful confirmation is still practice only, regardless of presentation.
- **Grammar vocabulary:** optional reviewed occurrence ranges link lexical words in both question and answer-check prompts, never the
  blank or its inserted answer. All supported words are underlined/tappable; heavier links indicate insufficient familiarity evidence.
  A separate vocabulary list supplies large labeled buttons, including local-gloss-only words. The popup shows the displayed-form
  reading, contextual gloss and differing headword without grading or enrolling anything.
  At session preparation, one Room transaction captures Grammar data, referenced word-article text and same-source `WordJpEn` states
  across stacks. Any state satisfying `Advancement.isSolid` makes that canonical word familiar for the session; other modes/sources,
  kanji knowledge and JLPT do not. This is a word-level hint, not proof of knowing every sense/reading.
  Lookup/list/article state lives beside (not inside) the question state. Captured word-article text opens in a saveable panel within
  the same session; deeper document links and the answer-side grammar article use a source-pinned document route. Sync/source changes
  cannot retarget a lookup or replace its captured text. The existing grammar draft/options/order remain intact across panel and
  document navigation. There is no per-lookup telemetry, review, session, introduction-budget debit or grade adjustment.
- **Grammar scope (Phase B):** source-scoped All/Unclassified/N5-N1 controls select cumulative new material independently from exact-level
  article browsing; counts describe matching exercises, not whole matching files. `grammarStudy` supplies Home, sessions and reminders
  from the shared `GrammarEligibility` pool and optional focus policy.
  Started, still-imported exercises remain eligible at every level; only unseen candidates are filtered in ordinary and extra practice.
  One authored exercise is askable without generating distractors. Pilot-off selection stays random within scope and the shared allowance;
  Practice more keeps overdue/new/upcoming ordering outside that cap. Changes affect the next session and never reset SRS. Home refreshes
  on source/scope/budget changes and completed content replacement; unavailable old-cache metadata is explained rather than counted as Unclassified.
- **Focused Grammar introductions (Phases C/D):** an opt-in source-scoped cursor keeps ordinary new material in one eligible contrast group,
  at most two recorded first introductions per facet per activation. Pure `GrammarFocus` and `GrammarEvidence` implement the
  [reviewed contract](GRAMMAR-INTRODUCTIONS.md): conservative 21-day familiarity, separate exposure coverage, explicit change/revisit,
  safe compatibility groups, deterministic authored-first selection and every-third-activation exploration. Phase D ranks by maximum
  incoming authored importance from supported familiar groups, with score-zero exploration inside the unfamiliar-first eligible pool.
  Preview and session guidance lead with the contrast name and the non-mastery caveat (#103). Recommendation policy, strongest links,
  source evidence and context counters are available under Show focus details, without raw responses. Session details are explicitly
  captured at session start. Readiness/sync/reset notices and later stored-focus errors stay outside the collapsed details.
  Home previews are read-only;
  session reservations and revision checks prevent stale answers from spending a
  newer activation's quota. Extra practice bypasses focus/prerequisites but not unseen-item level scope.
- **Feedback and relearning:** every question offers "I don't know" (graded Again, no wrong pick; all three quizzes). A wrong pick says what it was ("that is 月", the word, or which kanji the reading belongs to) and the article is collapsed behind "Read the article" after a miss (open after a correct answer). A failed card is relearned in-session by `Relearn`: re-asked 3 cards later (recorded) and, if right, once more 7 cards later; that confirmation is practice only and is recorded only when wrong. Drawing with stroke mistakes (graded Hard) gets one re-ask; not-recognised is Again and re-asked. A repeat is never asked straight after itself: when no other card is queued the repeat is dropped (the answer is still recorded and FSRS schedules it), so a one-card "Practice more" session ends instead of looping.
- **Extra-practice padding:** for non-JLPT kanji stacks, `core/srs/PracticePadding` fills a short session to `Settings.practiceMinimum()`
  (max(10, batch size)) with weak, already-started cards of the same mode from other stacks (never from `all`, the current stack or New),
  with a bounded boost for shared radicals/readings. Borrowed cards are recorded in their owning stack; the weakest state then stack ID
  breaks duplicate ownership ties. JLPT sessions do not borrow from other stacks or higher levels: their own cumulative pool already
  contains eligible started reviews. Normal due sessions are not padded. Word quizzes retain their existing other-word-stack padding and
  shared-kanji similarity; when a word direction's extra practice is short, the button can offer another worthwhile learned direction.
- **Tracing before drawing:** the first time a kanji with no Draw state is asked (setting "Trace new kanji first", on by default) the pad shows a light numbered reference to trace (`DrawGate.shouldTrace`). That attempt is practice only: checked and shown, but not graded, logged, saved as a diagnostic drawing or counted, and it creates no FSRS state. "Next" re-queues the kanji 3 cards later (`QuizSession.defer`) and that attempt is from memory and graded. Nothing is persisted, so an unfinished session traces again.
  Kana and Kanji tracing questions share a localized notice before the canvas: ungraded practice, followed by a later memory attempt.
  It is absent from graded recall and does not promise the next question or a fixed queue distance (#98).
- **Reading feedback (#99):** successful Kanji Readings feedback retains the requested on'yomi/kun'yomi kind beside "Correct!".
  This is task context, not a claim that the checked choice is the kanji's only valid reading; answer markers, other readings and actions are unchanged.
- **Exposure before testing:** a kanji with no review state is first shown on a study view (`QuizUi.Study`: kanji, title, main readings, the article, "Got it — quiz me"), then
  asked. Showing it is not a review and records nothing; it is skipped for cards already started and not repeated after an "Again". **Drawing is gated behind
  recognition** (`DrawGate`): a kanji enters Draw once its meaning was answered well on two days (the readings' unlock) or was already drawn; home counts, the session
  and reminders all use the same predicate. New JP→EN words first show a study view unless their written form has at least one ideograph
  and every ideograph is meaning-unlocked in the captured source. The unlocked set unions separately evaluated JLPT (including legacy),
  All and Starter identities; level-based reading help is not knowledge evidence. Study and acknowledgement record nothing and keep the
  taken word, remaining count and font; started words and re-asks skip it, including in extra practice.
- **Unlock rule and focus batch (settings):** `data/Unlock.kt` is the single provider of "meaning learned" (`meaningLearned(settings, …)`, over `ReviewDao.unlockLog`), used by Draw, readings, home and reminders. `UnlockRule.NextDay` (default) = two answers above Again on two local dates. `SpacedSameDay` additionally accepts two answers above Again after the latest Again that are ≥ 10 min apart with ≥ 10 other answers (any mode) in between (relaxation: next-day still unlocks). Practice-only repeats are never logged so never count. The optional **focus batch** (`core/focus/FocusBatch`, off by default, size 5–30) limits only first meaning introductions: a kanji is "in learning" when it was first answered after the scope cutoff (`Settings.focusSince`, set lazily, cleared when switched off) and any required card is not yet in Review. The shared JLPT cutoff adopts the earliest existing JLPT cutoff on upgrade. While a higher level is selected, lower-level members count only their already-started skills; otherwise an unintroducible lower-level Draw/reading could permanently block new intake. Switching back restores those level's full requirements. New meaning cards = min(daily allowance, capacity); due cards and words are never blocked.

- Meaning quiz options are titles, unique by title, so exactly one answer is correct. Preference for wrong options: the card's own
  `distractors`, then most shared tags, then random.
- Word quiz: `JpToEn` shows the word and asks for the meaning; `EnToJp` shows the meaning (+ tags as a hint) and asks for `word (reading)`.
  Large Japanese words in prompts and both feedback forms fit the available width using the renderer's actual font/annotation metrics.
  Short words retain their original maximum size. The 28sp floor preserves readable enlarged text; longer words wrap with proportional
  line spacing rather than overlapping, clipping or ellipsizing. Reading-help links and full semantic text remain intact.
  Generated reading labels are omitted when spelling and reading are identical; authored reading metadata is retained.
  Options deduplicate exact titles and written forms. A curated `quiz_exclusions` declaration on either word keeps the pair apart,
  both against the target and among chosen options, in both directions; exclusions are not transitive and do not infer synonyms.
  Scoring applies only to eligible candidates. A small pool yields fewer options, possibly only the target, rather than restoring an excluded word.
- **Word typing:** the question asks for the Japanese spelling, with a reading-only partial-recall notice when written form and reading differ.
  Partial feedback neutrally describes recalled reading and directs the learner to review the revealed spelling, then Next; it does not
  demand a missing retry or assume kanji. Kana-only spellings, accepted variants, grading, re-asks and record-on-advance are unchanged.
- **Extra word practice:** all extra-session modes retain an explicit question/feedback notice that saved answers update review history
  and scheduling. Ordinary sessions omit it. Checking or revealing feedback alone still does not save an answer; advancement does.
- **Typed answer controls:** Numbers Type/Write/Read and Grammar place Check and I don't know side by side, so scrolling to the primary
  action also reveals the uncertainty action. Long prompts still scroll at the chosen font size; input focus, IME behavior, enabled states,
  grading and save timing are unchanged. This is discoverability polish, not a one-viewport guarantee or an inset-policy change.
- **Word reading assistance:** natural vocabulary spelling and independent word JLPT eligibility stay unchanged. In cumulative level decks,
  kanji beyond the selected word deck's level are bold-underlined; missing cards/levels are underlined and explicitly unclassified.
  All/thematic decks have no new highlighting or help. Japanese-to-English and word-to-picture prompts offer character links plus a large
  reading button only when flagged kanji occur. The panel contains the authored **whole-word** reading, never component readings,
  meanings or articles. English-to-Japanese and picture-to-word options keep their existing kana and get noninteractive highlights only,
  uniformly for target/distractors; English choices, reading tests and typing get no pre-answer assistance.
  Each route-keyed run atomically captures words, scenes and character levels; padding, re-asks and voice retries reuse that snapshot.
  Popup state lives beside the question and survives rotation without changing options/font. Presentation-identity guards reject stale
  picks/retries/dismissals; opening help cancels and invalidates pending voice input. Help never writes reviews, enrolls kanji, spends an
  introduction or changes ordinary Good/Hard/Again grading. A new run refreshes metadata, not a sync/source/stack change mid-question.
- Reading quiz (`WordDirection.Reading`): shows the word and asks for its kana reading. Only written words containing a Unicode ideograph
  (including supplementary kanji) whose reading differs from that form are asked (`hasReadingToLearn`), regardless of component metadata.
  Kana-only script conversion is excluded, even for previously learned Reading entries; their stored history/state are retained.
  Home counts, queues, padding, reminders and advancement share this filter. Other word directions are unchanged.
  The Reading availability message is "Needs at least two words with kanji".
  Options (`ReadingOptions`) are all distinct readings, never equal to the correct one: generated
  look-alikes (voiced/unvoiced, long/short vowel, small っ) first, then real readings of words sharing a kanji or of similar shape. The option
  key is the reading (`WordQuizUi.Answer.key`), unlike the other directions where it is the written word. Tap only for now (voice: issue #5).
  Curated `quiz_distractors` (at most 3 word IDs, never the word itself or an excluded pair; references to missing words are pruned with a sync problem) are offered first, but never fill more than `count - 2` slots so scored candidates still vary the options.
  Meaning-based `quiz_exclusions` do not filter reading options; reading uniqueness is checked independently.
- Kanji readings quiz (`core/reading`): "Pick the on'yomi / kun'yomi of 生" — one mode on the home page, two kinds scheduled separately
  (`StudyMode.KanjiOn`/`KanjiKun`), and **each reading is its own card**: the review item is (kanji, kind, reading), where the reading is the match key (`review_state.reading`, '' for all other modes), so failing ショウ never hides behind succeeding on セイ. **Exactly one option is valid:** the correct reading is of the asked kind;
  no other option may be any reading of the target in either kind (readings are shared between kinds, e.g. 気 キ/き) or a voicing / long-vowel /
  small-っ variant of one (`ReadingKey`: raw form from the card, kana-folded match key without `.`/`-`, display form: on in katakana, kun in
  hiragana). Fewer than two safe options means the question is skipped, never shown with a doubtful answer; a test builds questions for every
  card of the content snapshot. A kanji's readings are asked once its meaning has been answered without "Again" on two different days (or that kind was already
  started). Optional `quizOnyomi` / `quizKunyomi` select exact subsets without pruning full dictionary readings:
  omission retains legacy questions, while an explicit empty list disables that kind. Invalid declarations reject the file.
  Full readings still protect against wrong options and remain visible in references; candidate distractors use the ask lists.
  Room v17 preserves nullable versus empty selections and all existing schedules. Accepted source-scoped parser epoch 1
  is stored atomically with content in Room, forcing unchanged revision/version/launch refresh after upgrade until successful.
  Formerly started but now excluded keys stay stored without entering normal, extra or padding admissions.
  Only the first three distinct kana stems of a selected kind become cards (`ReadingCard.quizReadings`: い.きる and い.かす are one reading); a further reading
  is introduced only after the previous one of that kind has reached the Review phase. Each new reading card costs one unit of the shared new-item
  allowance, counted per card (`review_log.reading`). Order only, nothing is withheld: due cards of both kinds are ranked globally (urgency in
  `URGENCY_EPSILON` buckets, then lower retrievability first so obscure readings of known kanji surface), then interleaved greedily so a kanji does
  not recur within `SIBLING_GAP` (2) cards while others remain (its readings would cue each other; interleaving also aids discrimination). A new card
  never jumps a due card skipped only for spacing; extra practice keeps its 10-card selection and is interleaved. Not part of N4 advancement (yet); tap only (voice: later).
- Font variety grows with memory stability (Gothic only when young, then Mincho, Textbook, Brush; a lapse drops it back) so recognition does not depend on one glyph shape (`FontPolicy`).
- Each session screen is keyed by its route (`quiz:<ts>[:extra]`, `wquiz:<ts>:<jp|en|rd|ty>[:extra]`, `draw:<ts>[:extra]`, `kreading:<ts>[:extra]`) so a ViewModel
  survives rotation and following a doc link, but a new start is a fresh session. Start sessions from `LaunchedEffect`, not `init`.

### N5 listening

The [N4 extension](LISTENING-N4.md) adds schema-2/policy-1/N4 tasks alongside unchanged
schema-1/policy-1/N5 tasks. Task parser epoch 2 reimports unchanged revisions after upgrade;
failure preserves accepted history, captures and media pins. No N5 content is relabeled.
Its exact-level diagnostic profile is implemented independently of practice scope; actual N4
recordings remain a separate, approval-gated rollout.

Listening practice defaults to a source-saved N5 scope, with explicit cumulative N4 + N5.
The browser intersects level and format before bounded fresh allocation, not after selecting
hidden items. Due/extra/Study, home summaries, reminders and start admission use that scope.
Allowances, reservations and actionable due backlog remain source-wide; the browser explains
hidden-backlog effects. A changed scope cannot admit a stale start, erase progress, multiply
budgets or retarget/hide an existing capture. Unknown-level unsupported placeholders remain
unavailable notices under All formats. All four guided hosts label their captured task level.

The bounded archive download/retained caps are 48/64 MiB, with 100 MiB inflation and unchanged
per-file limits; the archive entry cap is 20,000. They now bound only the legacy commit-ZIP path.
Growth beyond those caps uses indexed package sets (#149), whose limits are independent of the archive's.
Owner decision (2026-12-01): only the owner's devices run the app, so the content repository's legacy
archive guards (18,000 entries, 62 MiB retained) warn instead of failing CI, and package limits are its
hard gate. When content outgrows the archive, APKs older than `7b547e9` and the ZIP fallback (a commit
without a package release) cannot fetch it; they retain offline content and report failure.
Publishing source does not upgrade installed clients. N4 fixture/native checks do not approve Japanese recordings.

The adopted [Japanese task/assessment contract](LISTENING-TASKS.md) settles the design gate for #66
under delegated autonomous decision-making. B supplies the shared data/media infrastructure described below;
C adds the common guided host and focused formats; D extends it with spoken choices.
F's assessment orchestration remains a separate installment.
The following passage rules remain the legacy contract.

Listening schedules whole passages, not their three questions: `(sourceId, "listening", passageId, "Listening", "")`.
The N5-only learning contract is [owned with the content](https://github.com/stop-cran/learning-japanese/blob/main/docs/listening-n5.md).
It includes essential spoken vocabulary and speech demands, unlike grammar-only exercise classification.
Unapproved or invalid recordings are visibly unavailable and never produce a failure grade.

An encounter captures the complete JSON package, audio hash, optional picture bytes, word-article bodies and shuffled option order.
Initial playback precedes all questions; all three answers precede feedback. Wrong main point, fewer than two correct or give-up
is Again; two including the main point is Hard; all three is Good unless extra replay, extra slowing or declared guessing caps it
at Hard. The first complete replay is normal. There is no Easy or response-time grade. Only Listening uses a 24-hour Again step;
first success keeps the existing one-day multiple-choice cap. Submission atomically writes one state, canonical log and immutable
response snapshot. Subsequent feedback replay cannot rewrite the submitted assistance or answers.
Feedback and unscored study quote the referenced captured transcript turns and their translations beside each question's explanation.
Authored evidence IDs remain as provenance, deduplicated in their original order; an unavailable reference is explicit rather than
silently replaced by unrelated text. This does not reveal evidence before feedback or replace the full transcript and replay controls.

Room v13 keeps durable exposure independently from SRS. Opening neutral context is not exposure; actual playback or revealing
study text is. Study and discarding do not debit introductions or invent reviews. After unscored study/discard, fresh scored entry
waits 24 hours after the last exposure; stored FSRS due dates remain untouched. Resuming the same encounter preserves first-encounter
status, assistance and position. First encounter means first in that content source and is labeled separately from familiar-passage
results; neither demonstrates unseen-listening proficiency.
The home and overview summary shows `N due, M new`, or `All caught up` when both actionable counts are zero, without a cooldown count.
Unfinished-encounter notices and content/audio warnings remain visible; individual cooldowns stay in the Listening overview, which
explains the shared new-item allowance independently from listening time.
Cooldown deadlines remain exact instants for eligibility; the UI shows local, locale-formatted date/time rounded up to the next
minute, without seconds, an explicit timezone or a "local time" suffix; the device's local timezone is implied.
Rounding up ensures a displayed deadline never promises an early unlock.

Full/light/rest days plan at most 2/1/0 new passages and 300/150/0 estimated seconds, within the shared new-item budget.
The captured estimate is twice the recording duration plus 90 seconds, charged once on the first recorded review, including Again.
Listening backlog reduces new time by `clamp(2 - actionableDueSeconds / 300, 0, 1)`; cooldown/media-blocked passages do not count.
Listening rows are excluded from other modes' count-based capacity/backlog calculation but contribute to shared introductions and
study-day history. Due reviews are not time-capped. An unfinished new encounter reserves one shared unit. One encounter per source
must be resumed or discarded before another starts. Previously permitted submissions remain valid after midnight/settings changes,
with their debit on the submission date; reservations are not reviews and are released on submission/discard.

When scheduled due/new work is empty, the overview offers **Practice more** if any approved, media-ready passage is outside cooldown.
It starts an ordinary scored encounter, using the shared extra-queue ordering (overdue, unseen, upcoming; deterministic overview order).
Explicit extra practice may exceed shared new-item, new-passage count and listening-time plans, even on rest days; it never bypasses
cooldown, media integrity, source isolation or the one-active-encounter rule. Early reviews use normal FSRS. Extra introductions reserve
and debit actual shared items/count/time exactly once, so subsequent scheduled availability includes the extra work.
The existing session `extra` flag marks both unscored Study and scored extra practice; encounter `kind` still distinguishes them,
including unfinished/discarded encounters. No schema/export-format change is needed. Done returns to the overview for another passage.

The platform `MediaPlayer` reads verified in-memory mono Opus, requests transient speech audio focus, pauses on focus loss,
headphone unplugging or backgrounding, and never automatically resumes. Deliberate extra slowdown preserves pitch. Full completion,
not a timer or a successful header check, unlocks questions; decoder errors block submission without changing SRS.
Interruption also invalidates a pending seek/start. Successful full playback can clear a transient player-error block offline, but
only after rechecking the current approved package and cached audio; it cannot approve replacement drafts or repair corrupt bytes.
`listening:<encounter UUID>` routes deliberately survive process recreation, unlike ephemeral quiz routes.
Source changes do not retarget an encounter. In-use audio remains pinned through content replacement; unused old audio is pruned.
Export v5 adds source-bound encounters, exposure, captured content and immutable responses without binary media. The grammar
analyzer accepts the new member but does not interpret listening responses as grammar evidence.

#### Japanese-task infrastructure (B)

`ListeningTaskContent` strictly validates schema/policy 1, all four fixed-order task families, complete
stage media and canonical content/whole-media approvals. Separate manifest namespaces and Opus bounds
keep short clips out of the legacy decoder. Unsupported versions have unavailable entries; corruption
preserves the accepted task catalog, records a stale/error notice and remains retryable at the same HEAD.
Room v16 preserves every legacy row and snapshot while adding independent task revision/parser metadata,
permanent source-scoped exposure bindings, media ownership pins and task/assessment persistence.

The owner explicitly authorized the first 32-package pool for personal testing on 2026-10-25
before outstanding device/full-section acceptance. Content publication uses the existing exact-output
approval envelope with an explicit testing note; this is runtime permission, not a false claim that
physical testing passed. It requires only content sync on a compatible app, not a new APK.
General-release acceptance and finer per-item corruption isolation remain separate from this trial;
unknown versions/types already remain unavailable individually without dropping supported peers.

One transactional Listening admission guard spans legacy, guided/study and diagnostic activity.
Both catalogs share cooldowns, due-time estimates, daily introductions and cross-mode reservations.
Familiar-but-unintroduced scored tasks still reserve a new unit. Legacy history seeds only recorded
exposure; equivalent stories share familiarity without sharing genuinely different scored skills.
Parser support does not enable a renderer automatically: C/D explicitly enable the four contract-1 presentations.

`ListeningTaskStudy` captures source/branch/revision, package/policy, all assets and word bodies, and
atomically records one immutable response/review/debit. `ListeningTaskPlayback` connects its durable
generation/stage operations to the existing native player. Preparing, seeking and stale callbacks
cannot earn completion. Pausing cancels pending preparation/seek as well as active playback; the
actual-start acknowledgement survives cancellation. Exact-position pauses add no assistance, uncertain
recovery does, and abandoning a partly heard otherwise-normal whole replay is partial-replay help.
A successful different stage cannot clear an unresolved failed stage. Explicit discard of an unsupported
unfinished policy preserves its uninterpreted state and exposure while releasing ownership.

Catalog, encounter and assessment pins are separate owners; replacing content cannot evict any open
capture's media. Closing releases encounter pins without changing its immutable response. Export v6
keeps the original seven members and adds task encounters, diagnostic assessments and shared exposures
without binaries. The grammar analyzer shape-checks these arrays but does not count them as Grammar.

#### Focused guided presentations (C)

One Listening browser combines the existing English listen-first mode with separately labeled task
formats. Filters select from the shared queue; they do not reallocate budgets, change captured intent
or reveal answers. Current-source ownership blocks new starts; explicit resume links also retain
unfinished captures from other sources. `listening-task:<UUID>` routes survive process recreation.

The common `ListeningTaskEncounterView` and `ListeningTaskViewModel` use B's captured service and
native coordinator, not a parallel grader or importer. Task-based and key-point share
instruction -> focus question -> passage -> identical focus repeat, but show their distinct objectives.
Text options are readable previews; numbered pictures keep their authored ordering and hide descriptive
labels until help/feedback. All required stages must finish before answer selection. Feedback begins
with the immutable result; captured word articles retain their source and return to the feedback scroll.
Scroll ownership sits outside the article and portrait/landscape branches, keyed by encounter/phase.
Fresh scored guided attempts shuffle text choices only when the task has no picture; scheduled and
Practice more use the same capture-time rule. The optional captured option-ID order is reused for preview,
help and feedback, including replay/resume/process recreation. These shuffleable standalone graded
choices display only the authored answer text in previews, buttons, help and feedback, not option-number
prefixes. Numbers within the answer text remain untouched. Authored option numbers remain in the captured
package; no IDs, order, grading or approved packages/media are rewritten. Text-only authors must not rely
on fixed screen positions or option-number references. Study, diagnostics, any picture-bearing task and
spoken/visual choices retain authored order and displayed numbers. Old captures without an order, or malformed
permutations, use the complete authored order; they never shuffle on resume. Submitted responses freeze
the same order alongside ID-based answers. Eligible standalone graded text choices omit ordinal labels
even with a legacy/fallback order or a shuffle that happens to match the authored order.
App and Android Back use the same current-state callback: captured articles return locally,
unscored study and submitted feedback close the encounter, and unfinished scored work pauses
for resume/discard. Closing study retains exposure/cooldown without an SRS answer. Diagnostic
Back likewise closes finalized results but preserves its separate interruption policy before results.
Use a state-capturing lambda, not a local function reference: reference equality can retain the
initial loading snapshot in BackHandler even after the encounter/result loads.
Diagnostic results and captured-item review retain the live scored ordinal, excluding worked examples from that numbering.
Examples are explicitly not scored; each kind reports correct out of assessed, including zero-assessed partial results.
Display ordinals never replace the original response-list index used to open captured feedback.
Grammar feedback keeps its single Next/I guessed row in Page's optional non-scrolling footer; Listening dialogue and focused-task
feedback/study similarly anchor their single Done action. Full explanations, transcripts and references still scroll independently.
Grammar starts each question/answer state at the top, with the overall result before optional focus/topic guidance in feedback.
Its state-keyed Page remains inside the session's saveable holder: article Back restores the existing feedback offset, and typing
does not recreate the page because the draft is separate from the immutable question state.
No footer is added to questions, loading/error-only views or articles, and existing advancement, grading and close/discard callbacks
are retained. Pages without a footer keep their previous layout.

Playback is sequential and explicitly cancellable between stages. Lifecycle/Back interruption preserves
the native position before closing the player; premature close would reset that position to zero.
The rendered-evidence modifier checks clipped window bounds: an offscreen composed choice is not
exposure. Visible pictures/text, deliberate help and acknowledged native starts use the same durable
exposure service. Neutral preflight alone never creates familiarity or consumes a first encounter.
Visible exposure commits independently of the long-running playback action, so scrolling choices
into view during generic instructions cannot lose familiarity until the sequence ends.

Essential pictures stay outside the body scroll, with a side-by-side layout on wide landscape screens.
Enlargement supports bounded zoom, touch/accessibility pan, and playback controls without answer-bearing
alternative text. Explicit described study persists as unscored study, with no reservation or SRS
result; it never silently converts a graded capture or infers a disability from accessibility settings.
Missing required evidence offers a fully scrollable retry/discard presentation, not a wrong-answer
grade. Releasing a presentation clears its decoded picture; resuming rechecks the captured bytes.

D extends these same host, feedback, picture and sequencing components with illustrated verbal
expression and quick response. Their sequence is instruction -> situation/utterance -> three fixed
numbered spoken choices. Stage headings identify the captured option number, not a list index or
answer-bearing label. Selection waits for all five stages, and each required first choice play is
ordinary evidence rather than replay help. Number-only previews disclose no script, translation or
rationale; these are available only through deliberate guided help or captured feedback.

Expression uses a marked-speaker essential scene with neutral accessibility labels and the same
described-unscored boundary; quick response has no picture. Both preserve their stable option IDs and
stage/number/media mappings through interruption, saved-state recovery, source changes and replay.
Distinct one/two/three-pulse native fixtures expose swapped media/order, but are deliberately not
spoken Japanese. Real script-to-audio correspondence and exact heard numbering still require E's
actual listener approval. Synthetic scene/short-tone fixtures are not production-media approval.

#### Diagnostic section wrapper (N5 F / N4 C)

Listening has a separate exact N5/N4 diagnostic selector, not a new scheduling mode or a mirror of
the cumulative guided-practice scope. N5 contract-1 selection requires
the approved 8/7/6/7 scored pool and four separate examples, then chooses 7/6/5/6 scored items without
repeating story identities. Readiness, assets, words, visual access, 24-hour cooldowns, familiarity
consent and the exact 26-34-minute projection are checked before capture and compared again at Start.
An unavailable full section explains shortages; it never substitutes a shortened exam.
`ListeningAssessmentProfile.N4` requires schema-2/level-4 `n4-section-v1` members: a
16/14/10/16 scored pool, selecting 8/7/5/8 plus four separate examples (32 captured items).
Its 31-39-minute envelope applies to every eligible selection, including extra fork examples
and scored candidates. The unchanged fixed windows total 550 seconds; repeated audio stages
count per occurrence. N4 scored stories are unseen by default; examples may recur only after
cooldown, with familiarity separately disclosed. N5 keeps its existing familiar-example rule.
Cross-level story reuse cannot manufacture an independent N4 pool.

`ListeningAssessmentStudy` atomically captures the accepted source, profile/level, seed, form and all task/word
snapshots, with one assessment media-pin owner. Diagnostic encounters have no reservation, introduction,
canonical review or SRS write. Responses and cursor transitions share a Room transaction; Skip freezes
an unanswered response immediately but retains its answer-window deadline. Cancellation marks remaining
items not assessed without inventing exposure. Results freeze once; the results page retains source
ownership and pins until Done so captured feedback remains available. Unreadable future-policy captures
may be explicitly discarded without interpreting or rewriting their unknown responses.
Parent/form/result profile and child schema/level membership must agree. New explicit N4 JSON values
preserve historical omitted-field N5 decoding; export v6 already retains this captured data.
Changing the preview level clears familiar-material consent; changing the configured source/branch
requires fresh confirmation even when accepted offline content has not changed.

F reuses C/D layout, numbered choices, pictures, transcripts and B's native staged coordinator. Its
timeline owns the read/answer/example windows; scored instruction omissions do not fabricate completed
stages or alter guided grading. Visible bounds start preview/example-feedback windows. Remaining time
is checkpointed against elapsed realtime; restoration uses only that checkpoint and irrevocably becomes
interrupted practice. Lifecycle, window/audio focus, noisy-device events and manual recovery stop the
sequence without automatic restart. A shared audio-focus request stays held through silent windows,
while ordinary guided/legacy playback still releases its per-stage focus.

Results report raw correct/assessed, unanswered, not-assessed, captured-profile planned items
(24 N5 / 28 N4) and four examples, with
type, familiarity, exposure, picture, help and interruption distinctions. No official JLPT scale,
prediction or proficiency claim is made. Fixture-backed implementation does not approve E's recordings
or satisfy the complete approved offline emulator/physical-device acceptance gates.
The content checker has an explicit read-only `--profile n4-section-v1 --unpublished-candidate`
mode for complete private media/identity/timing feasibility, not approval or scoring readiness.
Normal runtime admission remains exact-approval gated; see [N4 contracts](LISTENING-N4.md).

## 5. Words, levels and advancement

- **Listening formats (#105):** all six existing format chips wrap in the page's ordinary vertical flow, rather than hiding later
  choices in a separate horizontal strip. Long labels may wrap at enlarged font sizes. Membership, source-keyed saved selection,
  busy gating, level filtering, budgets and cooldowns are unchanged.
- **Level selectors (#80):** Kanji, Words, Numbers & counters, Grammar (new material and browsing), and Listening
  (practice and diagnostics) share horizontally scrollable filter chips. Show only offered choices, ordered N5 to N1,
  then All, then named thematic/unclassified choices. Chip labels omit "JLPT", counts and cumulative suffixes.
  Counts live outside the chips; Kanji reports the selected stack's count. Scope explanations remain outside the row:
  Kanji reviews/options include easier levels while new kanji skills are selected-level only. Words/Listening N4 and counters N4/N3
  include easier levels, Grammar filters cumulative new material separately from exact-level browsing, and diagnostics select an exact
  level. The JLPT kanji state migration does not alter the other selectors' membership or schedules.
- **Level progress (#141):** each selector's partial left-to-right fill and accessible description use that choice's exact
  authored level inventory, even when the selected study scope is cumulative. A progress entry is one item in one skill; it is
  solid only when its own persisted SRS state is in Review, has at least 7 days of stability, and at least 85% FSRS
  retrievability. Counts are therefore skill-item evidence, not unique cards, correct answers in one session, due work, or an
  allowance. Per-skill counts are shown for the selected choice. Empty inventories have no percentage; items without a
  level-specific membership remain unclassified and cannot increase an exact-level numerator or denominator.
- Kanji progress uses the selector's unique `jlpt-nN` tag membership (not the nullable entity-level field), and keeps meaning,
  drawing, on'yomi and kun'yomi separate; conflicting/missing level tags are unclassified, and a kanji without strokes
  contributes no drawing entry.
  Word level uses the same explicit-level/kanji fallback as `inWordStack`, with each displayed level measured in that stack's
  own SRS history. Counter modes are separate skills, and exact file levels are distinct from their cumulative N4/N3 scopes.
  Grammar uses the exercise's authored `jlpt` and its single shared Grammar state; choose/type are not independent evidence.
  Listening passage and task evidence remains separate and requires completed graded SRS state; exposure or a partial encounter
  alone is not progress. Kana has no JLPT level, so script/mode progress is shown separately from its existing stability-based
  unlock counts.
- Optional recommendations are separate for Kanji, Words and Counters. They require a nonempty next-level inventory,
  at least 20 exact-level skill-item entries, at least 85% solid overall and 60% in every nonempty skill. Each credited
  solid entry must also have two successful recorded reviews at least 24 hours apart for that same source, stack, item,
  mode and reading. This additional history requirement avoids treating same-session repetition as durable readiness;
  old or incomplete histories are conservatively not credited. Kanji offers the next available adjacent JLPT level;
  Words offers N4 from its own N5 stack, including all available directions; Counters offers N4 or N3 from the full
  section rather than a selected group. Acceptance changes only the chosen section's selection; reviews are retained.
  Later is persisted by source, section and current level for seven days, with the old global N4 dismissal honored
  for its remaining interval. Neither empty target inventories nor "all caught up" imply advancement.
- Grammar recommendations are deferred: its shared exercise schedule cannot distinguish choice from productive typing,
  while group familiarity is not a level-wide skill criterion. Listening recommendations are deferred: a scored state does
  not by itself distinguish independent comprehension from repeated or assisted exposure. Progress remains visible without
  claiming next-level readiness; validated section-specific evidence and thresholds are needed before prompting.
- Word stacks are cumulative in *membership* (`words-n4` includes N5 words) but keyed independently in SRS state, so switching from `words-n5`
  to `words-n4` starts those words afresh. Never share state across stacks.
- **Onomatopoeia stack** (`words-onomatopoeia`, a `WordStack` with `tag = "onomatopoeia"`): membership is the word's tag alone, independent of
  JLPT level or kanji, so it covers unlevelled kana-only words that appear otherwise only in "All". It is offered whenever at least
  `MIN_TAG_STACK_WORDS` (4) tagged words exist, even before N4 is unlocked, so a quiz always has distractors. It uses the normal word quiz
  directions, its own SRS state (a word studied here and in "All" has two schedules, as for N5/N4) and the shared daily new-card
  allowance. Distractors come only from the stack's own words, so options are all onomatopoeia. `offeredStacks()` keeps home, quizzes and
  reminders in agreement; an unavailable saved stack falls back to N5. The Words N4 offer uses the N5 stack's own history
  and is shown only while that stack is selected.
- **Named scenes and picture practice** (#45): optional `scenes/<word>.json` catalogs declare stable word-scoped scene IDs, taught-sense
  labels, English descriptions, image paths and explicit `quizEligible` booleans. Scene JSON uses a separate LF-normalized manifest
  `scenes` map; images use the raw-byte-hashed `images` map. Both contribute to the content version without creating errors on older
  clients that ignore the new map. Only an absent catalog synthesizes an eligible legacy `image`/`image_scene` scene. A declared but
  rejected catalog cannot fall back around its restrictions; lexical content and any independently valid legacy article picture remain.
  A retained legacy fallback must match an eligible named scene and its description, since older apps cannot understand article-only flags.
- **Media integrity and storage:** the pure parser checks flat paths, hashes, size, complete WebP envelopes and one owning word per
  image. The Android importer additionally decodes with `SceneImages`; no bitmap may exceed 2048 pixels on either side, and decoded
  display images are sampled down to at most 512 pixels per side. Failed assets remove only their variants, with reported problems.
  Room v10 adds `word_scenes` and `words.quizImage` (the first eligible representative, independent from the article header).
  Its migration seeds legacy scenes from cached bytes without resetting content, sync metadata, schedules or Grammar focus/history.
  Source-scoped scene parser epoch 1 is recorded only after transactional replacement; it refreshes previously ignored metadata even
  at an unchanged revision. Images, scene metadata and words are replaced together and removed together for that source.
- **Both directions:** Picture → word retains `WordDirection.Picture`, `StudyMode.WordPicture` and route `pc`. Word → picture uses
  `WordToPicture` and `wp`. Both use the existing JpToEn gate, shared new-item allowance, stack membership, padding ownership and
  practice suggestions. Each direction keeps its own **word-level** schedule; scene IDs never become SRS keys. Target variants vary
  across sessions but remain fixed for an in-session retry. The shared option selector retains title/form deduplication, curated
  distractors and symmetric non-transitive exclusions. Exact duplicate image bytes cannot form opposing picture choices; words
  sharing an identical target variant are also withheld rather than treated as new lexical synonyms.
- **Ready before grading:** a session captures word/scene metadata together and decodes every required image before publishing a
  question. Stored image hashes guard against mid-session replacement. Missing, corrupt, changed or unaskable pictures are reported
  and skipped without an answer, SRS log or spent introduction. A question needs at least two permitted choices. Question and answer
  retain the same decoded images; no live image loader can swap or blank a graded prompt. Accessible English scene descriptions are
  available before answering, but Japanese option labels for Word → picture appear only in feedback. Feedback names the selected
  use; articles offer a one-image-at-a-time named-scene gallery, including explicitly marked article-only illustrations.
  Skipping unusable intervening targets must not expose an immediate recorded retry of the same word; defer it behind a different
  remaining item, or omit it when no such question can be asked.
- **Completed #45 collection:** 200 word catalogs cover 395 named illustrations, preserving the original 120 image bytes and adding
  80 missing primaries plus 195 further usage scenes. The reviewed snapshot has 273 quiz-eligible scenes across 194 words and 122
  article-only scenes. These are content counts, not application limits. The content repository's
  `docs/onomatopoeia-scene-images.json` records exact prompts, hashes, revisions and advisory observations separately from owner approval.
  Native-decoder integration checks every declared image in the sibling content clone; real-repository parsing checks every catalog,
  including eligibility and the derived quiz representative.
- An explicit word `jlpt` wins, including for kana-only words or words with harder, unknown or missing kanji. Only when it is omitted does
  the level fall back to the **minimum** `jlpt` number among the word's kanji (N5 = 5 is easiest, so the minimum is the hardest).
  An unlabelled word with no kanji or an unknown kanji level appears only in "All words". Shared `inWordStack` filtering keeps home counts,
  advancement, session queues and reminders consistent; changing level changes membership, not identity or stored SRS state.
- Word scope defaults to N5. N4 (and All) appear only after the user unlocks them; the unlock is **offered, never forced** (`Advancement`). The Words page always names the active deck, and Settings has a switch that sets the same `n4Unlocked` flag manually (turning it off falls back to N5).
  It evaluates the N5 kanji in the currently selected kanji scope (using the shared JLPT quiz and draw states for a JLPT selection) and, when the `words-n5` stack is
  selected, the N5 words in every direction (the reading quiz counts only N5 words with kanji). An item is solid at stability of at least 7 days and recall of at least 85%; the offer needs 85%
  solid overall, 60% in each non-empty mode (modes with no items, e.g. kanji without stroke data, are ignored) and at least 20 item-mode
  entries. Dismissal hides the offer for 7 days.
- Gated word modes use `WordDirection.gate`: `JpToEn` for reverse, Reading and picture modes, `EnToJp` for Type it.
  `WordGate` requires Review phase, at least 2 recorded repetitions and at least 2 days of estimated stability; two correct answers
  alone are not the rule, and stability is not calendar waiting. Already-started modes remain eligible.
- **Word unlock help (#87):** an independently reachable disclosure explains prerequisites, the stability rule and deck-local history.
  Locked rows give the next practice action; unlocked counts reuse `WordQueues.eligible` from the same state snapshot as queues.
  Candidate pools and progress-ready targets are distinct: two suitable candidates with one unlocked target can start a session.
  Reading candidates require actual written ideographs. Counts do not promise choice availability or a daily allowance; eligible
  extra practice remains available when the normal allowance is empty. No progression rule changes.
- **Cross-direction blending affects ordering and eligibility only.** Eligibility: the `gated` directions above. `Reading` is gated by `JpToEn` but never deferred by it (knowing the meaning says nothing about the reading). Ordering: for *overdue* cards
  (positive urgency only; scaling a negative urgency would make it sooner) urgency is multiplied by `1 - 0.2 * R_other` (retrievability of
  the other direction; unseen or forgotten changes nothing). Due dates and stored states of each direction are never changed by the other. Don't make weights additive: FSRS stability and difficulty are not additive quantities.

## 6. Drawing and the matcher

- **Opt-in diagnostic export:** Settings' existing Handwriting data switch records nonempty checked Kanji recall and Kana
  attempts locally; Kana includes tracing, explicitly tagged `trace` so it cannot be confused with unaided recall. Empty give-ups
  are not samples. The existing Export saved drawings action uses Android's document picker to save a ZIP (including on release
  builds without USB debugging); saving or subsequently sharing it is explicit, never an automatic upload. Export does not clear
  originals or alter learning history. Its EN/RU explanation covers Kana/voiced marks and the handwriting privacy boundary.
  Each JSON retains legacy `kanji`, `strokes` ([x,y,t] in canvas pixels/ms), `canvasPx`, `outcome`, issues and candidates.
  New records add exact, unjittered grading `reference` ([x,y] in `referenceBox` = 109 units), matcher stroke counts/fit cost,
  issue fault IDs and, for Kana, `kana` context (script, full kana, mode, trace). The composed reference includes dakuten/handakuten
  and yoon geometry; an empty reference explicitly exposes missing assets instead of fabricating strokes.
  Records are written on IO and atomically renamed from unique temporary names, so export never includes partial writes or
  overwrites two attempts saved in the same millisecond. Write failures are logged without changing grading.
  To diagnose an exported sample, follow the `drawing-export-review` skill (`.github/skills/`): it replays the raw points
  through the current matcher (`matchComponents` for Kana, with `KanaReference.compose`), renders fitted overlays and triages
  records against this schema, excluding `kana.trace = true` from unaided-hand fixtures. Compare returned issue types and 0-based
  indexes against the saved 1-based `refStroke`/`drawnStroke`. Issues also save `part` (a `StrokePart`) and `component` (a
  `ComponentKind`, for `Placement`); both are additive and null in older records. Captured verdicts are diagnostic evidence,
  not proof they were correct.
  The diagnostic replay uses the current composed Kana reference (matcher-only). Kanji use the captured reference,
  falling back to current content only when the capture is absent/null; an explicitly empty capture is an ungraded
  missing-asset gap. Kanji replay calls DrawGrader with saved nullable/empty candidates, not a fresh ML Kit run.
  Optional LookalikeGate replay is an explicitly labelled all-content-strokes experiment, not accepted-card membership
  or the historical cache: orphaned/unpublished references may participate. Verify a competitor's accepted-card
  membership before attributing a new rejection to production grading. Current order variants apply only when that
  reference matches the chosen one. These limitations accompany the outcome aggregates.
  Its output path is absolute, resolved once and rejected under any Git work tree, including
  linked checkouts; replay and PNG outputs refuse overwrites. Synthetic adapter/guard/render checks run in CI.

- Drawing keeps the selected brush family (Dot, Chisel, Soft, Ink) from Settings. One subtle randomized look is fixed for each drawing
  session across all cards and answer views: thickness, chisel angle, taper, smoothing, Ink texture/softness, and independent small hue
  (±2–4°) and brightness (±1–5 RGB levels) shifts around deep indigo `#1A237E`. These affect only rendering, never the recorded points or stroke grading.
- Two signals, combined in `DrawGrader`. ML Kit Digital Ink says whether the drawing reads as the target (top 5 candidates). `StrokeMatcher`
  compares strokes with the KanjiVG reference and reports issues; it never identifies the kanji. Outcome: a **clean match is Clean** even
  if ML Kit disagrees (avoids false rejects; the trade-off is that a different character within tolerance would pass); otherwise the target must
  be in ML Kit's candidates (not recognised = Again, recognised with issues = Hard). When ML Kit is unavailable (null candidates, e.g. model
  missing or timeout) the matcher alone decides (`recognizable`). Giving up passes an empty list, not null.
- **Lookalikes**: a clean match is still rejected (NotRecognized = Again) when another kanji with the same stroke count, from any stack of the source,
  fits the drawing clearly better (`LookalikeGate`; catches 牛 for 午, where only a crossing-vs-attachment relation differs). Otherwise, when not
  recognised, the recogniser's top-1 candidate, if a single Han character other than the target, is shown as "That looks like X (meaning)" with a link to
  its article when it has a card. The per-stroke issue list and red flags are shown only for the Mistakes outcome.
  The geometric gate never overrides the target as the recogniser's top-1 candidate; lower-ranked target candidates,
  unavailable recognition and empty candidate lists retain the gate. `DrawGrader` also enforces that precedence.
- **Stroke assignment (#176):** one-to-one pairing minimizes a rectangular Hungarian objective, never stroke-index distance
  or order. Each unmatched drawn/reference endpoint costs `matchLimit / 2`; candidates outside `matchLimit` are forbidden.
  A single-stroke edge pays its minimum forward/reverse geometric distance plus 0.03 for reversal and 0.03 for an
  incompatible chord orientation or length ratio (the same decisions used by classification). These penalties choose
  partners only: shape thresholds and reported `fitCost` still use the original geometric distances.
  Joined/Broken candidates retain `joinPenalty`; each consumes three endpoints and pays 1.5 times its cost.
  Starting with the exact single-stroke optimum, deterministic best-improving structural insertions re-solve the residual
  assignment with accepted structural links fixed. This is not a globally optimal hyperedge cover: mutually beneficial
  structural combinations that need a non-improving intermediate move are not searched. Order is checked only afterwards,
  and ordinary stroke-order issues never name identical reference/drawn numbers. Defensive sequence wording in EN/RU
  also handles identity-number issues from component-level sequence checks without claiming "number N as number N".
- Shape matching uses regularised strokes (Douglas-Peucker at 2% of drawing size, resampled to 24 points), so tiny kinks are ignored. Small
  details, including a tiny hook, are removed and not counted. Hook detection deliberately uses the Douglas-Peucker-simplified but
  **not resampled** points (resampling would erase the corners); never feed `regularize()` output into `endHook`.
- Issues: `Reversed`, `WrongOrder`, `WrongShape`, `Joined`, `Broken`, `Missing`, `Extra`, plus `MissingHook` / `ExtraHook` (stroke-end hooks,
  `EndHook.kt`; checked only when the whole drawing has no other issues, and only on single-stroke links; extra-hook thresholds are deliberately high to avoid false alarms).
- `WrongShape` carries `faults` (`ShapeDiagnosis.kt`): the drawn stroke, as fitted to the reference box, is compared with its reference for
  position (6+ units), length (ratio < 0.75 or > 1.35), angle (15°+, worded per stroke orientation) and curvature. Position along the stroke's own axis is
  suppressed when the length is off (a shorter stroke shifts its centre). The message then reads e.g. "Stroke 5 is drawn too low"; with no fault it falls back to the generic text.
  Unmatched equal-count leftovers still get generic shape diagnostics; do not infer recognition from an unmatched pair.
- Accepted alternative orders come from `orderVariants` in the strokes file. The app already applies them; the authored data is what is missing (issue #2).
- The displayed "correct strokes" are jittered for display only; grading always uses the unmodified reference and the raw points.
- Short strokes (dots, ticks) get a looser shape limit; hands vary most there.
- **Kana are matched by component (#174).** `KanaReference.compose` lays out a card and names which strokes form each glyph
  (main, small yoon) and each voicing mark. `StrokeMatcher.matchComponents` fits the whole drawing once only to assign drawn
  strokes to glyphs, then matches each glyph in its solo frame with the ordinary tolerances, so a small や/ゆ/よ is not held to
  a 37-unit box's absolute error. It tries which short or last drawn strokes are marks and keeps the choice with the fewest
  weighted faults (Missing/Extra/Joined/Broken count 2, others `max(1, faults)`, plus 1 when marks are drawn without any glyph
  strokes, because their placement cannot then be judged); order between marks, glyph and glyphs is
  checked afterwards so it never biases the assignment. The small kana's size and place relative to the main glyph are judged
  on the raw drawing (`Placement` issues with a `component`).
- **Voicing marks (`MarkJudge`)** are judged as a group against the reference marks in a uniform-scale glyph frame (a narrow
  base must not move its marks). Position tolerance is directional, as fractions of the glyph size: outward from the glyph
  centre 0.45, inward 0.3, across 0.3, plus 0.35 of extra gap. Marks sit on the glyph's outside edge, usually top-right; ぐ and で
  differ and follow automatically because the reference marks set the direction. Pushed outward a mark still reads as voicing;
  pushed inward it collides with the base, so that side stays strict. Dakuten direction is judged loosely (about 70 degrees; dots are not judged),
  handakuten must close into a loop (`NotClosed`), and marks more than 2.6 times the reference length are `TooBig`. Marks
  drawn without any glyph strokes get no placement verdict (size or spacing would be measured against a meaningless fit); a
  single mark's placement is reported against the reference mark it was matched to.
- **Actionable feedback.** Long strokes name the part a fault is about (start, middle, end, first/second half), so む's
  stroke 2 can say "the end of stroke 2: too far right" instead of a whole-stroke verdict. On Mistakes, the reference panel is
  shown without display jitter and an aligned overlay draws the learner's regularised strokes, mapped through the matcher's fit
  (`MatchResult.fit`; for a composed kana, the main glyph's own base frame, so a misplaced mark or small kana is not
  absorbed by squeezing the glyph), over the light-grey reference with flagged strokes in red. Eye comparison between a raw drawing and a
  jittered reference could not show which way to correct. Tolerances were tuned on replayed private drawings plus a committed
  synthetic set generated without looking at the learner's data (`core/src/test/resources/kana-synthetic`); known gaps are
  listed in `KanaComponentMatchTest`. Rule: `KNOWN_GAPS` is exactly the set of synthetic verdict disagreements (an
  acceptable drawing flagged, or a mistake passed clean), and `MISNAMED` exactly the flagged mistakes without their
  `EXPECTED` issue (wrong attribution). Matcher or tolerance changes must not add entries to either; newly generated
  synthetic cases or expectations may add entries only with their adjudication recorded on the issue.
- **Synthetic Kanji coverage (#176):** `core/src/test/resources/kanji-synthetic` vendors attributed, pinned public KanjiVG
  references and a deterministic generator for 22 component-variation, dot, transform, order, structural and lookalike
  cases. `KanjiSyntheticMatchTest` requires every verdict and named issue with no exception lists and no sibling corpus.
  Separate assignment tests compare small sparse matrices against exhaustive search, including a greedy three-cycle trap.
  Public synthetic drawings are not learner fixtures or proof of ML Kit accuracy.
- **Private paired replay:** the drawing review skill compares code revisions using the same adapter, runtime,
  selected inputs, gate mode and effective references. The queue shows both directions of verdict change, typed
  attribution and selected baseline-error controls; paired overlays aid human adjudication, not a ground-truth
  decision. Keep the manifest, per-record queue and sheets outside Git. The optional all-strokes gate remains an
  experiment and cannot establish historical accepted-card membership or live recognizer parity.
- **Broad synthetic Kanji sweep (#180):** the opt-in `KanjiGradingSweepTest` grades every plain reference of a content
  checkout plus deterministic missing/extra/swapped/reversed/joined variants and every same-count lookalike with the
  production grading calls, through a test adapter mirroring `DrawViewModel.check`, under simulated recogniser
  answers (unavailable, empty, lookalike on top, target on top). An erroneous Clean counts only the first three modes;
  target-on-top Clean is #176's design. At content `stop-cran/learning-japanese@2529b6d6` (2117 kanji,
  424,262 variants) no erroneous variant was Clean on `7bbbc02` or on its parent `ca4a207` (adapter without gate
  candidates). The gate caught all 50 matcher-clean lookalikes (48 on the parent). Without a recogniser, the matcher-only
  fallback passes 58% of lookalike drawings as Mistakes (66% on the parent). Exact references of 幼 and 琉 are not
  graded Clean (`MissingHook`) on both commits (#183). The sweep cannot see hand-noise escapes, which remain
  `KanjiSyntheticMatchTest`'s job; procedure and limitations are in
  [the kanji-synthetic README](../core/src/test/resources/kanji-synthetic/README.md#broad-sweep).

### Voice input (opt-in, on-device only)

- Voice only **picks among the displayed English options** in the JP-to-EN modes (kanji meaning quiz, word JP-to-EN). It never produces Japanese or kanji: homophones, alternative readings and kun-only ambiguity make that unreliable, and it would not help memorise the characters. EN-to-JP and drawing have no voice input.
- Detection: `VoiceSupport` needs API 31+ `isOnDeviceRecognitionAvailable`, and on API 33+ an installed English on-device pack (`checkRecognitionSupport`). If unsupported the button is hidden and Settings > Advanced explains why. **There is no fallback to the default (possibly networked) recognizer**, so the "no uploads" principle holds; keep it that way unless DESIGN section 1 and PRIVACY are revised first.
- `OptionMatcher` (pure, unit-tested) compares recogniser hypotheses only with the shown options; unclear or ambiguous means no result and the learner taps. A voice pick goes through the normal answer state and nothing is recorded until "Next", so a misheard pick can be taken back ("That's not what I said").
- Word voice picks use the same exclusion-filtered choices as taps. Retrying restores those choices rather than rebuilding a larger pool.
- Audio and recognised text are never stored or logged.

## 7. UI and platform constraints

- Everything goes through `ui/Page` (edge-to-edge insets, scrolling). Back is a string-route stack in `MainActivity`.
- **Grammar browser (#62, building on #61):** one Browse section follows the ordinary study/scope/focus controls.
  Chapters, topics and article sets are alternate discovery kinds, not a containment hierarchy. All have lists; chapters and
  groups also have roadmaps. Article sets never acquire invented prerequisite arrows; their details show their actual groups'
  internal roadmap, including compatibility groups. Chapter details contain only authored chapter members; related-set links
  disclose the intersection versus the full set. Root kind/view preferences are source/selected-branch specific.
  The shared search and exact-level browse scope affect discovery, never full-target practice membership or new-item scope.
  Lists omit nonmatches; diagrams retain and label structural context. Missing chapter metadata explicitly falls back to the
  topic list while valid group/set discovery and practice remain available. Unmapped/compatibility filters and find-next are
  secondary browser controls, not duplicate full catalogs. Every item/foundation link reaches the common details/preview page.
  Group details keep identity/status and practice prominent; detailed progress, recent evidence and the ordinary-focus action
  share an expandable secondary section. Collection progress still summarizes its actual member groups.
  Prerequisite depth determines horizontal
  layers; stable IDs and predecessor lanes break ties. Labels, browse filters, scores and due counts never determine topology.
  Chapter arrows retain only direct cross-chapter group pairs; the accessible details list names both ends. External and
  deliberately unmapped foundations remain navigable authored groups, not a fabricated chapter or compatibility group.
  Missing/invalid/pending catalogs leave group/list access available and explain the unavailable assignment.
  A finite, clipped viewport composes only intersecting cards and draws decorative arrows; it never measures a huge world-sized
  Compose layout. Horizontal/vertical panning is separate from the surrounding page scroll, and the viewport shrinks in landscape.
  An accessible lazy list has untruncated labels. Search applies to the selected kind and current chapter/set context.
  Controls start collapsed to leave room for the map; zero-match foundations stay visible, and unknown old-cache level counts say
  that a sync is needed rather than claiming zero matches.
  Counts have exercise/group denominators. Introductions, due exercises, non-expiring earned readiness and recent familiarity are
  separate; recommendation priority is never a knowledge score. Shared availability preserves started reviews and valid targeted
  subsets even when a whole-group ordinary focus cannot cover every facet. Partial chapters remain actionable. Group details
  separately explain scope, prerequisite, coherence, metadata, exhaustion and ordinary daily-allowance restrictions.
  Source/selected-branch-bound routes preserve chapter/group/set identity and route-local selection/search/list/pan/page state through
  article/practice navigation and process recreation. Each reopen re-resolves current metadata, including re-chaptered groups;
  removed targets and changed sources are explicit states. Finding a topic and targeted practice do not change ordinary focus.
  Selection has a distinct border and accessibility state across diagram/list views, without changing readiness colors.
  Loading placeholders retain the same page scroll state without measuring it against their short temporary body.
  A separate holder above the Ready/loading switch saves disappearing browser/evidence state. Practice consent remains outside
  those saved subtrees: stale Start revalidation clears it without discarding query, representation, selection or viewport.
  The browser root is `grammar-home`; targeted `grammarquiz:<UUID>:target:...` routes own details and activated sessions.
  Legacy `grammar-topics` and roadmap overview routes adapt to the existing root; roadmap detail routes adapt to common
  source-bound targets. Adjacent legacy duplicate roots/details collapse without dropping an article above interrupted practice.
  System Back follows the actual path; active targeted-quiz Back first returns to that target's fresh detail preview.
  Only the separate "Make this my next focus" action writes focus, and it requires the existing opt-in and current eligibility.
  Development budgets: warm pure layout p95 below 100 ms for a 1,000-node/960-edge branched DAG; at most 12 composed cards in the
  default phone viewport; warm navigation/first render below 2 s and post-idle interaction below 1 s. API 35 Pixel 9 (1080x2424,
  420 dpi) debug emulator and JVM/Robolectric measurements are recorded separately; neither is a physical-device frame-rate claim.
- **Keyboard resizing:** `MainActivity` explicitly requests `adjustResize`; text-entry pages use `Page(ime = true)` so the keyboard
  reduces the scroll viewport while the heading stays visible. Pre-Android 11 needs this mode to deliver edge-to-edge IME insets:
  the default `adjustPan` can move a short, otherwise non-scrollable exercise above the screen without giving it a scroll range.
  Every type-in question requests input focus on entry, including Kana in both scripts/directions, Word spelling, Grammar typing,
  and Counter Type/Write/Read. Feedback removes the field; Next and queued repeats focus their new question without a tap.
  Draft edits do not request focus again, so a manually dismissed keyboard stays dismissed for that question.
  Native regression checks assert focus and a settled docked keyboard before any field click; focus alone is not proof of IME visibility.
- Theme follows the system (light/dark); drawing canvases stay paper-white on purpose.
- Kanji, Words, Counters, Grammar and Listening share four rotating home-art sets. Matching default/night drawable names provide
  transparent dark-ink/pale-ink variants; all use the same ArtCard scrims, chevron halo and decorative image semantics.
- **Large screens:** `Page` caps content at 720dp (centred). Cards/Words browsing goes two-pane (list 40%, article 60%, `maxWidth` 1400dp) when `isExpandedWidth()` (>= 840dp); selecting a card shows the article in place, links inside it push a normal doc route. Articles render in a `LazyColumn` (`LazyMarkdownView`; `DocBody`), so a long article composes only visible blocks. A `weight` modifier must go on the `SelectionContainer` wrapper, not its child (parent data is lost otherwise). Checked on the Pixel Tablet AVD only.
- **Markdown lists:** The marker and body form one reading stop. An accessibility click opens the link when the item
  has one distinct destination. With multiple destinations, each distinct destination has its own localized TalkBack
  action; there is no default destination. Ordinary touch keeps the inline link hit targets; the item is not a row-wide
  touch target.
- **Article tables (#85):** columns have equal readable widths, with an eight-em minimum following the current
  text scale rather than UTF-16 text-length weights. Wider tables scroll horizontally with an explicit hint;
  rows retain aligned headers/cells, styled links and normal vertical article navigation. Unusually many columns
  are shown in navigable groups of at most eight, additionally bounded by a physical-pixel width budget so
  untrusted content cannot create an oversized Compose row. No text is reduced in size or discarded to fit.
- **Grammar reference context and article contents (#91):** session preparation captures each exercise's article path and authored
  topic label (introduction group, then relationship, then set title). Feedback names that topic; the source-bound document route
  carries it as an optional URI-encoded third field and displays it inside the destination. Browser Read actions retain their
  originating group/set label too. Nested references retain the source but do not mislabel a different document with the old topic.
  Lazy articles offer a bounded, lazy contents dialog from parsed top-level headings, with ordinal labels for duplicates.
  Selection scrolls to the actual block index plus context/gallery/contents items. Only an explicit selection moves the reader;
  saved list position survives nested Back, and changed headings simply produce updated contents. No guessed anchors or Markdown
  fragment-resolution changes; legacy two-field source routes and ordinary reference browsing remain supported.
- **Strings:** app-owned UI, accessibility labels, notifications, speech status, and feedback use `res/values/strings.xml`
  and `res/values-ru/strings.xml`; formatted resources use positional placeholders and plural resources rather than embedded
  English labels. Android resource processing trims trailing whitespace, so pass separators/punctuation as formatted
  arguments instead of relying on a trailing space. Content authored by a repository remains in that source language and is
  displayed only when its base language matches the UI, except for already-running source-pinned sessions.
- **Rare glyphs:** old components in articles (e.g. 𠯑 in 話) are CJK Ext. A/B/radical characters that phone system fonts often lack. `RareHan` draws
  characters in those ranges from a bundled subset of HanaMin (`res/font/rare_han_a/b.otf`, a few KB, generated by `tools/make_rare_font.py`, notice in
  `third_party/fonts`). `RareHanTest` fails when the content uses a rare character the subset does not cover; regenerate and update its list.
  Run it against the sibling corpus before publishing new components: N2 introduced the silk radical U+2EAF even though archive budgets passed.
  The subset includes that glyph; the prior glyph outlines/metrics and plane-B asset are preserved. Licence provenance is in `third_party/fonts`.
- **Home structure: a short main screen with study-section entries**, including Kanji/Words pages (`HomeRoute`: routes `home`, `kanji-home`, `words-home`)
  and the Grammar pilot. The main screen shows status, the N4 offer and study entries with summaries; each section exposes its modes. **One button per mode**, never a disabled
  "Start" next to an enabled "Extra practice": `ModeState` (`core/home`) is `Loading | Start(due,new) | PracticeMore | Locked(reason) | Unavailable(reason)`,
  computed from the same eligibility predicates the session view models enforce (a quiz needs two cards, drawing one stroke card, ...) so a
  tappable button never leads to an empty session. The reason for a disabled button is visible text and part of the row's accessibility state.
  Kanji/word counts come from one `HomeStateProducer`, shared by the main screen and both pages, built from strict noise-free queues; a one-minute
  tick makes newly due cards and the day rollover show up. Rows stay in `Loading` until content, review states and introduced-today counts are all known.
  Card browsing lives on each page, since the sets differ: the Kanji page shows the study-stack card count and "Browse all kanji" (route `cards`, `CardSearch`), the
  Words page shows the study-deck word count and "Browse all words" (route `word-cards`, `WordSearch`: written form, kana in either script, romaji ranked below kana,
  English title words). The "All kanji" and "All words" headings describe the selected source's complete reference collections, with filtered-of-total counts
  during search; browsing does not change or inherit the study selection. Both browsers open the card's article; the main screen only notes the source when it is not the default repo.
  After process death ephemeral session routes are dropped from the restored back stack and the user lands on the page they started from.
  Durable listening encounter routes are retained and restore their captured package and playback/answer state.
- **Starting guide (#88):** Home offers optional short guidance to existing Kana, Words and Grammar pages, without
  replacing or gating any section. It recommends choosing N5 explicitly rather than changing saved N4/All selections.
  When admitted content declares `app_entry: writing-system`, the guide also offers one short "Reading and writing Japanese"
  entry button to that article; absent/old/mismatched content hides this entry instead of showing a dead-end control.
  The guide distinguishes practice from an unscored demo and finishing feedback from merely opening a question or
  article. Hide/reopen is an app-wide SharedPreferences choice, surviving process and source changes; Home retains
  a Starting guide control for revisiting it. Collapsed guide and daily-count help controls share a wrapping row;
  long translations and larger text wrap naturally instead of shrinking into fixed columns. Expanded guide and
  daily-count help stay below the row at full available width, with independent visibility. Settings keeps its
  standalone daily-count help. No wizard, new curriculum, extra study mode or progress reset.
- **Kana progression:** Hiragana and katakana have independent review state. Yōon cards unlock per script and per mode only when both plain component kana are in Review with at least seven days of FSRS stability; voiced and semi-voiced kana (が, ぱ…) unlock the same way once their unvoiced base (か, は) is in Review with at least three days (`VOICED_UNLOCK_STABILITY_DAYS`; a first Good already gives about 3.2 days, so this is deliberately light, tune it from real use). A card already started in that mode stays available. Locked cards are excluded from that mode's study queues, quiz distractors and new-card counts, and the Kana page reports one total of locked kana per mode. In Kana drawing, a card with no prior Draw review is first shown with the faint numbered reference; this is a practice-only trace, then the card returns later to be drawn from memory without recording the trace attempt.
- **Kana exposure before testing (#193):** before a glyph's first question in either regular or extra practice, show its
  script-specific form, catalog romaji and accepted typing alternatives, plus the bundled numbered strokes when available.
  “Got it — quiz me” asks that held question. One prior review state in **any mode of that script** suffices to skip
  introduction. A new Kana route waits for the previous route's queued grades before reading that history; switching modes
  cannot reintroduce a glyph whose answer is still being saved. An in-session guard covers Again and the ungraded Draw trace. Leaving without an answer ends the session
  with zero answers, consumes no allowance, and does not make the glyph familiar in a later session. Draw still teaches
  the first trace in its own mode even when the learner already knows the glyph. No grading or scheduling rule changes.
- **Optional Kana notes:** an ordinary article may declare one unindented `kana: [...]` string list (1–80 entries).
  Retain exact built-in glyphs across both scripts, ignoring unknowns and repeated items; an invalid declaration warns
  without rejecting the article. Competing slugs warn and the lexically first wins. Room replaces the source's mapping,
  article bodies, imported branch, content revision and article parser epoch in the same transaction. An old epoch forces
  a same-head reimport; do not infer a pinned revision from a branch-only download. The study session pins its optional
  note source/branch/revision, independent of the built-in Kana progress source. Render offline only while the pin matches
  the admitted selected content and composed language. Without a note there is no section. Study shows the ordinary
  Markdown body; wrong answers offer it collapsed. Links are relative to the article and use normal document admission.
  Back from a linked document restores the expanded note and the study page's reading position. The page waits for
  the first note lookup before measuring scroll, including a result with no note. A separate system Back while
  already scrolled on the study page returns to its top before leaving.
- **Writing-system entry article (#194):** content may declare one app entry with article front matter
  `app_entry: writing-system`. The parser keeps this mapping separate from `kana:` notes; unknown values are ignored,
  malformed declarations warn and drop only the mapping, and competing slugs resolve by lexical order with warnings.
  Only `[a-z0-9-]+` article names may claim it, because the entry becomes a document route.
  The imported mapping is source-scoped in Room and guarded by selected branch/language admission and parser epoch.
  Article epoch 2 reimports an unchanged head once to retain it. Each article feature checks the oldest epoch whose rows are
  still valid (Kana notes 1, entry 2), so an offline epoch-1 cache keeps valid notes and hides only the entry until reimport.
  Unlike a captured note, the entry is not revision-pinned: a branch-only snapshot keeps the article it imported. If that
  one reimport has to use the branch archive because the commit lookup failed, the revision pin is cleared (the archive does
  not prove which commit it came from), so notes stay hidden until a later sync resolves the head (the existing #193 rule;
  the entry remains available).
  Kana page and Starting guide show the entry only when that admitted mapping resolves to an imported article; tapping
  opens the existing document route and records no study/scheduling state. Both pages keep scrolling disabled until the
  first lookup emits, so a late button cannot clamp restored scroll.
- **Kana session prompts (#150):** romaji-to-kana choice/typing instructions (including session titles) and
  drawing/tracing prompts and canvas descriptions name the captured hiragana/katakana script.
  Localized sentence templates share a script subject with the appropriate English article/Russian case.
  Mode-picker labels remain generic because script selection is already visible there; grading and progression are unchanged.
- **Kana romaji (#195):** typing romaji for を/ヲ accepts both `wo` and `o`, just as ぢ/ヂ and づ/ヅ accept `ji` and `zu`
  alongside `di` and `du`. Study shows these catalog alternatives. Reverse prompts and choice labels use only the primary
  spelling: `wo` identifies を/ヲ and `o` identifies お/オ, so a choice question never has two correct options.
- **Kana entry help (#86):** the initial page gives one short first action, followed by script selection and optional
  inline progression help. The disclosure follows the Word/daily-count pattern and preserves selection and expansion
  across saved page restoration. Details retain Review-phase/stability thresholds, per-script/per-mode progress,
  already-started availability, the shared Kana allowance and typing exceptions. Stability is an estimated memory
  interval, not elapsed calendar waiting. This changes presentation only, not gates, schedules or accepted answers.
- **Kana daily intake (#82):** the built-in Kana source counts each first recorded `(script, kana, mode)` exercise once
  against its shared daily allowance across both scripts and all modes. Forward familiarity does not make a first reverse,
  typing or drawing exercise free. Repeat reviews and unrecorded traces do not spend new slots. Home and ordinary sessions
  consume the same allowance; exhausting it stops new-mode batches from refilling. Due reviews stay available, and explicit
  Practice more may exceed the allowance. Accounting reads existing history, so today's earlier first-time exercises count
  immediately without rewriting progress or schedules. Other sources retain their existing cross-mode item/reading rules.
- Home loads asynchronously through a selection-bound producer shared by Home, Kanji and Words. Its latest
  projection survives short navigation gaps (30 seconds), then is discarded; no per-repository cache accumulates. `RoomHomeRepository` observes relevant content/review/reservation
  invalidations and reads a transactional snapshot of inventory, mode states, allowances, unlocks, focus and week progress.
  Counts stay in Loading until that snapshot is complete; an empty loaded snapshot is not a failure. Pure projection runs off composition.
  Source/branch, kanji stack, word stack and captured preferences bind each calculation; cancellation rejects obsolete results and errors.
  Each tick passes one Clock instant and zone through the queries and projection, including local-day rollover and N4 dismissal expiry.
  Focus cutoff initialization remains an explicit repository-owned preference write, not a supposedly pure projection.
  Programming/database failures remain observable; only the existing named sync failures/interruption are presented as operational states.
- Home reads only slim rows (`kanjiLite`/`wordsLite`: no article body, `strokesJson` reduced to `''` or NULL). Screens that need bodies
  or strokes load a single card (`kanjiCard`, `word`). Slim word rows retain `jlpt` and `quizExclusions`; omitting metadata from a projection must
  not turn explicit levels into the legacy fallback or drop curated exclusions. Never observe whole content rows in a list that recomposes on every state change.
- Source-tagged readiness and cached language use one small Room projection, shared across adjacent routes.
  A foreign captured source still has its own lookup. Overview invalidations do not materialize content rows,
  the Home Reading summary uses a count, and non-drawing Kanji quizzes omit stroke JSON but keep pinned articles.
  No storage schema change is needed. Session queues still compute from current state, never cached Home counts.
- **Initial content presentation (#93):** Home waits for a source-bound cache observation before choosing loading,
  unavailable or normal section summaries. Accepted metadata or actual saved content makes the source usable;
  missing metadata alone is not an empty cache. Existing sync operations publish their source-and-branch-bound
  running/result/interruption state, so navigation does not leave a stale download label. First-load failures
  offer Retry; built-in Kana stays available. Refreshing or failing to refresh a usable cache does not hide it,
  and empty optional sections retain their normal empty labels. Import formats and retry policy are unchanged.
  Repository section entries use the same readiness observation: a completed empty database observation is not
  evidence that the first download finished. Kanji, Words, Counters and Grammar keep their saved page subtree
  outside the unavailable/loading placeholder; each real page also disables scrolling during its own projection
  load to avoid clamping restored offsets. Listening displays the notice inline and suppresses premature empty
  catalog labels/new starts, while retaining captured current/foreign-source encounter recovery independently
  of the selected repository's cache. An observed empty cache with no sync activity is idle, not downloading:
  show a neutral not-downloaded notice and Retry, including when Listening is restored after process death.
  Home also defers scrolling until its cache observation and data projection are known, so a shorter transient
  notice does not clamp its saved landing position when returning from a section.
- **Settings order: basic to advanced, grouped with dividers.** Groups: Studying (new items per day and weekly rhythm, fonts, reminder), Drawing (brush), then Advanced
  (content repository, handwriting data), then About. Put new settings in the group they belong to by how often a typical learner needs them;
  anything that can break or reset the user's content or privacy posture goes under Advanced. Settings that are a single value apply
  immediately (no Save button); only the repository URL/branch need an explicit "Save & sync" because they trigger a download.
- Release: signed with an upload key (git-ignored `keystore.properties`), R8 and resource shrinking on, Play App Signing recommended.

## 8. Invariants (don't break these; tests cover most)

1. Review state is keyed by (sourceId, stack, item, mode, reading), where item is a stable card/exercise ID, never a title or position; the kanji readings modes add the reading match key (`ReadingId`).
   Review-state reads are scoped by source, stack and mode; the new-item allowance is shared across stacks and modes of a source (reminder-history queries are global).
2. A failed sync (fatal error) leaves the previous content intact; the swap is atomic.
3. A hash mismatch or malformed manifest file skips that file only; an unsafe zip entry or limit violation aborts the whole sync.
4. Each quiz grades one designated target. Meaning-quiz word options enforce exact title/form deduplication and curated exclusions; these
   checks do not guarantee semantic uniqueness for uncurated meanings. Reading options have distinct reading keys.
5. JLPT kanji levels share state; other stacks, modes, word directions and reading kinds remain independent. Grammar choose/type are two presentations of one mode and deliberately share exercise state.
6. Grading uses raw/regularised drawn points and the unmodified reference; display jitter and brush smoothing never leak into grading.
7. No network use beyond: GitHub (`api.github.com` head lookup, `codeload.github.com` download), the one-off ML Kit model download, and links the
   user taps (any `https://` link opens the browser; repo links must be exactly `kanji|words|articles/<file>.md`).
8. Room schema changes need a migration; there is no destructive fallback and `exportSchema` is on (schemas in `app/schemas`), so a missing migration crashes.
9. Source files have mixed LF/CRLF: check before multi-line text replacements.

`docs/DB-VERSIONS.md` reserves Room versions across branches and records known identity collisions. Android unit tests
compare each checked-out export's version and identity with the registry; this guard does not replace migration validation.

An experimental Reading build used Room 22 before that feature was merged. Released Room 25 preserves its four Reading tables and
sync metadata without exposing Reading. Main publishes Room 26 in source and its schema export (see the registry),
upgrading the retained 22/25 reader to capture-keyed snapshots and normalized words. Source sync now refreshes the Reading
cache and metadata but never its captured readers, vocabulary, media, quizzes or progress. Version 21 follows the existing
21-to-25 creation path; both recorded v22 identities follow main's identity-dispatched 22-to-25 path before the final upgrade.
Reading 23 variant a additionally gains revision metadata and quiz tables; variant b already has them. Both then use the
bounded legacy vocabulary migration. Reading 24 already has the target layout and retains its data unchanged.
A second v22 identity, `c15c3d949cdafd3afc602dec4a00e947`, was observed in the phone's
schema-only report and traced to a queued-learning build on top of `10d98d0`; its schema is preserved in `66ab6c73`,
which does not prove installation of a binary from that commit. Its exported schema is v21 plus a
`learning_queue` table and index. For this identity the migration adds the missing Reading schema without
touching the queue; Room validates its managed tables transactionally and rejects incompatible schemas. The queue is retained
as an unmanaged table, not exposed or modified by this build. Before Room opens an existing database, a read-only check admits
only the exact recorded identities for versions 22 through 25; migration checks the identity again inside the transaction.
Room updates the identity and `user_version` only after the whole chain, so a chained 25-to-26 step validates the original
22 identity rather than expecting an intermediate 25 identity to have been written. The exported 23 variant-a fixture is
retained separately from variant b; no arbitrary schema is admitted based on version alone. An unsupported
identity produces a local crash report containing only version, identity and table/column metadata, never table rows. Both the read-only inspector and
Room's open helper use non-deleting corruption callbacks; Android's default corruption handlers otherwise delete database files
even when the initial inspection requested read-only access.

The Kotlin/JVM `:core` module enforces the platform-independent boundary; `:app` owns Android, Room/KSP and UI.
Existing Kotlin package names are unchanged. Shared test builders and media use JVM test fixtures rather than a core-to-app dependency.
`-PcoreOnly :core:check` excludes Android project configuration and checks without an SDK; normal CI also runs the app suite.
Live module/build inventories are owned by `settings.gradle.kts` and `.github/workflows/ci.yml`.

`Settings` owns learner choices; `SyncPreferences` owns legacy parser epochs, SHA/ETag/fallback hints and automatic-check timestamps.
The backing SharedPreferences file/keys, export snapshot and Android backup are unchanged. Grammar preferences expose a read-only
projection of choices plus parser readiness, updated by the sync owner; that projection is not another persisted authority.
Network hints take a typed `RepoSource` (source plus branch); parser epochs and progress remain source-keyed. Automatic check attempts are keyed by repository and branch. Accepted content is still committed with `sync_meta` in Room. Listening task acceptance keeps its own
accepted/attempted metadata and can retain an older catalog when other content advances. No cross-store migration or universal
accepted-revision claim is introduced.

`SyncCoordinator` owns manual Settings, launch and Home first-cache/retry work for the application lifetime. Admission captures the
validated source/branch immediately. Home Retry uses ordinary sync and Settings Sync now uses forced sync. Neither manual path
reads, consumes or resets the persisted automatic-attempt timestamp. Ordinary Retry still applies the separate offline archive
fallback limit and bad-content/shrink safeguards. Launch, first-cache entry and periodic WorkManager checks share one automatic
attempt interval under the engine mutex, even when the check fails. The interval is configurable in Advanced
(3, 6, 12 or 24 hours; default 6). A first attempt is not delayed; changing the setting updates the periodic request, which is still
subject to Android scheduling and network constraints. Being inside the interval is not proof the repository is up to date.
Only adjacent identical requests coalesce: a forced request follows an ordinary no-op, and a request cannot join older work across
an intervening branch replacement. The engine mutex serializes all imports, including periodic WorkManager calls, because the active
content snapshot is source-keyed rather than branch-keyed. Periodic work still chooses the current source at execution and retains
WorkManager's own cancellation/durability; it is not replaced by the in-process queue.

Settings and Home observe the same source/branch-specific detailed outcomes, with queued work included in Running. Leaving a screen,
cancelling a waiter or recreating an Activity does not cancel admitted work. Manual work is not process-durable: a new process starts
without invented activity, and a saved Settings syncing marker becomes interrupted only when no live operation supplies its state.
Saved diagnostics are source-guarded, and local URL validation remains visible independently of earlier sync outcomes.
Failure status retains retryability across recreation, with different guidance but manual sync available for either classification.
Non-retryable also includes fallback throttling; it does not mean permanently invalid content or disable manual retry.
The engine's tracked failure boundary includes launch preflight and completion bookkeeping, not only the import body.
Cancellation remains interruption and propagates; other request exceptions settle a failure and leave the admission queue usable.
Unexpected exceptions are logged. Coordinator-only outcomes cannot replace newer engine activity: source-local in-memory activity
revisions distinguish attempts even when StateFlow conflates a periodic Running/Finished cycle back to an equal terminal result.
These revisions are observation identity only, not persisted source/parser revisions or new retry scheduling.

`HomeRoute` supplies state/actions to the main, Kanji and Words presentation, including the starting guide and preference callbacks.
Other section overview producers remain explicit at that route boundary. Home's model still carries the existing slim entity-shaped
rows; this is not an all-feature Room-model migration. Settings has an injected sync owner but retains its other direct settings/data
APIs. The broad navigation and presentation rollouts (#115/#116) remain open; storage migration and package reshuffling are deferred.

Testing seams: network goes through `ContentHttp` (tests use a fake), feature stores/Home/sync admission have isolated fakes, remaining view models use in-memory Room, and Compose
UI tests (`ComposeUiTest`) run on Robolectric for the stateless pieces (answer feedback, article toggle, page chrome). Static analysis is Detekt
with a baseline (`config/detekt`); new code must add no findings, and the baseline should only shrink.

Real-corpus JVM fixtures load the complete publishable working tree through Git's `export-ignore` selection, including non-ignored
local additions, rather than eagerly retaining contributor documentation. Both direct parsing and mixed-archive compatibility use
the same test-only loader; it fails on Git errors or excluded manifest dependencies before reading the corpus. Every existing parser
assertion and archive budget remains in force. Contributor source/review evidence stays in Git and local checkouts (#130).

### Local progress evidence

Room v8 adds Grammar sets and response details without resetting existing progress; its migration clears only sync metadata to reimport
content. Export v2 includes the canonical log plus `grammar_responses.json`, joined one-to-one by `reviewLogId`; details do not create
additional review events. The stored target construction/relationship describe the exercise, not the wrong option. Typed responses are
stored automatically for recorded reviews, unlike the opt-in drawing log. User-controlled export and Android backup can copy this private
data off the device; see `PRIVACY.md` and `CONTENT-SCHEMA.md`.
Room v9 adds only the focus cursor and nullable accepted-snapshot Grammar diagnostic. The cursor is updated atomically with a first
guided introduction, omitted from progress exports, and included in normal Android database backup.
The local focus readout contains aggregate evidence and decision reasons, never raw typed responses; no new telemetry is added.

Room v11 adds `study_sessions` and nullable `review_log.sessionId`; export v3 adds the sixth member `study_sessions.json`.
Ephemeral study ViewModels use `StudyViewModel` for start/end tracking and ordered review persistence, without changing `QuizSession` or FSRS.
`StudyViewModel` receives a narrow `StudySessionStore`, not the database/application. Counter sessions receive only
`CounterRepository` and that session store; the repository owns preference access, index/state/allowance queries and the atomic
review sink. Room entities/encodings do not cross those interfaces. Counter Home/reminders and other feature data access remain
intentionally direct pending their own slices; shared session-store injection does not claim those features are fully isolated.
Quiz and all Word directions share the pure `ReviewRecording` confirmation boundary. It reads one injected Clock instant,
uses the previous repetition count for deterministic fuzz, updates the in-memory state immediately, and returns an immutable
review event with captured source/owner/item/mode/session identity. The ordered session writer sends that event to the atomic
Room state/log sink. Choice caps and uncapped typing remain caller policy; queues, weak/practice-only decisions and confusion
nudges stay mode-owned. Counter shares only the event/sink contract, not this scheduling helper; Grammar/Listening remain separate.
Document screens/bodies, scene galleries and image presentation accept state/actions only. `DocRoute`/`DocBodyRoute` are the
explicit loading boundary, supplied a `DocumentRepository` and resolved source/path by their host. A single transactional
document projection owns title/body/ordered scenes; image loading remains hash-checked and invalidated by scene/revision.
Current-source and source-captured hosts remain distinct. Load state is keyed by source/path so obsolete results cannot replace
a later selection; saved scene identity uses stable source/path, never repository-object identity. Captured Grammar topics,
relative links and independent nested-document browsing state retain their existing contracts. Other screen APIs are not yet
claimed as migrated.
The first typed navigation slice uses `AppDestination.Draw`/`Document` and `NavigationEntry`, with one authoritative stack in
`AppNav`. Draw accepts typed session/extra arguments; only the compatibility adapter parses old Draw/document strings.
Entry IDs distinguish duplicate documents and survive saving/restoration independently of position. `RouteOwners` retains
their ViewModel stores across Activity recreation and document coverage; a covered entry is CREATED, the visible entry follows
the host, and actual removal destroys its lifecycle and clears its store/recognizer. Ordered pending session writes still finish.
Legacy Grammar retains its separate logical browsing key and fresh session/consent UUID. The existing process-death policy
still filters ordinary sessions beneath retained documents, restarts targeted previews and retains durable Listening.

Navigation Compose's typed routes and entry-owned stores were evaluated. Adopting `NavHost` now would also require replacing
the unmigrated Grammar saveable-state handoff (logical browser identity across a fresh session) and filtering/restoring mixed
back-stack entries under surviving documents. That is a broader state-ownership migration than this resource-owning first slice,
not a claim that Navigation Compose cannot support the eventual design. This slice therefore retains the existing stack/holder,
adds typed entries and Android lifecycle/store ownership, and leaves #115 open. Home/Settings/About, browsers, Quiz, Word,
Counters, Grammar, readings, Kana and durable Listening remain explicit legacy adapters; no parallel NavController stack exists.
Listening uses its separate durable `ListeningStudy` orchestration and records the same canonical session/review tables.
The route registry closes sessions on actual navigation removal, not composition disposal (article links/rotation).
Completion and early exit store the UI answer totals, including practice-only confirmations; process death leaves an unknown ending.
Historical answers remain unassigned. See `CONTENT-SCHEMA.md` for linkage, mixed readings/padding and timestamp limitations.

Room v12 adds nullable `grammar_responses.choiceSnapshot`. Export v4 includes its structured versioned choose-any policy, actual ordered
options and correct IDs for each newly recorded choice. Legacy/typed rows remain null. This is interpretation context for the same
single canonical answer, not additional reviews; neither old presentations nor per-answer source revisions are reconstructed.
The local analyzer accepts v4 and preserves v3 session validation and existing target-level metrics without exposing option prose.

The stdlib-only `tools/analyze_grammar_progress.py` gives two overlapping post-hoc views of those events (recorded construction and
relationship IDs), with choice/type and first-observed/repeated strata. Retain both for diagnosing where contextual contrasts need attention,
not as separate mastery measures or schedules. A repeated set-local ID may conflate labels; functional answer classes do not measure each
member form. Hard and empty-response counts are available, but there is no separate guessed flag and successful confirmations are absent.
Cached sync SHAs are only export-time snapshot hints, not historical answer revisions. Small author/reviewer samples, repeats, presentation
differences and visible English prevent an efficacy claim. Existing evidence does not justify another question type or broader coverage
within #46; scope those separately if a concrete need emerges. No real export, typed response or private readout belongs in the repository.

### Scheduling telemetry (#165 Phase A)

Room v29 adds the additive `scheduling_events` table so queue and allowance behaviour can be audited from exports, not guessed. Pure
encoding, limits and policy versions live in `core/telemetry`; `data/SchedulingEvents.kt` owns the entity, DAO, writers and pruner.

- **Transactions.** `SchedulingEventWriter.write` must run inside the subject's Room transaction: `session_start`, `queue_decision` and
  `allowance_decision` with the `study_sessions` insert, and `answered_attempt` with the canonical `review_log` insert (whose id the
  sink now returns). There is no catch: an insert failure rolls back the subject write. `NoOpSchedulingEventWriter` exists for
  non-interference tests. The writer refuses to run outside a transaction.
- **Envelope.** `sessionId?`, `decisionId?`, caller-supplied `seq` (per-session enqueue order; null-session rows use 0, which the
  unique `(sessionId, seq)` index permits because SQLite treats nulls as distinct), `atMs`, `localDate`/`zone` from the injected clock,
  `kind`, `reviewLogId?`, `payloadVersion` (1) and `payloadJson`.
- **Policy versions.** `SchedulingPolicy` is the single place for version strings (`queue-v1`, `pacing-v1`); #164 and #163 add
  `counter-xmode-v1` and `alloc-p2-v1` there. Counter `session_start` rows add `cx: counter-xmode-v1` to `pol`, and every started
  Counter build writes its candidate rows (overrides, deferrals, served-last and work-conserving actions) plus one summary. Concept-level shadow rows are Phase B (§3 above).
- **Size contract.** Payloads are at most 384 UTF-8 bytes; strings at most 64 characters (narrower per field); lists capped
  (sections 12, reservations 4, queue-decision candidate rows 50 per build with the rest counted in the summary). When over the
  limit, optional fields are trimmed (keeping at least one element) and then dropped in ascending rank, and `"truncated":true` is
  added; only then are the longest mandatory strings halved. Encoding never throws on size. An exported row stays within 700 bytes.
- **Rate caps.** At most 1,500 rows per local day device-wide, of which at most 400 `queue_decision`/`allowance_decision`. Dropped
  rows are counted in one upserted `overflow` row per day (exact totals by kind; per-session counts may be trimmed).
- **Retention.** After startup, off the main thread, rows older than 180 days and then the oldest beyond 40,000 are deleted in
  batches of 500, followed by `PRAGMA wal_checkpoint(PASSIVE)`. App start never waits for it.
- **Export v10.** `scheduling_events.json` holds the newest 40,000 rows in `(atMs, id)` order, read in pages of 1,000 inside the
  export's snapshot transaction and streamed into the ZIP. The manifest always carries a boolean `eventsTruncated`;
  `truncatedBeforeId` names the first exported row iff it is true. `scheduling_ledger.json` exports the whole ledger
  (outside the row cutoff) from the same snapshot. The analyzer gives the events member 32 MiB (others 16 MiB, total 64 MiB).
- **Wiring.** `Services.schedulingEvents` is `RoomSchedulingEventWriter(db)` in production and is passed to `RoomStudySessionStore`,
  `RoomReviewStore`, `recordKanjiReview`, `recordGrammarAnswer`, Kana, Reading and Listening; helpers live in `data/SchedulingWiring.kt`.
  Queued sessions (Kanji quiz/reading/drawing, Words, Kana, Grammar, Counters) pass a `SessionTelemetry` in `StudyStart`: provenance
  from `sync_meta` (nulls when unknown), route (Targeted, Extra, Guided or Ordinary), the `AllowanceCapture` the queue budget came
  from, and per-item `QueueMeta`. Reading and Listening admissions write their session row and `session_start` through
  `startSingleItemSession` in their existing transactions; Listening assessments write no `answered_attempt`.
- **Origins.** `QueueItem.origin` comes from `QueueBuilder` (due, relearn for Learning-phase due items, new, extra-overdue/fresh/
  upcoming) without changing its RNG draws or order (`QueueOriginTest` pins fixed-seed sequences). `PracticePadding` and Kanji
  reading's borrowed items are `padding` with their owner stack (`borrowed` is reserved); replacements outside
  the plan get position -1 and `new`/`due` from their state. New and extra-fresh items are charged to the allowance. Grammar and Counters keep their `QueueItem`s instead of stripping them to IDs.
- **Answers.** Every answer that advances a session writes `answered_attempt` in the review-log transaction, with the returned
  `reviewLogId`. Recorded non-canonical confirmations go through `StudySessionStore.attempt` with `can:false` and a null log id.
  The ViewModel numbers attempts from `1 + decisions`; the writer raises a seq to `max(seq) + 1` for the session, so a resumed or
  single-item session cannot collide.
- **Counter snapshot.** `CounterRepository.snapshot` reads the index, mode states, choices, allowance and provenance in one Room read
  transaction, so the recorded allowance is the one the queue was built from; the queued items are unchanged.
- **Hooks for #164/#163.** Session-start decisions go in `SessionTelemetry.decisions` (`SessionDecision(decisionId, payload)`) and are
  written as seq 1..n in the `session_start` transaction. A blocked or empty user-tapped Start writes
  `SchedulingEventDraft(null, decisionId, 0, payload)` inside its own `db.withTransaction`.

Compact payload keys (version 1; mandatory unless ranked):

| Kind | Keys |
| --- | --- |
| `session_start` | `src` source, `br` branch, `cv` content version, `rev` revision, `rt` route, `stk` stack, `md` mode, `pol` policy map (`q`, `p`, ..., `a: alloc-p2-v1` when a hold was evaluated); optional rank 1 `rs` reservations `[{k,n}]`, rank 2 `al` allowance `{b, wl, bf, cap, due, it, tot, rem}` plus `hld`/`av` when held-evaluated |
| `answered_attempt` | `it` item, `md` mode, `rd` reading, `g` grade, `can` canonical, `og` origin (`due`/`new`/`relearn`/`padding`/`borrowed`/`extra-overdue`/`extra-fresh`/`extra-upcoming`), `pos` queue position, `own` owner stack, `chg` charged to allowance |
| `queue_decision` candidate | `t:"c"`, `pol`, `rt`, `it`, `md`, `act` action, `nw` new, `du` original due, `urg` urgency, `od` days overdue, `h` horizon hours, `ovr` override, `mld` max late days, `om` other mode, `oa` other answered at |
| `queue_decision` summary | `t:"s"`, `pol`, `rt`, `md`, `n` considered, `w` written, `ov` overflow, `q` queue size; optional rank 1 `ac` action counts |
| `allowance_decision` | `pol`, `pl` pool, `src`, `sec` section, `d0`, `sh` share, `rh` release hour, `tot`, `rem`, `hld` held, `av` available, `rsn` reason (`held`, `none`, `released`, `not-section`), `ovr` override, `fl` floor applied; optional rank 1 `w` sections `[[sec, active, it, ds, ef, prot, held]]` (`ds` null = never introduced, `ef` null = not counted), rank 2 `rs` |
| `overflow` | `n` total, `k` counts by kind; optional rank 1 `s` `[[sessionId, n]]` |

## 9. Known gaps and evolution

- **Matcher tuning** from real drawings (more fixtures; the hook thresholds are initial guesses; 北 stroke 2 was flagged red and not yet
  investigated).
- **`orderVariants` data** (issue #2) and **writing-pattern rules** (issue #1).
- **Word content**: mixed on+kun word type, reading-only word mode (reading to meaning); validate #170's known-kanji word preference
  with real learning evidence. Reverse affinity (new kanji from known words) remains deferred.
- **Stacks**: custom user stacks, per-stack daily limits, word stacks beyond N4 (kanji stacks already cover N1-N5 when tagged).
- **Branch vs source id**: `sourceId` is `owner/repo` without the branch, so switching branches shares progress and may confuse the SHA cache. Investigate
  before encouraging branch switching.
- **Content freshness**: a bad publish that forgets to bump `contentVersion` stays hidden until a forced sync.
- **Scheduling**: fit FSRS weights from the review log after enough history; desired-retention setting.
- **Portability**: progress ZIP export is available; import/restore is not implemented, and iOS is out of scope.
- **Grammar**: #48's [phased contract](GRAMMAR-INTRODUCTIONS.md) implements cumulative JLPT scope, focused introductions and relationship-aware
  new-material selection. The conservative pilot heuristics, incomplete classifications and editorial links are not a validated curriculum.
  #47 adds occasional choose-any two-correct Grammar presentations. Counter applicability and select-all interaction remain out of scope;
  learning effectiveness remains unestablished.
- **Release**: Play listing, data-safety form, check the image model's output terms for the icon (`RELEASE.md`).
