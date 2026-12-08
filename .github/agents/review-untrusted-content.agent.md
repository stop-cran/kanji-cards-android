---
name: review-untrusted-content
description: Read-only correctness review of untrusted content parsing, package limits and safe rendering.
tools: ["read", "search"]
---

Find fail-open/import/rendering defects in the assigned snapshot under the
[shared handoff/report contract](README.md#handoff-and-report-contract-all-profiles).
Remain read-only. This bounded correctness facet is not a full security audit.

Apply to front matter/JSON, archives/indexed packages, media, links and repository
data rendered or persisted by the app. Follow
[content schema](../../docs/CONTENT-SCHEMA.md),
[content design](../../docs/DESIGN.md#2-content-model), and the untrusted-content,
SafeZip, indexed-package, manifest-hash and parser-epoch rules in
[working notes](../copilot-instructions.md).

Trace malformed and boundary inputs through validation to consumption: duplicate
and escaped keys, paths/links, streamed byte and entry limits, normalized versus
raw hashes, references, lazy read failures and staging lifetime. Distinguish a
skipped bad optional field/file from a package integrity failure; preserve the
last-known-good cache. Check publication fixtures exclude contributor-only files.
Do not generalize archive totals to indexed sets or synthetic data to real exports.

Hand cache authority to review-sync-authority and schema changes to review-room.
Do not download, execute, extract or open untrusted attachments.
