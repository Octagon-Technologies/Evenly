# `domain/` — money math and pure logic

Governs `domain/**`. This layer is **pure**: no Room, no Supabase, no Compose, no I/O. That is what makes it
unit-testable on both JVM and Native, and it is the reason `MoneyLoop` / `ConflictFlow` tests can run in
`iosSimulatorArm64Test`. Persistence rules live in `../data/AGENTS.md`; screens in `../ui/AGENTS.md`.

**Keep it pure.** If a change here needs a repository, a DAO, or a clock, take it as a parameter instead. The
repositories already pass collaborators in (see the optional-ctor-dep pattern in `../data/AGENTS.md`).

## Money is integer subunits, never floating point

All amounts are `*_subunits` integers in the expense's own currency, and **stored** balances stay per currency.
A person sees one figure in a currency they pick (owner call, 2026-12-22, `docs/features/display-currency.md`):
`fx/CombinedBalance.kt` converts each side of each currency once at today's rate and the total is the sides'
difference, which is exactly what Settle asks for (`convertSide` splits a side across its lines). A currency with
no rate stays out of the total and is shown beside it. Converted amounts are never stored; a converted payment
stores only the rate, on each allocation. Old rates are used without a warning.

**Every split runs through the largest-remainder allocator (`allocate`).** It is penny-exact by construction:
the remainders are handed out deterministically so the parts always sum back to the total. A $10 line over 3
units bills 334/333/333 with no leak. If you are writing a division that produces money, you are almost
certainly meant to call `allocate` instead.

**Never multiply two money-sized Longs directly.** `total * weight` passes `Long.MAX_VALUE` on real input (a
$40M bill at weight 4e9) and wraps silently on both JVM and Native, so one share goes negative. Use
`mulDivRem` (`Allocator.kt`), which is exact past 64 bits; `test-vectors/bill-split.json`
`largeProductPreservesExactAllocation` pins it for both engines.

**A money rule gets ONE home here, even a trivial one.** `BillTotal.kt` holds what a bill adds up to and the
two ways that sum stops being a legal expense (`billTotalProblem`); it lived twice in `data/repository/` and
the second copy called no validator at all, so create and edit refused a negative bill and *undo* stored one.
`Convert.kt` holds where a converted amount stops being a `Double` — call `convertSubunits` **once per figure
a person reads**, never once per row behind it: rounding fifteen shares and summing is not the same number as
summing and rounding once, and the drift changes sign with the rate.

## `BillSplit.kt` — the itemized engine

`splitBill` is the pure function that turns line items + claims into per-person amounts. It is the single
source of truth for itemized money; `BillRepositoryImpl.materializeShares` only *persists* what this returns.

**A line's units are distributed by portions.** A portion is a *quantity of units + the people splitting it*:

- a **solo** assignment is an `item_claims` row (per-user quantity);
- a **shared slice** is a set of `item_shares` rows sharing a `portion_id` + `quantity`.

MULTIPLE distinct slices coexist on one line — "Andrew ×2, Bob ×3, {Bob,Mary} ×1, 2 left" — which the old
single all-leftover set could not express. **A person can hold several slices of the same line at once** —
solo on one serving, sharing another — because the active unique index is `(item_id, user_id, portion_id)`,
per-portion and not per-item (`schema.sql`, `ItemShareEntity`). The older "at most one shared slice per
line, keyed `(item_id, user_id)`" written here described an index that does not exist. A **null
`portion_id` is a legacy all-leftover slice** and must keep reading byte-identically, so old bills are
unchanged.

The portions path is penny-exact and returns `perItemByUser` (the per-line "who pays what"). Leftover units
reconcile as UNCLAIMED. Over-claim is **surfaced, not capped** — `ItemStatus` is RESOLVED / UNCLAIMED /
OVERCLAIMED and the UI shows the gap rather than silently rounding it away.

**The line total is the entered source of truth.** `expense_items.line_total_subunits` is what receipts print
("4 … $96.00") and stays penny-exact even when it doesn't divide evenly. Per-unit is **derived** for display
(`perUnitSubunits` = round(total ÷ qty)). `unit_price_subunits` is **vestigial** — kept populated with the
rounded per-unit for backward compat, but read `line_total_subunits` as truth. `splitBill` splits each line
total across its claimed units via the allocator, so claiming 2 of 4 units pays 2 of the 4 slices.

**Bill extras:** tax, gratuity, and **other charges** split **proportionally**, tip **always splits
evenly**, discount is **negative-proportional** — all penny-exact through `allocate`.
`otherChargesSubunits` (added 2026-08-08) is a printed charge that is none of the others: a delivery fee,
bottle deposit, bag fee, or card surcharge. It shares tax's proportional bucket, and `TabBreakdown.taxSubunits`
folds all three — the breakdown explains one person's number, and splitting it three ways when they ride
identically tells the reader nothing they can act on. The bill *editor* keeps them apart, because there the
amounts are being entered. `splitBill` still supports
`TipSplitMode.PROPORTIONAL`, but the editor no longer exposes the toggle and always sends `EVEN`; leave the
domain support in place, just don't wire a new UI to it.

**The engine states its own preconditions and does not trust its callers.** `validate` in
`BillRepositoryImpl` refuses these at entry, but rows also arrive from sync and from the web guest path,
where nothing re-checks them, so `splitBill` normalises rather than assumes (`review/findings-domain.md`):

- **A line total is never negative** — clamped at 0. A negative one makes largest-remainder leak a subunit
  *and* hands its claimants a share below zero.
- **A discount never exceeds the item subtotal it rides proportional to** — clamped to it. Past that the
  claimant's `items − discount` goes negative while the parts still sum to the bill, so no conservation
  check catches it; `ShareDao`'s `remaining > 0` filters then erase the credit and the payer reads as owed
  MORE than the bill. Clamp at the boundary, never per person: that would break conservation.
- **"Fully claimed" is a statement about units** — every line RESOLVED, never `claimedSum >= fullSubtotal`.
  A comped bill is finished and costs nothing; the two are not the same question.
- **Order must not decide money.** `allocate` sorts its own weights, individual claims sort by `UserId`, and
  shared portions sort by `portion_id` — because portions consume a line's unit costs in list order and the
  DAO queries carry no `ORDER BY`, so an unsorted list gave two devices different answers for one bill.

## Settlement: `remaining` is derived, never stored

A share's `remaining` is `owed − Σ(applied allocations of non-voided settlements)`, and the payer's own share
is always 0. An expense is settled iff every share's derived remaining is 0. Allocation runs **oldest-first**
within whatever set the payment is scoped to. There is no stored "settled" flag to go stale — do not add one.
The persistence consequences are in `../data/AGENTS.md`.

**Money paid beyond what was owed is `extra`, and what it pays for is derived too.** `spreadExtra`
(`settlement/ExtraMoney.kt`) hands it to the payer's own open bills, oldest first, on every read; what is left is
a debt line the other way with `isExtra` set. So `remaining` after allocations alone is not the answer, and it is
never negative once it leaves the data layer. Its SQL twin is `_group_ledger`: change both together. Only the
group and People settles may create extra, through `CashPlan`; one bill keeps its limit
(`docs/features/overpayments.md`).

## Everything a person reads is netted per pair (D-02, reversed 2026-12-15)

If Tom owes Bob $100 and Bob owes Tom $50, every screen says Tom owes Bob $50, once, and Settle asks for that
same $50. **One number per pair everywhere is the rule**; the old "never net" version of D-02 protected the same
thing, after Balances said $50 while Settle asked for $100. So never net on one screen and not another
(`docs/features/netted-balances.md`).

- `buildDirectedBalances` (`balance/BilateralBalance.kt`) is the **ledger view**: both directions, because a
  payment lands on one direction's shares. Don't show its output to a person.
- `netByPair` is the **only** place the subtraction happens. Every reader goes through it: the People tab and
  the group Balances tab (the same screen, `Person.netTotals` / `netYouOweTotals`), Home and Overview. No
  `forward - reverse` anywhere else.
- **The scope of the input decides what nets.** People on All groups nets across groups; a group filter, the
  Balances tab and Home's group card net inside one group. Linked names net as one person.
- Converted to one currency, a pair's currencies net into one figure (`combineBalance`, and `observeBalances`
  in the group's currency). Before conversion they never do, and triangles are never simplified.
- **A converted payment allocates in each share's own currency** (`settlement/ConvertedAllocation.kt`), with
  the rate on the allocation. A converted share within `conversionSlack` of clearing clears; the server allows
  the same slack, so the two move together. Never with extra money.
- A pair that comes out even is *Paid up*, though its expenses can still be open on both sides.
- **Writing a net payment is `settlement/NetPayment.kt`**, the write-side twin of `netByPair`: one settlement
  per group and direction, never one for the difference, because an allocation can only pay the debtor's own
  share. The smaller side is paid in full first, then the cash comes off the larger side, oldest first. All
  legs go through `PeopleRepository.recordPayment`, which writes them in one transaction.

`balances.ts` in `web/src/lib/money/` is the TS twin of `buildDirectedBalances`. It has no vector file, so
`web/test/balances.test.ts` mirrors `BilateralBalanceTest` case for case.

## This math is implemented twice. Changing it here is half the job.

`Allocator.kt` and `BillSplit.kt` are hand-ported to TypeScript in
`web/src/lib/money/` so a web guest's total is instant on a restaurant connection
(`WEB_CLAIM_SPEC.md` §2.10). **Kotlin is the authority** — it is what the ledger records; the port is
only what the guest sees, and is allowed to be stale by one poll, never to disagree.

`test-vectors/bill-split.json` runs against both engines and a divergence is a red build
(`.github/workflows/money-vectors.yml`). So a rule change here is not done until:

1. the TS port changes with it, in the **same commit**;
2. a vector that would have caught the old behaviour is added and recorded from Kotlin —
   `cd code && EVENLY_VECTORS_RECORD=true ./gradlew :shared:testAndroidHostTest --tests '*BillSplitVectorsTest*'`.

Never record to turn a red build green; see `test-vectors/README.md`. The vectors file is declared as
a test input in `shared/build.gradle.kts` precisely so a vectors-only edit cannot pass as UP-TO-DATE.

## Categories

`CategoryDefaults` holds the built-in set in app code and mirrors the legacy `ExpenseCategory` ids and
colors. A group's effective categories are defaults until it customizes; see `../data/AGENTS.md` for the
copy-on-write materialization.

## Tests are the specification for this layer

`commonTest` and `iosTest` cover the money loop and the conflict flow. When you change an allocation rule,
add the case that would have caught the old behavior — this is the layer where a regression is a wrong dollar
amount in someone's real dinner, so a test here is worth more than a paragraph anywhere else.

```bash
cd code && ./gradlew :shared:testAndroidHostTest :shared:iosSimulatorArm64Test
```
