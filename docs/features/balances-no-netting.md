# Balances without netting, plus a Payments list (W1)

**Status:** implemented on `claude/balances-no-netting-c61e3a` (`223d086`), not merged; device hand check pending
**Owner agent/session:** W1 session of the November 2026 tester round
(`docs/features/feedback-round-nov-2026.md`)
**Mockup:** drawn after the build to confirm the §7 design calls (owner kept all four). Owner call for this round: build from existing components (`PaymentListSection`, the
payment row, `PaymentActionSheet` / `PaymentEditSheet`, `EvSegmented`, the Home row chips) instead of
waiting for a mock. Design calls that existing UI could not answer are listed in §7.

---

## 1. Behavior brief

**Problem.** Bob owes Tom $50 and Tom owes Bob $100. The Balances tab netted the pair and showed one row,
"Tom owes Bob $50"; Tom tapped Settle up and was asked for $100. Two screens, two answers. Separately, when
someone owed *you*, the settle screen said "Nothing to settle", and payments could be edited only from a
list buried under the pay controls (and not at all from the People person page).

**User outcome.** Every balance figure equals what its Settle screen asks for, either side can record a
payment, and every place a payment can be recorded lists it with a visible "Change".

**Non-goals.** Cross-group netting (still never). The double-payment banner logic. The bill page's
payment chip and sheet (W2). The People tab's "Same person?" cards (W8). Any server or schema change.

**Platforms and systems affected.** Android and iOS (`domain/balance`, `domain/people`, `ui/screen/group`,
`ui/screen/settle`, `ui/screen/home`, `ui/screen/people`, `ui/navigation`), `web/` group page, `spec/`.

---

## 2. Acceptance criteria

- Given Bob owes Tom $50 and Tom owes Bob $100 in one group, when Tom opens Balances, then "You owe" lists
  Bob $100 and "Owes you" lists Bob $50, each expandable to its own expenses.
- Given that state, when Tom taps "Settle up with Bob", then the settle screen asks for exactly $100; when he
  taps "Bob paid you" on the owes-you row, the screen opens on the "Bob paid you" side at exactly $50.
- Given only Bob owes Tom, when Tom opens Settle with Bob, then he can record "Bob paid you" (a payment from
  Bob to Tom) instead of seeing "Nothing to settle".
- Given payments exist, when Tom opens Balances, then a Payments section lists every live payment he is in,
  newest first, each row with a "Change" control that opens the existing action and edit sheets.
- Given payments with Bob, the settle screen shows them at the top under "Payments with Bob", and Bob's
  People page shows the same list (any group they share), editable the same way.
- Home group card shows both directions when both are open; Overview lists both rows; People shows what
  each person owes you in each group, gross; the web group page shows both rows.

| State | Expected behavior |
| --- | --- |
| Empty (no debts, no payments) | "All settled here 🎉" empty state, as before |
| No debts, some payments | "All settled here..." line plus the Payments list |
| Settle with nothing either way | "Nothing to settle with X." plus the payments list |
| Edit refused (above what's owed / not a party) | Existing edit sheet keeps the sheet open with the reason |
| Offline | Unchanged: payments write to Room and sync later |

---

## 3. Constraints

- No data-model change. `remaining` stays derived; payments go through `applySettlement` /
  `editSettlement` / `voidSettlement` as before.
- Compatibility: rows written by older builds are read the same way; only the *display* of balances changes.
  An older build still nets, so two devices on different builds can show different balance figures until
  both update.

---

## 4. Test plan

| Criterion | Proof | Where |
| --- | --- | --- |
| No netting, any shape | `BilateralBalanceTest` (rewritten) | `commonTest` |
| TS twin agrees | `web/test/balances.test.ts` (same cases) | `web` |
| Balances amount == Settle amount, both people; "Bob paid you" clears only Bob's side | `MoneyLoopTest.opposing_debts_show_both_directions_and_each_matches_its_settle_amount` | `iosTest` |
| Balances rows: two rows, distinct keys, own breakdowns | `BalanceRowsTest` | `commonTest` |
| People amounts gross, offsets listed | `PeopleTest.amountInAGroupIsWhatTheyOweThere...` | `commonTest` |
| Screens | Manual run on the iOS sim + `ux-firsttimer` | §7 |

---

## 5. Scout findings

- `buildBilateralBalances` netted forward minus reverse per pair and currency; the FX path in
  `ExpenseRepositoryImpl.observeBalances` re-ran it after converting to base. Renamed
  `buildDirectedBalances`; the FX path now sums each direction after conversion and never nets.
- Settle listed only `debtor == me` lines (the gross), so the two screens disagreed.
- Home summed `+owed −owe` across *peers*, a cross-peer net. `People.kt` netted per group. Overview simply
  lists every `Debt`, so it follows the engine with no change.
- `PaymentListSection` had one caller (settle); the edit affordance was a bare chevron.
- `SettleSingleRoute` / `SettleSingleSheet` had no caller anywhere in `ui/`. Deleted.
- Web: `group.svelte.ts` builds the same debts; `GroupPage.svelte` already renders "You owe" / "Owes you"
  and `SettleSheet.svelte` already records both directions against `record_web_group_payment`, which caps
  per direction (gross) on the server. Its expand key was `peer + currency`, which collides once a person
  is in both sections.

---

## 6. Slices

- [x] Engine + TS twin + spec D-02 + `domain/AGENTS.md` + tests
- [x] Readers: Balances, Home, People (Overview and web follow the engine)
- [x] Settle: "X paid you" side
- [x] Payments list: Balances tab, settle screen (moved to top), People person page
- [x] Delete `SettleSingleRoute` / `SettleSingleSheet`

---

## 7. Completion report

**Verification:** all four §5 gradle checks plus the APK, run on the committed tree:
`:shared:compileAndroidMain`, `:shared:compileKotlinIosSimulatorArm64`, `:shared:linkReleaseFrameworkIosArm64`
and `:androidApp:assembleDebug` built clean. `:shared:testAndroidHostTest` and `:shared:iosSimulatorArm64Test`
passed with 0 failures. That includes `MoneyLoopTest.opposing_debts_show_both_directions_and_each_matches_its_settle_amount`
on iOS, `BilateralBalanceTest` (10), `PeopleTest` (10) and `BalanceRowsTest`. `web` tests: 56/56.
`code/iosApp/run-ios-sim.sh` built, installed and launched the app on `Evenly-balances-no-netting-c61e3a`, where it
is still running. The worktree needed the gitignored `GoogleService-Info.plist` copied in from the main checkout.

**Acceptance criteria checked:** the Bob/Tom amounts (Balances == Settle for both people; "Bob paid you" clears
only Bob's direction) are proven by the iOS end-to-end test against the real repositories. The row mapping
(two rows, own breakdowns, distinct keys) is proven by `BalanceRowsTest`.

**Not verified on a device:** the hand check of the Bob/Tom screens. The simulator tool needs the owner to
grant this session access to `Evenly-balances-no-netting-c61e3a`, and that prompt went unanswered. The app sits
on the signed-out welcome screen. To check by hand: sign in as a `@sharecost.test` user, make a group, and add
"Bob" by name. Add $100 paid by you (split evenly) and $200 paid by Bob (split evenly). Balances should show
"You owe Bob $100" and "Bob owes you $50", Settle should ask for $100, and "Bob paid you" should open at $50.

**`ux-firsttimer` (build-time, walked from the screens' code as Sam and Mara, not on a device):**
- Job 4 (Sam: "do I owe or am I owed?"): pass. Bob sits under the "You owe" label with an amber chip and
  under "Owes you" with a green chip, so direction is carried by text, not color alone.
- Job 5 (Mara: settle up): pass, same taps as before (expand row, Settle up, Pay or Mark as paid).
  "Bob paid you" opens straight onto its own side with "Record $X from Bob".
- Editing a payment: pass. Every row Mara is part of shows a pencil and "Change". Removing a payment takes
  a second confirming tap ("I didn't pay this" / "I didn't get this").
- No P0/P1 found. **P2:** on the received side the over-limit helper still says "Can't exceed the $X you're
  settling". It reads fine, but "Can't be more than the $X Bob owes you" would be plainer.
- **P2:** with a long payment history, the "Payments with Bob" list at the top pushes the checklist down.
- **P3:** a person in both sections may make Sam wonder why the app doesn't just net the two. That is the
  owner's call (D-02), and each row's own button says what it does.
- The new strings pass the jargon blocklist.

**Design calls made without a mock, confirmed by the owner on 2026-11-25** against a hand-drawn mock canvas
(https://claude.ai/artifact/GJfDr9DtUWstjjeBgZsW6Y, private):
- Home group card: when both directions are open, two compact lines ("you owe $X", "you're owed $Y") with the
  existing labels and chips; subtitle "You owe and you're owed".
- Settle screen: an `EvSegmented` switch ("You pay Bob" / "Bob paid you") only when both sides exist; the
  received side records with "Record $X from Bob" and has no "How to pay" block.
- Payments list sits at the top of the settle screen under "Payments with <name>"; every editable row shows a
  pencil + "Change".
- People person page: payments list under the hero card; the old offset note now reads "You also owe <name>
  $X in <group>." (no longer subtracted).

**Discovered but out of scope:** web group page lists payments only on the expense sheet and cannot edit them
(needs a server RPC); `test-vectors` cover bill split only, so `balances.ts` is pinned by mirrored unit tests,
not vectors; the design-system check script fails on a missing `design/system/dist/catalog.js` (pre-existing).
- Older app builds still net. Until both devices update, two people can see different balance figures for
  the same pair. Nothing is stored differently, so the figures agree again once both devices are updated.
- Shared files touched, for the merge: `EvenlyNavHost.kt` (two added lines), `Route.SettlePerson` (a new
  `received` flag, default false), `GroupHomeScreen.kt` (a new `onRecordReceived` callback),
  `PaymentSheets.kt` (`PaymentUi.currency`, the `PaymentListSection` title and "Change" control),
  `PersonScreen.kt` (payments list and the offset copy, W8's file), and `PeopleRoutes.kt` (payment wiring only).
