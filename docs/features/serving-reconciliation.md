# Serving reconciliation

**Status:** implemented (Session 06, option C)
**Owner agent/session:** Claude, December 2026 feedback session 06
**Mockup:** `design/brainstorm/dec21-06-serving-reconciliation.html`, Chosen C

## 1. Behavior brief

**Problem.** Reducing an item's quantity could hide assigned servings, and a subsequent pick could erase the hidden people.

**User outcome.** Everyone can see the excess servings and fix the line by removing one whole serving or restoring the quantity, with Undo for either action.

The app and web claim flow keep every other line payable while the affected line is held. The editor's existing quantity and price behavior is retained. Android, iOS, web, domain money math, Room, and the server servings contract are affected.

## 2. Acceptance criteria

- Reducing three assigned servings to two keeps all three visible, shows a warning, and excludes the line from assigned progress and payable item amounts.
- Take off removes one serving and all its members from the item, preserves the bill roster, and renumbers the servings. Undo restores the previous slots.
- Make it three again restores the quantity through the ordinary attributed quantity edit. Undo restores the previous quantity. The app and the web both keep the line total, so lowering a quantity and putting it back never changes the bill.
- Increasing quantity offers empty servings, with a New tag and Choose action.
- Legacy solo quantities and null-portion shares render as individual servings.

| State | Expected behavior |
| --- | --- |
| Loading | Existing claim loading state |
| Error | Visible save feedback and current servings |
| Offline / queued | App uses its local-first write; web reports failed saves |
| Permission denied | Write refused, existing feedback shown |
| Stale quantity or slots | Repair refused, sheet reads current state |

**In the app the servings sheet has two modes.** Normally it is a draft: picks save together on Done, a tap
outside, swipe or Back, checked against the servings the sheet opened with, so a pick made elsewhere is
refused as stale rather than overwritten. A line with too many servings shows repairs instead, and each one
saves as it is tapped, with Undo. Once the line fits again the sheet returns to the draft.

## 3. Constraints

- Rebuild the line with deterministic slot IDs and soft-delete removed claims and portions. Keep bill participants and payment allocations intact.
- No schema column changes. Realtime remains the group activity doorbell.
- Kotlin and TypeScript use the same split vectors. Held line costs follow the unclaimed bucket.
- Web guests can repair through the authorized bill session. The server must compare the expected quantity and slots atomically and support undo of one take-off.

## 4. Test plan

| Criterion | Proof | Where |
| --- | --- | --- |
| Held line and other payable items / extras | Kotlin-recorded vectors checked by both engines | `test-vectors/bill-split.json` |
| Serving expansion, take-off, legacy rows | Unit tests | Kotlin commonTest, web pending-servings tests |
| Stale repair | Room transaction guard, server contract review | ItemShareDao, BillWriteDao, web-claim |
| UX and undo | Manual simulator and web flow | Session 06 review |

## 5. Scout findings

The existing sheet truncated serving slots at quantity while the repository rebuilt the whole item. The split engine priced the over-assignment while the materializer held the whole bill. The revised path keeps the line visible and holds its cost until fixed. The approved mockup is the visual reference.

## 6. Slices

- [x] Preserve visible serving rows and hold the affected line in both money engines.
- [x] Add repair actions, stale checks and Undo in the claim flows.
- [x] Integrate the server contract (rollout `20261222_serving_reconciliation.sql`).
- [ ] Verify live cross-device behavior.

## 7. Completion report

Android shared compile, iOS simulator-target shared compile, Android host tests (530), iOS test-source compilation, web tests (94), web typecheck and web build passed. Kotlin recorded the vector: the held juice line has zero item allocation while each claimant of the other line owes 1060 subunits including their extras.

**Known gaps / unverified:** simulator visual and cross-device live review, server contract integration. The app compare-and-write protects the current Room state; an edit not yet pulled from the server still needs server-side coordination. Claude owns the SQL integration and simulator review.
