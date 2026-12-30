# Display currency and converted payments

**Status:** Built on `feat/fx-display-currency`, not released. Server change live on the hosted project since 2026-12-22.

## What it must do

A person you owe in one currency and who owes you in another (Purity: a USD Airbnb, a KES loan) shows as one
amount, in a currency you pick, at today's rate. Settle up asks for that same amount and records it as one
payment.

- **Show in.** A labelled field at the top of the person's balance card ("Show in USD: US Dollar"). Picking a
  currency only changes what you see. It is remembered per person on this device (`DisplayCurrencyStore`), and
  defaults to the currency of the list they were tapped in.
- **One currency per list** (owner, 2026-12-27). Every row of People, or of a group's Balances tab, shows in one
  currency, and "Owed to you" and "You owe" are those rows added up (`listTotals`). Before, the cards stacked one
  line per currency, which read as an amount and its conversion, over rows that each picked their own currency. The
  "Show in" button in the title row changes it, and is there only when something is in another currency. Remembered
  per filter; defaults to the group's currency, else the only one in use, else your base
  currency (`listCurrencyFor`).
- **USD when nothing is picked** (owner, 2026-12-29). New accounts start with USD as their base currency, whatever
  the phone's region; only Profile > Base currency changes it. That
  picker lists common currencies first and saves on its "Use KES" button, never on a row tap.
- **One rule for every figure.** Each side of each currency converts once at today's rate; the total is the
  difference of the sides (`combineBalance`). The person page, the People list, the group Balances tab and
  Settle all show the same numbers to the subunit.
- **Disclosure.** One foreign currency: "Converted at 1 USD = 130.38 KES · Rates ›". Several: "Converted from N
  currencies · Rates ›". The Rates sheet lists every rate, the converted and entered amount, and the total.
  Rows on the person page carry "≈ KES 5,215.14" under a foreign amount.
- **No rate.** A currency with no rate stays out of the total (a list's card gives it its own "+" line) and shows on its own "and" line as a chip, with
  "We don't have a rate for MGA yet, so it isn't in the $1,461.06." No staleness warnings.
- **Rates.** open.er-api.com (166 currencies). A snapshot ships in the app (`BakedFxSnapshot.kt`), refreshed by
  `code/scripts/refresh-fx-snapshot.py` before every store build.
- **New expenses** start in the currency of the group's newest expense.

## Converted payments (Settle up, option A)

Settle offers the person's currencies plus the one their page shows. Picking one converts every other line into
it: each side of each currency is converted as one figure and split across its lines with `allocate`
(`convertSide`), so the lines add to the side and the payment to the page's total. Each line leads with its
entered amount.

The payment is written in the chosen currency. Its allocations stay in each share's own currency, with
`settlement_allocations.fx_rate_used` / `fx_rate_date` set when that differs from the payment's
(`allocateConverted`). Nothing derived changes: a share's remaining still subtracts allocations in its own
currency, on the client and in `_group_ledger`.

Rounding: a converted share within its rate's slack of clearing clears, so a settled bill never keeps a stray
subunit. `conversionSlack` is `ceil(rate / 2) + 1` per converted allocation, in the payment's currency, and the
server allows exactly that (`private.payment_value` / `private.conversion_slack`).

Must not:
- carry extra money (paying ahead) on a converted payment. Extra is owed back in one currency. The sheet says
  "pay up to …" and the server refuses it.
- change a converted payment's amount. The edit sheet says to remove it and record it again.

## Server change

`supabase/rollouts/20261222_converted_payments.sql` (rollback alongside). `save_payment` and
`check_mobile_allocation` accept an allocation in another currency only with a positive rate, compare the
converted sum within the slack, and keep exact sums for same-currency payments, so older builds are unaffected.
Applied to the hosted project 2026-12-22, after checking the hosted bodies matched `main`; it must stay ahead of
any build that records a converted payment.

## Proof

- `ListTotalsTest` (cards equal the rows), `CombinedBalanceTest`, `ConvertedAllocationTest` (incl. every partial payment lands inside the server slack),
  `ConvertedPaymentRepositoryTest` (USD pays USD + KES, oldest first across currencies, refusals).
- Server: 9 cases on a scratch Postgres 16 (exact same-currency, converted inside and past the slack, no rate,
  extra money, overpaying a share); the rollback restores the old refusal.
- Simulator: Bob in KES, page and Settle agree at KES 319,870.32. No converted payment has been recorded yet.
