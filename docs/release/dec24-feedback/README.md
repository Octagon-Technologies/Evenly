# Dec 24 feedback: work split

Mockups: [`design/brainstorm/dec24-feedback-mockups.html`](../../../design/brainstorm/dec24-feedback-mockups.html)
(sections 1 to 6), approved Dec 24. Claude designs, writes the views marked Claude, reviews, runs the simulator and commits.
Codex (`gpt-6.2-sol`) writes the logic in its own worktree. No two packages own the same file.

| # | Package | Who | Effort, why | Files | Needs |
| --- | --- | --- | --- | --- | --- |
| 1 | **Receipt flow.** Keyboard closes before any receipt sheet; Photos / Files / Take a photo; Replace + Remove; Cancel-only reading card; "not a receipt" and "couldn't read it" outcomes; offline | Codex | high: read generations, cancel and undo races | `ReceiptQuickRead`, `ReceiptReadingCard`, `AddExpenseReceiptCard`, `AddExpenseSheets`, `AddExpenseScreen`, `BillEditScreen`, `LedgerRoutes` + `BillRoutes` (reader wiring) | Nothing |
| 2 | **Web identity and home.** Own name in "Who are you?", no top bar, one-time home, Evenly goes home, "Viewing as" dropdown, app card | Codex (logic), Claude (home view) | high: session switching, Back stack | `store.svelte.ts`, `join.svelte.ts`, `ClaimFlow`, `WelcomeBack`, `PickName`, `JoinPick`, `NameEntry`, `IdentityBar`, `ViewAs`, `AppBlock`; delete `KeepName` | Nothing |
| 3 | **Web add someone.** "Add someone" sheet on one or several servings, no "New" chips | Codex (web), Claude (server action) | medium: mirrors `PeoplePickerSheet` | new `AddSomeoneSheet`, `ClaimList`, `ServingsSheet`, `api.ts` | After 2 (shares the store). Server deploy OK |
| 4 | **Items editor.** Open rows show the name and cost only in their fields; closing a row fades them back in, with the chevron fixed at the right. Remove item, quantity as words, green discount | Claude | | `ItemizedExpenseBody`, `ExtrasCard`, `ReceiptPriceFields` | Nothing |
| 5 | **Who ordered what.** Own card under the total and "You paid"; Assign on each row, three rows then "10 more", centred Change picks, no link block, Unclaimed first, share icon in the top bar | Claude | | `BillPickCard`, `ExpenseDetailScreen`, `BillFlowRoutes`; row order in `LedgerRoutes` (after 1) | Nothing |
| 6 | **Small app fixes.** App servings sheet stays on the open serving, with "Add someone"; emoji badge on top; no invite pointer; Members lists people only | Claude | | `BillServingsSheet`, `BillAssignCard`, `EvEmojiPicker`, `InviteFriends`, `GroupExpensesTab`, `GroupTabRoutes`, `ShareTip`, `WiredScreens`, `GroupSettingsScreen` | Nothing |

**Order:** 1, 2 and 6 run side by side. 4 runs beside them. 3 starts from 2's branch, 5's row order from 1's.

## Found while tracing the code

- **"Type it in myself" and "Cancel" differ today.** Typing keeps the receipt attached, Cancel drops it. With
  one button, Cancel drops it (Undo shows). Offline and "try again in a minute" get **Skip reading**, which keeps it.
- **The link block is the only way back to a group bill's link** from the bill once you have picked your items.
  A share icon beside Edit replaces it.
- **Your own name is hidden by one client-side filter** in `store.svelte.ts` `changeName()`. The server sends everyone.
- **The server only lets people already on the bill onto a serving** (`set_web_item_servings`). Ticking a group
  member who is not on the bill needs a small `web-claim` action first, then a deploy.
- **"Claim a name as me"** in Group settings was the only lasting way to that screen. The "Is this you?" card
  on the group stays until it is answered.
- **"Open Evenly" falling back to the store:** Android supports this directly. iPhone Safari shows an error for a
  link no app handles, so it needs a separate web address set up for app links. And `PRE_LAUNCH` still points the
  store link at the waitlist.
- **The emoji badge** sits inside the tile, and Compose paints a tile's border after its content.
