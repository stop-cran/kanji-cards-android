# Content schema

The authoritative content format lives with the content: [docs/content-format.md](https://github.com/stop-cran/learning-japanese/blob/main/docs/content-format.md)
in the default repo `stop-cran/learning-japanese`.

Numbers & counters uses `manifest.files` for both legacy v1 suffix/reverse cards and separate v2
whole-expression files. The [counter contract](https://github.com/stop-cran/learning-japanese/blob/main/docs/counter-n5.md#version-2-transport-and-future-authoring)
defines required fields, bounded authored alternatives, grouping and article targets.
V2 decoding rejects unknown fields; malformed/unsupported files produce diagnostics without invalidating valid siblings.
IDs cannot collide across forward, reverse and expression records. Optional v1 `readingAnswers` refer only
to that card's canonical phrase; omission means its canonical reading alone, not its alternate-counter `kana` list.
Present `level` values must be unquoted integers 1-5; omitted v1 levels retain the legacy default of 5.
V2 requires `level`. N5 / N4 (levels 4–5) / N3 (levels 3–5) / All levels (1–5) is a source-persisted
practice filter, not a separate deck. N3 uses the existing formats and parser epoch without a migration.
Parser epoch 2 is source-scoped and forces an unchanged-content reimport after app upgrade.
The new `CounterExpression` and `CounterReading` schedules use existing storage without resetting old modes.

What the app enforces when importing (`core/content/ContentParser.kt`, `FrontMatter.kt`, `SafeZip.kt`):

- The repo archive (`codeload.github.com/<owner>/<repo>/zip/refs/heads/<branch>`) must contain `manifest.json` with `schemaVersion` 1.
- Only `manifest.json` and files directly in `kanji/`, `words/`, `articles/`, `strokes/`, `counters/`, `grammar/`, `scenes/`, `listening/`, `curriculum/`, `listening-tasks/` are read,
  plus `images/*.webp` and `task-images/*.webp` (at most 150 KiB each), and `audio/*.ogg` and `task-audio/*.ogg` (at most 512 KiB each).
  Zip-slip paths, more than 20,000 entries (including directories and skipped files), wanted text files over 2 MiB or wanted data over 64 MiB are rejected.
  Downloaded bytes are capped at 48 MiB; the separate 100 MiB inflated limit includes skipped entries too.
  Limits are enforced on the actual decompressed stream while wanted files are staged on app-private disk (`ContentStaging.kt`), not on sizes declared in the ZIP.
  Older apps retain their last accepted content if an expanded archive exceeds their former 8,000-entry or 30-MiB download cap.
  Deliver an upgraded APK before publishing an archive beyond an installed client's limits.
- When the resolved head commit C has a published package set (release `content-<C>`, format v1 in the content repository's
  `docs/content-packages.md`), the app imports it instead of the archive. It is trusted only through `manifest.json` read at C
  and accepted only when every package verifies (`PackageIndex.kt`, `IndexedSnapshotStore.kt`); see `docs/DESIGN.md` (#149).
  Those snapshots have their own limits (512 MiB inflated/compressed, 100,000 entries per set; `manifest.json` up to 16 MiB),
  so the archive's 64 MiB/20,000-entry ceilings do not cap them. A commit without `index.json` still uses its archive.
- Images are listed in the manifest's separate `images` map with SHA-256 over the raw bytes (no LF normalisation). A word's `image` and
  `image_scene` keys are read together; an image that is missing, oversize, not WebP, hash-mismatched or shared by two words is reported as a
  problem and only that word's picture is dropped.
- Optional `scenes/<word>.json` catalogs use a separate manifest `scenes` map with LF-normalized hashes, included in `contentVersion`.
  They must not appear under `files`, because older clients discard this directory. A catalog has integer `schemaVersion: 1`,
  a filename-matching `word` and a nonempty `scenes` array. Each entry requires unique word-scoped lowercase kebab-case `id`,
  nonblank English `sense`/`description`, a unique flat WebP `image` path and an explicit JSON boolean `quizEligible`.
  Article-only variants remain imported but are not quiz candidates. Asset ownership stays word-scoped, including legacy references.
- A declared catalog is authoritative. Missing, hash-mismatched or invalid catalogs disable that word's picture eligibility without
  deleting its lexical card. Only absence permits a synthetic eligible legacy scene. Retained legacy fields must match an eligible
  catalog scene and its description exactly; otherwise the catalog is rejected. A failed individual asset drops only its variants.
- The Android sync boundary checks actual WebP decoding, not just its envelope, and rejects sides outside 1-2048 pixels. Display
  decoding is downsampled to at most 512 pixels per side. Picture questions require all of their images to be ready and at least
  two permitted choices; unavailable media never counts as a wrong answer. Article-only scenes do not enter either picture direction.
- Every file listed in the manifest must match its SHA-256 (computed over LF-normalised bytes); mismatching, missing or malformed files are
  skipped and counted as problems instead of failing the sync. Duplicate kanji titles are rejected (titles are quiz answers).
- Front matter is a restricted subset: `key: value` scalars and inline `[a, b]` lists (commas inside quotes are kept; an unterminated quote
  makes the value a scalar). A scalar in a list field (`tags`, `onyomi`, `kunyomi`, `distractors`, word `kanji`/`tags`) rejects the file.
  The closing `---` must be a standalone line; `---\n---` is a valid empty header.
- Optional article `app_entry: writing-system` declares a content-owned app entry point for the writing-system series.
  It must be one top-level, unquoted, unindented kebab-case scalar in `articles/<name>.md`, where `<name>` matches `[a-z0-9-]+`
  (the same rule as Grammar and Counter article references). Unknown values are ignored; malformed or duplicate declarations, or
  a claim from another article name, report a problem and drop only that mapping, never the article body. If several imported
  articles claim `writing-system`, the lexically first slug wins and a problem is reported for the others.
- Optional kanji `quizOnyomi` / `quizKunyomi` select exact raw-string subsets of the matching full reading list.
  Omission retains that full list; `[]` disables questions of that kind. Preserve full readings for articles and wrong-option
  exclusion. Curated order still uses the first three distinct stems per kind and existing reading IDs.
  Each declaration must be a single top-level unquoted key and an inline string list with unique, nonempty kana entries.
  Simple quoted keys, indentation, duplicate declarations, malformed lists and non-subset entries reject the card, never fall back.
  Content tooling additionally requires each selected reading's own Readings table row to link a real word article;
  dictionary attestation, correct kanji-reading allocation, frequency and register remain editorial checks.
  Older APKs ignore these optional fields and continue asking full readings: publish a compatible APK before relying on curation.
- Optional kanji `quiz_exclusions: [冗]` lists exact single-character kanji IDs, not titles or readings.
  Omission and `[]` retain legacy meaning choices. Declare it once as an unquoted top-level key with an inline
  string list. Malformed, duplicate, indented/shadowed, quoted/encoded, tagged or anchored/aliased declarations,
  self references, duplicate IDs, unsafe IDs and Unicode noncharacters reject the owning card.
  References must exist in the full accepted corpus after duplicate-title removal; dangling references cascade
  until every retained reference resolves. A selected deck/filter does not change reference validity.
  Either endpoint excludes the direct pair against the target and among distractors, for curated and fallback
  choices; this is symmetric, not transitive. Sparse pools may yield fewer choices, including the target alone.
  Room schema 20 stores exclusions (default empty) and source-scoped `kanjiMeaningParserEpoch` (default 0).
  Pending reimport to epoch 1 bypasses unchanged HEAD/contentVersion at the next eligible automatic check or on manual sync.
  The automatic attempt interval still applies. The epoch advances only with transactional snapshot acceptance;
  failures retain the previous snapshot and epoch.
  Progress, full readings and NULL-versus-empty curated readings are preserved. Older clients ignore this
  optional field and do **not** enforce the guard: an upgraded compatible client is required before relying
  on exclusions. This bounded owner-testing mechanism is not general-release/device acceptance or a claim
  that all semantic ambiguity is prevented.
- All word front-matter keys, including unknown fields, must be unquoted, unindented ASCII identifiers matching
  `[A-Za-z_][A-Za-z0-9_-]*`; whitespace before `:` is allowed. All raw keys are validated before duplicate-key collapse.
  Quoted/escaped, tagged, anchored/alias and complex keys are rejected with a path-specific import problem. Whole-line
  comments and unrelated quoted value text do not create key declarations.
- A word header closes with a standalone `---` marker, allowing trailing whitespace or a whitespace-separated `#` comment
  (for example, `--- # comment`). Prefixes such as `---notes`, `----` and `---#comment` are rejected, not treated as closing
  delimiters that could hide later keys. These word-only restrictions leave legacy kanji and article parsing unchanged.
- Word front matter may specify `jlpt: 1` through `jlpt: 5`, an explicit community vocabulary label independent of kanji difficulty.
  This takes precedence even for kana-only words or words with harder, unlevelled or missing kanji. Without it, the app retains the legacy
  hardest-kanji inference; unlabelled words with no kanji or any unknown kanji level appear only in "All words".
- Omit word `jlpt` when no sourced level is available; only omission enables the legacy fallback. When present, write one top-level
  unquoted scalar `jlpt: 1` through `jlpt: 5`. Blank/null values, quoted strings, lists (including `[]`), invalid or out-of-range values,
  duplicate declarations and indented/multiline declarations are rejected with a path-specific import problem. Raw declarations are checked
  before unquoting or duplicate-key shadowing can hide an invalid value. Existing kanji `jlpt` parsing is unchanged.
- Word tags remain free-form and are preserved as authored. No `jlpt-nX` word tags are required or generated, and word level metadata does
  not change quiz tag scoring.
- Optional word `quiz_exclusions: [other-word]` lists exact written-word IDs, not readings or titles. Omission and `[]` mean no curated
  exclusions. A declaration on either word keeps that pair apart, both against the target and among distractors, in both quiz directions.
  Exclusions are not transitive and do not infer synonyms. Exact title/form deduplication and scoring among eligible candidates are unchanged;
  an insufficient pool returns fewer options, possibly only the target, rather than reintroducing an excluded word.
- Declare `quiz_exclusions` once with an unquoted, unindented key and an inline string list. Plain string IDs and simple single/double-quoted
  IDs are supported; numeric/boolean/null/date scalars must not masquerade as strings. Empty IDs, duplicate/self IDs, nested lists/maps,
  aliases/tags, escape sequences, embedded commas/matching quotes, duplicate declarations and multiline shadowing are rejected. This is not full YAML.
  References must resolve to successfully imported words in the same snapshot; invalid referencing files are skipped with path-specific
  problems, including references made dangling when another invalid word is skipped. Kanji front-matter behavior is unchanged.
- Optional word `typing_hint: 扌` is a short spelling hint shown only under the English prompt of Words → Type (#153), for example to
  tell 搾る (`扌`) from 絞る (`糸`). It is never shown in English → Japanese choices, other directions, study cards or the article view,
  because those share the prompt's title and tags and a hint there would identify the correct option. It does not change options,
  grading, accepted spellings or tags. Write one top-level, unindented `typing_hint:` with a plain, unquoted, single-line value of
  1–32 code points; it must not contain `[ ] { } ' " # : & * ! | > % @` `` ` `` `\` or control characters, must not be `~` or a `null`
  spelling, and must not start with `- ` or `? `. An invalid or duplicated value drops only the hint (the word still imports).
  Block/multi-line forms (`typing_hint: |`, an indented continuation line) break the existing plain-key header rule and skip the whole
  file, in old and new clients alike. Older clients ignore the key. The value is shown verbatim after a localized "Spelling hint:"
  caption, so author it in a form that reads in every UI language (a radical or kanji component rather than an English sentence).
- Optional word `typing_alternatives: [other-word]` explicitly lists exact written-word IDs accepted for this word's Words → Type prompt
  only. It is not inferred from titles, tags, readings, gloss overlap or `quiz_exclusions`; each direction must be authored separately,
  with no automatic reciprocity or transitive closure. The listed spelling earns Good for the asked word only; it does not change the
  alternate word's review state. For example, if ちょっと lists 少し, typing 少し earns Good, while its reading すこし
  earns partial recall. Both rules apply even when 少し is outside the selected deck.
  Declare it once as an unquoted, unindented key and an inline string list, using the same strict ID syntax as `quiz_exclusions`.
  Malformed declarations reject that word; references to missing or otherwise rejected words skip the referencing word with a
  path-specific problem, cascading until all retained references resolve. Room v28 stores this metadata, and word parser epoch 2
  reimports unchanged revisions. Older clients ignore it, so publish a compatible client before relying on accepted alternatives.
- Word stacks stay cumulative: N5 contains level 5, N4 contains levels 4 and 5, and "All words" includes unlevelled words too. The same
  selection drives quiz sessions, home counts, reminders and N5 advancement. Existing unlock and per-direction scheduling rules still apply.
- Review state is keyed by (content source `owner/repo` lowercased, stack, item, mode, reading), so content edits never reset scheduling;
  pointing the app at a different repository or studying a different stack uses a separate set of review states. Changing a word's level
  changes stack membership, not its identity; state in its previous stack is retained, not copied to other stacks.

The historical Room database version 3 added nullable `words.jlpt` and non-null `words.quizExclusions` (default empty string, using the existing
list separator). The version 2-to-3 migration keeps all content, word IDs, review states and review logs; existing rows initially have no explicit
level or exclusions. It clears only sync metadata so normal home-screen sync reimports even an unchanged content revision and fills in metadata
that older app versions ignored. Cached content remains usable with legacy behavior while offline. Version 1 databases upgrade through both
registered migrations. The content manifest remains schema version 1; regenerate hashes and `contentVersion` when changing word metadata.
`contentVersion` is the update contract: a new commit with an unchanged `contentVersion` is treated as up to date and not imported.

Room v17 adds nullable `kanji.quizOnyomi` / `quizKunyomi` using the existing list separator; NULL and empty string remain
distinct across reopening. Migration 16-to-17 preserves all content, sync metadata and history. The source-scoped
`sync_meta.kanjiReadingParserEpoch` starts at 0. It bypasses unchanged HEAD/contentVersion at the next eligible automatic check
or on manual sync until epoch 1 is committed atomically with a replacement snapshot. The automatic attempt interval still applies;
failure leaves the previous accepted content/epoch intact.
Removed reading keys remain stored but are not admitted to normal, extra or padding queues; their IDs are not rewritten.

Room v10 adds `word_scenes` and nullable `words.quizImage`. The v9 migration retains every existing schedule and Grammar record and
synthesizes named legacy metadata for stored word images. Scene parser epoch 1 is source-scoped and independent of Grammar epochs;
until refreshed it bypasses unchanged HEAD/contentVersion at the next eligible automatic check or on manual sync.
The automatic attempt interval still applies. The epoch is recorded only after successful snapshot replacement.
The existing Picture mode remains `WordPicture` (`pc`); the inverse is `WordToPicture` (`wp`). Both schedule words, not scene IDs.

## Grammar content JSON v1

Each manifest-declared `grammar/<id>.json` is one set with `schemaVersion: 1`, a matching lower-case `[a-z0-9-]+` `id`, a nonblank `title`,
and an `article` path to an imported `articles/<slug>.md`. The set contains:

| Field | Contract |
| --- | --- |
| `constructions` | Unique valid `id` and nonblank `label` for each answer class. A class may contain several contextually fitting forms. |
| `relationships` | Unique valid `id`, nonblank `label`, and at least two distinct known construction IDs in `constructions`. |
| `exercises` | Nonempty list with unique valid exercise IDs. Every member of each relationship must be targeted by an exercise in that relationship. |
| `introductionGroups` | Optional authored groups, default `[]`, with source-global IDs and local facet/context membership; explicit null is invalid. |

An exercise has `id`, `target`, `relationship`, `prompt`, `translation`, `evidence`, `explanation`, `answer`, `acceptedAnswers` and `options`.
The target must belong to the named relationship; `answer` must equal the target ID. The prompt contains exactly one `____` blank.
Translation, evidence and explanation are required, nonblank strings. Options have unique relationship construction IDs, nonblank `label`
and `rationale`, at least two choices, and exactly one occurrence of the answer ID. The nonempty `acceptedAnswers` list contains no blank
forms and must include the correct option label after trimming.

The response slot may hold a construction fragment, a defined response label, or a whole sentence. The `translation` field can instead
hold answer-independent English task instructions when a full translation would reveal a tested order or discourse relation; put that
translation in answer-side `explanation`. This does not hide or relocate existing authored pre-answer translations.
For scrambled-chunk tasks, state whether to omit labels, spaces and punctuation. Authors must enumerate valid constrained orders
and verify that every accepted string uses the supplied chunks as instructed; the runtime does not independently check chunk use.
Typed feedback shows the learner's response separately from the canonical model completion, so explain meaningful accepted orders.

Optional `additionalCorrectOptions` is an array (default empty; explicit null is invalid) of `{id, label, rationale}` objects.
Each field is a nonblank string; IDs are lowercase slugs local to the exercise, distinct from every base/additional option ID.
They identify authored realizations, not constructions or new schedules. Every additional label must match an accepted typed answer
after trim then NFKC normalization. All base/additional labels must remain distinct after that normalization; no base distractor
may match any accepted answer. Malformed declared grading metadata rejects the set, unlike optional vocabulary hints.
Old clients ignore this additive field and keep the safe one-correct base `options`.

Grammar choice presentations independently sample one in five eligible appearances: append one randomly selected authored alternative,
retain the primary and all base distractors, then shuffle. Other appearances show only base options; typing is unchanged.
One tap on either displayed correct option completes the question. The question captures order, labels, rationales and correct IDs;
callbacks are bound to that presentation instance. Feedback highlights both displayed correct answers after mistakes or give-up and
separately marks the chosen wrong answer. Typed feedback can explain all authored alternatives without limiting typed acceptance.

An exercise may also contain one optional `jlpt` integer in 1..5. Omission means Unclassified; explicit `null`, strings, booleans,
fractions and out-of-range values reject the set. Do not duplicate the level as tags or add cumulative memberships. The level describes
the required grammar/contrast, not incidental vocabulary or every accepted alternative. New-material scope is cumulative (`jlpt >= selected
level`); browsing is exact. Neither creates another exercise identity or schedule.

Group definitions require `id`, `label`, `facets` and `members`; optional `next` and `requires` default to empty arrays.
Each facet needs two distinct example keys and one local target/answer class. One exercise has at most one authored owner.
Recommendations are `{groupId, importance, reason}` with integer importance 1-3; prerequisites are group-ID strings.
Unknown nested fields, null arrays, duplicate groups/ownership and missing/cyclic prerequisites reject declaring files and dependents;
missing optional recommendations only warn and drop the edge. See [the complete introduction contract](GRAMMAR-INTRODUCTIONS.md#additive-metadata).
Accepted snapshots with rejecting Grammar diagnostics block guided new intake, never reinterpret malformed groups as legacy contrasts.
The focused pilot ranks eligible next groups by maximum incoming importance from supported familiar groups; links are not prerequisites
or automatic familiarity. Phase D uses the already-retained epoch-2 fields without another parser epoch or Room migration.

The importer also rejects duplicate set/exercise identities across the content snapshot and missing article references. Construction and
relationship IDs are validated within a set, not as global grammatical concepts. Structural validation does not establish linguistic
uniqueness: authors/reviewers must keep every fitting in-pool completion, never use an accepted equivalent as a wrong button, and make each
accepted string fit the actual blank and the app's 80-UTF-16-code-unit typing limit. There is no arbitrary count cap on accepted alternatives.
See the content repository's authoring guide for the source/review requirements.

Typing grades exact membership after trimming and Unicode NFKC normalization of both the input and accepted forms. There is no kana
folding, romaji conversion, typo tolerance or substring matching. Choice grades the option ID, not its label. The complete Japanese prompt
and authored English meaning or task instructions appear before answering; feedback and the linked article do not supply hidden required context.

### Optional occurrence-addressed vocabulary

An exercise's optional `vocabulary` object has exactly `schemaVersion: 1`, `promptSha256` and `spans`.
The hash is SHA-256 of the exact UTF-8 prompt, without normalization. A span has integer `start`/`end`, exact `text`,
displayed-form `reading`, dictionary `headword`, context-specific English `gloss` and optional canonical `word` ID.
Offsets are half-open Unicode-code-point intervals in the original prompt. Rendering converts them to UTF-16 and shifts only
ranges after the filled blank; it never searches for guessed substrings or annotates the inserted answer.

Spans must be sorted/nonoverlapping, match their occurrences, avoid the blank and not split combining sequences.
Limits: 128 spans; 80 code points for nonblank form/reading/headword/word IDs; 240 for the nonblank gloss.
Word references are flat IDs without slashes, control characters, `.` or `..`, resolving to accepted `words/<id>.md` entries.
Local glosses without word references are valid. Repeated spellings may have distinct readings/glosses and share a word identity.
Omission remains valid legacy content; explicit null, malformed fields/types or a stale hash disable only this exercise's hints.
Missing article references are removed while preserving local glosses. These diagnostics are reported separately from rejecting
Grammar errors and never populate `sync_meta.grammarProblem` or block otherwise valid guided introductions.

`vocabularyProblem` is an internal import/cache diagnostic, not an authored field; supplied values are stripped before import.
Typed Room serialization retains hints and real diagnostics. Epoch **3** introduced vocabulary support; the current Grammar parser
epoch is **6**, also recovering additional correct choices, optional chapters and foundation requirements discarded by older caches even at the same commit/manifest.
Vocabulary support itself needs no additional Room migration.
The maintained content repository has a revision-bound authoring/coverage gate; the app does not require its inventory or mandatory
annotations from legacy/fork content. See that repository's `docs/content-format.md` for editorial exclusions and provenance.

### Optional Grammar chapters (navigation foundation)

The additive manifest field `curriculum` is a map containing only `"curriculum/grammar.json": "<LF-normalized SHA-256>"`.
Omission or `{}` means absent. Explicit null, other value shapes, unsupported paths, malformed hashes, missing bytes and hash mismatches
produce a **roadmap-only diagnostic**. Keep this catalog out of `manifest.files`: older clients ignore the separate namespace and folder.
Any content-side publisher must include the catalog hash in `contentVersion`; authoring tooling/publication is a later gated change.

The catalog has strict integer `schemaVersion: 1` and a required `chapters` array:

```json
{
  "schemaVersion": 1,
  "chapters": [
    {"id": "example-chapter", "label": "Example chapter", "groups": ["existing-source-global-group"]}
  ]
}
```

This shape example assumes that the referenced authored group exists in the same accepted snapshot.
Chapter IDs use `[a-z0-9-]+`; labels are nonblank strings; each chapter has a nonempty list of authored group-ID strings.
Reject unknown object fields, duplicate chapter IDs, repeated/conflicting membership and nonexistent groups. An empty chapter array
is valid and leaves all authored groups unmapped, not completed. Chapters do not own exercises directly or create SRS identities.

Partial mapping is valid: a mapped group can require an existing authored foundation with no chapter. Its real leaf gate and authored
identity remain intact; it must not become a virtual compatibility group. Derive chapter arrows only from direct leaf edges between
different mapped chapters, retaining exact supporting pairs. Never synthesize transitive arrows through unmapped groups or a blocking
"Ungrouped" chapter. Recommendations do not produce blocking edges. Check the collapsed DAG as well as the leaf graph; later chapter
assignment may expose a collapsed cycle without making the underlying exercises invalid.

Catalog failure does not populate `grammarProblem`, reject otherwise valid exercises or alter current prerequisite scheduling.
The read-only source-scoped provider reports pending refresh, absent, invalid (with reason), or ready. The existing set browser remains
the available fallback; diagram navigation is not implemented in this foundation. Genuine missing/cyclic leaf prerequisites retain
their existing rejecting behavior. This catalog is not prerequisite-policy negotiation. New prerequisite publications use
the separate set-level `foundationRequirements` envelope so old readers do not acquire new rolling-window locks.

### Optional foundation requirements

A Grammar set may declare `"foundationRequirements": {"schemaVersion": 1, "requires": {"local-group": ["source-global-foundation"]}}`.
The root has exactly these keys; version 1 is an unquoted integer. Each key must own a local authored group and each value
is an array of group-ID strings. Omission is valid; null, malformed values, unknown fields and invalid references reject
the Grammar file. A local group cannot combine a new declaration with nonempty legacy `requires`. Existing source-global
leaf validation applies, including duplicates, missing targets and cycles. Typed caches retain the effective group edges.
Parser epoch 6 recovers this metadata. Older readers ignore the additive set field, not the exercises; new readers gate
prerequisite-aware intake on persistent attained readiness. See [GRAMMAR-INTRODUCTIONS](GRAMMAR-INTRODUCTIONS.md).

## Room content replacement

The current Room version is **23**. The 7-to-8 migration creates `grammar_sets` (key: source + set ID) and `grammar_responses`
(key: `reviewLogId`) and clears only sync metadata to force a content reimport. Existing content, review states and history are preserved;
all older versions use the registered migration chain, with no destructive fallback.
The additive 8-to-9 migration preserves that snapshot and all history, creates source-keyed `grammar_focus` (`revision`, cursor JSON),
and adds nullable `sync_meta.grammarProblem`. Atomic replacement invalidates outstanding focus tickets and stores snapshot diagnostics.
The 11-to-12 migration adds nullable `grammar_responses.choiceSnapshot` JSON without reconstructing old presentations or resetting history.
The 13-to-14 migration adds nullable `sync_meta.grammarCurriculumJson` and `grammarCurriculumProblem`, preserving the old snapshot,
focus and learning history. The catalog or its diagnostic is replaced atomically with the same source's content. Failed downloads retain
the old catalog; a successful snapshot with invalid catalog metadata records its error instead of silently using a stale chapter map.
Neither column is learner progress; Android database backup includes them, and the progress ZIP schema is unchanged.
The 14-to-15 migration adds `grammar_readiness` keyed by source/group/facet/policy-version, source-keyed
`grammar_readiness_status`, and an index for chronological source/stack/mode history paging. It preserves content,
focus and canonical learning history. Replacement invalidates only the derived rebuild status, not earned milestones.
Startup and accepted-sync maintenance reconstruct missing milestones; Home reads are side-effect-free.

Grammar uses `(sourceId, stack="grammar", item=exerciseId, mode="Grammar", reading="")` as its review-state identity. The generic Room
`kanji` column holds the exercise ID. Choose and type are presentations, not separate modes or schedules. Editing a set's prose without
changing exercise IDs preserves progress; switching repositories uses another source scope. Branches of one repository share that scope.
Content replacement never clears review states, canonical logs or Grammar response details.

Grammar levels need no Room migration: `grammar_sets.json` retains the optional field, omitting absent/default-null values on serialization.
Source-scoped settings store independent introduction/browse scopes (both default All) and the last successfully imported Grammar parser epoch.
Epoch 1 supports retained levels; epoch 2 additionally retains and validates groups. A pending epoch refreshes typed caches even when the
head SHA/contentVersion is unchanged or the launch check is recent.
Only successful atomic replacement advances the epoch; it does not bypass rejected-file/shrink protection or offline archive backoff.
Epoch 0 permits only unguided All new intake; epoch 1 permits level-aware unguided intake; group metadata starts at epoch 2,
while prerequisite-aware guided introductions now require epoch 6.
Started reviews remain safe throughout, and the selected scope/pilot is never silently changed. Failed downloads retain the previous snapshot
and diagnostics, rather than marking last-known-good content invalid.

`DatabaseMigrationTest` checks upgrades from versions 1, 2, 3, 7, 8, 9 and 11, native-SQLite reopen preservation and the Grammar event/export join.
`ContentSyncTest` checks a changed Grammar snapshot without losing its existing progress or response history.
`GrammarFocusPersistenceTest` covers reservation/reopen, stale tickets, rollback and source isolation. Cursor updates share the answer's
state/log/detail transaction. The cursor retains automatic ordinal, manual selection nonce, active group/origin/seed and recorded exposure
IDs with their facet/context keys. It is omitted from progress ZIPs; Android backup includes the database and preferences normally.

## Substantial Reading JSON v1

The [Reading contract](READING.md) defines the strict package structure, Unicode occurrence/evidence offsets,
provenance and authoring gates. Flat `reading/<id>.json` files are listed in the optional `reading` manifest map
using LF-normalized SHA-256; flat `reading-images/<slug>.webp` files use raw SHA-256 in `readingImages`.
They do not belong in `files`, Listening maps or Word scenes. Existing EN schema-1 language binding is unchanged.
Older clients ignore these namespaces; their compatibility must also be checked against the actual exported pilot.

The 21-to-22 migration creates source-keyed `reading_texts` and `reading_images`, persistent `reading_readers`
and `reading_reader_images`, and adds `sync_meta.readingParserEpoch` (default 0) and nullable `readingProblem`.
Accepted catalog replacement and epoch 1 commit atomically; failed downloads leave them unchanged.
Reading captures retain their exact package, referenced word-card bodies and required media independently
of catalog replacement. Position, reading-support preference and completion survive reopen.
The 22-to-23 migration rekeys readers and captured media by source/text/capture identity,
preserving historical captures, and adds source/word selection intents. New capture identities
include branch, accepted content version and package hash, so reopening a browser item can
capture an update without retargeting a retained reader.
Nullable `sync_meta.contentRevision` records the fetched commit in the same accepted content
transaction. Reader captures use it rather than a potentially older preference mirror;
unknown historical revisions remain unknown until a subsequent accepted import.
It also introduces `reading_quizzes` (immutable plan, durable sequential answers and submitted
result) and `reading_progress` (shared source/text unlocked tier). Open-book and closed-book
use separate `ReadingOpenBook` / `ReadingClosedBook` review states in the `reading-texts` stack.
The first quiz reserves one shared source-budget introduction for the text. Submission
atomically commits its immutable result, shared unlock, mode-specific schedule and single
review, replacing the reservation with recorded introduction. Discard releases an unfinished
reservation. The comprehension UI and final integration remain in progress.

## Listening JSON v1

See the authoritative [N5 schema and authoring contract](https://github.com/stop-cran/learning-japanese/blob/main/docs/listening-n5.md).
Listening documents and binary audio use separate manifest `listening` and `audio` maps; legacy `files` cannot contain them.
JSON hashes are LF-normalized; audio hashes are raw bytes. Both maps affect `contentVersion`. Listening parser epoch 1 forces
reimport of formerly ignored content even at an unchanged commit/version. Room v13 preserves existing progress while adding
passages, hash-keyed audio and durable encounters.

Only schema 1 and integer JLPT 5 are supported. Stable filename-matched IDs identify one or two speakers, ordered turns,
exactly three four-option questions with one main point, vocabulary tips and optional hash-bound contextual WebP.
Generated mono Ogg Opus is limited to 15-60 seconds and 512 KiB. Container framing, sequence, CRC, duration and hashes are
checked; actual playback still must succeed. Audio metadata includes ordered exact turn boundaries.

`contentSha256` is canonical UTF-8 JSON over the whole package except `audio` and `audioReview`: sorted object keys,
preserved arrays, unescaped Unicode, integer numbers and no optional whitespace. The audio and declared final listening
approval both bind that hash and the recording hash. Changed questions, pronunciation or picture bytes invalidate approval.
Absent audio/review is an explicit pending draft, not grading-ready content. A bad listening import preserves an existing
listening snapshot even with force; valid pending drafts may replace old content. Active encounters pin their original audio
and presentation independently of later content changes.

## Japanese listening task schemas 1 and 2

The [contract-1 infrastructure](LISTENING-TASKS.md) uses separate `listeningTasks`, `listeningTaskAudio`,
and `listeningTaskImages` manifest maps. Schema 1/policy 1 is N5-only; [schema 2/policy 1](LISTENING-N4.md)
is N4-only, with the same four task shapes and grading. An optional blueprint must match the package
level (`n5-section-v1` or `n4-section-v1`); parsing it does not enable that diagnostic profile.
Supported packages reject unknown fields, coerced primitive
types, incomplete media and stale complete-output approvals. Optional fields are omitted, not null.
Unknown schema/policy/type entries are unavailable and do not decode unreferenced future media.
The manifest's new maps retain their raw shape until task validation, so a malformed task map cannot
prevent unrelated content from updating. New mono Opus uses a separate 250-90,000-ms envelope;
the legacy 15-60-second envelope is unchanged.

Room v16 preserves legacy content/history and adds task catalogs, hash-keyed assets, owner pins,
permanent scored-ID/exposure bindings, recorded exposures, captured encounters and assessment storage.
`listening_task_sync` atomically records the independently accepted revision/parser epoch separately
from failed attempts. Corrupt supported imports retain the complete accepted task catalog and assets,
with an error and an unchanged-HEAD retry. An explicitly unsupported replacement disables that
known task's current availability even if another package fails; it never changes an open capture.
Task parser epoch 2 refreshes an unchanged source revision/version after upgrade and advances only
after acceptance. No Room migration or N5 identity/approval rewrite is needed. All four guided
formats support either accepted level; N4 diagnostic orchestration remains installment C.

## Progress export v9

**Settings → Export progress** writes fourteen UTF-8 JSON members. Database rows are read in one transaction:

| ZIP member | Meaning |
| --- | --- |
| `export_manifest.json` | `{"formatVersion":10,"eventsTruncated":false}`; when older scheduling events were omitted, `eventsTruncated` is `true` and `truncatedBeforeId` names the first exported event. Independent of content JSON/manifest schema versions. |
| `review_state.json` | Current SRS rows: `sourceId`, `stack`, `kanji`, `mode`, `reading`, `phase`, `stability`, `difficulty`, `dueMs`, `lastReviewMs`, `reps`, `lapses`. JLPT kanji levels use the shared `kanji-jlpt` stack. |
| `review_log.json` | Recorded events: `id`, `sourceId`, `stack`, `kanji`, `mode`, `reading`, `grade`, `atMs` (Unix milliseconds), nullable `sessionId` and `previousReadingStarted`. The latter records the prior per-reading state for new reading events; null means historical or not a reading. Legacy JLPT level-stack events are preserved; new events use `kanji-jlpt`. Grades: Again=1, Hard=2, Good=3, Easy=4. |
| `jlpt_transition_checks.json` | Spaced confusion-check reservations: `id`, `sourceId`, `triggerKanji`, target `kanji`, `mode`, `reading`, `dueMs`, `originalDueMs`, and nullable `completedAtMs` and `cancelledAtMs`. Completed reservations retain their original slot; cancelled reservations no longer occupy one. |
| `grammar_responses.json` | `reviewLogId`, `sourceId`, `stack`, `exerciseId`, `constructionId`, `relationshipId`, `promptType` (`choose`/`type`), `response`, `correct`, nullable structured `choiceSnapshot`. |
| `study_sessions.json` | Session `id`, `sourceId`, selected `stack`, `mode`, `extra`, `startedAtMs`, nullable `endedAtMs`, `endReason`, `answered`, `correct`. |
| `listening_encounters.json` | Source/passage identity, captured JSON/hash/audio hash, current playback state, immutable submitted `response`, exposure/first-encounter timestamps, reservation/introduction flags, canonical review link and closure. No image/audio bytes. |
| `listening_task_encounters.json` | Captured source/branch/revision/content/policy, task/exposure IDs, package/media hashes, word bodies, current stage/help state, immutable response, nullable assessment/review links, admission/debit/exposure and closure. No media bytes. |
| `listening_assessments.json` | Source/version/blueprint/policy, captured form, durable session state, nullable final response and closure; populated by F's diagnostic orchestration, never canonical SRS evidence. |
| `listening_exposures.json` | Source/story identity with first and last recorded exposure timestamps, including known legacy exposure; no invented historical activity. |
| `reading_quizzes.json` | Attempt/source/text/capture identity, branch/revision, captured package/hash and word bodies, mode/question/option-order plan, durable answers, immutable nullable result, review/session link, reservation and closure. No picture bytes. |
| `reading_progress.json` | Shared source/text unlocked tier; both book modes contribute. Independent mode schedules remain in `review_state.json`. |
| `settings.json` | Stored preferences, including source configuration and cached sync metadata. |
| `scheduling_events.json` | Newest 40,000 scheduling telemetry rows in `(atMs, id)` order: `id`, nullable `sessionId`/`decisionId`, `seq`, `atMs`, `localDate`, `zone`, `kind`, nullable `reviewLogId`, `payloadVersion` and a parsed `payload` object (see below). |
| `scheduling_ledger.json` | Whole scheduling ledger (format 10, [C2-POLICIES.md](C2-POLICIES.md) §10.4): `{"state":{"coverageStart","prunedThrough"},"rows":[...]}`; each row is either a date row `{date, zone, zc, ev, of, late, idle, ls, lb, tl}` or a range `{"gap":{"from","to"}}`. `state` is `null` before the first ledger write. |

Scheduling telemetry (#165, Room v29) records why queues and allowances behaved as they did. `kind` is `session_start`,
`answered_attempt`, `queue_decision`, `allowance_decision` or `overflow`. A non-null `sessionId` joins `study_sessions.id`; within a
session `seq` is the unique enqueue order. Rows without a session use `seq` 0. `answered_attempt.reviewLogId` joins the canonical
`review_log.id` written in the same transaction, with the same session. Payload version 1 uses compact keys (documented in
`DESIGN.md`); reals are integers in thousandths. A payload is at most 384 UTF-8 bytes: optional fields are trimmed in a fixed order and
`"truncated":true` is added. At most 1,500 rows are kept per local day (400 for decision kinds); the rest are counted in one
`overflow` row per day (`sessionId` null; `n` total, `k` by kind, optional `s` `[[sessionId,n]]`). Rows are deleted after 180 days
or beyond 40,000 rows, so an exported session can lack its `session_start`. When rows older than the exported 40,000 exist,
`truncatedBeforeId` is the first exported row's `id`. Readers must ignore unknown keys and skip unknown `payloadVersion` rows.
Format 8 and earlier never contain this member.

Diagnostic `listening_assessments.content` is an `AssessmentForm` (version 1): blueprint, seed,
familiar/visual consent, projected milliseconds and ordered example/scored encounter references with
task/type/content/media identities. Its state contains a versioned cursor, phase/stage, monotonic
deadline, checkpointed remaining time and irreversible interruption/help flags. Persisted deadlines
are not trusted across process restoration.

An assessment child has `kind="assessment"` and a non-null `assessmentId`, but no canonical review,
introduction or new-item reservation. Its immutable response records task/type/example/familiar/
exposed/visual distinctions, answer ID, `correct`/`incorrect`/`unanswered`/`not-assessed`, assistance,
interruption and finalization time. It has no SRS grade. The parent's version-1 response preserves
these ordered diagnostic responses, planned/example counts and full-form/interruption status.
Assessed includes deliberate/deadline unanswered responses but excludes not-assessed items and examples.
Diagnostic study-session counters stay zero; use the diagnostic response, not canonical answer counts.
Listening data is unchanged from v6, and the Grammar analyzer continues to exclude all Listening evidence.

For a recorded Grammar answer, state, canonical log and response detail are written in one transaction. Join `reviewLogId` to the unique
log `id` for grade/time; source, stack and exercise identity must also match, with canonical mode `Grammar`. Choice `response` is an option
ID, typing `response` is normalized text, and give-up records an empty string. Details record the exercise's target construction and
relationship, not the wrong choice's construction. There is no separate guessed flag: the current UI's correct-choice "I guessed" yields
Hard. Successful practice confirmations create no state update, log or detail, even though the session's displayed tally includes them.
The export's answer count is the number of canonical log rows, not log rows plus details.

New choice records contain `choiceSnapshot: {"schemaVersion":1,"interaction":"choose-any","options":[...],"correctOptionIds":[...]}`.
Options retain their actual displayed order and `{id,label,rationale}`; the correct-ID set contains one or two displayed IDs.
The selected response is interpreted against this snapshot, never current content. Typed and pre-v12 records have null snapshots.
There is no second answer event for the unselected correct option and no retroactive reconstruction of historical choices.

Join a non-null `review_log.sessionId` to `study_sessions.id`. Each prepared study queue gets a UUID; repeated answers keep it,
and a new start or "Practice more" gets another. `extra=false` means the ordinary due/new queue, not necessarily due-only cards.
`mode` matches the log except `KanjiReadings`, which groups both `KanjiOn` and `KanjiKun`. A borrowed padding card retains its owning
log `stack`, which may differ from the session's selected stack. Opening an article, rotating or backgrounding does not split a session.
Exhausting the queue records `endReason="completed"`; removing its route early records `"left"`. The end marker follows all pending
recorded answers. Ended sessions' `answered`/`correct` match the UI tally, including successful practice confirmations, but excluding
study views, traces and skipped questions. These are answered-attempt counts, not every on-screen presentation or per-card attempt logs.
If no ending was observed (still open or process killed), all four ending/count fields remain null, even after restart.
Times are wall-clock Unix milliseconds, not active-study durations. Never infer an exact killed-session end or fill historical boundaries.
Room v11 preserves old state/log/detail rows; pre-tracking log rows have `sessionId=null` and no synthetic session.

Legacy exports have only `review_state.json`, `review_log.json` and `settings.json`, with no version manifest, log `id` fields or Grammar details.
They provide no Grammar evidence. V2 has five members and Grammar details, but no sessions or session links.
A v2-v7 export missing its required files or linked details is corruption, not legacy absence.
Listening encounters retain their own captured content and bind a non-null `reviewLogId` to one canonical Listening event.
Unscored study/discarded encounters have no event. A discarded Listening session may use `endReason="discarded"`.
Current playback `state` may change during feedback study; the submitted `response` cannot. First-encounter status is not inferred
from SRS absence. These timestamps are exposure markers, not proof that every sound was heard or every displayed word read.
The grammar analyzer checks all Listening and transition-check members' basic array-of-objects shape but does not audit or report their
details. Empty arrays remain present even before a diagnostic assessment or transition check has been created.

Other modes still have no per-answer content revision or set ID. `sha:<source>@<branch>` settings give last-synced commit hints, but cannot establish
which snapshot a historical answer used (a session can retain questions loaded before a later sync).

`tools/analyze_grammar_progress.py` validates the canonical/detail join and emits local aggregates without response text or general settings.
It rejects duplicate JSON keys/ZIP members, incomplete v2 data, invalid types and mismatched/duplicate/orphan links rather than counting them
as evidence. It accepts v1-v10 (v9 requires `scheduling_events.json` and v10 also `scheduling_ledger.json`, which earlier versions must not have; v10
requires a consistent `eventsTruncated`/`truncatedBeforeId` pair; 32 MiB for the events member, 16 MiB
for others, 64 MiB total). It strictly checks telemetry types, order, duplicate `(sessionId, seq)` and session/review joins, skips unknown
payload versions with a count and reports only per-kind counts. Payload version 2 adds `shadow_concept`/`shadow_capture`, validated
strictly against C2-POLICIES §9.1/§9.2; unknown `sv`/`pv` are counted as `skipped_unknown_shadow_schema`, and the ledger is reported as counts. It also validates v3-v6 session links and final counts without treating confirmations as extra SRS reviews.
V4 choice snapshots do not change these aggregates: the tool does not infer per-option mastery or independently regrade their text.
First-observed/repeated attempts use `(sourceId, stack, exerciseId)` in `(atMs, id)` order, still across sessions. Both recorded-ID views use the same
events; reused set-local IDs cannot be disambiguated from this export alone. This is an observability tool, not an import/restore feature or
proof of grammatical mastery or learning benefit.
