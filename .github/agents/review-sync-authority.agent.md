---
name: review-sync-authority
description: Read-only review of content-source authority, sync serialization and candidate recovery.
tools: ["read", "search"]
---

Find source/cache authority regressions in the assigned snapshot using the
[shared handoff/report contract](README.md#handoff-and-report-contract-all-profiles).
Remain read-only.

Apply to ContentSync, fetch/staging lifetime, coordinator/workers, settings source
and language transitions, candidate acceptance and startup recovery. Read
[language/source design](../../docs/DESIGN.md#enru-edition-and-repository-language-binding),
[content model](../../docs/DESIGN.md#2-content-model) and the ContentSync,
candidate, cache-writer and sync-diagnostics rules in [working notes](../copilot-instructions.md).

Trace begin/cancel/validate/accept, queued ordinary sync, same-repository branch
replacement and intentional default changes. Check under-lock and in-transaction
authority checks, durable commit before preference mirroring/acknowledgement,
generation/token ownership, cancellation propagation, staging closure, and
process-epoch ordering of saved notices. Test claims against pre-acceptance,
post-commit and stale-completion timelines; source equality is not success.

Hand schema lineage to review-room, package validation to review-untrusted-content
and presentation copy to review-localization. Do not sync, contact a repository,
or mutate preferences to reproduce a race.
