# Changing who paid after people have paid

**Status:** built (`feat/payer-change-and-readability`); database, `web-claim` (v44) and web live 2026-12-26; app not released. Until this branch is on `main`, the next push to `main` replaces the site with one that lacks the sheet
**Mockup:** `design/brainstorm/payer-change-payments-sheet.html`

## 1. Behavior brief

**Problem.** Changing a bill's payer was refused with "A payment is recorded. Remove it before changing who
paid." It named no payment and led nowhere. On an itemized bill it was allowed, and left payments made to a
person who was no longer owed anything.

**User outcome.** The editor sees exactly which payments are in the way and removes them, with the payer
change, in one tap.

**Decided (owner, 2026-12-26).**
- A sheet lists the payments, with one button that removes them and saves. If a payment also covered other
  bills, they are named, because they become unpaid too.
- Itemized bills follow the same rule. This replaces the 2026-12-13 decision to leave those payments in place.
  Nobody's picks are touched.
- Whoever edits the payer may remove every payment on that bill, including one between two other people. It is
  logged in each affected bill's history. Outside a payer or currency change, a payment is still its two
  parties' alone.
- The app uses the same sheet when a paid expense's currency changes.

**Non-goals.** Moving a payment to the new payer; editing payments from the sheet; changing the web currency.

## 2. Rules

- **Both or neither.** The payment ids travel inside the edit (`void_payment_ids` in `p_expense`,
  `voidPaymentIds` on the web), so the server removes them and changes the payer in one transaction. The app
  does the same in one Room transaction.
- **The list must cover every live payment on the bill.** If one is missing, nothing is removed. In the app the
  sheet opens again with the new list; the web server answers `PAYMENTS` with it.
- **A netted payment goes whole**, including its rows in other groups' bills, and shows as one line with the
  cash that moved.
- **The list is ignored when neither the payer nor the currency changes.**

| State | Expected behavior |
| --- | --- |
| No payments on the bill | Saves at once, no sheet |
| Offline | Applies locally; the ids are sent with the edit |
| Someone else's edit won meanwhile | The app puts the payments back (`kept_payments` in `merge_expense`'s answer), and history says the removal didn't happen |
| Server without this rule | Same as above: the payments are put back |
| Undo on the web after new payments to today's payer | Refused with `CHANGED_SINCE` |
| Web page older than this change | Its itemized payer change gets the generic refusal. Nothing is written |

## 3. Proof

`supabase/tests/payer_change.sql`, `tests/races/races.sh` race 3, `ExpenseRepositoryTest`, `BillRepositoryTest`,
`SyncTransportTest`, `PaymentsInTheWayTest`, `web/test/payer-change.test.ts`.

## 4. Release order

`supabase/rollouts/20261226_payer_change.sql`, then `web-claim`, then the site, then the app. The rollback file
restores the earlier function bodies.
