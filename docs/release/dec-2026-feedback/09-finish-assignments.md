# Session 09 · Simplify finishing assignments (design decision first)

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-finish-assignments` from latest main when ready for implementation. This is the separate design iteration the owner requested. Begin with mockups, then wait for their decision about the Finish flow before changing behavior. Implement after 06.

The current mobile "Review assignments" screen overloads users with remaining items, each person's individual breakdown, and the ambiguous "Picked all of yours? Yes, I'm done" decision. People just finished assigning and may be tired. The user wants to remove that intermediate page from the normal journey, replacing it with a simple Finish action and a lightweight handoff when items are still open. The user explicitly wants to iterate on the best experience in a dedicated session.

### Explore with three mockups

- Fully assigned: user taps Finish on Assign the items and continues directly to the relevant expense/bill result with an accurate completed state. No additional review step, no repeated assignment question.
- Partially assigned: Finish leads to a compact, reassuring state such as "3 items still need someone" and a direct share/copy/QR handoff so friends can finish. Compare a minimal confirmation sheet, a small screen with the count and optional open-items list, and a results card with the link primary. Allow reopening remaining items from an obvious action without forcing another assignment pass.
- Invalid/overclaimed: use session 06's reviewed repair model and explicitly state how the user fixes invalid servings or saves a visibly unresolved bill. Do not label an invalid overclaim as merely waiting for a friend. Explain the difference using ordinary user-facing language.

Show both a host assigning for the table and a host who wants friends to claim remaining items; existing users can return to Change picks. Discuss whether first-time users benefit from a small post-Finish summary of what they already assigned while the unassigned handoff stays prominent. Most shared servings are handled via a single guest selecting themselves and a friend; avoid unnecessary explanations of unusual splits.

### Once approved, implement

- Remove the Review assignments screen from the active default path and the old "I'm done picking my own items" gate from this mobile host flow. Update the button text, routing and contextual help as required. Preserve any data/claim-progress mechanisms the web guest uses, as well as back navigation or other callers that legitimately need them. Delete dead screen code only when usages are proven absent; an unreachable route must not break restored navigation.
- All-resolved Finish immediately displays accurate saved bill state. Partial Finish persists partial assignments, displays the actual unresolved item count and a usable share link (copy, share, QR where standard). Recipient opens the correct bill and can pick outstanding servings. Cancel/back, interrupted save, empty bill, offline queued edits, duplicate taps and returning to Change picks must have explicit behavior and never lose prior picks.
- Use actual status and counts from the split engine; claims done indicators and money derived exactly as before. Keep detailed what-each-person-owes information accessible on the expense detail/result, without making it an obligatory step.
- Walk a tired first-time user through Finish on an all-assigned, partly assigned and overclaimed bill, then a guest finishing from the shared link. Prove the app/web states converge.

Scope leads: `ui/screen/bill/BillAssignScreen.kt`, `BillClaimProgressScreen.kt`, `BillReviewScreen.kt`, `ui/navigation/BillReviewRoutes.kt`, `BillAssignRoutes.kt`, corresponding route callbacks and sharing flow. Read `docs/features/split-by-items-flow.md`, `design/bill-claim-partial-review-redesign.html`, `design/bill-claim-receipt-to-complete-flow-spec-v2.html`. Reference Recording B ~1:17 and Screenshot 123442. 06 owns serving repair, 07 web line and editor changes, 08 web visuals. Any web help content referring to Review assignments should be updated with the final approved flow.
