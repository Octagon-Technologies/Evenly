# Session 07 · Web bill editing, missing items and change history

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-web-bill-editing` from latest main. Scout and mock now, then implement after 06's serving-recovery contract and 01's membership/server changes reach main.

Guests using the web should be able to correct a mobile-created bill in the ways the app supports and the guest's actual permissions allow. Today itemized expense changes are fragmented. It is unclear where to edit item names, quantities and prices, who paid, categories/tags, date, tax and tip or other supported charges. Some functions may already exist, or may exist in source while the deployed web bundle is behind. Verify the current behavior from an existing mobile-created bill, including the one-time bill link and group bill guest access.

### Existing code and references

- Read `web/AGENTS.md`, `supabase/AGENTS.md`, `docs/features/web-claim-edit-expense.md`, `docs/features/payment-proof.md`, `WEB_CLAIM_SPEC.md`. The December 13 brief describes existing details-only itemized edits for title/date/category/payer/tax/tip with a server deployment and pending web bundle. Check current main and actually reachable editor rather than assuming every requested field is missing.
- Scout `web/src/screens/group/ExpenseForm.svelte`, `ExpenseSheet.svelte`, `web/src/components/BillCard.svelte`, `web/src/screens/ClaimList.svelte`, `AddItemSheet.svelte`, `web/src/lib/store.svelte.ts`, and `supabase/functions/web-claim/index.ts` (`actionEdit`, `actionGroupExpenseEdit`). Inspect `apply_web_expense_edit`, `apply_web_bill_edit`, existing add-once requests and undo paths in schema.
- Use existing authorization/session, stale checks, audit history and undo. Verify precise parity for applicable supported editor fields including title, date, category/tag semantics, payer, item name, each/total price and quantity, adding/removing items, tax, tip/gratuity/other charges/discount where represented by the existing model. Avoid inventing a tag system if categories are the actual app field. Compare with the normal mobile editor.

### Missing item flow (Recording B ~3:40–4:15)

The current web "Add what's missing" sheet automatically claims all added servings for the person typing the item. In the recording, Bob adds two Chips and has both servings assigned to himself before choosing who actually had them. Change this.

- Mock a straightforward add-item flow that shows label, quantity, price, bill total impact and an Add action. After saving, give the option to immediately allocate people to the item or leave it unassigned so friends claim it later. For quantity 2, allow the same per-serving selection UI as other items. The item addition itself creates zero claims unless the user explicitly allocates.
- Make Add safe under retries and older web/mobile versions. Maintain existing notification/audit semantics for total changes. If the user dismisses the allocation step after adding, the item is still visible, unclaimed, with correct amount in the unassigned pool. Recovery from failed add or failed assignment must clearly indicate what was saved and allow retry without duplicate items or claims.

### Visibility and presentation

- Make the web bill card's Edit button a blue rounded action, matching mobile's established visual weight. The button opens the accessible editor directly.
- Add a clear, visible "Changes to this bill" card/section with individual changes (who did what, item/field and money impact where relevant, time, Undo when allowed). ClaimList already has a changes section and ExpenseSheet has existing edit history; reuse the underlying sources and give meaningful changes their own row/card. Verify both web and mobile can notice web edits after sync. If the mobile expense detail needs a history card presentation change, make it targeted to the history section and coordinate with remaining sessions.
- Create a faithful mock before implementation, showing complete edit flow, missing item and the change card.

### Acceptance

- On both mobile-created group expense and one-time itemized bill, a legitimate web guest edits permitted details, prices/quantities, payer, category/date and applicable charges. The mobile app sees the results after sync; modifications from the app refresh on web. A user can correct an existing item without being forced to claim it.
- Quantity reductions use 06's reviewed recovery behavior. Preserve claims, payments, monetary conservation, split zones, stale edits, undo safety and author permissions. No secret/service key in the client or broad RLS grants. On unauthorized/expired token or concurrent conflict, show actionable feedback.
- Demonstrate the Chips scenario with add-and-allocate and add-later; verify zero implicit claims and exact total/change log. Test normal even-split bill editing and old-client compatibility. Run web checks and local SQL/RLS regression cases for every changed mutation.

Own general web edit UI/API and missing item/history flow, their targeted server contract, and web Edit expense action style. 06 owns serving conflicts. 08 owns web identity header/results layout and should wait for your merged ClaimList/ExpenseSheet changes to integrate. Evidence Screenshot 123658 and Recording B ~3:30–4:57. The final mobile detail history is also visible in the recording.
