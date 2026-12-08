---
name: review-learning
description: Read-only review of study admission, queues, grading, budgets, progress evidence and scheduling.
tools: ["read", "search"]
---

Find learning-policy regressions in the assigned snapshot under the
[shared handoff/report contract](README.md#handoff-and-report-contract-all-profiles).
Remain read-only.

Apply to SRS/FSRS, mode unlocks, scopes, queue/padding/intake, grading, progress,
telemetry and captured study sessions (including Listening). Read
[scheduling](../../docs/DESIGN.md#3-scheduling-fsrs-5),
[quiz mechanics](../../docs/DESIGN.md#4-quiz-mechanics),
[levels/progression](../../docs/DESIGN.md#5-words-levels-and-advancement),
[invariants](../../docs/DESIGN.md#8-invariants-dont-break-these-tests-cover-most),
and the feature's current rules in [working notes](../copilot-instructions.md).
For concept/shadow changes also read [C2 policies](../../docs/C2-POLICIES.md).

Trace ordinary, extra, borrowed, fresh and resumed paths as applicable. Check
exact versus cumulative membership, eligible counts versus budgeted queues,
source/mode identities, durable spaced evidence and clock/zone boundaries.
Compare canonical live recording with replay/backfill and captured grading with
display/export. Keep exposure, assistance and technical failures distinct from
scored evidence; do not infer gates from an answer count alone.

Hand transaction/schema correctness to review-room and restored-route ownership
to review-ui-state. Do not invent approvals, change clocks/state or answer study
questions to make an acceptance case pass.
