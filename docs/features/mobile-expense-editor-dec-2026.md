# Mobile expense editor: participants, categories and prices

**Status:** implemented, both targets compile and Android host tests pass. Owner simulator review pending.
**Owner agent/session:** December release feedback session 04
**Approved design:** [December 21 handoff, section 4](../../design/handoff/dec21/README.md), [interactive Expense editor](../../design/handoff/dec21/mockups.html) and [expense PNGs](../../design/handoff/dec21/expense/)

## 1. Behavior brief

**Problem.** Adding people in the expense editor opens a centered dialog that closes after a single name. The category grid truncates labels. Receipt prices have too little room for amounts such as KES 1,650.00, especially in narrow widths and with larger type.

**User outcome.** Enter several names in one visit, pick or clear a category from a readable list, and inspect, type and save the full receipt amount.

**Scope.** Android and iOS Compose UI, including group expense entry/edit, receipt review, the one-time bill names step, payer selection, item price and extras entry, and assignment display. Session 01 owns authoritative roster and duplicate prevention. Sessions 05 and 06 own receipt processing and assignment conflict behavior respectively. Keep the existing money storage and allocation contract.

## 2. Acceptance criteria

- Given an expense with a partly selected group roster, adding three names consecutively with keyboard Add or Done shows each new person, clears and refocuses the field, preserves prior deselections, and returns to the same draft with a single Done action.
- Given an existing group member match, picking the suggestion selects the existing ID. Match existing names locally. If the add fails because the roster changed, retain the name and let the updated roster offer the match.
- Given a bill with existing item claims, deselecting a claimer still invokes the existing confirmation. Selecting or creating a payer includes that person as appropriate.
- Given a one-time bill with three friends, repeated submissions preserve owner inclusion and reuse of previous names. Next opens the expense editor and Back returns to the same names and bill context.
- Given a category list with a long custom label, the entire label wraps at 320–360dp and elevated font scale. Picking a category or clearing it survives save and reopen.
- Given a scanned or manually entered item of 3 × KES 550.00, the each and total prices are readable, editable and accessible from the keyboard and quantity stepper. When totaled and saved, the bill retains 1,650.00 and its exact driver behavior. Check an additional KES 1,890.00 line, large amounts, USD and JPY.
- Given narrow layouts or elevated font scaling, the editor, extras fields, assignment cards and per-serving sheet give currency, value, labels and names sufficient space. Prices must remain readable when the keyboard is open.

| State | Expected behavior |
| --- | --- |
| Empty name | Show a prompt on Add and keep the field focused. |
| Adding name | Prevent a second concurrent submit until the result arrives; preserve the draft. |
| Duplicate | Present the existing-name match and reuse the authoritative identity. |
| Failure to add | Keep typed text and show a retryable error. |
| Missing roster | Observe the existing loading state and authoritative lookup result. |
| Offline / queued | Follow the repository's result semantics and provide feedback. |
| Long amounts or labels | Wrap or stack fields as needed and allow scrolling to all controls. |

## 3. Constraints

- Maintain stable participant IDs, current expense draft and claim-removal confirmation. Reuse the existing local `GroupRepository.addPlaceholder` result to select by stable ID.
- Preserve the current receipt price driver, persisted integer amounts, and price parsing semantics. The scout found the existing common amount formatter and editor represent every currency with a factor of 100. JPY-specific display can only omit a redundant .00 without changing stored representation or hiding fractional legacy values.
- Keep existing design-system colors and typography, including the selected price border. Update the relevant living catalog entries and run its checker.
- The approved handoff takes precedence over the earlier mockups. Claude runs the simulator review and commits the reviewed diff.

## 4. Test plan

| Criterion | Proof |
| --- | --- |
| Batch add, existing pick, error and stale selection | Manual simulator walkthrough against test accounts plus repository integration test from 01. |
| Payer and deselections | Add/edit expense and claim-removal flow on simulator. |
| One-time bill Next / Back | Create one-time bill from names with a remembered person, then return to the name step. |
| Category | Pick, clear, reopen, inspect long custom label. |
| Receipt input and extras | Import actual receipt fixture on test account, edit price/quantity and extras and reopen. Test KES, USD and JPY at narrow / large font dimensions. |
| Assign items, serving sheet | Walk multi-serving receipt, inspect long price and quantity. |
| UX | Cold walk with ux-firsttimer build-time mode. |

Codex verification from `code/` runs `:shared:compileAndroidMain`, `:shared:compileKotlinIosSimulatorArm64` and `:shared:testAndroidHostTest`. Claude owns simulator verification, iOS tests and APK assembly.

## 5. Scout findings

- `AddExpenseSheets.kt: AddParticipantSheet` uses `EvModalScaffold` and dismisses on Add or Pick. `AddExpenseScreen` infers a new member from the observed roster and matches the payer by name. Both new and edit routes launch addPlaceholder and discard its result, so the UI cannot know when the addition succeeded.
- `BillEditScreen` duplicates the centered add dialog. Its roster observer only auto-selects new members for new bills, so adding through an edit requires explicit selection by returned ID. Its existing `selectTo` owns claim-removal confirmation.
- `MembersSheet.AddByNamePage` already provides a focus requester, a fixed add field, scrollable roster and result feedback. `EvSheetScaffold` already accounts for IME insets and the keyboard bar.
- `QuickSplitNamesScreen` already commits via Return, handles previous bill suggestions and has a workaround for stale iOS keyboard text. The field and selected chips are inside the same scroll area, so selection growth can displace the add field. The route stores its draft names and prior group ID and applies names at Next.
- `PeoplePickerSheet` already holds pending typed names until Done for individual assignments, but its roster snapshot is remembered on open and it filters the list when typing. Preserve its commit boundary and use the authoritative identity lookup at the writer.
- `CategorySheet` uses a grid with one-line ellipsized labels. Web's `ExpenseForm.svelte` uses single vertical rows, with a tinted category icon and check for the selected option.
- `BillEditScreen.LabeledPriceField` has a 94dp outer width and embedded symbol. `PriceField` used by `ExtrasCard` has a 96dp outer width and embedded symbol. The common item component also renders in `ItemizedExpenseBody`. `BillServingsSheet` constrains each of three statistic tiles to a third of the sheet. `BillAssignCard` puts name, assignee text, price and chevron in one row.
- `ReviewWhoRows` currently has no call sites on origin/main. The active receipt review follows the unified editor.
- Existing money code uses hundredth-unit storage for all currencies, including JPY. A change to the global storage scale needs its own backward-compatible contract. For this layout, retain exact stored amounts and use currency-aware visual formatting.

## 6. Slices

- [x] Batch participant picker and route integration, including quick split and payer selection.
- [x] Category list.
- [x] Currency-aware item, extras, assignment and serving layout.
- [x] Both-target compile and Android host tests.
- [ ] Live cold walkthrough and receipt fixture on simulator (Claude).
- [ ] Owner review and serialized integration.

## 7. Completion report

- Reused the shared people list for group expense entry/edit, one-time bills, payer selection and assignment additions. New members are selected by their returned local IDs. Existing group names are matched locally, and the one-time flow preserves the explicit decision to link or distinguish a prior name.
- Added full-width category rows with an explicit Clear action. Editing preserves a previously cleared category.
- Receipt items collapse into quantity, wrapped name, per-serving price and line total. Opening an item exposes one editor with quantity and Each/Total controls. Prices use integer hundredths throughout the editor math. JPY whole amounts omit decimals while legacy fractional amounts remain visible.
- One-serving chips use the existing shared portion representation. The assignment route serializes writes; opening the next line collapses the previous one. Multi-serving edits keep their draft until dismissal, open the first empty slot, advance after a pick and use the same save path for Done and outside taps.
- Added common regression tests in `ExpenseEditorTest.kt` covering typed price drivers, KES and JPY formatting, grouped and decimal-comma input, deterministic remainder allocation, the next active item, serving gaps and repeated local name entry.
- Compose's shared IME API uses its native Done return key; the inline Add action and accessibility action are labelled Add and perform the same submission.
- Cold review of the Compose code checked the paths for Sam and Diego. The live keyboard, tap count and 360dp rendering still need Claude's simulator walkthrough. Retained the session's explicit file scope, including required callers and regression tests; the living design catalog is deferred to integration.

Final verification from `code/`:

| Command | Result |
| --- | --- |
| `./gradlew :shared:compileAndroidMain` | Pass |
| `./gradlew :shared:compileKotlinIosSimulatorArm64` | Pass |
| `./gradlew :shared:testAndroidHostTest` | Pass (532 tests, zero failures, including five new editor tests) |

Gradle reported configuration-cache warnings and recovered from the sandbox's Kotlin daemon marker permission error using the fallback compiler. All commands exited successfully.

For Claude's simulator review, add three names in one visit, inspect local duplicate and payer behavior, pick and clear a long category, check KES 357,800.00 beside the long catering item at 360dp and JPY whole amounts, tap two people on a one-serving item then another item, and compare a multi-serving edit saved via Done with one saved by an outside tap. The test suite covers the integer arithmetic and selection state; live geometry and dismissal gestures are pending.
