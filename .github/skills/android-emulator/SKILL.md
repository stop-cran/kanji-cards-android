---
name: android-emulator
description: Verify Android UI behavior on an owned emulator or deliver a signed APK over MTP from Windows PowerShell. Includes shared-host storage, build provenance and native evidence checks.
---

# Android emulator and device workflow (Windows, PowerShell)

Return a record of what ran, against which source, APK and device, and what the evidence shows. A phone copy is not an installation.
Use only the assigned build slot, AVD and private output paths. Preserve learning data and failed attempts; never stop another session's emulator.
Default route: check capacity and ownership, bind the build, verify the device, exercise the requested flow, restore state and inventory outputs. Deviations are fine within these boundaries; report what differed and why.

## Storage and shared-host preflight

Before provisioning reviewers, building or booting, run `Get-PSDrive -PSProvider FileSystem | Select-Object Name,Root,Free` (bytes).
Check the volumes for source, outputs, Gradle cache, TEMP and **resolved** AVD targets. For a directory mount point use `Get-Volume -FilePath $existingFile` on a file in that location and check `SizeRemaining`, not free space on the parent drive. Budget for growth using a comparable run; don't start until the chosen workload fits on every identified volume. On this host keep a task's large source/build outputs together on D:; moving images does not free space used by C: worktrees or session state.

Here the normal `%USERPROFILE%\.android\avd\*.avd` entries are junctions to `D:\Copilot\kanji-cards-android\avd`; don't sum both trees. Check `ANDROID_AVD_HOME`, `ANDROID_USER_HOME` and launch arguments for actual roots. Record before/after free bytes, `.ini` names and their `path=` targets, junction targets, sizes/timestamps of task-created images, `%LOCALAPPDATA%\Temp\AndroidEmulator\TMP*.tmp.qcow2` overlays and task logs (emulator stdout/stderr, logcat and Gradle daemon logs under the chosen `GRADLE_USER_HOME\daemon`). Use `Get-ChildItem -LiteralPath` on those directories, `Select-Object Name,Target,Length,LastWriteTime` on the corresponding entries, and sum files under a resolved image directory **once** for logical bytes (not necessarily space recoverable). Note retained evidence and who owns it.

- **Mechanical orphans only:** coordinate a window with no concurrent boot/creation. Before removing an exact `.ini`, resolve `path=` **and any `path.rel=`** in the effective Android user home. All candidate targets must be unambiguously absent on accessible volumes through verified parent paths, with no associated runner. A live alternative, conflicting fields or a broken junction means retain/report. For an exact temp overlay verify it belongs to a finished run and no emulator holds or will reuse it. Check live emulator/QEMU command lines (`Get-CimInstance Win32_Process`, all AVD homes) and open file handles, e.g. Resource Monitor → Associated Handles, immediately before removal. An incomplete process/handle view, offline drive, access denial, old timestamp or stale lock is not proof; leave it alone. Do not delete through junctions or issue wildcard deletes.
- **Owner decision:** task AVDs (including stopped ones), logs, backups and anything holding learning data or evidence. `Pixel_9` holds learning data. Report exact paths and sizes; never wipe an AVD to make room. Preserve abnormal logs for diagnosis. No scheduled job is required by this skill.

## Bind the build before device work

Reserve **one active heavy workload** on this host: finish the heavy build, then run one measured native batch on one AVD at a time. Agree on the slot with other operators; don't use `gradlew --stop` to acquire it. Run targeted tests first, then the prescribed full command once on the final tree; a changed tree requires fresh gates. See [Windows build and test](../../copilot-instructions.md#build-and-test-windows) for the full CI command, corpus and local baseline.

Start from a fresh, task-owned materialization of the named tree, with no inherited build output, hidden index flags or ignored source inputs. Introduce only declared external inputs (e.g. SDK/signing configuration); `git diff` alone cannot establish that precondition. In the block below `$expectedTree` is the full tree ID from the independent review packet (or the selected commit's tree), **not** a value sampled from the current index to make the check pass. Run at the repo root, before building and again when recording the receipt:

```powershell
if ($expectedTree -cnotmatch '^[0-9a-f]{40}$') { throw 'Missing expected Git tree' }
$tree = git write-tree
if ($LASTEXITCODE -ne 0) { throw "write-tree failed: exit $LASTEXITCODE" }
if ($tree -cne $expectedTree) { throw 'Index is not the expected tree' }
git diff --quiet --no-ext-diff --
if ($LASTEXITCODE -eq 1) { throw 'Unstaged changes' }
if ($LASTEXITCODE -ne 0) { throw "diff failed: exit $LASTEXITCODE" }
$extra = git ls-files --others --exclude-standard
if ($LASTEXITCODE -ne 0) { throw "Untracked-file inventory failed: exit $LASTEXITCODE" }
if ($extra) { throw 'Untracked files' }
$ignored = git ls-files --others --ignored --exclude-standard -- app/src core/src
if ($LASTEXITCODE -ne 0) { throw "Ignored-source inventory failed: exit $LASTEXITCODE" }
if ($ignored) { throw 'Unexpected ignored source inputs' }
```

In that guarded, exclusively owned tree, build `.\gradlew.bat :app:assembleDebug` (add `:app:assembleDebugAndroidTest` for instrumentation). Stop on nonzero exit; never reuse an old output after failure. Before install, save a private receipt: HEAD, expected and actual tree, build command/status, SDK and signing configuration used (ignored inputs aren't covered by the tree; no secrets), exact app **and selected test** APK paths, SHA-256 (`Get-FileHash -Algorithm SHA256`) and certificate SHA-256 from the installed SDK build-tools' `apksigner.bat verify --print-certs` (require success and compare against an independently known signer for that variant). `BuildConfig.GIT_SHA` names HEAD, not staged changes. Recheck hashes before use; distinguish build-output hashes from independently verified installed bytes.

## Start the emulator
- Discover rather than assume: `& "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -list-avds` lists registrations in the selected home, not ownership. `Pixel_9` and `Pixel_Tablet` are examples. For creation, use `avdmanager.bat list device -c`: this SDK lists `pixel_7`, not `pixel_9`. An AVD name is not a hardware profile ID.
- Reserve an AVD **and** a free even console port plus its following ADB port with the other operators. Set `$avd`, `$port`, `$serial = "emulator-$port"` and the expected API from that reservation. Launch `& "$env:LOCALAPPDATA\Android\Sdk\emulator\emulator.exe" -avd $avd -port $port -no-snapshot-load -no-snapshot-save` in a separate terminal. If the port/AVD is occupied, stop this attempt, not the occupant.
- `adb devices -l` is discovery only. Before app or input commands, require `adb -s $serial emu avd name`'s **first trimmed line** to equal the expected nonempty name (the final line is `OK`); compare `emu avd path` to the intended resolved image when homes could collide. Require `adb -s $serial shell getprop ro.build.version.sdk` to match and `sys.boot_completed` to return `1`. Bound readiness waits and retain failures. Recheck identity after reconnection and before shutdown.
- An old Quick Boot snapshot can restore older app data as well as stale activity state. `-no-snapshot-save` alone does not prevent
  loading it. Cold-boot with both flags when preserving current data or recovering instrumentation lifecycle/reporting failures.
- Stop **only an emulator you started**, with `adb -s $serial emu kill`; never stop by process name. An empty `adb devices` is not proof that no emulator is starting or holds files.

## Install and launch
- **Before replacement install or first launch on a non-disposable profile**, record platform settings and verify a restorable backup of the stopped app's database, any WAL/SHM
  sidecars and affected preferences. If you cannot, stop or switch to a disposable AVD. A local SQLite reader can checkpoint a backup and remove its sidecars. Restore the coherent snapshot, not a
  mixture with the device's newer WAL. Use `adb -s $serial push` to a named temporary file followed by `run-as ... cp`, then remove the
  temporary file and verify the destination hash and learning counts. Large stdin transfers through `adb shell`/`exec-in`
  have truncated despite exit code 0 on Windows; never accept the command's success alone as a restored database.
  Run `adb -s $serial shell sync` before terminating the emulator, then verify the restored data after a cold boot. An immediate read-back
  can come from the guest's filesystem cache and is not, by itself, proof that restoration survived shutdown.
- Install the receipted APK(s) explicitly with `adb -s $serial install -r $apk` for each exact file. Require exit 0 **and** `Success` for each; stop on ambiguity or failure. Record raw results with the receipt, AVD/API and serial. An old install can still answer `pm path`. Reinstall after matcher or font changes.
- On a fresh cold boot let system startup settle (`sys.boot_completed` plus a responding package manager: `adb -s $serial shell pm path io.github.stopcran.kanji` must list the installed app), then warm-launch once: `adb -s $serial shell monkey -p io.github.stopcran.kanji 1` (without `-c`). Confirm the app reached the expected screen and startup sync settled; record this separately from the measured run. When testing cold startup itself, preserve the first launch as the subject, not a warm result.

## Look at the screen
- Screenshot: choose a fresh private `$png` path; `cmd /d /c "adb -s $serial exec-out screencap -p > ""$png"""` preserves binary data on Windows PowerShell. Check exit status and view the actual image.
- For touches, `adb -s $serial shell wm size` gives the display size. Scale coordinates from the viewed image to the actual display.
- For pixel bounds **outside TalkBack checks**, set `$out` to your existing private evidence directory. Use a fresh name per attempt; a failed dump can exit zero and leave stale XML. Settle the window and retry with new paths, never pull a previous `/sdcard` dump.

  ```powershell
  $xml = $null
  $id = [guid]::NewGuid().ToString('N')
  $remote = "/data/local/tmp/ui-$id.xml"
  $local = Join-Path $out "ui-$id.xml"
  try {
      $result = adb -s $serial shell uiautomator dump $remote
      if ($LASTEXITCODE -ne 0) { throw "Dump failed: exit $LASTEXITCODE" }
      if ("UI hierchary dumped to: $remote" -cnotin @($result | ForEach-Object { $_.Trim() })) { throw 'No fresh hierarchy' }
      adb -s $serial pull $remote $local
      if ($LASTEXITCODE -ne 0) { throw "Pull failed: exit $LASTEXITCODE" }
      $candidate = [xml](Get-Content -LiteralPath $local -Raw -Encoding UTF8 -ErrorAction Stop)
      $rectangle = '^\[-?[0-9]+,-?[0-9]+\]\[-?[0-9]+,-?[0-9]+\]$'
      $bounded = $candidate.SelectNodes('/hierarchy//node[@bounds]') | Where-Object { $_.GetAttribute('bounds') -cmatch $rectangle } | Select-Object -First 1
      if (-not $bounded) { throw 'Missing hierarchy bounds' }
      adb -s $serial shell rm $remote
      if ($LASTEXITCODE -ne 0) { throw "Removal failed: exit $LASTEXITCODE" }
      $xml = $candidate
  } catch {
      throw "Invalid capture $local; check for retained $remote on the verified device. $($_.Exception.Message)"
  }
  ```
- A valid capture need not give usable bounds for **every** node. Locate the intended node in that capture and check its own rectangle; for a tap require right > left, bottom > top and a visible target.
- For IME-inset checks, confirm the screenshot shows a docked keyboard. Gboard's "Write in text fields" mode can instead show a
  floating handwriting toolbar/keyboard with no ordinary bottom inset; temporarily disable it in Gboard settings if necessary,
  then restore its original value. UI hierarchy dumps may still list app nodes covered by the keyboard, so inspect their actual visibility.

## Drive the UI
- Tap: `adb -s $serial shell input tap X Y`. Wait for the destination before the screenshot.
- Draw strokes: `adb -s $serial shell input swipe x1 y1 x2 y2 250` (250 ms), one per stroke in stroke order, 400 ms apart. Direction and order matter for the matcher, so swipe like a person writes. The pad is a canvas, so uiautomator sees nothing inside it.
- Home -> kanji stack -> Drawing "Start" reaches the Draw screen; which kanji appears depends on what is due or new today, so look before drawing.
- State persists (reviews, settings). For first-time flows use a disposable, task-owned AVD, not `pm clear` on an existing learner profile.
- Emulator gotcha: "I don't remember" always grades Again, so a session of only give-ups never reaches Done.

- **Back and scroll:** capture a named anchor's bounds at a demonstrated positive offset; open the link and verify the intended destination *before* pressing Back. Observe the delayed loading frame and compare the same anchor and bounds once content is ready, at unchanged layout/scale. Zero-to-zero or an immediate frame cannot prove restoration across loading; record an unobserved loading phase as a gap.

## TalkBack Actions

For real gesture checks keep TalkBack bound; hierarchy dumps can suppress it. Record the original service, notification permission and verbosity and restore them afterward. In #199, re-enabling TalkBack after notification permission was revoked brought a permission dialog to the front. Check the focused window and handle the dialog within the approved test setup; re-establish focus on the intended row before counting gestures.

On the owned emulator console (localhost at `$port`; authenticate locally, never log the token), explore the multi-link row. To cycle reading controls, swipe **three fingers down**. Use **one `event send` per frame**, not per finger: start slots 0, 1, 2 with distinct tracking IDs, X/Y and pressure, set `BTN_TOUCH:1`, end with `EV_SYN:0:0`. In each movement frame send all three slot/Y updates and one sync; in the release frame end all three tracking IDs (`-1`), set `BTN_TOUCH:0` and sync. Wait for console `OK` for each command. Scale display pixels to the touch device's axis ranges (`adb -s $serial shell getevent -lp`); #199 used 0–32767, not raw screenshot pixels. Separate per-finger frames opened Search instead.

Cycle until TalkBack indicates **Actions** (after Speech rate in #199, not a fixed swipe count), swipe up/down with one finger to select the named link, then double-tap. Verify the destination and Back on each link separately. Record focused labels via screenshots and, when authorized, private scoped VERBOSE `ttsOutput` logs. Log-derived speech is not audible validation; a list result is not whole-article traversal.

## Grammar roadmap stress check
- From the guarded build install both APKs, including `app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk`.
- At default text size, run `adb -s $serial shell am instrument -w -r -e class io.github.stopcran.kanji.ui.GrammarRoadmapPerformanceTest io.github.stopcran.kanji.test/androidx.test.runner.AndroidJUnitRunner`.
  Save raw status, logcat and runner output. Require normal runner termination and the expected summary (`OK (1 test)` here) **and** match each selected class/method to its own `INSTRUMENTATION_STATUS_CODE: 0`. A completed method in a truncated stream is not a completed run. A crash/ANR before any case starts is a failed harness attempt, neither a failed assertion nor a pass. Keep the failed logs, investigate startup and rerun separately on a settled device; never relabel the first run.
- This renders 1,000 synthetic nodes using the production diagram, measures warm layout, first render and two-axis interactions,
  and bounds composed-card counts. It does not insert synthetic content or progress into the learner's database.
  Read `cache/roadmap-synthetic-benchmark.json` and its `.png` through the target app's `run-as`; preserve binary output correctly.
- After syncing real chapter content, add `-e roadmapCorpus real` to also time the production screen's overview/largest-chapter
  navigation. It reads accepted content without replacing it; results are in `cache/roadmap-real-benchmark.json`.
  Let cold-boot background work settle before measuring the warm-navigation budget. Observation waits allow diagnostic timing
  collection; they do not replace the tighter measured acceptance assertions. Do not accept stale cache JSON after a failed run.
- Keep real-corpus navigation, source/Back/process restoration, large-text, theme, TalkBack and gesture checks separate.
  A semantic node can be partially clipped even though it exists: inspect screenshots and check the actual visible touch area.
- `uiautomator dump` temporarily suppresses other accessibility services. For TalkBack checks, use direct screenshots and keep
  the service bound. `GrammarRoadmapAccessibilityTest` uses `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES` to exercise exported
  Android scroll/focus/click actions with TalkBack enabled; it is not a spoken-output or physical gesture usability audit.
  Traverse the exported virtual-node tree and refresh nodes after layout changes before trusting cached actions/bounds.
  Enable TalkBack before running that class, then restore the original accessibility settings afterward.

## Release APK to a phone (MTP, no adb over USB)
- For a pinned release, use the requested commit; for latest main, fetch the exact `refs/heads/main` and record the fetched SHA/time (not a possibly stale `origin/main`). Require `HEAD` at the chosen SHA and the guarded tree equal to its commit tree. Build `.\gradlew.bat :app:assembleRelease` and follow [release signing](../../../docs/RELEASE.md#signing). Verify the signed APK with `apksigner verify --print-certs`, the independently trusted release certificate fingerprint, and the short `GIT_SHA` **in the APK payload** (e.g. inspect its DEX), not just generated `BuildConfig.java`.
- On the authorized unlocked phone in File transfer mode, select the exact phone, internal storage and `Download` through the Shell COM API (`NameSpace(17)`). Copy the exact receipted APK under a new revision-suffixed name; refuse a collision. Wait for MTP to finish, copy that file **back** to a fresh local path and compare length and SHA-256. A size-only Explorer check is not sufficient.
- Save **one private delivery receipt** binding requested revision, clean commit/tree, build status, packaged revision, APK bytes/SHA-256 and verified signer, phone destination and readback bytes/hash. For latest main include the fetch/time and `git ls-remote origin refs/heads/main` **after** the copy. If main moved or any check failed, say so; don't claim latest-main delivery. Copy only: no install, overwrite or phone settings change without separate authorization.

Report observed outcomes, retained failures, untested paths and deviations. Put discrepancies (observed → expected → proposed, with evidence) in the repository's [skill decision log](../../../docs/skill-lessons.md); the owner decides.

## Android Studio
Only needed for what the shell cannot do: Layout/Compose Inspector, Profiler, the Device Manager GUI (create or edit AVDs) and the SDK Manager. New AVDs can also be created with `avdmanager` from `cmdline-tools`.
