---
name: freehand-coordinator
description: Coordinate FreeHand sessions for Ensō Nihongo Android, including when asked “you are a coordinator session for this project”.
---

# FreeHand coordinator

Start in the **trusted Git checkout** containing `AGENTS.md` and `settings.gradle.kts`,
not an enclosing workspace. A bare role assignment means acknowledge readiness:
name Ensō Nihongo Android, queued handoffs and separate worktrees, then wait.
It does not authorize work, publication, or changes to trust settings.

## Dispatch, then yield

1. **Map work.** Follow the [repo PR policy](../../../.github/copilot-instructions.md#work-flow).
   Check the issue and existing assignments before spawning. One author session,
   branch and worktree per issue by default; at most one PR per author session.
   The coordinator may supervise several PRs without becoming their author.
   Share the host deliberately: assign the emulator to one worker at a time
   and coordinate heavy builds instead of assuming worktrees isolate resources.
2. **Launch and verify in Desktop.** Use the registered repository root as the
   Desktop project and its native isolated-worktree launch for new authors.
   Follow the [Windows launch and storage rules](../../../.github/copilot-instructions.md#unattended-windows-console-jobs).
   Title sessions `#<issue> author — <slug>` or `#<issue> review:<facet> — <slug>`;
   use full IDs for routing, not titles. Verify the exact project root, ID, title
   and worktree in Desktop. From the actual fresh author worktree, check
   `git rev-parse --show-toplevel` and `git branch --show-current` against the
   assigned path and branch. Run `git rev-parse --verify HEAD` and require its
   full output to equal the pinned base commit. Require the matching entry in
   `git worktree list --porcelain` to agree on path, full HEAD and branch, and
   `git status --porcelain=v1 --untracked-files=all` to be empty before working.
   Project registration and Git ownership are not folder trust. If `needs_trust`
   appears, get a one-time decision for that folder through the visible Desktop
   UI from the maintainer; stop if denied or unresolved. Don't change trust in code.
   A titled but untouched session may not appear in the sidebar until its first
   accepted message starts a turn. Verify exact state by ID first, then check
   the correct project sidebar after that turn starts; a missing listing is not
   grounds to re-create a known ID. Reuse existing assignments, or hand them off
   explicitly. Confirm expected Git state on reuse; don't reset the author's work.
   Give participants the coordinator ID, assignment and authorized peer IDs;
   update the roster when reviewers join. An existing authorized peer can be
   registered under a legacy project; verify its full ID and actual Desktop
   metadata rather than assuming it shares the new author's project.
   Keep a private ledger of issue/PR, role, full IDs, worktree, base/head,
   expected handoff label and disposition.
   On resume use the ledger and issue/PR, not guesses. See the
   [handoff and reflection templates](handoff.md).
3. **Return control.** Name each assignment's return channel. Workers with
   authorized Desktop messaging can queue one labeled callback at meaningful
   checkpoints. Restricted reviewers (and workers without callback access)
   return through their permitted final reply. The coordinator arranges a
   bounded check of that reply, or uses a verified runtime notification; do not
   expect these reviewers to call the helper, message peers or gain tools.
   For longer work, report what is running and **end your turn**. A Desktop
   callback can wake you; otherwise re-open the assignment at the planned check.
   Don't sit in `watch` or a polling loop by default. For a missing callback,
   inspect state/history or the PR once, then ask the worker or report the gap.
   Only workers authorized to message may contact listed peers about logistics
   or evidence. Keep initial review findings private until **all** independent
   reviewers return. Verify callbacks against the assignment/history; the label
   is not authentication. Don't repeat actions for stale or duplicate callbacks,
   callback to yourself, or automatically reply to an acknowledgment.
4. **Decide within scope.** Answer routine questions within delegated authority
   only; take product decisions, gate exceptions, trust and release/merge
   decisions to the maintainer unless explicitly delegated. Match the exact
   question ID; `wait: true` means the worker is blocked. For review, follow the
   [review contract](../../../.github/agents/README.md) and pin base/head and
   evidence to each reviewer. Independently verify the effective read/search-only
   tool scope in the supporting runtime; a prompt or self-reported tool list
   is not enforcement. If that scope can't be verified, use the contract's
   generic fallback only with verified read-only scope, or report the gap.
   Separately confirm receipt of the pinned base/tree (or head), readable patch,
   snapshot-matched neighbors and evidence in each reviewer's own session via
   its permitted reply or runtime evidence that the inputs are readable there.
   A sender's accepted/queued status alone is not delivery of a readable packet.
   Resolve or record missing scope or inputs before counting the review; keep
   the distinction in the PR evidence.
5. **Reflect and close.** Feedback is a deliverable alongside the work, even
   when the answer is “none observed.” Ask the worker to reflect on actual
   instruction/skill use, tools, architecture and testing friction. Before
   archiving, preserve substantive findings and observed validation on the
   issue/PR; use [skill lessons](../../../docs/skill-lessons.md#triage-and-follow-up)
   for guidance and linked issues for app/test/debt follow-up. Proposals aren't
   authorization to edit. If reflection is unavailable, record the gap rather
   than claiming success. Follow the closeout in [handoff.md](handoff.md).

## FreeHand Desktop commands

Use Python 3.9+ (`python3` or `py -3` if needed). Run from the checkout; see
`--help` for each command. These authorized helpers supplement Desktop, not its
native project/worktree launch. They use the internal local Desktop/Web 0.2.1
API, except `whoami`, which only reads your session environment. Use `spawn`
only for an already prepared worktree when the project grouping can be verified.

```sh
python tools/freehand_sessions.py whoami
python tools/freehand_sessions.py spawn --cwd WORKTREE --title "#207 author — workflow" - < kickoff.txt
python tools/freehand_sessions.py list --project PROJECT
python tools/freehand_sessions.py find "#207 author"
python tools/freehand_sessions.py state SESSION_ID
python tools/freehand_sessions.py send SESSION_ID "[#207 | author | ready | HEAD] See PR for evidence."
python tools/freehand_sessions.py answer SESSION_ID REQUEST_ID "Answer confirmed by the owner"
python tools/freehand_sessions.py watch SESSION_ID --after CURSOR
python tools/freehand_sessions.py archive SESSION_ID --project PROJECT
python tools/freehand_sessions.py unarchive SESSION_ID --project PROJECT
```

- Keep model names configurable. The optional `spawn --expect-model` checks
  the Desktop default and new session model without changing settings. A
  deployment 404 for an unavailable dated name is not trust or throttling:
  verify the connection and an available alias in Desktop before retrying. In
  #209 a fresh no-tool turn succeeded on the maintainer-selected alias while
  folder trust was still unset. `spawn` and `send` accept `-` for UTF-8 stdin.
  `find` searches all projects and can match body text; it returns metadata,
  not excerpts. Verify the project and exact ID before opening or messaging
  a match. Queue by default; use
  `--steer` only to deliberately change active work.
- `state` includes pending question and queue text; `state --history` and raw
  `watch` can expose replies and tool events. Use only for authorized sessions
  and use the private UI if the content shouldn't enter tool logs. Don't export
  credentials, private transcripts, or learner data to issues, PRs, or Git.
- `watch` emits events through the **next** `turn_end`, not necessarily your
  turn. `after` is a replay cursor, not a turn ID. Even a send to an idle
  session can race another sender. Match message, reply and outcome in history
  before treating work as complete. If a read stream drops, reconnect within
  a short budget and replay from the last processed cursor if known and valid;
  otherwise inspect state/history and continue observation from verified state.
  Do not replay writes. After an ambiguous create, send or answer, reconcile
  the exact ID, queue and history (check Desktop if the ID is unknown); only
  retry a write if verified not applied. If uncertain or out of budget, report
  the gap.
- Let active Desktop recovery finish; don't add parallel or layered retries.
  For confirmed transient upstream throttling only, honor `Retry-After` when
  supplied within the retry budget; if it exceeds the budget, stop and report.
  If the upstream supplied no header, use a short, bounded backoff. The pinned
  helper neither exposes nor honors `Retry-After`; do not infer its absence
  from a helper error. Stop and resolve quota, authentication or access errors,
  unavailable deployments, `needs_trust` (in Desktop), and invalid input
  instead of backing off. None of these alone proves a write failed.
- For an idle session with a terminal failed turn and a resolved cause, verify
  the exact session ID, actual project and failed turn in state/history, then
  use Desktop **Try again** once to resume from the saved step. In FreeHand
  0.2.1 this is the local authenticated `POST /api/sessions/{id}/resume`, with
  the fully verified ID and a JSON integer `turn` field, e.g. `{"turn": 42}`
  only if 42 is the verified failed turn. This is not a helper command or a
  substitute for reconciling a lost create/send response. If the resume
  response is ambiguous, check state/history; never replay it.
- Before `archive` or `unarchive`, verify authority and the exact ID/project in
  your assignment ledger. The helper checks the explicit `--project` against
  Desktop state; FreeHand doesn't expose an ownership ACL for this action.
  Archive is for one finished, unpinned session, not your own current session.
  Its live precheck is best effort, not a lock; stop assigning first. It does
  not remove the worktree or stop other processes.

If the API differs or another process holds the session, use the UI, CLI help,
or [matching FreeHand source](https://github.com/microsoft/FreeHand/tree/v0.2.1).
Keep the local service token private; don't edit live discovery or session files.
For one-shot work, `freehand -p "task" --json` returns `session` and `result`
records without the live Desktop question/callback workflow. Read `status` and
`summary`, not just exit status. No MCP server is needed.

Offline checks: `python -B -m unittest discover -s tools -p test_freehand_sessions.py`.
