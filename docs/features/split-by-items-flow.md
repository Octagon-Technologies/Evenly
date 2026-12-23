# Split by items: receipt to completed assignments

**Status:** implemented 2026-09-30 (see §9)  
**Mockup:** `design/bill-claim-receipt-to-complete-flow.html` (frames 1–7B); revised permanent QR screen: `design/bill-share-link-auto-qr-redesign.svg`; Finish flow (Session 09): `design/brainstorm/dec21-09-finish-assignments.html`
**Scope:** itemized expenses inside an existing group, on Android and iOS

## 1. Outcome and boundaries

A creator can capture or enter a receipt, check its items before saving, then choose how the group assigns them: on one phone or by sharing a bill link. Members can continue an unfinished bill from their group home. Both paths use the same saved items and claims and meet at the bill, where each person's total and remaining items are visible.

This revises the group itemized flow. It does not create a one-time expense outside a group, alter settlement rules, change the web guest's claim UI, or replace `splitBill`'s money allocation. The amount on the expense remains the whole receipt total while claims are incomplete; owed shares remain derived only from assigned items and bill extras.

The mockup is a product-state reference. Use the shipped `EvenlyTheme` tokens and `Ev*` components for Compose, including dark mode; do not hard-code the mockup's CSS values. The existing `SplitApproachChooser` (divide one amount versus itemize) remains the entry question. The new choice comes **after** an itemized expense has been saved and asks how people will pick its items.

## 2. Screen and transition contract

| Step | Screen and action | Result |
| --- | --- | --- |
| 1 | `Restaurant bill` editor: title, participants, payer, scan sources directly on the card, or manual item entry. | A staged draft; no expense yet. |
| 2 | `Scanning your receipt` sheet: page count, indeterminate progress, Cancel. | Success opens receipt review; failure offers retry, repick, or manual entry. Cancel keeps the editor usable. |
| 3 | `Review the receipt`: attached receipt opens the in-app viewer; item rows open editors; missing items and extras can be corrected. `Save & continue` validates and saves. | Creates one itemized expense, its ordered items and participant roster, and attaches the staged receipt. No assignment is required to save. Manual entry reaches the same save boundary. |
| 4 | `Finish splitting` chooser: saved bill title, total, item/people counts, and current assignment progress. | `Assign on this phone` opens the accordion. `Share link or QR code` opens bill-link sharing. Returning visitors who open the chooser see explicit *continue* copy and their current progress. Neither choice erases or restarts claims. |
| 5A | `Assign the items`: one expanded item at a time; first unfinished item initially opens, others are collapsed. Participant chips assign a simple item to one or more people; `Everyone` selects the full bill roster. Multi-quantity items use the existing per-serving sheet. | Writes through `BillRepository` and updates progress and totals from the observed bill. The phone holder may assign only their own items and leave the rest to group members. |
| 6A | Completed and unfinished accordion sections. | During this visit, newly completed items append to the completed section in **completion order**. A just-completed open card stays where it is until another card opens. Editing an item already in the completed section keeps its place while it remains complete. |
| 5B | `Let friends pick their items`: a bill-specific QR created automatically on entry, a share action, and scope reassurance. The QR shimmers while the permanent link is loading; success reads `QR ready`. | Every active group member sees the same permanent bill link on every device. The link remains valid until revoked or the bill/group is deleted. Phone assignment remains available from the chooser, not this screen. |
| 6B | `Claim progress`: people, their done/waiting state, remaining items with an `Assign it` action, and a route back to the QR. | Polls/observes current state. `Finish` returns to the bill. |
| 7 | `Finish` | Wait for pending saves, then mark the viewer done and open the bill. Open lines appear above the totals with Assign and link sharing. Overclaimed lines offer Fix it or Save and fix later. |

The chooser's explanation must make shared responsibility explicit. Suggested copy for its phone option: **“Assign yours now, or choose for anyone. Others in this group can pick their items later.”** The open-item card and sharing actions make it clear that others can pick the rest later. Do not imply that finishing later pays or settles the expense.

Newly saved bills may open the chooser. Unfinished rows on group home and Change picks on expense details open the assignment screen with the current saved picks. Keep the bill link distinct from the permanent group invite.

## 3. Assignment ordering and state

An item is **complete** only when its `ItemStatus` is `RESOLVED`: all physical units are assigned and none is overclaimed. One selected person on a multi-quantity line is not enough if units remain. `OVERCLAIMED` needs correction and stays in the unfinished section. Progress counts complete **items**, not people, servings, claimed dollars, or `done_at` markers. Counts and the Finish decision derive from the current `BillView.reconcile`, never from local chip selection alone.

The accordion tracks one active item ID. Tapping another header closes the active card and opens the tapped one. A successful assignment updates its chips, totals, and progress immediately after the repository reports/observes it, but does not move the active card under the user's finger. On opening a different card, the previous complete item joins the completed section at the bottom. Existing completed cards retain their relative positions when opened, expanded, collapsed, or edited without losing completion. Unfinished items retain receipt order. A card's receipt number remains visible as a reference after it moves. Keep this in-memory ordering state through a push to progress and Back to assignment; discard it only when the person exits the bill flow. A later opening of the bill creates a fresh session.

Ordering is keyed by stable `expense_items.id`, never label or current list index. Newly added items get their receipt order from `sort_order`. The completion sequence is **screen-session state only**: when a bill is reopened, partition its current items into completed and unfinished, each initially in receipt order. From that point, newly completed items append at the bottom of the completed section. If a completed item becomes unfinished, remove it from the completed section; when it becomes complete again, append it as a new completion. Editing a completed item without making it incomplete leaves its current position unchanged. No completion-order column, migration, or cross-device ordering guarantee is needed.

Deleting an item removes it from both sections, with existing soft-delete behavior. A remote claim or edit updates completion counts without stealing focus or unexpectedly scrolling the active card; after the active card changes, the sections reconcile with the latest bill. Progress uses true current status, while a newly completed active card can remain visually anchored in its prior position until focus moves. Section badges count cards actually displayed in each section during that brief anchored state, so their labels do not claim the card has already moved.

## 4. Incomplete work, sharing, and finishing

Finish is always available. It waits for pending item writes, reads the current reconciliation and marks only the viewer done before opening the bill. Back leaves saved picks intact without writing a done marker. A failed done-marker write stays on Assign for retry. Quick splits return to their bill. The restored BillReview route redirects to the bill.

The bill shows the open-item count, remaining servings, focused Assign actions and its permanent link with Copy, Share and QR code. Offline, the card keeps the local item state and offers link retry. When every item is assigned the card turns green; Everyone has picked appears only when all participants are done. An empty bill offers Add items.

Overclaimed lines show a repair choice before Finish. Fix it opens the servings sheet and returns to Assign. Save and fix later opens the bill with a red repair card and an explicit not-counted-yet label. The guest's done marker and progress polling remain available.

| State | Required behavior |
| --- | --- |
| Empty draft | Keep the scan sources and manual `Add item` action visible. Saving explains the missing title, people, or named item on tap. |
| Saved bill still loading | Paint the page and show a shaped loading state, then current bill data; never render a blank route. |
| Scan blocked, failed, or cancelled | Show a truthful retry/manual path. Preserve already staged receipt bytes unless the user explicitly removes them. |
| Camera permission denied | Use the existing `CameraPermissionGate`; Photos, file/PDF, and manual entry remain usable. |
| Offline assignment | Apply only writes that the repository can save locally; show pending sync. A write that requires the join RPC reports failure and leaves the affected chip unselected. |
| Offline QR/link action | Explain that the bill link needs a connection, allow retry, and keep Back to the chooser available for phone assignment. Do not show a QR for an unconfirmed token. |
| Bill edited or removed on another device | Reconcile by stable item ID, preserve the active item if it still exists, and explain if it was removed. Never use stale indices to assign a different line. |
| No remaining item, but participants not done | Show accurate item completion and people progress separately. Do not claim all people are done based only on assigned items. |

## 5. Acceptance criteria

1. Given a new scanned receipt, when OCR succeeds, then the user can compare it in-app, correct items, quantities, prices and extras, add a missing item, and save only after confirmation. No expense exists before `Save & continue` succeeds.
2. Given manual entry or a cancelled/failed scan, when the user enters a valid bill manually, then the same saved-bill chooser is reachable without scanning.
3. Given a saved bill with existing claims, when any member reopens it, then assignment shows current progress and resumes the same bill without clearing assignments.
4. Given an unassigned simple item, when a chip is selected, then the assignment is saved for that person and the derived totals update. Multiple selected people split the same line; `Everyone` selects the current roster.
5. Given a multi-quantity item, when only some servings have assignees, then it remains unfinished. Once every serving is assigned without overclaim, it becomes complete.
6. Given completed items A and C, when unfinished B is assigned while open, then B remains open in place. When another item opens, B moves to the bottom of the completed section: A, C, B. Editing C while it remains complete leaves A, C, B unchanged.
7. Given unassigned items, Finish opens the bill with the exact open count, focused Assign actions and Copy, Share and QR code. Overclaimed lines first open the repair choice.
8. Given the creator assigns only their own items and leaves, when another group member opens the bill from home, then they can see the prior assignments and add theirs. The creator's partial work remains saved.
9. Given a saved bill, when any active group member opens the QR path, then the screen creates or recovers the same permanent QR automatically, shares the existing browser claim flow, and claim progress updates without losing the chooser's phone-assignment path.
10. Given every line is RESOLVED, Finish marks only the viewer done, opens expense details with accurate totals and the green assignment card, and Back returns to group home.
11. Given a repository or link write fails, when the user acts, then the screen reports that the action did not land and provides a retry. No false completion or silently changed chip is shown.
12. Back saves no new done marker. Finish waits for in-flight picks and saves the viewer done marker even if items remain open. If saving fails, stay on Assign and offer retry.
13. Given a QR bill with all lines assigned, the bill card says Everyone has picked only when all participants have marked done.

## 6. Code map and implementation plan

| Area | Current behavior | Work needed |
| --- | --- | --- |
| `ui/screen/expense/AddExpenseScreen.kt`, `bill/ItemizedExpenseBody.kt` | Split-type chooser, restaurant editor, direct scan sources, inline editable items and extras, `Save & assign items`. | Give scanned OCR its own review step before creation; make the save action `Save & continue`; keep manual entry and receipt viewer connected. |
| `ui/navigation/LedgerRoutes.kt`, `ui/navigation/BillRoutes.kt` | Stage scan files, call OCR, attach receipts, create/edit bill, map `BillView` to claim UI. | Preserve draft through review; route newly saved bills to the method chooser; map current progress and ordering metadata. Keep route wrappers DI-facing and screens callback-only. |
| `ui/navigation/Route.kt`, `EvenlyNavHost.kt` | `AddExpense` creation jumps to `ClaimBill`; expense detail and unresolved rows also jump there. | Add/repurpose typed routes for chooser, phone assignment, progress and the old review redirect; ensure saved-bill entries resume their assignments and final navigation has the requested Back behavior. Preserve in-memory accordion order while progress is pushed. Use string nav args on Native. |
| `ui/screen/bill/BillClaimScreen.kt`, `BillWebClaimEntry.kt` | One long screen combines totals, web doors, guide, all expanded cards, and Done. | Extract new accordion and chooser and bill card surfaces into separate files; keep the serving sheet, participant chips, add-person path, web edit history, and link/progress doors reachable. The current 598-line file must not grow. |
| `ui/screen/bill/BillShareLinkScreen.kt`, `BillClaimProgressScreen.kt`, `ui/navigation/WebClaimRoutes.kt` | QR creation is automatic and permanent; progress lists people without a line-by-line `Assign it` route. | Match revised frame 5B and frame 6B, keep the link table closed behind membership-checked RPCs, show all people and remaining items, and wire `Assign it` to the relevant item. |
| `ui/screen/group/UnresolvedBills.kt`, `GroupTabRoutes.kt`, `ExpenseDetailScreen.kt` | Unresolved bills already appear on home; detail has a claim-items door. | Copy and routing must communicate “pick yours, others can pick theirs” and distinguish your own done state from overall bill progress. |
| `domain/expense/Bill.kt`, `BillSplit.kt`, `domain/repository/BillRepository.kt` | `BillView` has ordered items, `ItemStatus`, derived tabs and per-person done markers. | Add a pure accordion-order reducer/presenter; change allocator only if a separately verified money defect is found. |
| `data/repository/BillRepositoryImpl.kt`, Room `expense_items`/claim/share/participant entities | Claims and servings are local-first; receipt order and per-person done status are stored. | Reuse persisted claims and done markers. Completion order stays in the screen session, so the synced schema is unchanged. |
| `design/system/dist/catalog.js` | Catalog says assignment-first and records the older screen flow. | On implementation, update the screen/route/flow entries and run `node design/system/scripts/check-design-system.mjs`. |

## 7. Proof plan

| Criterion | Proof |
| --- | --- |
| Receipt review and save boundary (1–2) | Screen state tests for OCR success/failure/manual paths plus an iOS simulator walkthrough; repository test proves no bill before save and receipt attachment on save. |
| Chooser resumes existing work (3, 8) | Navigation/state test entering from create, group home, and expense detail; reopen after partial assignment and verify item IDs, claims and totals unchanged. |
| Assignment, money and multi-serving status (4–5, 10) | Existing `BillSplitTest`/`BillRepositoryTest` plus focused regression vectors for exact derived totals and `RESOLVED`/`UNCLAIMED`/`OVERCLAIMED`. If money rules change, update the TypeScript port and shared vectors in the same implementation commit. |
| Completion order (6) | Pure common-test reducer tests: A/C completed, assign B, keep B anchored while open, open D => A/C/B; edit C complete => same order; unassign/recomplete => B appends again; re-open the bill => current completed/unfinished groups each reset to receipt order; remote status update does not steal focus. Run on Android host and iOS simulator. |
| Finish and repair choices (7–8, 12–13) | UI state/navigation test and a cold iOS simulator walk: no false success, visible handoff copy, Finish and Back, their distinct done-marker effects, accurate QR completion copy, and a member resuming from group home. |
| QR and progress (9, 11) | Verify automatic create/recovery, same-token reuse across two active group members, revoked/offline states, and a manual QR scan to the current web bill with a second-device claim observed on progress. |
| Final Back stack and done state (10) | Navigation test with a real group entry, then on-device Back from expense details; repository assertion that only current participant's `done_at` changed. |

Implementation green gate: `:shared:compileAndroidMain`, `:shared:compileKotlinIosSimulatorArm64`, `:shared:linkReleaseFrameworkIosArm64`, `:androidApp:assembleDebug`, `:shared:testAndroidHostTest`, and `:shared:iosSimulatorArm64Test` from `code/`; then launch the iOS simulator and leave the app running. Before calling changed UI done, walk it with `ux-firsttimer` in build-time mode and clear P0/P1. The existing design file is the pre-Compose mockup.

## 8. Proposed slices

1. Receipt review and saved-bill chooser, including resumption from all entry points.
2. Phone accordion, explicit completion order and regression tests.
3. Finish and group-member handoff on the bill.
4. QR/progress update and bill card; Back-stack and done-marker verification.

Each implementation slice should be verified on both platforms before its feature commit.

## 9. Completion report

- **Built:** scanned items fill Add expense in place (the `ReceiptReviewScreen` step was removed in W3, Nov 2026), chooser (`BillChooserScreen`, `Route.FinishBill`), accordion
  (`BillAssignScreen`/`BillAssignCard`, ordering in `domain/expense/AssignOrder.kt`), Finish (the old `Route.BillReview` redirects to the bill), progress and share updates, home and expense-detail entry copy. `BillClaimScreen.kt` removed.
- **Multi-serving lines** open the existing `ServingsSheet` from the card; the per-serving rows in frame 6A are not
  drawn inline (owner's choice).
- **Proof:** `AssignOrderTest` (12) and `BillProgressTest` (3) on JVM and Native; iOS simulator walk of manual entry →
  chooser → accordion ordering (A, C then B) → Finish → details → group home →
  resume → servings → Finish → details → group home, plus QR and progress screens.
- **Not exercised on device:** live link creation and a second-device claim (both need a server write), and the
  OCR success path (no receipt image on the simulator); the review step is wired to the same scan result.
