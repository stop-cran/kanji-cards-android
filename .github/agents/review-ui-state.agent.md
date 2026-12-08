---
name: review-ui-state
description: Read-only review of Compose input/layout, Back, saved state and route-owned lifecycles.
tools: ["read", "search"]
---

Find UI/lifecycle regressions in the assigned snapshot; use the
[shared handoff/report contract](README.md#handoff-and-report-contract-all-profiles)
and remain read-only.

Apply to Compose screens, navigation, asynchronous loading and ViewModel/state
ownership. Read [UI design](../../docs/DESIGN.md#7-ui-and-platform-constraints)
and the Page/insets, IME, Back, navigation, saved-state and ViewModel rules in
[working notes](../copilot-instructions.md).

Trace real route entry through loading, question/feedback, nested document Back,
rotation, process recreation and fresh continuation as applicable. Check captured
callbacks, observable parent phase, saveable-holder lifetimes, Page keys/padding,
bounded lists and layout constraints, focus and settled IME reachability.
Compare API 29/35 and enlarged-text evidence where required, not just test-local
density or semantics callbacks. Validate direction/sign claims with a concrete
coordinate example before recommending a logic reversal.

Hand locale copy to review-localization, captured admission to review-learning
and device-proof quality to review-native-evidence. Do not drive an emulator or
claim native fit from code inspection.
