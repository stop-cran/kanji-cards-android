---
applyTo: "AGENTS.md,.agents/skills/**,.github/skills/**,.github/agents/**,tools/*freehand_sessions.py,tools/learning_timeline*,tools/test_learning_timeline*,tools/*c2_*"
---

# Reviewing repository skill and agent changes

Applies to `AGENTS.md`, changes under `.agents/skills/`, `.github/skills/` or `.github/agents/`, and scripts and tests that
a skill's `SKILL.md` tells users to run wherever they live (for example the `tools/` scripts of
`learning-timeline-experiment`). Copilot loads this file only while working with matching files, so the trigger is
the final diff, not whether this file happened to load: the [Work flow](../copilot-instructions.md#work-flow) points
here too. It refines the review gate there and the [routing table and handoff contract](../agents/README.md).

After implementation, give one fixed snapshot (index tree ID or base/head commits plus the readable patch) to
separate nested sessions, one per facet:

1. **Instructions and method:** `review-instructions` checks clarity for a fresh runner, goal and boundaries,
   promised tools and mechanisms, failure/refusal distinctions and evidence claims.
2. **Correctness:** scripts, harnesses and tests against the skill's stated contract and the neighbouring code they
   call or mirror (field names, output formats, ordering of writes and refusals).
3. **Usage value:** a practitioner follows the documented commands end to end on synthetic or owner-approved inputs
   and inspects the real outputs.
   - The handoff lists every input the commands need (snapshot, any second "before" snapshot, content checkout path,
     JDK/Python, synthetic or approved data). A missing input is a recorded coverage gap, not an improvised substitute.
   - Materialize each snapshot in private scratch outside every Git work tree, for example
     `git archive -o <scratch>\snapshot.tar <tree-or-commit>` then `tar -xf <scratch>\snapshot.tar -C <scratch>\tree`
     (create `tree` first). If a command needs a Git work tree, initialise a disposable repository in that folder and
     record that its `HEAD^{tree}` equals the snapshot ID (if not, for example through line-ending conversion, stop
     and report). This boundary overrides a `SKILL.md` suggestion such as
     `git worktree add`; report each substitution (for example `--android` or `-PreplayContent` paths) as a deviation.
   - The runner may execute commands and write only in scratch, the run's output directories and shared tool caches
     (`~/.gradle`, pip cache). Installs, network access beyond dependency resolution, credentials, GitHub, emulator or
     device state, and any write to a checkout (files or `.git`) are out of scope: stop and record the gap.
   - The coordinator records, before and after the run, `git status --porcelain --ignored`, `git worktree list` and
     `git stash list` for each checkout in reach (including the sibling content checkout) and compares them.
   - This facet follows the handoff/report contract except its no-execution and no-write clauses, within the limits
     above: report each command with its raw exit status, keep observed outputs separate from explanations, and list
     what was not run. A skipped applicable facet 3 is a coverage gap named in the gate 2 record, not a clean review.

For an agent profile without scripts, facet 2 does not apply. Facet 3 is run by the coordinator, which already
delegates reviews: it starts the changed profile from the materialized snapshot as an ordinary nested review of a
small fixed sample (a snapshot ID plus patch the profile is meant to review), then checks the tool list the profile
reports against "Runtime and maintenance" in the agents README and the report against the handoff
contract. The profile under test keeps its own read/search-only tools; if it received more, the coordinator stops and
records the mismatch. Start it in a new session whose working directory is the materialized tree, so the changed file
rather than the coordinator's already-loaded copy is discovered, and record which profile file was loaded; treat its
self-reported tool list as reported unless the runtime shows the loaded tools. Run native discovery and allowlist checks in a runtime that supports the profile format. A fresh or trusted
FreeHand 0.2.1 session does not discover Copilot `.github/agents` profiles or prove their restrictions.
If the profile cannot be selected, use the README fallback and record discovery and enforcement as untested.

Add a behavioural facet from the routing table when the change alters that behaviour's contract. After fixes, request
delta reviews of the new snapshot from the facets whose area changed. Reviews do not replace tests: run the skill's
documented tests locally whenever its commands or scripts change, recording commands and raw exit statuses on the
issue. Linux CI runs both the `drawing-export-review` adapter and the FreeHand helper tests. In #182 the CI run
caught a Linux Pillow antialiasing difference that did not surface locally.

Scale down for wording-only edits that change no command, path, guarantee or boundary: facet 1 alone is enough; record facets 2-3 as not applicable, with that reason.
Record facet selection, skipped facets with reasons, findings and adjudication on the issue.

Optional aid, not a dependency: if a methodology review skill is loaded in the current session, the coordinator may
apply it or name it in a reviewer's prompt, and records that it did. The checklist in `review-instructions` stays the
minimum standard; an absent personal skill is not a coverage gap.
