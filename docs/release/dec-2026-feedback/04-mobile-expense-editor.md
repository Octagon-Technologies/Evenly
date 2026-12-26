# Session 04 · Mobile participants, category picker and currency layout

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-mobile-expense-editor` from latest main. Own mobile expense editor presentation and people-picker integration.

### Participant entry

The centered "Add a participant" dialog in New expense makes adding multiple people feel laborious. The existing group Members sheet's "Add by name" page is closest to the desired UX. Carry that experience into the group expense editor (including itemized entry/edit, receipt review and payer entry where they share the name flow) and Who's splitting? for a new one-time bill.

- Mock a keyboard-aware bottom sheet that keeps the person list and add field visible, accepts repeat submissions by keyboard Add/Done, clears and refocuses after each successful add, and shows selected/new people and a single clear completion action. Use existing name suggestions and group members. Show a separate state for existing people vs creating a new name.
- Start from `ui/screen/group/MembersSheet.kt`, `GroupMembers.kt`, `ui/screen/expense/AddExpenseSheets.kt` and `AddExpenseScreen.kt`, `AddExpensePeople.kt`, `BillPeopleSection.kt`, `BillEditScreen.kt`, `PeoplePickerSheet.kt`, `ReviewWhoRows.kt`, `QuickSplitNamesScreen.kt` and relevant route wrappers. Check `design/bill-assign-people-sheet-redesign.html`, `design/bill-assign-add-member-mockup.html`, and `design/brainstorm/add-member-pages.html`.
- Group expenses can select an existing member or add multiple new names without reopening a dialog. Preserve prior deselections, payer inclusion, split mode/receipt draft and stable participant IDs. One-time bill names can be added repeatedly without navigation fatigue; preserve owner inclusion, suggestions/reuse across previous bills, Next/back behavior and correct draft context.
- 01 owns stale roster/duplicate server protection. Wire the sheet to its authoritative name lookup/result contract. Until that branch is available, implement picker presentation and use existing repository interfaces; integrate and verify the stale Steve scenario against 01 before merging. Do not introduce another duplicate rule in UI.

### Category selector

The mobile expense category picker is a cramped two-column chip grid, while web's single vertical list in a rounded bottom sheet is legible. Port the exact interaction and visual rhythm into mobile using existing category icons/colors and checkmark/selected state. Make long labels readable at small widths and larger font scales, scroll if necessary, preserve category clearing and custom group categories. Reference Recording B ~4:40–4:57, `web/src/screens/group/ExpenseForm.svelte`, `CategorySelectField.kt` and the existing `CategorySheet` in AddExpenseSheets.

### Currency-aware layout

Screenshot 123300 shows fixed-width price controls with "KES" consuming the input area and values clipped. `BillEditScreen.kt` currently uses 94dp fixed-width LabeledPriceField and 96dp PriceField with currency inside. The assignment screen and serving sheet in Recording B also struggle with long KES numbers.

- Mock mobile item rows showing quantity, each price and line total, including KES 550.00 × 3 = 1,650.00 and KES 1,890.00. Use a shared currency heading/label or adaptive layout that provides the digits adequate space without losing currency context. Keep each/total driver indication, quantity increment/decrement and direct quantity entry, precise decimals, editing cursor and keyboard access. Include large amounts and long three-letter currency codes as well as short symbols.
- Preserve integer-subunit math, currency-specific decimal places, authoritative each/total behavior and receipt totals; changes are about display/input sizing. Include tax/tip/discount and any other narrow price field used by the editor.
- On assign cards and the every-serving sheet, fit prices and quantities without collisions, ellipses of significant digits or tiny unreadable fonts. Keep names and actions tappable. Test 320–360dp at default and elevated font scaling, KES, USD and a zero-decimal currency. Verify OCR-prefilled values are fully visible when editing and can be changed, saved and reopened unchanged.

### Acceptance and ownership

Show mockups of batch adding, category sheet and KES layout before code. Verify three people can be added consecutively from one sheet, a known person can be picked, the payer is still included, a one-time bill proceeds through Next, and category/price values survive save/reopen. Run both targets and a real receipt fixture on a test account. Own picker/category/price-layout portions of AddExpense*, QuickSplitNamesScreen, BillEditScreen, BillPeopleSection, ReviewWhoRows, and visual portions of BillServingsSheet/AssignCard. 05 owns receipt processing, 06 owns quantity/claim conflict behavior. Coordinate with 05/06 before touching their specific wiring.

Evidence Recording A ~1:45–2:22, Recording B ~0:27–1:10 and ~4:40–4:57, Screenshot 123300.
