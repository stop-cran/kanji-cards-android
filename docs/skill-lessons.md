# Skill lessons

Durable log of problems found while using the repository skills in `.github/skills/`. Append one entry per
finding; never put private learner data here (aggregates and file anchors only). The repository owner decides.

Entry fields:

- **Skill**: the skill name.
- **Observed → expected → proposed**: what happened, what should have happened, the proposed change.
- **Evidence**: file:line, command with exit status, or commit.
- **Decision**: owner decision and reason (`accepted`, `rejected`, `deferred`, or `pending`).
- **Outcome**: commit and test for an applied change; otherwise the current state.
- **Later effect**: what changed in later runs, or `unknown` until observed.

## 2026-12-08 learning-timeline-experiment: stale JVM zone instruction

- **Observed → expected → proposed**: the skill said to pass `UTC` as the JVM zone "until the JVM evaluator also
  uses UTC dates", but the evaluator already did (commit 6779d23), so the instruction would hide a zone regression.
  It should say both evaluators ignore `zone` and show this with a non-UTC zone and `null`. Proposed: a reusable,
  data-free cross-check tool and an updated instruction.
- **Evidence**: `SKILL.md` "c7d0 reference evaluator" section before this change; JVM test
  `datesAreUtcAndZoneIsIgnoredIncludingNull` at 6779d23.
- **Decision**: accepted by the owner ("please implement necessary changes").
- **Outcome**: applied with `tools/c2_jvm_xcheck.py` and `tools/test_c2_jvm_xcheck.py`. Its first end-to-end
  run found a converter defect (unmapped rows were sent with `mv = null`, so the JVM reported `v` where the
  reference reported `u`); fixed, with the regression test `test_unmapped_rows_keep_a_known_mapping_version`.
- **Later effect**: unknown.

## 2026-12-08 learning-timeline-experiment: route and feedback destination missing

- **Observed → expected → proposed**: the runnable route started after extensive reference material, and the skill
  named no place for findings or decisions. Following the repository's skill methodology, it should state its goal,
  deliverable, boundaries and default route first, then define failure handling and the run report. Proposed: add
  those sections and this log.
- **Evidence**: `SKILL.md` "Procedure" section, previously the first actionable section.
- **Decision**: accepted by the owner.
- **Outcome**: applied in the same change; the default route was executed literally on the synthetic fixture.
- **Later effect**: unknown.
