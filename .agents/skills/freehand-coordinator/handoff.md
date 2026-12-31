# Assignment, reflection and closeout

The route is a default. Depart within the PR, review and ownership boundaries
and say why. Don't launch unrelated work because a template mentions it.

## Assignment and callback

- **Issue / role / acceptance:** <issue, role or review facet, scope, exclusions>.
- **Identities:** <coordinator full ID, author full ID when known, your ID from
  `whoami`, authorized peer IDs as assigned>; <dedicated worktree for editing>.
- **Evidence:** <base/head or index tree, readable patch and neighbors from that
  snapshot, planned checks, shared resource ownership, actual owner decisions>.
- **Return:** queue one message to the explicitly named coordinator at a decision
  or result checkpoint. Start with `[#N | role | event | SHA-or-assignment]` and
  include your full session ID. Give the result, evidence anchor and next action;
  use the final reply instead for a synchronous assignment, not both.
  Direct peer messages may resolve input or evidence gaps. No sharing verdicts
  before independent reports are returned; no automatic acknowledgment loops.

## Feedback deliverable

At handoff, report what instructions, skills or tools you **actually used** (or
only read), which helped or misled you, and architecture/test/dev friction.
For each substantive finding give **observed → expected → proposed**, a
sanitized issue/PR/commit/file-and-command anchor, and what remains unverified.
Distinguish correct refusals, transient environment trouble and durable defects.
No evidence or no issues is valid. A proposal isn't approval to edit guidance or
expand the product PR. At closeout the coordinator may ask a short follow-up tied
to an actual review or test event, not a generic questionnaire.

## Closeout checklist

1. Confirm merged PR or explicit closure with work abandoned or preserved. Keep
   open PRs and unresolved work available, including reviewers needed for delta
   review. Record exact reviewed/landed SHAs, outcomes, and durable evidence.
2. Capture worker feedback or the missing-feedback gap; route follow-ups before
   losing live context. Close owned emulators, servers, builds and terminals.
3. Stop dispatch, check pending questions/queue, local commits, tracked, untracked
   and relevant ignored files; preserve needed artifacts. Archive only explicit
   IDs you own or were authorized to manage, not your active coordinator. Verify
   archive status. It hides the session but preserves the searchable conversation.
4. Remove only the associated clean, dedicated worktree, from another checkout,
   with `git worktree remove -- WORKTREE`. Check the path against `git worktree list`
   first. Don't force and don't remove branches or trash sessions as an automatic
   side effect. Workbench 0.2.1 can refuse removal even with an archived session;
   ordinary Git removal leaves a saved transcript but may make live resumption or
   file links unavailable. Preserve the checkout if either is needed. If anything
   is active, dirty, unverified or refused, keep it and report the blocker.
