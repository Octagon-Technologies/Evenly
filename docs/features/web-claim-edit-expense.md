# Edit expense from the web claim page

## Session 07 update (2026-12-22)

The approved design is `design/brainstorm/dec21-07-web-bill-editing.html`. The details-only editor described below is superseded for itemized bills. The new web editor opens directly from the blue Edit pill, covers title, date, category, payer, item names, quantity, each/total price, additions/removals and all five charges. Save uses one `bill-edit-once` request with per-field base values and a durable request id. A stale response rebases edits whose fields were untouched and asks which value to keep for overlapping edits. Removing a saved line or stepping below one requires confirmation. Excess assigned servings use Session 06 repair after saving.

Add what's missing now sends `add-line-once` with zero claims. Once saved, the guest may assign people or leave the item for friends. Both entry points use the same collapsed Changes to this bill card, combining item edits, expense edits and app history, with Undo guarded against later changes. Older claimed ADD calls remain compatible. Non-itemized editing retains its existing form.

**Status:** Web implementation in progress. The matching edge/RPC changes and live cross-platform review are owned by Claude. The December 13 implementation and rollout record follows.


**Status:** Built 2026-12-13. DB applied to the hosted project 2026-12-13 (no drift beforehand; bodies verified equal after). `web-claim` deployed 2026-12-13 (from the working tree; it also shipped `631b091`'s `home` action). Web not deployed yet. SQL in `schema.sql` plus
`rollouts/20261213_web_itemized_edit*.sql` (forward, rollback, and rollback-then-forward all checked on a
local stack; `tests/web_group_page.sql` green). Also adds `taxSubunits`/`tipSubunits` to
`web_group_snapshot` so the form can show the current values. Web: `BillCard` Edit pill on the claim list →
`screens/BillDetails.svelte` → `ExpenseSheet`/`ExpenseForm` details-only mode. Rollout order still: DB, then
`web-claim`, then web.

## Why

The owner asked (2026-12-13) to replace the claim summary's "Change who paid" with "Edit expense" on the
claim page, reusing the web's existing expense screen and its change log rather than a new sheet. The summary
half already landed (`design/web-claim-summary-directions.html`, direction B), so until this ships a guest has
no way on the web to fix who paid an itemized bill.

The blocker: every claim-page bill is `ITEMIZED`, and `apply_web_expense_edit` refuses anything but
EVEN / EXACT / PERCENT with `UNSUPPORTED`. The web `ExpenseForm` edit mode only handles those three as well.

## What a guest gets

1. The bill card at the top of the claim list (`components/BillCard.svelte`) gets an **Edit** pill. The card
   also says who paid ("Andrew paid"), so a wrong payer is noticed before the summary.
2. Edit opens the existing bill screen, `screens/group/ExpenseSheet.svelte`, for this one bill. It runs on a
   `GroupStore` built from the bill token and session, as `OneTimeBill` already does (`resolveGroupScope`
   confines every `group-*` action to that bill). The screen already shows who paid, the split, payments,
   and the change log with Undo: this is the "who did what" UI the owner pointed at.
3. Its **Edit expense** button, today hidden for itemized bills, opens `ExpenseForm` in a details-only mode
   for an itemized bill: **Title**, **Date**, **Category**, **Paid by**, **Tax** and **Tip** (owner,
   2026-12-13). No amount, split mode, people or items: the total follows the items plus tax and tip, and
   items stay on their cards in the claim list, where they are edited today.
4. Save applies at once and is logged ("Wilson set Andrew as the payer"); anyone on the bill can Undo; the
   payer gets the existing push. All the same as an even-split edit.
5. On the claim page the screen's "Change your items" link points at the page you are on, so it closes
   the screen instead.

## Server change (one migration, then a `web-claim` deploy)

**`apply_web_expense_edit`** gains one optional argument, `p_more jsonb` = `{date, category, tax, tip}`
(the old 10-argument version is dropped in the same migration; `write_web_expense_with_people` is its only
caller and changes with it).
- **Date and category, every split type.** Written as Zone-1 fields (`expense_date` + `date_updated_at`,
  `category_id` + `category_updated_at`), no `split_version` bump. This also fixes an existing bug: the
  even-split Edit form already shows Date and Category, but its save never sent them, so changes there were
  silently dropped.
- **Tax and tip, itemized only.** Set `tax_subunits` / `tip_subunits`, then `_reprice_web_bill` recomputes
  the total and bumps `split_version`, as an item edit does. Refused (`UNSUPPORTED`) on other split types.
- **`_web_expense_state`** adds `date`, `category`, `tax`, `tip`, so the change log can describe them and
  Undo can restore them. Older log rows lack the keys; undo skips a key that is missing.

**Itemized bills** accept title, date, category, payer, tax and tip.
- Refuse `amount`, `split_mode` or `people` on an itemized bill with `UNSUPPORTED`, as today.
- Payer: must be an active participant of the bill (`bill_participants`), the same rule as
  `set_web_bill_payer`, not just a group member.
- Payer change writes only `payer_user_id` and clears `payer_outside_name`. It bumps `split_version` and
  never touches `shares`. The app re-derives an itemized bill's shares from its claims (Kotlin is the
  authority), exactly as it does after `set_web_bill_payer` today.
- Keep the existing STALE check on `baseSplitVersion`.
- **A payer change is accepted even after payments are recorded** (owner, 2026-12-13), as
  `set_web_bill_payer` always allowed. The recorded payments are left as they are. The even-split path
  keeps its own guard; only itemized bills skip it, in both the edit and its undo.
- Log to `web_expense_edits` and `expense_history`, and send the push, unchanged.

**`undo_web_expense_edit`:** restore date and category the way title is restored (only if the field still
holds the edit's value). For an itemized bill, also restore payer and tax/tip (re-pricing), each only if
it still holds the edit's value, and **never** shares. Today a money undo
rewrites `shares` from the snapshot. On an itemized bill that would wipe out every claim made since the
edit, because claims do not bump `split_version`, so the existing "changed since" guard would not catch it.
The per-field check replaces that guard for itemized bills.

**Rollout**, per `supabase/AGENTS.md`:
- Edit both functions in `schema.sql`.
- Extract forward and rollback SQL to `rollouts/20261213_web_itemized_edit*.sql`.
- Diff the hosted bodies against `main` first, then apply with the Supabase MCP.
- This is the **live project**: applying needs the owner's yes at that moment.
- Then deploy `web-claim`: `actionGroupExpenseEdit` forwards `date`, `categoryId`, `taxSubunits`,
  `tipSubunits` as `p_more`. Then the web bundle.
- No new column and no realtime change. Older bundles and the old function keep working against the new
  SQL, since `p_more` is optional.

## Web change

- `BillCard.svelte`: who paid, plus an Edit pill (claim list header only).
- `ClaimList.svelte`: opens `ExpenseSheet` over the list, built from a `GroupStore` on the bill token. It
  reloads the claim store when it closes, so a renamed title or new payer shows at once. The claim page
  keeps polling while the screen is open.
- `ExpenseSheet.svelte`: `editable` includes `ITEMIZED`; hide or close the "Change your items" link when
  opened from the claim page.
- `ExpenseForm.svelte`: a details-only branch for an itemized expense (Title, Date, Category, Paid by,
  Tax, Tip, Save), reusing its existing fields; and every edit now sends date and category when changed.
- `ExpenseSheet.describe()` learns date, category, tax and tip ("changed the tip to $5.00").
- `lib/mock.ts`: support the itemized edit and undo so `?mock` walks it.
- `web/AGENTS.md` and `docs/features/web-app-parity-audit.md` updated in the same commit.

## Proof

- `supabase/tests/web_group_page.sql`, new cases:
  - itemized title, date and category edit (no `split_version` bump);
  - itemized tax and tip edit re-prices the total and bumps `split_version`;
  - tax or tip refused on an even split; date and category accepted on one;
  - itemized payer edit;
  - payer not on the bill refused;
  - amount, split or people refused on an itemized bill;
  - STALE base version;
  - payer change accepted with a payment recorded, and the payment left untouched;
  - undo restores payer, tax, tip, date and category, re-prices, and leaves shares from claims made after
    the edit alone.
- Run on a local stack (`evenly-local-rls-testing`: set default privileges before loading `schema.sql`).
- `npm test` and `npm run typecheck` in `web/`; walk Edit, Save, the change-log line and Undo in `?mock` at
  393px.
- After applying: one real edit and undo on a test bill from the simulator's debug account. That account
  writes to production, so use a throwaway bill.

## Not in scope

- Gratuity, discount and other charges on an itemized bill (only tax and tip were asked for).
- Changing the app: it already handles a payer change on an itemized bill via `set_web_bill_payer`.
- Removing `set_web_bill_payer`. Nothing calls it from the web after this, but it stays until a later
  cleanup so older bundles still work.

## Decided

- **Payer change after a payment (owner, 2026-12-13): allowed.** A payment already recorded to the old payer
  stays recorded and keeps counting against this bill, so that guest still shows as paid even though the new
  payer didn't receive the money. The people involved sort that out between them; the change log line says
  who changed the payer.
