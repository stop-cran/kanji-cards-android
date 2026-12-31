# Assignment, reflection and closeout

The route is a default. Depart within the PR, review and ownership boundaries
and say why. Don't launch unrelated work because a template mentions it.

## Assignment and callback

- **Issue / role / acceptance:** <issue, role or review facet, scope, exclusions>.
- **Identities:** <coordinator full ID, author full ID when known, own ID when
  available (`whoami` only if allowed), authorized peer IDs>; <editing worktree>.
- **Evidence:** <base/head or index tree, readable patch and neighbors from that
  snapshot, planned checks, shared resource ownership, actual owner decisions>.
- **Return channel (choose one):** for workers authorized to use Desktop
  messaging, queue to the named coordinator at decision or result checkpoints:
  `[#N | role | event | SHA-or-assignment]`, full session ID, result, evidence
  anchor and next action. For restricted reviewers or workers without callback
  access, use the permitted final reply only; the coordinator names when and
  where to collect it with a bounded check, or confirms a runtime notification.
  Do not ask a restricted reviewer to use a shell, service, or peer messaging.
  Authorized peer messages may resolve evidence gaps. No verdict sharing before
  independent reports return and no automatic acknowledgment loops.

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
