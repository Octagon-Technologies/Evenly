# Overpayments: paying more than you owe

**Status:** built on `feat/overpayments`, stacked on `feat/netted-balances`. Server change not applied.
**Mockups:** `design/brainstorm/overpayments.html` (approved 2026-12-15); `design/brainstorm/overpaid-in-expenses.html`
(approved 2026-12-16) replaces its Balances cards

Paths are under `code/shared/src/commonMain/kotlin/app/splitevenly/` unless noted.

## 1. What it does

Paying more than you owe, or paying ahead when you owe nothing, is allowed. The extra belongs to you: the other
person owes it to you straight away, with no confirmation from them, and it pays your next bill by itself.

Rules, all owner decisions unless marked:

- **A possible double payment is only the same amount as the last payment, above what is owed.** A different
  amount is an overpayment and is never called a double payment.
- **The sheet warns and never blocks.** Above what is owed it says where the extra goes, and the button becomes
  "Record anyway".
- **Where you settle from sets the limit.** One bill takes only what is left on it and keeps its errors. The group's
  Balances tab covers that group. People covers everything with that person, or one group when filtered.
- **Extra pays the next bill by itself, oldest bill first.** Copy: "This will be subtracted the next time you owe
  Cynthia money."
- **Extra stays in its group.** Paid from People, it goes to the group the two last shared a bill in (build
  decision, shown in the approved mockup). It does not pay bills in another group, but People still nets it.
- **Deleting a bill cancels what was paid directly on it**; that money does not become extra. A payment that
  covered several bills only loses that bill's part (build decision).
- **Extra that had paid a deleted bill goes back to being extra.**
- **A share lowered after it was paid** turns the difference into extra.

### Where it shows (2026-12-16)

A balance must add up on the page it is opened from. "You owe $8.94" over a single $1.06 expense sent people to
Balances to find the other $7.88.

- **Expenses tab:** one foldable **Overpaid** card right above the expenses (`OverpaidCard.kt`), closed by default,
  with the amount in its header. Open, it lists everyone who paid extra either way. Not shown under Settled or a
  filter. It reads the same `Person` data as Balances, so the two can't disagree.
- **Pay back** opens the payment sheet with only that person's extra ticked. Open expenses stay open.
- **Balances tab:** no card for ordinary extra or a lowered share; it is in what is owed, and the row says
  "1 expense + $7.88 paid extra".
- **A possible double payment is still a card in Balances**, because it asks something: "Review payment" or
  "Approve" (the primary button).

## 2. How it works

`settlements.extra_subunits` is the part of a payment beyond what was owed. It is written once and said out loud by
the caller (`NewSettlement.extraSubunits`); a payment that doesn't fit and doesn't say so is refused, so a stale
screen can't overpay by accident.

What extra has paid for is **derived on every read and never stored**. `spreadExtra`
(`domain/settlement/ExtraMoney.kt`) hands it to the payer's open bills, oldest first, and `_group_ledger` in
`supabase/schema.sql` is its SQL twin. That is why deleting a bill or editing a share needs no repair step. What
nobody has used yet reads as one more debt line the other way (`isExtra`), so netting needs no special case.

Paying extra back is an ordinary payment the other way with no bills, all of it extra.

An edit that raises a payment fills what is owed and the rest becomes extra; one that lowers it takes the extra
first. An edit made from one bill keeps that bill's limit.

## 3. Known limits

- The website shows extra and can pay it back, but can't pay ahead.
- With nothing owed, only "you paid" can be recorded, not "they paid you".
- While someone owes you, Settle records what they pay you. You can't pay further ahead until that is even or you owe.
- Someone you never shared a bill with has no group to hold the money, so there is no button.
- A payment's row keeps the split it was recorded with ("$20.00 for bills, $80.00 extra"). What the extra was used
  on later is on the person's page.
- "Approve" on a possible double payment is remembered on this phone only.

## 4. Rollout

1. `supabase/rollouts/20261215_payment_links.sql`, then `20261215_extra_money.sql`. Both before any phone has this
   build: the app sends the new column on every payment.
2. Deploy `web-claim`, then the site.
3. The app.

Undo with `20261215_extra_money_rollback.sql`.
