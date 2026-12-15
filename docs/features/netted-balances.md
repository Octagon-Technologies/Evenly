# Netted balances: one amount per person, the breakdown on their page

**Status:** in progress on `claude/nice-ptolemy-d9y57w`
**Owner agent/session:** design session 2026-12-15 (remote); build needs a session with a Mac (iOS gate)
**Mockup:** `design/brainstorm/people-netted-final.html` (locked). Rounds 1 to 6 in
`design/brainstorm/people-history-and-net*.html` hold the rejected options and why.

Paths below are under `code/shared/src/commonMain/kotlin/app/splitevenly/` unless noted.

---

## 1. Behavior brief

**Problem.**
1. *Two numbers for one friend.* If I owe Cynthia $100 and she owes me $50, People and the group Balances tab
   show her twice ("owes you $50", "you owe $100"). The owner had to subtract in a calculator app before
   settling, which defeats the app.
2. *Paid-up history vanishes.* After a payment, the person page goes empty (it only lists expenses with
   money still owed, `domain/people/People.kt` ~line 390), and paid-up people hide in a collapsed section.

**User outcome.** Every list shows one amount per person, the difference. The person page shows how it
was reached, and Settle asks for exactly that amount, paid in full or in part.

**This reverses D-02** ("balances are never netted", `domain/AGENTS.md`). D-02 existed because Balances once
showed $50 while Settle asked for $100. The new rule keeps that guarantee the other way round: **every
place that shows a person's amount shows the netted amount, and Settle asks for the same netted amount.**
`domain/AGENTS.md` and `ui/AGENTS.md` (Balances tab paragraph, People notes) are rewritten in the same
commit as the domain change.

**Non-goals.**
- No Raw / Balanced (or Separate / Net) switch. Considered over rounds 2 to 5 and dropped by the owner.
- No change to how an expense's shares are computed or allocated.
- No currency mixing: netting is per currency, always.

**Platforms and systems affected.** Android, iOS. Layers: `domain/balance`, `domain/people`, `data/`
(settlement writes), `ui/screen/people`, `ui/screen/group` (Balances tab, Overview), `ui/screen/home` (group
card), `ui/screen/settle`. `supabase/` and `web/` (O1, O2).

---

## 2. Decisions (owner, 2026-12-15)

| # | Decision |
|---|---|
| N1 | People list keeps today's UI. A person appears **once**, under *Owe you* or *You owe*, at the difference. No "both ways" tag. Totals add up the netted rows. |
| N2 | **Net across groups** on "All groups": Lisbon and Flat bills balances with the same person combine into one amount. Filtered to one group, only that group nets. |
| N3 | The **group Balances tab nets too** (one row per person). So do the Overview card and the Home group card, which sum the same rows (otherwise the same pair shows two numbers). |
| N4 | **Person page = design A:** hero "You owe Cynthia $50.00" (or "Cynthia owes you"), under it "You owe her $100.00" and "She owes you − $50.00", then **Settle up**, then every expense newest first, each labelled "She owes you" / "You owe her". |
| N5 | Person page history: a person with nothing owed opens on their paid-up history (paid expenses greyed and struck through, plus the payments that cleared them); a person with something owed opens on what's owed (round 1, section 2). |
| N6 | Paid-up people stay visible, greyed, under the owing sections, newest payment first; anyone paid up over 30 days ago folds under "Earlier · N". |
| N7 | **Settle** lists both directions with ticks, then "You owe her $100.00 / She owes you − $50.00 / You pay Cynthia $50.00" (fixed, not editable), and one button: **Pay Cynthia** when you owe on balance, **Record payment** when they do. No tabs. No hint line, no caption under the button. |
| N8 | The button opens today's `RecordPaymentSheet` prefilled with the net amount; any lower amount is a part payment ("$30.00 of $50.00 · $20.00 left"). |
| N9 | On save, the smaller side cancels out in full first, then the cash comes off the larger side, oldest expense first. |
| N10 | The settle-side memory fix from the first request is moot once every screen shows one direction; drop it unless some screen keeps two sides. |

---

## 3. Acceptance criteria

- Given I owe Cynthia $100 and she owes me $50 in Lisbon, then People (All groups), People (Lisbon), the
  Lisbon Balances tab and Lisbon's Home card all show "You owe Cynthia $50.00", once.
- Given she owes me $60 in Lisbon and I owe her $20 in Flat bills, then People on All groups shows "Cynthia
  owes you $40.00"; filtered to Flat bills it shows "You owe Cynthia $20.00".
- Given the amounts are equal, she appears under *Paid up* ("even"), not in either owing section.
- Given two currencies with the same person, each currency nets separately and shows on its own line.
- Given I tap Pay Cynthia and save $50.00, then both sides read 0 and she moves to *Paid up*.
- Given I save $30.00, then my $100 is reduced by $50 (cancel-out) + $30 (cash), her $50 is cleared, and
  every screen reads "You owe Cynthia $20.00".
- Given I untick an expense on Settle, the fixed total recomputes from the ticked lines only.
- Cross-group settle writes per-group payments (see §4); each group's own Balances tab stays consistent.
- The person page timeline includes paid expenses and payments when on the history view (N5).

| State | Expected |
| --- | --- |
| Before first pull | Blank, never a false "nobody owes anyone" (`HydrationTracker`, as today). |
| Offline | Local-first; payments queue and push later, as today. |
| Payment edited / removed later | Both linked halves change together (see O1). |

---

## 4. Data and math

- `buildDirectedBalances` (`domain/balance/BilateralBalance.kt`) keeps returning both directions: the
  ledger still needs them. Add a pure `netByPair` step (per person, per currency, and per group or across
  groups by scope) that every **reader** uses. Unit-test it next to `BilateralBalanceTest`.
- `domain/people/People.kt`: `owing` / `youOwe` become disjoint (a person is in at most one per currency);
  `settled` includes "even" pairs and keeps people with history after payment; person expenses include paid
  lines for the history view.
- **Writing a net payment.** No new column is needed for the money: in each group the payment touches, write
  one settlement in each direction. The smaller side's debtor "pays" the cancel-out amount; the larger
  side's debtor pays the cancel-out plus the cash. Each allocates oldest-first within its group via
  `applySettlement`, as today. Across groups, split the cash oldest-group-first (the existing
  `RecordPaymentSheet` split), and cancel out per group where both directions exist in that group.
  A cross-group cancel-out (she owes me in Lisbon, I owe her in Flat bills) cannot be one settlement, since
  a settlement belongs to one group: write it as one settlement per group, each direction paid in full by
  the cancel-out amount (O3).
- Owner's earlier preference (round 1, Q3): show the pair as **one** payment entry, edited and undone as one.

---

## 5. Answered questions (owner, 2026-12-15)

| # | Decision |
|---|---|
| O1 | Add nullable `settlements.link_id`. The two halves show, edit and undo as one payment, and send one push. **The owner applies the migration**, before any build that syncs the column runs. |
| O2 | The web group page nets in this work too, and so does its Settle sheet: it pays through the server, so it needs a server function that writes the net payment. Nothing is deployed without the owner. |
| O3 | A cross-group cancel-out is recorded as paid in each group and names the other group ("cancelled out with Lisbon"). |
| O4 | Merge `codex/evenly-correctness-dec13` before slice 4, so net payments are written on its payment saving and sync. |

---|---|---|
| O1 | Link the two halves of a net payment so they show, edit and undo as one entry? | Add nullable `settlements.link_id` (server first, §4.4), group by it in `PaymentListSection`. Without it, the history shows two payments. |
| O2 | The web group page (`web/src/lib/money/balances.ts`, `web/test/balances.test.ts`) shows both directions under D-02. Net it too? | Yes, so the web and app show the same number for the same pair. |
| O3 | Cross-group cancel-out recorded as "paid in full" settlements in each group: acceptable on each group's own history? | Yes, labelled as a cancel-out with the other group named, once O1 lands. |

---

## 6. Test plan

| Criterion | Proof |
| --- | --- |
| Netting per pair, per currency, per scope | `netByPair` unit tests (`commonTest/domain/balance`) |
| People sections disjoint; even pairs → Paid up; history kept | `PeopleDirectionsTest`, `PeopleBalancesTest` updated |
| Net payment write: cancel-out + cash, oldest first, part payment | New allocator test in `commonTest/domain/settlement` |
| Balances tab / Home card one row per pair | `BalanceRowsTest` updated |
| Both targets | AGENTS.md §5 commands, including `linkReleaseFrameworkIosArm64` |
| Screens | iOS simulator run, light + dark; `ux-firsttimer` (Diego settling with one friend) |

---

## 7. Slices

1. Domain: `netByPair` + People sections + rewrite D-02 in `domain/AGENTS.md`. Tests.
2. UI readers: People list, Balances tab, Overview, Home card. `ui/AGENTS.md` Balances paragraph rewritten.
3. Person page design A + history view (N4, N5, N6).
4. Settle: two-direction ticks, fixed net, one button, sheet prefill, net payment write (N7 to N9).
5. O1 link column (server first). O2 web display and web settle.
