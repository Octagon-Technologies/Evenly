# Session 05 · Receipt processing experience

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-receipt-processing` from latest main. Start diagnosis and mockups now. Integrate shared expense-editor changes after 04, coordinating with 06.

After a receipt is selected, the current UI lets users begin typing while OCR is still reading. The returned draft may overwrite the typed values or be ignored, wasting their upload and undermining trust. Show a centered processing card with an animated loading indicator that makes it clear the app is doing the work and lets the user wait comfortably.

### Design direction and code

- Use the Evenly-specific spinner/motion direction from the auth inspiration clip, coordinated with 02 without introducing a shared component conflict. Mock the entire screen after selecting a photo/file/camera receipt: centered card with receipt thumbnail or receipt icon, clear "Reading your receipt" status, animated indeterminate activity, short trustworthy copy, and a legible cancellation path. Show success handoff, failure/Retry, and manual alternative. Do not add a fake timer or fabricate progress percentages.
- Scout `ui/navigation/ReceiptQuickRead.kt`, `StagedReceiptWiring.kt`, `ui/screen/expense/AddExpenseReceiptCard.kt`, `AddExpenseScreen.kt`, `ui/screen/bill/ItemizedExpenseBody.kt`, `BillScanSheets.kt`, `BillEditScreen.kt`, and actual OCR request/cancellation state. There is currently an inline "Reading the receipt…" card in the expense editor and a separate older scan progress sheet in bill flow. Identify all active entry points and use consistent behavior.
- Make the active read a clear modal interaction or equivalent protected state. Prevent conflicting manual mutations while the OCR result is pending, preserving anything typed before invoking the scan. On success the parsed receipt is applied once and the user can review/edit. On cancellation or explicit manual entry, invalidate the in-flight result so a late reply cannot overwrite the draft. Distinguish attachment upload from structured receipt parsing where relevant so the shown status is honest.

### Acceptance

- From camera, photos and file, the waiting UI appears immediately, handles keyboard/dismissal/back accessibly and keeps single/multiple-page state consistent. Show slow scan (5–30+ seconds), failure, retry, offline, cancellation, replacement and success; delayed/double responses must not mutate the wrong draft or create duplicate receipts.
- Preserve existing scan modes, receipt attachments, extracted money fields, participant/payer choices, and user modifications made before starting. Test changing split mode via parsed data according to the existing rules; user can confirm results before saving. Cancel/manual path never silently discards an already committed expense or applies late OCR.
- Measure select → first feedback → OCR completion → editable fields, and report before/after. The animation enhances feedback while actual scan latency improvements are measured separately.

Own receipt card/sheet, OCR UI state/wiring and targeted receipt tests. 04 controls editor fields and participants. 02 owns auth transition. 06 owns quantity-change semantics. Reference Recording B ~0:05–0:27, `design/receipt-autofill-and-native-sheets-mockup.html`, `design/bill-edit-autosave-scan-mockup.html` and animation inspiration ~0:08–0:11, ~0:16–0:19.
