# Tester feedback round, November 2026 (coordination)

**Status:** planned, not started
**Base branch:** `feat/web-join-scan-payments` at `a1c9b7a` (or `main`, once that branch is merged). Each
workstream gets its own worktree and branch, merged back one at a time.
**Planning:** this file (Opus session, 2026-11-25). **Implementation:** one session per workstream.

This file is the map, not the contract. The first job of each workstream session is to copy
[`_TEMPLATE.md`](_TEMPLATE.md) into its own brief, using the scope below as §1–§2 and the scout notes as §5.
It then gets owner sign-off on any mock before writing Compose (AGENTS.md §7).

Paths are under `code/shared/src/commonMain/kotlin/app/splitevenly/` unless noted.

---

## Payments: where you can record and where you can edit

The rule from this round: **anywhere you can record a payment, you can edit it on the same screen, and
the edit is visibly offered** (a pencil or a "Change" link on every payment row, not hidden in a long-press).
"Payment" here means a `settlements` row. Editing goes through `SettlementRepository.editSettlement` /
`voidSettlement` (wrapped by `savePaymentEdit` in `ui/navigation/PaymentUiMapping.kt`).

| # | Where | Record | Edit today | Gap → workstream |
| --- | --- | --- | --- | --- |
| 1 | Group → Balances → "Settle up with X" (`SettlePersonScreen`, `SettleRoutes.kt`) | Yes, but only what **you owe** X | Yes, but the list is at the very bottom, below the pay controls, with no heading that says it can be changed | When X owes **you**, the screen says "Nothing to settle" and you can't record "X paid me". The history is effectively invisible. → **W1** |
| 2 | Group → Balances (the tab itself) | No | Only "Remove" inside the double-payment banner | No list of payments at all. → **W1**: a Payments list on the Balances tab |
| 3 | Bill page → "$X left" chip → `RecordPaymentSheet` (`BillPaymentSheets.kt`) | Yes | Yes (history card in the sheet) | Only the chip is tappable; tapping the rest of a person's row does nothing. → **W2** |
| 4 | People tab → person → Record payment (`RecordPaymentSheet` in `ui/screen/people/`, `PeopleRoutes.kt`) | Yes, spread across groups | **No**: the person page deliberately shows no payment rows | → **W1** (needs the same payment list as #2, filtered to the person) |
| 5 | One-time split → bill page | Same as #3 | Same as #3 | Same fix as #3 |
| 6 | Web bill page (`web/src/screens/MyPayment.svelte`) | Yes | Yes ("Change what you paid") | None |
| 7 | Web group page (`web/src/screens/group/SettleSheet.svelte`) | Yes | Unverified | W1 checks it and lists it in its brief |
| — | `SettleSingleRoute` / `SettleSingleSheet` (`SettleRoutes.kt:161`) | — | — | Has no caller. W1 deletes it or names its caller. |

---

## Workstreams

Each row can run at the same time as every other row unless the **After** column says otherwise.

| WS | What | Mock first? | After | Owns (no one else edits) |
| --- | --- | --- | --- | --- |
| **W1** | Balances without netting + a Payments list | Yes | none | `domain/balance/`, `ui/screen/group/GroupBalances*`, `GroupTabRoutes.kt` (balances part), `ui/screen/settle/SettlePersonScreen.kt`, `SettleRoutes.kt`, `domain/people/People.kt` (amounts only), `web/src/lib/money/balances.ts`, `web/src/screens/group/SettleSheet.svelte` |
| **W2** | Bill page: tap the whole person row; nudges to add payment proof | Yes (proof nudge only) | none | `ui/screen/expense/ExpenseDetailScreen.kt` (participant rows), `BillPaymentSheets.kt`, `ui/screen/settle/PaymentProofViews.kt`, `LedgerRoutes.kt` |
| **W3** | One "Add expense" screen; three split modes; the scan picks the mode | **Yes**: `design/brainstorm/unified-add-expense.html` | none | `ui/screen/expense/AddExpense*`, `DivideSplitBody.kt`, `SplitApproachChooser.kt`, `RestaurantSplitPrompt.kt`, `ReceiptQuickReadSection.kt`, `ui/screen/bill/ItemizedExpenseBody.kt` |
| **W4** | Duplicate-expense warning | Covered by the W3 mock, frame 3c | **W3** | the duplicate check in `domain/expense/` and its card in the add-expense screen |
| **W5** | Sign-in fields won't focus after sign-out (bug) | No | none | `ui/screen/auth/`, `ui/navigation/SignOutFlow.kt`, `ui/components/EvContextMenu.kt` (focus only) |
| **W6** | Make sharing obvious: a one-time tip on the share button after creating a group; Share in the long-press menus | Yes | none | `ui/screen/home/HomeCards.kt`, `QuickSplitCard.kt`, `NewGroupSheet.kt`, the share button in `GroupExpensesTab.kt` top bar |
| **W7** | Help center that Google and AI overviews can read | Yes (one article page) | none | `web/` marketing only (`web/src/marketing/`, `seo.ts`, `prerender*`, `sitemap.xml`) |
| **W8** | "Same person?" cards on the People tab: same name in different groups, with Dismiss / Link | Yes | none | `ui/screen/people/` except `RecordPaymentSheet.kt`, `PeopleRoutes.kt` (links part) |

**Shared files.** `ui/navigation/EvenlyNavHost.kt` is append-only for every workstream. W1 and W8 both touch
`PeopleRoutes.kt`: W1 only the record/edit payment wiring, W8 only the link wiring. Merge W1 first.

**Merge order:** W5 → W2 → W1 → W8 → W6 → W3 → W4. W7 is `web/` only and lands whenever it's ready. Re-run the
§5 compile pair after each merge.

---

### W1 · Balances without netting, plus a Payments list

**What testers saw.** Bob owes Tom $50 and Tom owes Bob $100. Balances shows one row: "Tom owes Bob $50". Tom
taps Settle up and is asked to pay **$100**. Two screens, two answers.

**Cause (verified).** `buildBilateralBalances` (`domain/balance/BilateralBalance.kt`) nets each pair inside one
currency. The settle screen (`SettlePersonRoute`) lists only the shares where you're the debtor
(`items.filter { debtor == me && creditor == peer }`), which is the gross $100. The web copy in
`web/src/lib/money/balances.ts` nets the same way.

**Owner decision.** No netting at all, even inside a pair. Balances shows **both directions**: "You owe Bob
$50" under *You owe* and "Bob owes you $100" under *Owes you*. Each number is exactly what its Settle screen
asks for. Spec principle D-02 changes from "pairwise net, never simplified" to "never netted". Update
`spec/` and `domain/AGENTS.md` in the same commit.

**Scope.**
- `buildBilateralBalances` returns one `Debt` per direction (rename it, since it no longer nets). Port the same
  change to `balances.ts` and run the money-vector record command to keep Kotlin and TS identical
  (memory: *Evenly web claim tooling*).
- Every place that reads these numbers moves together: the Balances tab, the Overview card
  (`OverviewRoute.kt`), home group totals (`HomeViewModel.kt` lines ~102/123), the People tab amounts
  (`domain/people/People.kt`), and the web group page. A home card showing "you owe $50" while Balances shows
  $50 *and* $100 is the same bug again. Decide with the owner what the home card shows: probably both lines.
- Settle with X when X owes you: "X paid you" records a payment from X to you (the bill sheet already does
  this direction).
- **Payments list.** A "Payments" section on the Balances tab: every live payment you're part of, newest first,
  each row with a visible edit control that opens the existing edit sheet (`previewPayment` / `savePaymentEdit`).
  The same list, filtered to one person, goes on the settle screen (moved up, under a heading) and on the
  People person page (gap #4).
- Delete `SettleSingleRoute` if it still has no caller.

**Not in scope.** Cross-group netting (still never). The double-payment banner logic stays as it is.

**Tests.** `BilateralBalanceTest` is rewritten for the two-direction rule. Add a test for the Bob/Tom case
end to end in `MoneyLoopTest` (iosTest): Balances amount == Settle amount for both people.

---

### W2 · Bill page: the whole person row opens payments; nudge for proof

**Row tap.** In `ExpenseDetailScreen.kt` (~L470–535) only the `BalanceChip` sets `recordFor`. Make the whole
participant row clickable whenever `s.canRecord`, opening the same `RecordPaymentSheet`, which already holds
the record form *and* the payment history with edit. Keep the chip as the visual cue. Rows where
`canRecord` is false stay inert. That rule is
`payer != null && s.userId != payer && (viewer is payer || viewer is s)` (`LedgerRoutes.kt:683`).

**Make editing obvious.** In `PaymentHistoryCard` (`BillPaymentSheets.kt:209`) every row gets a visible
"Change" affordance, not just a tappable row.

**Proof nudge (trust, not enforcement).** Owner call 2026-11-25: copy only, option 2A. The tile reads
"Add the payment screenshot / So Bob can see it went through". Never required (cash payments have nothing to
attach). The after-save offer and the per-row "Add screenshot" link are paused. Future, not now: a "verified"
tick for payments with proof.

Owns `PaymentProofViews.kt`, so W1 uses the updated tile after merge and does not edit it.

---

### W3 · One "Add expense" screen (mock: `design/brainstorm/unified-add-expense.html`)

**What testers saw.** The up-front "Split evenly / Split by items" question makes new users decide before they
understand the product. Someone with a restaurant bill who just wants to split it evenly is pushed into
items. On the plain-amount screen the receipt card is missed (small, dashed, `ReceiptQuickReadSection`). On the
itemized screen the "Scan the receipt" hero (`ItemizedExpenseBody.kt:214`) is too loud. The split mode chips
are too small to notice.

**Scope (pending owner choices in the mock).**
- Remove `SplitApproachChooser` and `RestaurantSplitPrompt`. "Add expense" opens one editor.
- One receipt card style (A, B or C in the mock) for both paths, with a ✦ "Fills this in for you" pill and no
  explanatory sentence.
- Split modes: **Evenly · Percentage · By items**, as three large tiles under the amount. Share and Exact are
  hidden from new expenses. An existing expense in those modes still opens in its own mode (read-only fourth
  tile). No data migration.
- After a scan, the mode follows the receipt: line items → By items, a single total → Evenly. Use the
  `ReceiptDraft.items` count and `VenueKind`. The scan only sets the mode while the user hasn't tapped one.
  A one-line ✦ note says what was picked.
- Switching modes never loses the amount or the scanned items before Save.

**Risk.** `AddExpenseScreen.kt` (31 KB) already holds the two bodies. Expect to split it into files as part of
this, without changing behavior first (one commit), then the redesign.

---

### W4 · Duplicate-expense warning (after W3)

The receipt reader already returns `merchantName`, `printedDate`, `printedTime` and the total
(`domain/receipt/ReceiptOcr.kt`). After a scan, look in the same group (or across one-time splits) for a
non-deleted expense with the same total and currency, an expense date within ±1 day of `printedDate`, and a title
containing the merchant name (case-insensitive). On a match, show the "Already added?" card (mock frame 3c):
**Open that one** / **Add anyway**. No schema change. Pure matcher in `domain/expense/`, unit-tested. Manual
entries without a receipt are not checked in v1.

---

### W5 · Sign-in fields won't focus after sign-out (bug)

**Report.** After signing out on a tester's phone, the email field (and the test-password field) on
"Sign in with email" would not take focus and no keyboard appeared. Buttons still worked. Killing and
reopening the app fixed it. Platform not recorded; assume iOS until reproduced.

**Not reproduced yet.** Reading the code didn't find it. Leads, in order:
1. A **focusable `Popup`** left in the window. `EvContextMenu.kt:156`, `HomeCards.kt:144` and
   `DeleteBillSheet.kt:53` use `PopupProperties(focusable = true)`. On Compose iOS a focusable popup takes
   keyboard focus for its own layer. If one outlives its screen (sign-out pops `Route.Home` while a menu or
   sheet is mid-exit), fields underneath can't get focus, while plain taps still pass through.
2. The sign-out path: `onSignedOut` navigates with `popUpTo(Route.Home) { inclusive = true }`
   (`EvenlyNavHost.kt:84`) and `SignOutFlow.Dialog()` (an `EvModalScaffold`) may still be animating out.
3. Anything that calls `clearFocus` or hides the keyboard in a `LaunchedEffect` on the shell being torn down.

**Repro to try on the sim.** Sign in with the debug password (memory: *Evenly debug sign-in*), open a long-press
menu or a sheet, sign out from Profile, then try the email field. Also try with the "changes aren't saved"
dialog showing. Fix the cause, add a note to `ui/AGENTS.md` if it's a general rule (e.g. "no focusable popups
for menus").

---

### W6 · Make sharing obvious

- **After creating a group** (owner call 2026-11-25, mock `design/brainstorm/feedback-nov-design-calls.html` 1A+1B):
  both. (1) The tip bubble on the top-bar share button, once, right after `NewGroupSheet` → `Route.GroupHome`.
  (2) An "Invite your friends" card at the top of the Expenses tab with the link, Share and Copy, and a
  prominent "No app needed" chip (the "without the app" part is the point). The card stays until **someone
  else joins the group** by any route (the group link, or a bill link that adds them as a member), not
  until the first share or expense: a join is the proof the owner can share. Derive it from membership
  (another real user member), not a device flag, so it holds across devices.
- **Long-press menus:** add **Share** to group cards (`HomeCards.kt` ~L109) and one-time split cards
  (`QuickSplitCard.kt` ~L166), next to Open / Archive / Delete. It opens the same share sheet as inside.
- Mock the tip and the menus first. Run `ux-firsttimer` as Sam (the invited friend).

---

### W7 · Help center that Google and AI overviews can read (`web/` only)

People who get stuck search Google ("how do I split an expense unevenly in Evenly") and act on the AI
overview. For an overview to quote us, the answer has to be a crawlable page that states the steps plainly.

- `split-evenly.app/help` plus one page per question, **prerendered** with the existing `prerender.mjs`
  pipeline. Each page is a short question title, a numbered list of steps, and one screenshot. Add `HowTo` or
  `FAQPage` JSON-LD, add each page to `sitemap.xml`, and give each page its own `seo.ts` entry and canonical URL.
- First articles (from this round): split an expense unevenly (percentage) · split a restaurant bill by item ·
  share a group with someone who doesn't have the app · record or change a payment · add a screenshot of a
  payment · **move everything to your own account after you sign up** (see W9) · turn a one-time split into a
  group (once that exists).
- Verify with Google's Rich Results Test and Search Console after deploy. Deploying is outward-facing:
  **propose, don't perform** (memory: *Evenly site deploy*).
- Optional later: link the help page from Profile → Help in the app.

---

### W8 · "Same person?" cards on the People tab

**What testers saw.** One tester made two groups with the same friends, so each friend exists twice as a
hand-typed name.

**What exists.** `person_links` and the People tab (`docs/features/people-tab.md`) already link names, but
only from inside one person's page ("Same name elsewhere", plus a blue dot on the list).

**Owner direction.** Bring it to the surface. On the People list, when hand-typed names match exactly
(case and spacing ignored) across different groups, show one card per name with the groups it appears in and two
buttons: **Dismiss** (left) and **Link these 2 people** (right; the count follows the matches). Link writes the
same `person_links` rows the person page writes; Dismiss writes the existing `NOT_SAME` rows, so the card
never comes back. Same matching rule as today: exact name only, hand-typed names only, never two real accounts,
never two people from the same group. Mock it.

**Revised 2026-12-01** (`design/brainstorm/same-name-and-known-people.html`, option 1A). The card asks **"Are
these the same Purity?"** with no description, then one tinted row per person: "in" + their first group as a
chip + every other group as an emoji, and what they owe on the right. Tapping a row lists all their groups
in place. Buttons are **Different people** and **Same person**; what each writes is unchanged.

---

### W9 · "I signed up. Where are my books?" (future feature: [claim-your-books.md](claim-your-books.md))

Today a friend who was a hand-typed name becomes themselves only by opening a **group link** and answering
"Is this you?" (`IdentityClaimCard.kt`) for that group. A friend who installs the app on their own sees an
empty home. One-time splits have no claim path at all.

Candidate direction, for the owner to choose: from the People person page, **"Invite Bob to Evenly"** creates
one link covering every group and one-time split that Bob is in (via `person_links`). Opening it and signing in
joins all of those groups and claims Bob's name in each. The help article (W7) explains it either way. This
needs a server design (new RPC over `person_links` + group joins, RLS). Write its brief after W8 lands.

---

### W10 · Home card layout (owner call 2026-11-26)

Mock: `design/brainstorm/home-cards-and-make-group.html`, frame "4.4 revised". Every group and one-time card:
title with a small grey "· N people" on the same line (the name ellipsizes first), then the balance chips right
under the title, left-aligned: "Owe $50" (amber) and/or "Owed $100" (green), one chip or two. The subtitle that
repeated "You owe and you're owed" goes. A settled card keeps today's layout: people count under the name,
"Settled" on the right.

### W11 · Make a group from one-time bills (owner call 2026-11-26)

Same mock, section 3. Chosen: **3.1** (a strong card at the top of Home when 2+ one-time bills have exactly the
same people; "Not now" hides it for that set for good), **3.4** ("Make a group with Bob, Tom" in a one-time
bill's long-press menu), **3.5** (pick the bills, grouped Same people / Some of the same people / Other bills,
matches pre-ticked) and **3.6** (name it, create). Not chosen: the overlap hint (3.2) and the New-sheet entry
(3.3). Partial overlap still shows up in 3.5's middle section. Needs a data model first: a one-time bill is a
hidden one-bill group (`Group.isQuick`), so "moving" bills means re-parenting expenses, payments and people
across groups, server-side. Agree that model with the owner before Compose.

## Parked (future release, not scheduled)

- **One-time splits → group** moved out of Parked, now W11 (owner call 2026-11-25): suggest from **2** one-time splits.
  The same people in both is a strong suggestion; a large overlap (Bob+Tom, then Bob+Tom+Henry) is a quiet
  hint. 3C (card opens a pre-ticked selection) is the direction; entry points get their own mock first.
- **Verified payments.** A second tick on payments that have a screenshot.
- **By share** and **Exact amounts** split modes come back only if testers ask for them.

## Rules every session follows

Same as the October round: read root `AGENTS.md` and the nested `AGENTS.md` for every tree you touch, mock
before Compose, green on both targets, `ux-firsttimer` before calling UI done, one commit per slice, and
outward-facing steps (deploys, Supabase changes) are proposed rather than performed. Each session fills in §7
of its own brief.
