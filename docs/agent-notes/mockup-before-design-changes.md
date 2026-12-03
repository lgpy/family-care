---
name: mockup-before-design-changes
description: Mock up UI/design changes for approval before editing app code
type: feedback
---

Before changing any screen's design in family-care, run the global `mockup` skill and get the user's approval; only then touch Compose code. family-care has no `ui-mockup` renderer, so the mockup is hand-written HTML in the style of `docs/ux/mockups/`.

**Why:** On 2026-11-20 I redesigned the Today screen (low-stock summary row, folded "all given" groups, compact done slots, outlined later buttons) straight in code; the user said "you should mock things up before changing design".

**How to apply:** Here this is stricter than the skill's "only when the design is open": every visual or layout change gets a mockup, even one the user has already described (even "this page is a mess" style requests). Show Original and Requested, then wait for sign-off. Pure bug fixes (e.g. data rules like untracked stock counted as low) can still go straight to code, but say which part is a design call.
