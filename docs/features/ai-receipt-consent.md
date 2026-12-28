# Asking before a receipt goes to AI

**Status:** Built (2026-12-27). Mockup: `design/ai-receipt-consent-mockup.html` (owner approved, with the
"whole photo is sent" line removed). Required by App Review 5.1.2(i): explicit permission before personal data
goes to a third-party AI.

## What it must do

- The first tap on Camera, Photos or File (Add expense and the bill editor) asks "Read receipts with AI?".
  Nothing is sent before a yes. Closing the sheet answers nothing and asks again next time.
- **Allow** carries on to the source that was tapped. **Add photo without AI** does too, but only attaches the
  photo: the row says "Not read by AI" and offers "Read it", which asks again.
- After a no, scan cards say "Add a receipt" and stop promising to fill anything in.
- Settings > Privacy has a "Read receipts with AI" switch.
- The website asks the same on its add-expense page. It keeps no photo, so its second answer is "Type it in
  myself", only a yes is remembered, and "Turn off" sits under the scan card.

## Where it lives

- `platform/AiReceiptConsent.kt`: the answer, in `SecureStorage`, so sign-out clears it and the next person is asked.
- `ReceiptQuickRead.mayReadWithAi`: the enforcement point. Every app read goes through it.
- `AiReceiptGate.kt` / `AiReceiptSheet.kt`: the question. `web/src/lib/aiConsent.ts` + `ExpenseForm.svelte`: the site.
- Tests: `ReceiptReadGenerationTest`, `AiReceiptConsentTest`.

## Not covered

The server does not check consent, so app versions from before this still send without asking.
