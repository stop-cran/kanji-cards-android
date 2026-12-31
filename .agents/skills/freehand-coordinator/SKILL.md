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
2. **Make sessions findable.** Title them `#<issue> author — <slug>` or
   `#<issue> review:<facet> — <slug>`; a coordinator may span issues. Use full
   session IDs for routing, not titles. Give each participant the coordinator's
   ID, its assignment and any authorized peers' IDs; send roster updates when
   reviewers join. Keep a brief private ledger of issue/PR, role, full IDs,
   worktree, base/head, expected handoff label and disposition. If resuming,
   recover existing assignments from this ledger and the issue/PR, not guesses.
   See the [handoff and reflection templates](handoff.md).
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
   evidence to each reviewer. A prompt-only FreeHand consultation is not an
   enforced read-only profile. Keep this distinction in the PR evidence.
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
`--help` for each command. These commands use the internal local Desktop/Web
0.2.1 API, except `whoami`, which only reads your session environment.

```sh
python tools/freehand_sessions.py whoami
python tools/freehand_sessions.py spawn --cwd WORKTREE --title "#207 author — workflow" - < kickoff.txt
python tools/freehand_sessions.py list
python tools/freehand_sessions.py find "#207 author"
python tools/freehand_sessions.py state SESSION_ID
python tools/freehand_sessions.py send SESSION_ID "[#207 | author | ready | HEAD] See PR for evidence."
python tools/freehand_sessions.py answer SESSION_ID REQUEST_ID "Answer confirmed by the owner"
python tools/freehand_sessions.py watch SESSION_ID --after CURSOR
python tools/freehand_sessions.py archive SESSION_ID --project PROJECT
python tools/freehand_sessions.py unarchive SESSION_ID --project PROJECT
```

- `--expect-model` checks the Desktop model without changing settings. Use
  `--cwd` for the designated worktree; get any new trust decision through the UI.
  `spawn` and `send` accept `-` for UTF-8 stdin. `find` searches all projects and
  can match body text; it returns metadata, not excerpts. Verify the project
  and exact ID before opening or messaging a match. Queue by default; use
  `--steer` only to deliberately change active work.
- `state` includes pending question and queue text; `state --history` and raw
  `watch` can expose replies and tool events. Use only for authorized sessions
  and use the private UI if the content shouldn't enter tool logs. Don't export
  credentials, private transcripts, or learner data to issues, PRs, or Git.
- `watch` emits events through the **next** `turn_end`, not necessarily your
  turn. `after` is a replay cursor, not a turn ID. Even a send to an idle
  session can race another sender. Match message, reply and outcome in history
  before treating work as complete. After a timeout, expired cursor or partial
  write, inspect state/history before retrying; a created worker whose ID is
  unknown may be untitled in Desktop. Don't retry automatically if unsure.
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
