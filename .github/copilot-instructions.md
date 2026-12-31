# Ensō Nihongo Android – working notes

Kotlin + Jetpack Compose app that studies kanji from a user-configurable GitHub content repo (default `stop-cran/learning-japanese`).
Design decisions, principles, invariants and evolution: `docs/DESIGN.md` (read first; update it when a decision changes). Plan: `docs/PLAN.md`. Content format: `docs/CONTENT-SCHEMA.md` and the content repo's `docs/content-format.md`.
Keep this file current: add a short note whenever you hit a gotcha, pitfall or non-obvious decision.

## Layout

The pure `core` packages live in the Kotlin/JVM `:core` module; Android `data` and `ui` packages remain in `:app`.
Production package names are unchanged. Shared JVM test builders/media live in `core/src/testFixtures`.
The current module inventory lives in `settings.gradle.kts`; build tasks and integration setup live in `.github/workflows/ci.yml`.

- `core/` – pure Kotlin, no Android imports, unit-tested on the JVM. Packages: `content` (front matter, parser, safe zip, repo URL, search), `srs` (FSRS-5, queue builder, stacks, pacing, font policy, reminders),
  `quiz` (option builder, `QuizSession`), `words` (word queues/stacks/search), `kana` (built-in kana catalog and progression), `draw` (stroke matcher, grader, regularisation, brush geometry), `markdown` (own parser).
  Put new logic here whenever possible.
- `data/` – Room entities/DAOs (`Database.kt`) and migrations, learner `Settings` and legacy `SyncPreferences` bookkeeping
  (same SharedPreferences persistence), `ContentSync` (network through `ContentHttp`), workers and `DrawingLog`.
- `ui/` – Compose screens and view models. `MainActivity` owns navigation (see Gotchas).
- `KanjiApp` is the composition root (`db`, `settings`, `contentSync`, application-lifetime `syncCoordinator`, `services`).
  Factories provide dependencies; legacy ViewModels still receive `Services`, while Counter/session persistence uses narrow stores.
  Home loading/projection lives in `HomeRepository`/`HomeStateProducer`; `HomeRoute` supplies state/actions to scoped presentation.

## Build and test (Windows)

- Needs `JAVA_HOME` = JDK 17 and `ANDROID_HOME` (see `docs/PLAN.md`). Android Studio's Gradle JVM must be JDK 17 (this Gradle version rejects newer JDKs).
- `.\gradlew.bat detekt :core:test testDebugUnitTest assembleDebug lintDebug assembleRelease` matches CI; lint alone does not run Detekt.
  `.\gradlew.bat -PcoreOnly :core:check` excludes Android project configuration and needs only JDK 17, not the SDK.
  `RealContentTest.parsesRealContentRepoWhenPresent` reads `../../learning-japanese` if that
  clone sits next to this repo, and is skipped otherwise.
- On a checkout or TEMP without filesystem ownership metadata, Git's dubious-ownership check can fail Git-backed
  temporary-folder tests and reach the app build: `app/build.gradle.kts` puts `git rev-parse` output, including that
  error text, into `BuildConfig.GIT_SHA` (in #199, on a drive without ownership metadata, it broke Java compilation).
  Run the affected task in a one-shot PowerShell child, append `safe.directory` entries via `GIT_CONFIG_COUNT` and
  `GIT_CONFIG_KEY_n`/`GIT_CONFIG_VALUE_n` (exact checkout and content paths for a build; `*` only for unpredictable
  temporary test repositories), and pass `--no-daemon`, so the override ends with that child process. Never set it
  globally or leave the environment variables in an interactive shell. `GIT_SHA` must be a short SHA, not Git error
  text or `unknown`; it names HEAD only, so for a build with uncommitted changes also cite the staged tree ID
  (`git write-tree`, after confirming the working tree matches the index) and the APK SHA-256.
- Real language-archive acceptance requires a GitHub-style single root directory
  (`git archive --prefix=repository/ ...`), not a flat ZIP. A flat merge-test export produced
  `manifest.json is missing`; correct the harness, not the parser. Supply
  `KANJI_CARDS_RU_PILOT_B_ARCHIVE` for the separate wider-pilot cases; do not retarget frozen
  Pilot A expectations. Rerun `:core:cleanTest :core:test` with the selected cases when only the
  external archive changes, and check XML for actual executions rather than assumption skips.
- Emulator (Pixel 9, API 35), adb, screenshots and APK delivery: [android-emulator](skills/android-emulator/SKILL.md).
- Crash investigation and private phone reports: [android-crash-triage](skills/android-crash-triage/SKILL.md).
- Recorded drawing/export evidence: [drawing-export-review](skills/drawing-export-review/SKILL.md).
- Scheduling, shared-allowance or queue-policy changes: evaluate them first with [learning-timeline-experiment](skills/learning-timeline-experiment/SKILL.md)
  (`tools/learning_timeline_*.py`; private exports and derived timelines never enter the repository).
  Problems found while using a repository skill go to `docs/skill-lessons.md` (observed → expected → proposed,
  evidence anchor, owner decision, outcome).
- Reserve new Room versions in `docs/DB-VERSIONS.md` before changing or exporting a schema; record every identity and resolve
  branch collisions explicitly. The registry check runs with Android unit tests.
- Gradle treats `RealContentTest.parsesRealContentRepoWhenPresent` as up to date when only the sibling content clone changed; re-run it with
  `.\gradlew.bat :core:cleanTest :core:test cleanTestDebugUnitTest testDebugUnitTest --tests '*ContentTest*'` after pulling or editing the sibling
  content checkout (`..\learning-japanese` from the repository root, `..\..\learning-japanese` from `app` or `core`).
- Check the exit status/test results before committing; a chained `test; commit; push` publishes a red build.
- Concept review tooling (`:core:conceptReview`, `docs/CONCEPT-FP.md#review-tool`) takes `-Pargs="..."` split on whitespace (no
  spaces in paths) and reads `git archive` of a commit on the named branch. Use `--git-dir=` with bare clones (`-C` fails under
  `safe.bareRepository=explicit`). Its pinned test runs only with `KANJI_CARDS_CONCEPT_REVIEW_GIT` naming a content clone that has
  `main` and 5bb77c76; temp repos in tests must pass `commit.gpgsign=false` because the global config signs commits.
- `RareHanTest.contentRareCharactersAreCoveredByBundledFont` lives in `:app` (`-PcoreOnly` does not run it). It scans `kanji/`, `words/`
  and `articles/` `*.md` in the sibling content checkout (`../../learning-japanese` from `app`; it skips silently through `assumeTrue` when
  that directory is missing) for code points where `RareHan.isRare` holds and fails unless each is in its hard-coded `covered` set. It
  never reads the fonts, so content growth can turn Android red with no Android change. Observed: it failed in all nine `main` CI runs from
  2026-11-15 to 2026-11-21 although `RareHanTest.kt` had not changed since 2026-10-27, and at content `97282e43` (2026-11-25) 13 code
  points are not in `covered` (#147, which also records what is and is not established). As of 2026-11-25 the fix is an open owner decision,
  neither option approved (#147 has the current state): extend the subset with `tools/make_rare_font.py` *and* `covered` (mechanism #12,
  extended in #83; needs an Android test run), or revise the cards in the content repository (needs content review). Keep `RareHan.isRare`,
  the `RANGES` in `tools/make_rare_font.py` and the content repository's N1 rare-glyph rule in sync. CI prints only
  `AssertionError at RareHanTest.kt:26` and never the message with the code points (`Rare characters without a glyph: [U+...]`); run the
  test locally to read it, or use the scan in #147. The `'*ContentTest*'` re-run filter above does not select this test; add
  `--tests '*RareHanTest*'`. A static scan shows which code points content uses, not what a phone renders: do not claim tofu on a
  device without testing one. `tools/make_rare_font.py` writes into `app/src/main/res/font` of the checkout that holds it and has no output
  option: for a dry run, run a copy from `<scratch>/tools/`.
- CI (`.github/workflows/ci.yml`) runs on pushes to `main` and on pull requests in this repository, and clones the content repository's
  `main` (`--depth 1`) at run time. Content pushes never re-run it and the log does not record the cloned commit, so a content-dependent
  failure can come from content newer than the commit under test. To find a candidate for the cloned content, take the content `main` tip
  at the run time from `gh api --paginate "repos/stop-cran/learning-japanese/activity?ref=refs/heads/main"` (push times; committer dates
  can precede the push; without `--paginate` only the newest 30 entries come back, so an older run has no tip to match) and check that
  `git ls-tree -r --name-only <sha>` lists as many files as N in the log's `Updating files: 100% (N/N)` line. A matching count makes the
  tip a candidate, not a proof.
- `PublishableContentFixture` lists files with
  `git -C <content root> ls-files -c -o --exclude-standard -z -- ":(exclude,attr:export-ignore)"`: the root must be inside a Git work tree
  (a plain directory such as an extracted ZIP fails with `git ls-files failed for publication fixture`), untracked, non-ignored files count
  as publishable content, and paths marked `export-ignore` in the content repository's `.gitattributes` (`.github`, `docs`, `tools`) do
  not. Use a clean checkout or worktree of the exact content commit under test, not a scratch copy.
- Native `OK (N tests)` can include `assumeTrue` skips. Use raw instrumentation output (`-w -r`) and require a
  status-code 0 for each selected case; provide the external acceptance archives those cases require.
- Signed-release ADB/UI smoke is not instrumentation or debug-host coverage. Record the installed APK hash/signer,
  actual MainActivity taps, raw command statuses, captured UI phases and restart results separately.
  Compose radio selection may not appear as a checkable UIAutomator node: verify selected-state screenshots,
  not just the presence of option labels. API 29 has no `cmd locale` service; disclose that unavailable probe.
  API 33+ per-app `[en]` versus `[]` distinguishes English from System on an English device; compare the probe
  with its actual captured phase, not just the effective UI language. Normal force-stop/relaunch does not prove
  a crash before mirroring/acknowledgement. Preserve failed coordinate attempts and exclude them from passed flows.
- IME visibility can precede the end of its native inset animation. Await that completion before scrolling/tapping in keyboard
  reachability tests; Compose idleness alone does not wait for the platform animation.
- Native Kana button selectors should read `kana_remember` from resources: its English apostrophe is curly, unlike
  the Kanji drawing skip label. A shared ASCII literal misses the Kana control even when it is rendered.
  Listening outcome/result selectors likewise use resource templates (em dash, not ASCII hyphen). Record the
  emulator's per-app locale before English-only native tests and restore it afterward; #181 exposed both mismatches.

## Work flow

Land changes to `main` through a GitHub pull request, including changes to AI instructions, skills and tools. No direct pushes
or local fast-forward as a substitute for merging the PR. One issue per work item: check existing assignments and PRs,
get an independent plan review and record its outcome on the issue. Assign one author session with its own branch and worktree;
that session opens at most one PR. Reuse it for fixes and handoffs instead of opening duplicate PRs. A coordinator may supervise
several PRs, but an author doesn't review its own changes. Use the [FreeHand coordinator skill](../.agents/skills/freehand-coordinator/SKILL.md)
for session IDs, callbacks, and closeout.

Then implement, run the required tests, check changed UI on the emulator, update `docs/DESIGN.md` when a design decision changes,
and commit as stop-cran with signing and the Co-authored-by trailer. Say plainly what was not tested on a real device.
Release build: `assembleRelease`.

Code review: give each feature at least one bounded read-only review. Select all applicable specialist profiles using
[the review-facet routing table](agents/README.md); use its handoff/report contract, including intent, a fixed diff snapshot
and neighbouring implementation. Record facet selection, coverage gaps and adjudication on the issue. Review the uncommitted
snapshot, then confirm the commit contains that same reviewed content; changes require renewed review.
Changes to skills (including scripts their `SKILL.md` runs) or agent profiles also follow [the skill review route](instructions/skill-review.instructions.md).
Adjudicate findings yourself: a reviewer's claim about direction or sign semantics
(left/right, clockwise, up/down on a y-down screen) must be checked against a concrete example before acting. If the claim is only
ambiguous wording, reword the user-facing text instead of flipping the logic.

Merge policy (owner decision, 2026-12-08; narrow testing stage, single maintainer): land requested changes on `main` through the PR
only after its gates pass and the maintainer authorizes or delegates the merge. Surface pending gates or authorization so branches don't go stale.
Before the gates, rebase the branch onto the current `main`, signed as stop-cran. Any later change to the head, including a
rebase, reruns gates 2-4.
1. The issue plan was reviewed independently and the outcome was posted.
2. The diff got the read-only facet review above (generic fallback where no facet applies). Reviewers work independently and
   return before seeing one another's findings. Each report names the base and candidate it actually reviewed. Record findings
   as fixed, rejected with reason, or deferred by the maintainer to a linked issue; missing inputs aren't a clean review.
3. The prescribed validation passed: the full local CI command, the native/emulator checks the change calls for, and the
   corpus-dependent tests (`RealContentTest`, `RareHanTest`) with a sibling `learning-japanese` checkout. Without that checkout
   they skip silently, so a local green run is not CI parity. Docs-only changes skip this step.
4. CI passed on the exact head commit. CI runs only for pull requests and pushes to `main`, so push the branch and open a pull
   request to get a run.

A known baseline failure is acceptable in gates 3 and 4 only when all of these hold:
- the same test fails on the latest `main` run;
- an open issue tracks it (currently `RareHanTest`, #147);
- the change does not touch it.

Name that failure in the pull request and in the issue outcome.

Before merging via GitHub, verify the PR's current base and full head match the reviewed and validated candidate, all gates
are met, and the maintainer has authorized the merge or delegated it. Pass the checked head to `gh pr merge --match-head-commit`.
If `main` moved, rebase and rerun the gates; a changed head does not inherit old approval. A review comment by the author account
is not a GitHub approval. If a gate cannot pass, leave the PR open and report which gate is blocked and why.

After merge, record the landed commit and close the issue. Treat evidence-based feedback on instructions, skills, architecture and
testing as a deliverable; triage it under [Skill lessons](../docs/skill-lessons.md#triage-and-follow-up) before archiving owned
sessions or removing clean worktrees. Record missing feedback, but do not hold a ready PR for unrelated improvement proposals.
Content-repository work follows that repository's own rules.

### Unattended Windows console jobs

Use a Windows-native no-console-window launch for an **unattended console program**, including review runners and each console
helper they start. Set `CREATE_NO_WINDOW` at each launch; Windows ignores it with `DETACHED_PROCESS` or `CREATE_NEW_CONSOLE`.
Bash `&` or `nohup` alone does not set this flag. It does not propagate to descendants or hide a GUI. Keep interactive
sessions, login/trust and user approvals, and intentional emulator/UI work visible. If a background job needs interaction,
stop and move that step to the visible UI; do not change saved trust or permissions to make it run.

Handle stdin, stdout, stderr and exit status separately. For small outputs, this Windows Python example sends input and EOF,
captures both streams and returns the actual status (including nonzero):

```python
import subprocess
import sys


def run_console_job(argv, request, timeout=30):
    return subprocess.run(
        argv, creationflags=subprocess.CREATE_NO_WINDOW,
        input=request, capture_output=True, timeout=timeout, check=False,
    )


result = run_console_job(
    [sys.executable, "-c", "import sys; print(sys.stdin.readline().strip()); "
     "print('diagnostic', file=sys.stderr); sys.exit(7)"],
    b"sample\n",
)
assert (result.stdout.splitlines(), result.stderr.splitlines(), result.returncode) == (
    [b"sample"], [b"diagnostic"], 7,
)
```

For no input, pass `b""` for immediate EOF, or use `stdin=subprocess.DEVNULL` instead of `input`. Redirect large stdout and
stderr to separate private files. Record the owner, process/handle, output paths, deadline and retrieval/cleanup plan. Check
completion and status, not just that the launch returned. On timeout the example kills and waits only for its **direct** child;
record `TimeoutExpired` and any partial output separately from a completed exit. If jobs launch helpers, arrange owned-tree
cleanup before launch (e.g. a Windows Job Object or explicit tracking and reaping of owned children); a direct-child timeout
is not tree cleanup. Use bounded waits and stop only processes you own. Keep evidence until handoff is verified.

On this host keep the light Git checkout on NTFS at `C:\repos\enso-nihongo` and its dedicated worktrees on C:. Keep large
review packets, persistent build results and emulator/ADB images on D: outside Git; leave existing D: Android/ADB artifacts
in place. For file-backed Windows build/test scratch, give the job a short, owned NTFS directory on C: via `TEMP` and `TMP`.
If a JVM uses a different temp path, set `-Djava.io.tmpdir` for the actual JVM process that needs it and verify the effective
path. Scope these settings to the job and its children, not user or system environment; don't reuse a daemon with stale
settings. In the PR #206 pilot, SQLite open failures with exFAT scratch cleared on NTFS. Preserve needed results on D: and
remove only the job's scratch after its processes exit. Remove only owned, clean worktrees you no longer need, after
preserving evidence.

The window source reported in #209 is unverified. A console association does not establish whether a window is visible;
a console-attachment probe neither reproduces that report nor measures desktop window visibility.

## Gotchas

- Keep navigation caches bounded and tagged by the selected repository/branch; use Room invalidations, not full-row
  queries as change signals. Home counts are not session-start input. Launch, first-cache entry and workers share
  the automatic sync interval; explicit Retry/Sync now and candidate validation must remain available.


- Word fresh-intake affinity (#170) uses source-scoped `wordMeaningUnlocked` and distinct written ideographs, not word `kanji` metadata.
  Keep Reading selections ahead of weighting, extra practice unweighted, and null/uniform-weight RNG sequences unchanged.

- **C2 shadow policy:** `docs/C2-POLICIES.md` records owner-approved `c7d0`, including the full
  #165 amendment. The registry holds owner approval revision n=1 (Grammar and Counters) for
  `main` at content `568514ee` (`ar` = 1, #165 comment 7489844620): never invent approvals, and add one
  only with a reviewed `:core:conceptReview` artifact plus its listing/review in `docs/concept-reviews/`
  (`ConceptRegistryTest` checks coverage). C2 dates are UTC (local day only for learner limits).
  The applied mode failed its sanity bar and its setting was dropped (#165); keep `da` = 0. Preserve retained-history/clock limitations and
  unchanged live schedules and gates. Capture `mv` resolves with the durable `accepted_source` branch, not head-matched
  `provenance()` (null for default selections: ordinary sync records no accepted head); unit fakes missed this, the emulator did not.
- Crash reports are written before delegation and mirrored best-effort to app-owned MediaStore Downloads on Android 10+.
  Repeated native startup probes need `am start -S`: otherwise an existing top activity can receive the intent without
  recreating the provider, so repeated starts do not prove repeated crashes.
- Experimental Reading used Room 22, 23 and 24 on a separate branch. Main's 25 preserves the recorded v22 Reading
  tables and metadata; reconcile the branch's later schemas explicitly rather than reusing version numbers or dropping data.
  Use the non-deleting corruption handlers for both read-only SQLite inspection and Room: Android's defaults can delete corrupt files.
  The phone's other v22 identity came from an uncommitted queued-learning build based on `10d98d0`: v21 plus `learning_queue`.
  Preserve that unmanaged table and its index, and gate its migration by identity plus Room's transactional schema validation.
- JLPT kanji selectors share `kanji-jlpt` state but retain exact-level new-card eligibility in all three modes,
  including extra practice. Preserve legacy level logs for unlock/pacing and never borrow higher-level cards to pad a JLPT session.

- Kanji meaning feedback for wrong and unknown answers formats both the character and its meaning; exercise both branches in EN/RU.

- Kanji meaning exclusions must reach both ordinary and borrowed-padding `QuizCard` mappings and both slim DAO
  projections. Native733's filtered N1 pool exposed 剰/冗 despite unique titles and curated distractors.
  Resolve references after duplicate-title rejection, and keep the meaning epoch separate from the reading epoch.

- **EN/RU language/source implementation:** follow the [shared implementation plan](https://github.com/stop-cran/learning-japanese-ru/blob/main/docs/IMPLEMENTATION-PLAN.md).
  Custom-source edits are pending candidates until the exact package has been downloaded, parsed and verified; stale or cancelled
  completions cannot activate them. The canonical owner/repository has a stable base language across branches. New EN schema-1
  packages must remain compatible with the released EN reader, while schema-2 RU must fail closed there. Legacy metadata absence
  means EN/ja only. Use actual exported EN and reviewed RU archives for the parser and native gates; synthetic fixtures cannot
  prove compatibility or delivered lessons. UI/content mismatch must block ordinary browsing rather than silently show EN lessons
  under Russian. The ordinary RU default branch is rollout-gated; `ru-pilot-a` is the named official-source
  exception. Later cohorts use an explicitly authorized controlled test source rather than weakening that gate.
- **Locale and live sessions:** API 33+ uses Android per-app locales; API 29–32 use `AppLocale.wrap` and Activity recreation.
  Reconcile System on return from Android Settings, but never replace a custom repository with a language default. Active exercise
  and Listening routes retain their captured source; session article routes must preserve that source and must not become
  standalone language-mismatch bypasses after process death.
- Candidate acceptance is a single `ContentSync`-serialized protocol: begin/cancel/validate/accept must use its lock, Room commits
  the candidate cache plus durable accepted-source metadata together, and SharedPreferences is only mirrored after commit.
  Startup may repair only a still-matching pending token. Keep ordinary RU-default entry gated even when canonical-source cache
  data from the explicit pilot branch exists. A mismatch bypass requires a persisted, currently registered exercise capture;
  Practice More creates a fresh route and must pass source/language admission again.
- Protect every cache writer, not only candidate acceptance: an ordinary sync request may have captured branch A before waiting
  for the `ContentSync` mutex. Recheck the selected source and durable accepted branch under serialization and again inside the
  Room replacement transaction; otherwise a queued worker/coordinator request can replace an accepted same-repository branch.
  Keep review rows and the independent Kana source untouched by content replacement.
- Intentional built-in default/language transitions are also cache-authority writes. Route `setAppLanguage`, System-on-return and
  confirmed default replacement through `ContentSync`'s serialized authority protocol; update the durable selected branch before
  mirroring preferences, and recover a committed transition after process death. Do not retain obsolete accepted-branch authority
  that can permanently reject sync for the intentionally selected default. Direct preference setters are only setup/test helpers.
- Every approved language choice, including System versus explicit English on the same repository, branch and effective language,
  must persist its intent marker. Mirror preferences before acknowledging the exact marker; startup recovery must not overwrite a
  newer mirrored choice. Apply the Android per-app locale inside the serialized selection operation, and on recovery force-align
  platform locales (including clearing explicit locales for System) before acknowledging.
- Route exemptions are capture- and source-specific: the registry records a source only after the study-start write succeeds.
  Apply locale/rollout admission to every fresh typed Draw route, including Practice More; only the already registered route may
  finish under its captured source. Never treat a legacy/typed route family or a reused route shape as a capture.
- Inspect manifest root keys before JSON-object decoding so duplicate or escaped-equivalent contract keys fail closed. At Grammar
  presentation boundaries, carry typed scope values and diagnostic IDs/arguments into localized templates; do not interpolate
  core English scope labels or render raw evidence diagnostics. Keep diagnostic meaning and event identity. Candidate validation
  busy-state cleanup must use generation/job ownership so rejected work can be retried without editing the form. Persist candidate
  status as typed message IDs, render in the current locale, and save terminal acceptance before applying a locale that may
  recreate the Activity; migrate older saved strings and clear checking only when no pending candidate remains. Long localized Settings
  chips/actions should wrap with 8 dp row and column gaps rather than squeeze or truncate labels, preserving callbacks and gates.
  Save custom-source replacement confirmation before `AppLocale.apply`, too: on older Android, its platform callback
  recreates the Activity before the suspending Room acknowledgement returns, so post-apply UI assignments can be lost.
  `SettingsLocalizationUiTest` models cancellation at that callback and restores saved state to verify both Keep and Use default;
  do not bypass durable language-intent markers for an already-selected language to avoid recreation.
  Align the visible repository/branch draft with a language-driven default-source replacement, preserving drafts when
  the selected source is unchanged; otherwise a later Save can silently reselect the previous source.
  Recovery, stale preview and expired-consent notices are learner-facing localization surfaces too; model their distinctions as
  typed messages and localize them at the actual Practice renderer rather than exposing ViewModel strings.
  Map producer-owned unlock-rule hints through the rule's existing resource mapping; a normal
  learning prerequisite must not fall through to a repository-unavailable diagnosis. Composed voice notices receive complete
  localized reason sentences, so the wrapper must not append another full stop.
  Keep already localized Word-mode prerequisite copy in ModeRow's localizedReason override, not a new
  legacy Locked.reason; format prerequisite directions with localized mode resources, not core English labels.
  Native7's valid-but-locked RU word pool otherwise showed content-recovery advice instead of its learning prerequisite
  (Android #127, comment 6617308178). Preserve the original state and gates.
  Localize canonical Word type/tag hints at the prompt renderer without rewriting persisted classification IDs.
  Native8 exposed `noun · nature` below a Russian Type caption; cover the adopted cohort's visible metadata vocabulary,
  retaining origin-tag suppression and as-authored custom labels. Pilot B introduced 18 more canonical tags;
  its real-composable red/green regression extends the resource mapping from 14 to 32 without changing content
  IDs or gates (Android #128). Check each new cohort's hints across EN/RU/EN; unknown custom labels remain
  as authored in that source's base language.
  Resolve UI captions in the composed locale, not `Services.context`/application resources. If a localized caption is
  captured by `produceState` or a similar long-lived effect, include it in the effect keys. Pilot B's real counter
  reference stayed English despite an existing RU resource; the same-source EN/RU/EN regression covers both mechanisms.
  Verify earned gates from actual phase/reps/stability, not “two correct answers”: Pilot B's same-day second answer
  reached only 1.41 days of stability, below the two-day Word gate. Ordinary extra practice may earn readiness;
  counter suffix typing still requires two distinct practice days. Do not alter clocks, state or gates to complete a matrix.
  Shell `input text` can fail to map Japanese Unicode to key events even with a focused field and visible IME;
  that is not proof of an app focus defect or of a keyboard's language support. Capture actual focus/IME before
  a disclosed input-only helper, and keep its successful input separate from keyboard-capability evidence.
  `am instrument` can return ADB exit 0 with `INSTRUMENTATION_CODE: 0` and a helper failure. Assert the helper's
  success result, not only the shell exit code; retain failed attempts and settle/capture focus before retrying input.
- **Resource formatting:** Android may trim trailing spaces from string resources. Use `%1$s`/`%2$s` arguments (and localized
  plural resources) for separators and punctuation. Check both locales for duplicate IDs and placeholder/plural parity.
  Home help geometry tests need Robolectric native graphics and the real Page padding. For button labels, compare actual
  line bounds and complete, non-ellipsized text: `hasVisualOverflow` can flag a wider paragraph allocation even when glyphs fit.
- **Method findings during localization:** reproduce and adjudicate failures before changing app behavior (the API-29
  autofocus test host needed manifest resize, not a production layout rewrite). In the same fix batch, record reusable
  verified mechanisms in the relevant app/content instructions with the finding/evidence; correct/review code and run
  affected tests. Amend the shared plan if dependencies change. Do not add speculative rules or force a finding quota.
  Emit each native command/output/error/status record atomically, or use separate logs per concurrent device.
  Native9 shared-file line appends damaged eighteen record boundaries and left extra unassignable status markers
  (Android #127, comment 6618617092). Total exit-marker counts do not prove per-command completeness:
  preserve damaged originals, exclude ambiguous records from acceptance, and rerun only affected critical evidence.
  Pass PowerShell argument arrays by name and reject empty native argument lists before launch; repeated identical
  usage/binding failures are not boot delays. Keep commands requiring device confirmation asynchronous until
  the fresh dialog is confirmed, then await completion and verify its artifact. Native10 waited for ADB backup
  to finish before confirming: its token had already expired, leaving a zero-byte file, not a platform-backup
  capability finding (Android #127, comment 6619212791).
  A serial/port is not an AVD identity: before app commands, verify the scoped emulator's AVD name and API.
  Native12 found an unrelated API35 AVD at its assigned API29 port and correctly stopped before install.
  Never stop or use that foreign AVD; authorize a free console/ADB port pair for the same owned AVD instead.
  Use `-s` for every device command and retain real before/after fingerprint rows, not reconstructed expected values.
  After scrolling or changing text scale, derive taps from the current hierarchy, not a filename or remembered position.
  Native12b's first Russian-labelled tap actually selected Spaced same day; it was corrected to Next day before further
  checks, without study answers. Disclose the mistake and correction. Restoring an effective default may materialize a
  preference (NextDay or font scale 1.0) that was previously unset; compare both raw values and effective behavior.
  Bind GitHub test-source writes to an operation-local owner credential and verify that login/repository permission
  before native execution; the default CLI account's denied push is not proof that the owner's stored credential
  is unavailable. Native13 stopped those checks under the wrong account; parent owner preflight succeeded
  (Android #127, comment 6626137486). Cleanup verification must check exact task-created paths on the scoped device:
  Native13's unscoped `find .` traversed the device filesystem and failed, so it did not prove task-file absence.
  An empty AVD-name property with exit0 is not identification; use the scoped emulator-console name and require
  the expected nonempty value before app commands. `adb emu avd name` also returns a separate `OK` line: compare
  its first trimmed line, not the whole PowerShell array. Native14's launch metadata names the owned AVD, but its property
  probe was empty. A Checking frame or configured network delay also does not prove interrupted validation:
  Native14's post-stop Room authority already accepted the candidate. Verify pre-acceptance state and actual request
  blocking before claiming pending-candidate recovery (Android #127, comment 6626796021).
  Native15 resolves that boundary on the owned userdebug AVD: temporary UID-only IPv4/IPv6 HTTPS rules show
  actual dropped packets, a fresh durable candidate token and Checking before force-stop at1.85 seconds.
  Post-stop Room and the entire DB/WAL/SHM archive remain unchanged; relaunch abandons the pending token.
  Fault controls must target only the test app, restore both complete rule sets exactly, and never modify host
  networking or another device. This proves pre-acceptance interruption, not mid-body/post-commit/pre-ack death.
  Evidence: Android #127, comment 6627649546; no study answers or database/authority fixtures were added.
- **Detekt callback formatting:** a semicolon-packed Settings callback (`if (changed) cancelCandidate(); value = next`)
  produced `EmptyElseBlock` findings at the `if`. Expanding the conditional into braces and placing the assignment on its own
  line cleared both findings without changing transition behavior.
- **Edge-to-edge on API 35:** content draws under the status/navigation bars; a button there is visible but untouchable. Every screen goes
  through `ui/Page`, which applies `statusBarsPadding`/`navigationBarsPadding` and a scroll container. Don't build screens without it.
- **Keyboard on older Android:** keep `MainActivity`'s `adjustResize` and use `Page(ime = true)` for text entry. Pre-Android 11 needs
  resize mode for edge-to-edge IME insets; default panning clips short exercises without creating a scroll range. Search pickers with
  bounded nested lists need it too: check that the final search result is selectable without dismissing the keyboard. Check API 29 and 35.
  Type-in quiz autofocus tests must assert field focus and a settled visible IME before tapping the field; existing click-first checks
  hid Kana's missing focus request. Scope focus effects to question entry, not draft changes, so dismissal remains respected.
  The debug test host also needs manifest `adjustResize`: setting it only after launch still panned on API 29.
- **System back:** `BackHandler` in `AppNav` pops the route stack; without it back closes the app.
- Stateful Back callbacks must be lambdas, not references to local functions capturing snapshots.
  Function-reference equality can hide changed captures from `rememberUpdatedState`, retaining a null loading row.
  Exercise Android key dispatch after asynchronous loading, feedback and nested article navigation.
- **Screen state across navigation:** `AppNav` composes only the top route, wrapped in `SaveableStateProvider` keyed by typed entry ID
  or legacy stack position/route (logical target for consolidated Grammar details); `pop()` removes the state. Without the holder, search/scroll is
  lost when another screen is pushed. Lists that must keep scroll use an explicit `rememberLazyListState()`.
- An asynchronous screen's short loading body can clamp a restored `ScrollState` to zero before real content arrives.
  Keep the same `Page` call but disable its scrolling while loading; test a measured loading frame on Back and process restoration,
  not only an isolated diagram/list saver. A conditional Ready subtree also unregisters its saveable values when it disappears:
  give its non-consent browser/evidence state a holder that survives loading, and keep exception consent outside that saved subtree.
  Exercise a rendered Start-loading frame before both stale-preview and fresh-session returns, with nonzero pan/list offsets.
- **ViewModel scope:** typed Draw/document entries provide route-owned stores/lifecycles, retained across coverage/rotation and cleared
  on removal. Other legacy families still use Activity-scoped, route-keyed VMs; their fresh session keys and explicit leave callbacks
  remain required until migrated. `AppDestination` is the typed/legacy adapter; do not add another authoritative back stack.
- **Live routing:** `MainActivity.kt` owns route dispatch and restoration; feature route helpers define argument contracts.
  Use those implementations rather than a duplicated route roster. `docs/DESIGN.md` owns the behavioral rationale.
- Source-bound docs encode source/path and optional captured Grammar topic separately. Never resolve a session's reference context
  from later settings/content. Contents jumps use real lazy indices, including leading items, and must not rerun on nested Back.
- Reading admission belongs to the exact retained source/text/hash route, not every route to a saved text.
  Captured word bodies use separate capture-keyed Room rows; never pack a large vocabulary's bodies
  into one CursorWindow row. Migrate older aggregates using bounded SQL slices before decoding.
  Verify the durable capture before restoring its locale exception or onward reading-document links. Keep reader list state
  outside the captured-card conditional and its holder across Loading; serialize position/furigana/completion writes.
  Chunk long vocabulary-reference queries below SQLite's portable 999-bind limit (the source parameter also counts).
  Select a newly added regression by its exact method at least once: Kotlin permits an annotated local function that JUnit
  never discovers, so an otherwise green class run can omit it. Test files can hold several classes: Kana-note/entry sync
  cases in `ContentSyncTest.kt` belong to `KanjiReadingSyncTest`, so `--tests ContentSyncTest` skips them; check XML names.
- Advancing a shared parser epoch must not hide still-valid rows retained by an earlier epoch while an offline cache awaits
  reimport. Article features gate on the oldest epoch whose rows are still valid (`KANA_NOTE_PARSER_EPOCH`,
  `ARTICLE_ENTRY_PARSER_EPOCH`); raise it when a fix invalidates older rows. Refresh uses `ARTICLE_PARSER_EPOCH` (#194).
- **Manifest hashes** are computed over LF-normalised bytes (`tools/build_manifest.py` in the content repo and `ContentParser.sha256`). Keep
  both in sync, otherwise files fail with "hash mismatch" on Windows checkouts with CRLF.
- Raw stroke provenance is separate from normalized manifest hashes: verify the actual public export against frozen source
  Git blobs when claiming byte-identical assets. Commit/branch codeload ZIPs can have different root prefixes and ZIP hashes
  despite identical file bodies; pin the exact endpoint/hash and never present a desktop fetch as native download evidence.
- Named word scenes use the separate manifest `scenes` map, never `files` (older clients discard that folder). A declared bad catalog
  disables quiz eligibility rather than synthesizing a legacy fallback. Graded image questions use predecoded, hash-checked snapshots;
  `DocRoute` owns live article image loading; `WordImage` only renders its result. Scene IDs must never become SRS keys.
- Image cache rows use the basename (`name.webp`), while article references use `images/name.webp`; native gallery fixtures must
  match that key and wait for the asynchronously decoded image, not merely for surrounding article text.
- Markdown links are file-relative: a word links to `../articles/name.md`, not `articles/name.md`, which is rejected as a nested path.
- Word reading help uses a per-run transactional word/scene/kanji snapshot and the selected vocabulary deck's cumulative level.
  Japanese choices already show kana: highlight only, never nest a help action in an answer button. Reading/typing get no answer-revealing aid.
- Word `typing_hint` (#153) renders only in Words → Type (`WordTypingHint`), never in the shared `WordQuizPrompt`: EnToJp shows the
  same title/tags beside 搾る/絞る-style choices, so a hint or tag there leaks the answer. Word header keys must stay plain single-line
  entries; a block value fails the whole file through `FrontMatter`, while invalid single-line hints drop only the hint.
  `typing_alternatives` is separate exact-answer metadata scoped to the owning Type prompt; it is authored by explicit word ID, never
  inferred or made reciprocal/transitive, and credits only the asked word. Resolve declared peers from the source snapshot, not
  just the selected deck: すこし for ちょっと recalls 少し but not its spelling. Test distinct readings; a shared reading can mask
  a missing peer lookup. Its strict list parsing skips malformed words and dangling
  references cascade through the retained snapshot. Room v28 stores alternatives while preserving v27 hints. Advance
  `ContentParser.WORD_PARSER_EPOCH` when newly retained word metadata must be reimported from an unchanged revision.
- Word Reading requires an ideograph in the written word, not just different spelling/reading or nonempty kanji metadata.
  Use the shared code-point-aware `hasReadingToLearn` filter for all admission paths; retain excluded kana-only words' saved progress.
- Word unlock counts reuse `WordQueues.eligible`, not queue length (which is budget/due constrained). Review phase, repetition count
  and stability all matter; started modes remain eligible. Candidate-pool size is not the unlocked-target count.
- Large word text must not inherit body line height: use proportional spacing and renderer-based fitting, with readable wrapping at the
  size floor. Preserve annotated reading links and test their bold metrics/clicks under narrow widths and enlarged text.
- Reading ruby uses actual-paint-relative em reserves and natural paragraph height. Compose 1.9.2's SP placeholder backend is
  linear, unlike API-35 large-font conversion; fixed line height can override ruby ascent. Test real-density 1x/2x child/glyph
  fit, varied long readings and complete text, not only placeholder rectangles or `hasVisualOverflow`'s allocation-width flag.
  Keep the reader's furigana control out of the Back/title width budget and inspect actual native images separately.
  Baseline equality needs the measured base baseline, not its box bottom: CJK fallback descent can differ from the
  paragraph font even with TextBottom. Reserve that descent in the metric span too, and check full child containment
  and next-line non-overlap alongside baseline equality at large fonts; a baseline-only fix can overflow below the line.
  Native 2x wrapping also exposed kana-link hit rectangles intercepting neighbouring ruby: verify actual exact-word
  touches (base, ruby and descent), hidden-reading taps and drag-to-scroll, not just direct semantics callbacks.
- Level chips use bare N5-N1/All labels; explain cumulative versus exact scope outside the shared `LevelFilter` row.
  Never infer membership or saved identity from a chip's text or position; concise labels do not unify scope semantics.
- Advancement recommendations use exact-level per-skill solid states plus two successful same-key reviews at least 24 hours apart;
  visible progress alone is not proof of spaced evidence. Dismissals are source/section/level-scoped.
- Progress fill for a cumulative level chip is computed from its exact authored-level inventory and that section's own
  persisted skill states, not the current cumulative queue. Keep each skill's evidence separate, exclude unclassified items
  from exact JLPT levels, and do not treat empty/due-free queues or transient answers as durable progress.
- Kanji exact-level progress follows a unique `jlpt-nN` membership tag, matching `Stacks` selectors; conflicting or absent
  level tags remain unclassified even if other fields suggest a level.
- Native browser tests must reveal the outer Page's chip row/list before scrolling the inner viewport.
  Returning from a vocabulary article restores its lookup dialog; close that dialog before testing question controls.
- Candidate Grammar chapters can span several article sets. Derive expected membership from the catalog and authored groups;
  select the exercised group from the requested set. Seed a disclosed due item on the disposable source when a linked alternative
  must appear first; shuffled fresh intake is not a deterministic coverage guarantee.
- Built-in Kana intake counts first recorded practice per script/kana/mode, matching its per-mode new queues.
  Keep this exception source-scoped; other sections retain their existing item/reading accounting.
- Daily-count copy must distinguish the Kana pool from the selected-repository pool, and allowance ceilings from eligible opportunities.
  Listening's extra introduction/time ceilings are not a third pool; unintroduced scored encounters can reserve repository slots before answers.
- **Content is untrusted.** Parse defensively, skip bad files instead of failing the sync, never render raw HTML, cap archive sizes.
- First-import readiness is separate from completed empty DB observations. Gate repository entry UI, not captured
  Listening recovery; test actual section controls and both cache-loading and section-projection restoration frames.
- Home calculations capture source/branch, selections, preferences, one Clock instant and its zone. Keep heavy projection outside
  composition; ticks must update allowances, local-day/week calculations and N4 dismissal expiry. Unexpected failures propagate.
  Focus cutoff initialization is a repository-owned write, not pure presentation. Do not revive cancelled selections.
- Submit Settings/launch/Home sync through the application coordinator, not screen/Activity jobs. Ordinary Home Retry and
  forced Settings Sync now must not read, consume or reset the automatic-attempt timestamp. Ordinary Retry still honors
  the separate offline archive fallback limit and bad-content/shrink protections. Do not coalesce across an intervening
  branch replacement. Periodic work shares the automatic interval but keeps its execution-time source and cancellation.
  Shared diagnostics remain source/branch-bound, including queued and interrupted work.
  Save local repository validation errors with the form, so rotation cannot replace an invalid saved URL's error with old sync success.
  Keep failure retryability in saved status without treating every non-retryable result as permanent or disabling manual sync.
  Remap saved validation errors such as invalid repository URLs through the current locale without clearing the actual error.
  Candidate acceptance failures remain failures even when the selected repository/branch already matches; source equality alone
  is not evidence that the candidate import succeeded. Keep a candidate terminal notice ahead of an older same-source completed
  sync, but let a newer source-bound coordinator activity revision supersede it, even when the new result is equal.
  Pair saved candidate activity revisions with the coordinator's process epoch: counters from a previous process cannot
  outrank new activity, even if their numbers coincide. Clearing pending must not rebind or redate a terminal notice.
  Gate all candidate UI/locale completions by foreground generation and pending-token ownership, including successful
  same-source completions. Failed acceptance clears only its own pending token, preserving the selected cache and newer work.
  Catch operational failures around launch preflight as well as import; one failed request must not shut down the queue.
  Engine activity revisions are per-source observation identity: equal results from a later periodic attempt must supersede an old
  coordinator fallback even if the observer never sees the intervening Running state. Cancellation still propagates.
- N2 nearly exhausted entry headroom while byte budgets still passed. Count directories/skipped ZIP entries and coordinate the content
  publishing guard with `SafeZip` (see `docs/DESIGN.md`); more entry capacity does not relax byte limits or upgrade installed APKs.
  Complete-archive integration fixtures must honor Git `export-ignore` too, rather than zip contributor evidence that never ships.
- Sync stages wanted archive files on disk (`ContentStaging`, #148) and parses through a read-through map; enforce limits in
  `SafeZip.scan` on streamed bytes, and call `verifyReads()` after parsing and again inside the Room replacement transaction so
  disk read failures fail the import instead of becoming tolerated per-file problems. Staging (`StagedContent`) must stay open
  until `replaceContent` has read the lazy media, then close (candidates: on accept/cancel/rejection). Truncating only a ZIP's
  central directory still imports (`ZipInputStream` reads local headers); test malformed archives by cutting entry data.
- Indexed package sets (#149, `ContentFetcher`) are tried before the archive whenever a head commit is known. Every sync test
  fake must answer unpublished `releases/download/` and `raw.githubusercontent.com` URLs with 404 (`FakeHttp.published`,
  androidTest `UnpublishedPackages.kt`), or the fetch fails instead of falling back. The parser drops unreferenced images, so an
  image-bytes assertion needs a word/scene referencing it. `PackageSetFixture` uses fixed ZIP entry times so an unchanged
  package is byte-identical across commits (blob-reuse tests depend on it).
  Indexed limits (512 MiB set, 40 MiB per package; `docs/DESIGN.md`) are separate from the unchanged ZIP caps (48/64 MiB, 20,000
  entries); never route indexed snapshots through `SafeZip`'s totals. On a device, logcat tag `ContentFetcher` prints
  `Indexed set <repo>@<sha>: N packages verified, R reused` or `Archive fallback for ...`. No UI forces a sync, and Ordinary/Launch
  skip an unchanged head: to observe same-head blob reuse on an emulator, force-stop and remove only the `sha:<repo>@<branch>` key
  from `shared_prefs/settings.xml`, then Settings > Save & sync. Real-release acceptance: download the `content-<sha>` assets and
  that commit's `manifest.json`, then set `KANJI_CARDS_PACKAGE_SET`/`KANJI_CARDS_PACKAGE_MANIFEST` for `IndexedSnapshotImportTest`.
- Real-corpus fixtures share `PublishableContentFixture`: use NUL-delimited Git publication selection and reject excluded manifest
  dependencies before loading the corpus. Walking all non-`.git` files retained 1.56 GiB of contributor evidence and exhausted a
  2 GiB test heap (#130); preserve that evidence in Git rather than deleting it or raising heap limits as documentation grows.
- Sync diagnostics are not rejected-card counts: optional metadata warnings keep their owning cards.
  Report distinct rejected files with explicit units, and count retained Listening catalogs from the accepted cache, excluding unsupported placeholders.
- Counter reading metadata belongs to the displayed canonical phrase, not every counter in legacy `kana`.
  Whole-expression modes use narrow authored-answer matching, never legacy numeral arithmetic (十十 must not become 二十).
  Keep v2 files separate from v1, advance the source-scoped counter parser epoch for newly retained metadata,
  and distinguish the shared allowance from summed per-mode new opportunities. Counter Home summaries show
  `min(remaining shared allowance, summed eligible per-mode new)`; a positive allowance alone is not available work.
  Intersect counter level and group against the source once; sequential source-restoring filters can silently undo
  the first restriction. Retain foreign reverse-choice references without adding them to scoped queues.
  Native cumulative-scope fixtures must retain easier content and isolate target-level questions with test-only due states.
  Mount the real CountersPage to verify chip-to-route entry; a direct quiz mount cannot prove that handoff.
  For target-level extra continuation, await the persisted session end marker, then make a reviewed target due in the test DB:
  upcoming items rank by relative urgency with noise, so far-future easier cards can still precede freshly reviewed targets.
  Native home-entry tests must await the matching rendered mode action as well as refreshed counts; a count-only wait
  followed by a one-shot action lookup intermittently missed the N3 reverse Start action on API 35.
  Typed native fixtures must mirror edge-to-edge/adjustResize, await a visible settled IME, and measure both controls above it.
  Compose idleness and a keyboard-named screenshot do not prove this; at 200% font, wait for the same question's feedback
  only after a real control touch, not an immediate off-thread ViewModel cast.
- Grammar additional correct choices are authored, not derived from typed spellings. Use the captured presentation for grading,
  both correct highlights, rationales and response export; bind callbacks to its instance because different exercises can reuse IDs.
  Advance `ContentParser.GRAMMAR_PARSER_EPOCH` for newly retained Grammar metadata, not the historical level/group readiness thresholds.
- Grammar blanks can hold a whole sentence or response label, not only a construction fragment. Keep global answer instructions
  neutral; #74 fixed a native prohibition that contradicted valid whole-sentence tasks. The existing typing cap counts 80 UTF-16 units.
- Grammar's Page key uses immutable question/answer state, not the typed draft, so checking resets to the outcome without resetting
  scrolling on each keystroke. Keep that key inside the session's saveable holder to retain the feedback offset on article Back.
- Grammar roadmap catalog errors stay separate from `grammarProblem`: a navigation-only failure must not block valid lessons.
  An authored group without a chapter is not an unowned compatibility group. A valid leaf DAG can collapse into a chapter cycle;
  validate both graphs without deleting true prerequisites or inventing an "Ungrouped" prerequisite chapter.
- Roadmap diagrams measure a finite viewport and cull cards, not a world-sized layout that can overflow Compose constraints on
  large forks. Keep placement independent of progress/filter state, and preserve unknown level counts as unknown until sync.
  Adjacent two-axis `scrollable` modifiers install their own accessibility actions: put the combined scroll semantics before
  them, and exercise both `ScrollBy` and `ScrollByOffset` as well as touch drags and restoration. Touch-only checks missed this.
- Targeted Grammar practice must use `targetedNew`, not the whole-group guided lock or ungated ordinary `extraIds`.
  Compare complete accepted previews at Start, not only a repository version: changed questions, membership or restrictions expire consent.
  Targeted continuation and process recovery retain the logical source/branch/target but create a fresh route and unapproved preview.
  Validate cached exercises before building virtual compatibility groups, which assume valid construction/relationship references.
- A stable details key is not a session identity. Replacing a targeted batch must cancel the old registered ViewModel, create a
  fresh UUID, and key exception consent separately from preserved page/list/pan state. `rememberSaveable` inputs alone do not
  validate restored consent across process recreation. Exercise both unchanged rotation and a fresh route with identical membership.
  Preview refresh success and error paths must both check that the pending preview is still current before changing UI state.
- When splitting a Compose screen into phase-specific children, the parent's phase discriminator must itself be observable.
  A child observing `ui` does not recompose a parent reading a plain approval field. Test that the real host displays the first
  question after Start, not only that the ViewModel reached a question; the native Grammar flow regression covers this boundary.
- Grammar readiness must agree between live recording and replay of identical canonical history, including equal timestamps.
  Reconcile only provisional grants in that timestamp batch, never earlier milestones; test by deleting derived rows and rebuilding.
  Keep bounded backfill page reads/calculation/writes atomic against live answers; mapping checks alone cannot detect changed evidence.
  Reconcile a delayed timestamp from its original evidence window, not a moving "now minus 21 days" window that can erase valid proof.
  New prerequisite publications use `foundationRequirements`, not legacy `requires`: additive chapters alone do not negotiate old-client gate semantics.
- The real content-import test must independently project additive `foundationRequirements` into expected cached groups and check
  the declared curriculum/leaf-edge provenance. Plain `GrammarSet` deserialization intentionally ignores that transport field;
  comparing it unchanged with imported groups worked only while the real corpus had no new gates.
- **Scheduling telemetry (#165):** write `scheduling_events` only via `SchedulingEventWriter` inside the subject's Room transaction
  (session insert or canonical `review_log` insert); never catch its failure. Non-null `sessionId` must exist in `study_sessions`
  and `(sessionId, seq)` is unique: the analyzer rejects orphans and duplicates. Export v9 adds the member and v10 `scheduling_ledger.json` plus mandatory `eventsTruncated`; update the analyzer
  with every payload/export change. Only approved source/branch/fingerprint starts write `shadow_capture`; other `shadow_concept` rows are `v`.
- **Room:** list columns are joined with `SEP` (`\u001F`); use `joinSep()`/`splitSep()`. `review_log.id` is auto-generated, so pass `0`.
  Chained Room migrations retain the original `user_version` and identity until the entire chain succeeds. Validate
  historical identities against the original version, not an intermediate migration target; preserve queued-v22 extras
  and main's non-deleting corruption factory when adapting the Reading snapshots.
  Kanji quiz-reading columns distinguish NULL (legacy full list) from empty (no questions); never replace empty with full.
  Keep full readings for wrong-option exclusion. The reading parser epoch lives in Room sync metadata and advances in the
  accepted content transaction, not in SharedPreferences; migrations preserve both metadata and every excluded key's history.
  Review state is keyed by (`sourceId` = lower-case `owner/repo`, stack, item, mode). Never key it by title or position; titles are editable.
- **Listening:** persist exposure separately from SRS and retain the captured package/assistance through process recreation.
  Text mode alone does not mean unbound choices: #129 found numbered-picture text in `n4-task-discussion-room`.
  Shuffle only picture-free text on fresh scored guided captures; retain authored numbers and persist the ID order.
  Shared diagnostic/Study rendering must ignore guided permutations; old captures retain authored order.
  Scored Practice more bypasses daily plans, never exposure cooldowns/media checks; reserve extra unseen passages even outside the normal fresh list.
  Only a completed full playback unlocks questions. Technical errors and unscored study never manufacture failure reviews.
  `responseJson` is immutable after submission; feedback playback updates only encounter state/exposure.
  Focus/headphone interruptions must invalidate pending starts, not just active playback. Recover transient media blocks only after
  full playback and current approval/hash verification; invalid cache discovered during start must be blocked outside its rolled-back transaction.
  Key the listening page by phase so answer feedback starts at the result rather than retaining the questions' scroll offset.
  Export-version changes must update `tools/analyze_grammar_progress.py`, not just Kotlin export tests.
  The legacy importer validates every `audio` entry, even unreferenced ones; short new-task clips in that map can
  abort the entire sync when listening is cached. Keep new documents and media in separate namespaces; see the
  adopted `docs/LISTENING-TASKS.md` contract. An unknown task is not corrupt legacy content.
  B's task import has its own Room-stored accepted revision/parser epoch, independent of failed attempts and ordinary sync.
  Do not enable a task renderer merely because its package parses. Shared Listening admission/allowance runs transactionally
  across catalogs; a familiar but never-introduced skill still reserves against other modes. Preserve every owner media pin.
  N4 tasks require schema 2, not relabeled schema 1. Apply source-saved level and browser-format eligibility before
  bounded fresh selection; filtering an already truncated global list starves visible candidates. Keep actionable
  backlog/reservations source-wide, revalidate start scope and never retarget or hide an existing capture.
  Native start acknowledgement must survive coroutine cancellation; clearing a failed stage requires that stage's completion,
  not any successful clip. A partly heard whole replay becomes assistance if abandoned or submitted before completion.
  Consume replay allowance/requested audio assistance only at actual start, not preparation. Persist picture failures before
  rethrowing; only revalidating that captured picture clears its block, independently of audio-stage recovery.
  Cancelling an unstarted seek must retain restart provenance when its position was reset; ordinary resume must not erase that help.
  API-35 codec instrumentation must foreground an activity: a background-only runner cannot acquire target-35 audio focus.
  On this Windows host, SwiftShader crashed the emulator between native cases; host graphics with Vulkan disabled passed.
  New-task renderers share `ListeningTaskEncounterView`/`ListeningTaskViewModel` and the staged coordinator.
  Record preview exposure from clipped visible bounds, not composition: offscreen choices are not seen evidence.
  Commit visible exposure outside the playback-action mutex; a held generic instruction must not delay that durable write.
  Technical-error controls need their own scroll body for landscape/large text; do not leave recovery actions above the scrolling subtree.
  Keep phase-keyed scroll outside article/layout branches; native article Back caught lost nested saved scroll.
  Pause/persist native position before closing the player. A sequence token also stops between-stage continuation.
  Described study is a captured, unscored choice, never an automatic accessibility conversion. Picture accessibility labels
  remain neutral; answer-bearing descriptions belong only to explicit help/feedback/study.
  Check enlarged dialogs with actual system font scaling too; a test-local density override does not scale their separate window.
  Spoken-choice stage headings use captured `optionId` -> authored number, never the stage index or hidden response text.
  Keep three numbered controls auditory until help/feedback. First required choice playback is not targeted replay;
  distinct pulse fixtures test byte/order alignment only, not actual Japanese numbering or listener approval.
  Diagnostic F owns its timeline, not guided grading: omitting a scored item's generic instruction must
  never add fictional completed stages. Preserve responses and cursor atomically; Skip cannot shorten a
  window. Keep section audio focus across silent windows and checkpoint remaining time before restoration
  discards old monotonic deadlines. Feedback replay after process death also needs pending-start recovery.
  Keep timed evidence ahead of auxiliary source/control text so ordinary preview frames do not stall offscreen.
  Key timed evidence by capture and phase, not only its scroll state: unchanged picture geometry may not
  trigger another placement callback. Bind visible callbacks to that rendered capture/generation/phase.
  N4 diagnostics select an exact captured profile, not the cumulative practice scope. Default N4
  freshness excludes scored stories but permits cooled-down examples; retain N5's historical rule.
  Check every eligible N4 timing combination, not one lucky seed. Bind parent/form/result/child level
  and derive UI/export denominators from the capture; omitted new JSON fields still mean historical N5.
  Picture exposure cannot start a worked explanation's clock. Finalized raw results must remain readable
  when media recovery fails; only opening captured feedback needs its media.
  Fixtures and simulated elapsed time never satisfy approved Japanese-media or physical-device acceptance.
- **Quiz semantics:** options are meaning titles and unique by title (one correct answer). Wrong = Again (re-asked after 3 cards),
  right = Good, "I guessed" = Hard. Time-based Easy was dropped: with 4 options a fast answer is often luck.
- Keep Next neutral: feedback precedes retry insertion, and a final item can omit its retry.
  Kana guessing passes `weak`; ordinary Word/Grammar guessing does not itself request reinsertion. Trace-memory steps can also be deferred.
- **Daily new-card budget** counts kanji whose first review log entry is today (`newCardsIntroducedSince`), per mode.
- **FSRS:** weights are the FSRS-5 defaults typed from memory; verify against the official table before relying on exact intervals. Sub-day
  reviews use the short-term stability formula, so same-session re-asks don't inflate stability.
- Compose in a `Column` scope: `Modifier.weight` only works in the matching `Row`/`Column` receiver; `Page`'s content lambda is a `ColumnScope`.

## Tooling gotchas (Windows / PowerShell)

- Fresh content clones need `git -c core.longpaths=true clone ...` for deeply nested contributor evidence.
  An interrupted checkout can leave an existing zero-byte asset: restoring only missing files is insufficient.
  Verify manifest hashes with the parser's per-map raw/LF-normalised rules before treating corpus-test
  failures as content defects (#182).
- Drawing replay's Kanji gate uses current content, not a historical cache; record the content commit and reference
  provenance before claiming parity. The skill documents the mode/gate switches and aggregate report contract (#177).
- Drawing replay must validate and write the same absolute private output path: Gradle init scripts and JavaExec resolve
  relative paths against different working directories. The skill's guard and synthetic regression tests enforce this.
- The opt-in broad Kanji grading sweep (#180) and its Windows content-clone setup are documented in
  [the kanji-synthetic README](../core/src/test/resources/kanji-synthetic/README.md#broad-sweep).
- Run Gradle with `$env:JAVA_HOME` set explicitly; new shells don't inherit it.
- Non-ASCII output from Python/PowerShell needs `$env:PYTHONIOENCODING='utf-8'`.
- `uiautomator dump` can print `ERROR: null root node returned by UiTestAutomationBridge` yet exit successfully and leave old XML behind.
  Require its `UI hierchary dumped to:` success line before trusting/pulling the hierarchy; let the window settle and retry after a failed dump.
  If removing a shared `/sdcard` dump path fails with permission denied, use a unique `/data/local/tmp/<task-tag>.xml` path
  and pull only after the fresh success line; do not treat the inaccessible old path as current evidence.
- The file `create` tool refuses existing files and missing parent directories; create folders first.

## Markdown viewer and extra practice
- `core/markdown` is a small own parser (no library, no HTML). `Links.resolve` only allows `https://` and repo-relative `.md` links into `kanji/`, `words/`, `articles/`; anything else stays plain text. Content is untrusted.
- `ui/MarkdownView` renders blocks; doc links push a `doc:<path>` route (`DocScreen`), so Back returns to the quiz exactly where it was (quiz ViewModel is keyed by its route and survives).
- A linked Compose `Text` has span children. Keep a Markdown list item as one reading stop, but expose a localized custom
  action for each distinct destination when it has multiple links: the merged row has no default click, and TalkBack's
  double-tap on the explored row cannot activate either child span. Test the exported actions and route targets as well as
  ordinary inline taps (#199). Exported-action and inline-tap tests do not replace the real TalkBack check on the synced
  overview; record that result separately. Do not mark `stop-cran/learning-japanese#82` step 7 complete from tests or a
  semantics tree alone. On the emulator, reach TalkBack's Actions control with grouped three-finger swipe-down console
  frames (all pointers in each `event send`); on the focused multi-link row it followed Speech rate in the cycle.
  The list fix does not establish whole-article order (#200). On AVD `M199_Pixel_7` (API 35, TalkBack 15) with content
  `c444fdca` and `articles/japanese-writing-system-overview.md`, both the fixed APK (SHA-256 `1965bf50…`) and a pre-fix
  APK (SHA-256 `f401167c…`) skipped some blocks going forward, some during page auto-scrolls (including plain list
  items) and some without one; the skipped blocks partly differed between the APKs. Both skipped the four standalone linked
  paragraphs in reverse. The cause is unknown; do not cite list results as whole-article order.
- Do not call composable helpers from non-composable lambdas (table rows are a separate `@Composable`).
- Minimum table-column widths must also bound the combined physical row width. Keep the navigable column
  windows for unusually wide tables; an unbounded minimum-width sum can overflow Compose constraints.
- Weekly study days observe persisted `review_log` for the selected source plus built-in Kana. Selected-source
  state-map changes alone miss late Kana writes; rebind the observation on source/local-date/time-zone changes.
- Missing `sync_meta` does not mean an empty source: upgrades can retain usable content. First-load summaries
  wait for a source-bound cache observation and use sync activity scoped to the repository and branch.
- Quiz routes: `quiz:<ts>` (due + new) and `quiz:<ts>:extra` (`QueueBuilder.extra`, max(10, batch size) cards: overdue, unseen, soonest due; a short session is padded by `PracticePadding` with weak learned cards of other stacks, which are recorded in their owner stack via the view model's `owners` map, never the selected one). The ViewModel starts via `ensureStarted(extra)` from `LaunchedEffect`, never in `init`.

- Downloadable Google Fonts (`ui-text-google-fonts`) do NOT work for CJK: the provider serves only the Latin subset, and Compose falls back to the system face silently. Bundle subsetted fonts instead (see README "Fonts").

## Stroke matcher (`core/draw`)
- Kanji single-stroke pairing (#176) uses an exact order-independent assignment; Joined/Broken are objective-improving
  structural insertions with residual re-assignment, not a globally optimal hyperedge cover. Keep assignment penalties
  out of geometric `fitCost` and shape thresholds; the lookalike gate must defer to an actual target top-1 candidate.
- `StrokeMatcher.match(reference, drawn)` is pure Kotlin. It normalises the drawing onto the reference box (per-axis scale, refit on matched strokes), assigns stroke partners by geometry/direction (single, joined, broken candidates), then reports `Reversed`, `WrongOrder` (strokes outside the longest increasing run of reference indexes), `WrongShape`, `Joined`, `Broken`, `Missing`, `Extra`.
- Tolerances are in `MatcherConfig` (fractions of the 109 box). They were tuned only on SIMULATED hands (`StrokeMatcherTest.Hand`), so re-tune with real recorded drawings from a device before trusting them; add them as fixtures.
- `WrongShape` issues carry `faults` from `ShapeDiagnosis` (position, length, angle, curvature) so `describe()` can say e.g. "too low". Describe a position/lean by an unambiguous reference (a lean is named by where the stroke's top is). When two neighbouring strokes are both off, the leftover pairing can name the neighbour; verify against the exported drawing before changing a threshold.
- The matcher does not identify the kanji: similar kanji share strokes. Identity comes from the recognition gate (ML Kit), the matcher only grades strokes.

## Drawing mode
- Grading: `DrawGrader` combines the ML Kit Digital Ink gate (target in top 5 candidates) with `StrokeMatcher`. Clean = Good, recognised with stroke mistakes = Hard, not recognised = Again. If ML Kit is unavailable (`candidates` returns null) it falls back to matcher-only (`match.recognizable`).
- ML Kit `RemoteModelManager.download()` returns `Task<Void>`: success arrives as a null result, so never treat null as failure (this bug showed "model unavailable" while it worked). The model is a one-off download needing network.
- `DrawingPad` consumes pointer events so the screen does not scroll while drawing. Test on the emulator with `adb shell input swipe` (draw order matters).
- Matcher tolerances are tuned on simulated hands only; re-tune with real device fixtures.
- Short reference strokes (dots, ticks) get a looser shape limit (MatcherConfig.shortStrokeBonus, tapering from 15 to 50 units) because real hands vary most there; dotPlacedAndSizedLooselyIsAccepted covers a real 下 dot.
- Drawn strokes are regularised before matching (Douglas-Peucker with MatcherConfig.smoothing = 2% of drawing size, then resampled), so tiny kinks are ignored. Gotcha: after matcher changes reinstall the APK before asking for emulator re-checks.
- shapeLimit is 0.13: real hands drew 亻's slash ~30% short and the 0.10 limit rejected it (shorterSlashIsAccepted). Prefer relaxing shape tolerance over strictness; order, direction and join/break checks stay strict.
- MarkdownView is wrapped in SelectionContainer (copy/search works, links still clickable). The answer overlay shows the regularised drawing (core/draw/Regularize.kt, shared with the matcher).
- The correct-strokes panel is jittered per display (core/draw/Variation.kt: shift, rotation, scale, bow; display only, grading uses the unmodified reference). Follow-up for real variants and rules: issue #1.
- Opt-in drawing log (Settings, off by default): DrawingLog writes nonempty Kanji recall and Kana checks to private files/drawings/.
  Settings > Handwriting data > Export saved drawings saves a ZIP through the document picker on release builds too.
  Records retain raw [x,y,t] canvas pixels/ms, exact unjittered reference in a separate 109-unit space, grader/matcher data and
  Kana script/mode/trace context. Exclude Kana traces from unaided matcher fixtures; keep voiced-mark reference strokes.
  New JSON fields are additive; legacy `kanji` also holds Kana targets. Nothing uploads automatically. See DESIGN.md section 6.
- Kana drawings use `StrokeMatcher.matchComponents` with `KanaReference.compose` (#174): glyphs are matched in their solo frame,
  voicing marks by `MarkJudge` relative to the reference marks with directional tolerance. Review exports, replay drawings and tune
  tolerances with the `drawing-export-review` skill; `KanaComponentMatchTest.KNOWN_GAPS`/`MISNAMED` follow the rule in `docs/DESIGN.md` section 6.
- Emulator gotcha: drawing 'I don't remember' always grades Again, so a session of only give-ups never reaches Done.
- Brushes (`ui/Brush.kt`, setting `Settings.brush`, default Chisel): Dot, Chisel nib, Soft, Ink. Used for the pad, the answer drawing and the reference via `LocalBrush`; sizes are fractions of the canvas width so panels look alike. Width comes from direction (chisel) or position along the stroke (soft/ink); grading always uses the raw points. Gotcha: filled path quads with NonZero cancel where orientations differ, so the chisel normalises quad orientation. Speed/pressure-based width is not implemented (a finger has no pressure; the answer view loses timing after regularising).
- Fast strokes: DrawingPad also keeps change.historical touch samples (denser data for grading). drawBrushStroke runs smoothLongSegments (display only, Catmull-Rom for segments over 1.2% of canvas width); grading always uses the raw points.
- DrawingPad clamps touch points to the pad bounds and clips drawing, so strokes cannot leave the square.
- Browse cards has a mixed search (core/content/CardSearch.kt): kanji, English title words, and readings (katakana folded to hiragana; dots and dashes ignored); exact matches rank first; a katakana query prefers on'yomi and a hiragana query prefers kun'yomi (other kind still matches, lower). Romaji input is not supported yet.

## Review state, sync and release gotchas
- Review state is keyed by (sourceId, stack, kanji, mode); every DAO query takes a stack. Room schema bumps need a migration (see Database.kt).
- Content sync skips the download when the branch head SHA equals the stored one; use force=true to bypass.
- Release signing reads git-ignored keystore.properties; never commit keystores. See docs/RELEASE.md.
- Source files have mixed LF/CRLF line endings; check before multi-line text replacements.
- Word `jlpt` is optional vocabulary metadata, not a kanji-derived value to persist. `inWordStack` applies explicit levels first, then the legacy fallback for null; all queue/progression callers share it. Room v3 keeps IDs/SRS state and clears only sync metadata so previously ignored labels are reimported even from an unchanged revision.
- Kana yōon unlock is per script and mode: both plain components must be in Review at 7+ days of stability; voiced/semi-voiced kana (`KanaCatalog.voicedBase`) need their unvoiced base at 3+ days. Preserve already-started cards and apply the same eligibility filter to queues, quiz distractors, and new-card counts.
- Kana drawing introduces a never-reviewed card with the shared faint numbered reference once per session, then defers it for a from-memory attempt. The trace attempt must not enter SRS history.
- Only omitted word `jlpt` enables fallback: present values must be top-level unquoted integers 1-5. Preserve raw front-matter entries to reject blank/quoted/list values and duplicate or multiline shadowing without changing kanji parsing. Never synthesize level tags; word tags and quiz tag scoring stay independent of `jlpt`.
- `DatabaseMigrationTest` runs Room upgrades/reopen tests on Robolectric native SQLite (API 28), without the content repo or an emulator. Room 2.6 databases are not `Closeable`; close them explicitly in `finally` rather than using Kotlin `use`.
- In view-model tests, a DAO read or a barrier on the underlying executor does not drain Room's separately serialized transaction queue.
  With `UnconfinedTestDispatcher`, enqueue an empty `db.withTransaction {}` after advancing the answer and await it before asserting
  recorded events or their absence (see `GrammarQuizViewModelTest`). This also covers unrecorded successful confirmations without sleeps.
- JUnit coroutine expression-body tests must return `Unit`: use `runBlocking<Unit>` when the last expression is a value-returning
  assertion such as `assertThrows`, or JUnit rejects the whole class before executing any case.
- Robolectric Compose waits on asynchronous Room/ViewModel state must pump the main looper, as in
  `ReadingQuizUiTest.await` and `ListeningAssessmentLifecycleTest.await`. A bare state predicate can stall while a semantics
  query happens to drain the queue; adjudicate that harness difference before changing production coroutine behavior.
