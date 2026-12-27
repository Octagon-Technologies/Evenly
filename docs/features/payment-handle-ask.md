# Asks after you add an expense: payment handle, then notifications

**Status:** Built (2026-12-01), shown after every expense since 2026-12-27. Mockups:
`design/payment-handle-after-expense-mockup.html` (option B chosen),
`design/payment-handle-sheet-variants-mockup.html` (B1 chosen),
`design/payment-handle-preview-card-mockup.html` (preview card option 2 chosen).

## What it must do

- Onboarding asks for neither. It is name, then analytics.
- After **any** new expense (divided, itemized or quick split, whoever paid), someone with no payment handle
  sees a dimmed sheet: "<title> saved", app chips (Venmo, Cash App, Zelle, PayPal), one handle field, a
  preview of where a friend lands after tapping Pay, "Add <app>", "Dismiss" and "Never show again".
- When you paid and others owe a share, it also says who owes you and how much. Otherwise it talks about
  "a friend" with no amount.
- The preview shows your typed handle. It names someone with the app when there is one. Zelle has no deep
  link, so its preview says the handle is copied for their bank app.
- "Add <app>" validates on tap (empty or invalid says what to fix), saves the handle merged into any
  existing ones, and makes it the preferred app.
- "Dismiss", swipe down, tap outside and Back all mean "ask again after the next expense". No ✕ (sheets
  never draw one, `ui/AGENTS.md`).
- When that sheet closes, or straight away if it isn't due, the notification explainer shows **once**.
  Continue opens the OS prompt; a refusal there just closes it.

## When it shows

- **Handle:** no handle saved and "Never show again" not tapped (`payment_handle_ask_never`).
- **Notifications:** not answered yet (`notification_ask_answered`), not already refused in the OS, and not
  already on. People who had expenses before this shipped get it after their next one.
- Both flags are in `SecureStorage`, so they are per device and signing out clears them.
- **Where:** on the group, the bill or Home. An itemized or quick split save goes on to assigning or sharing
  first, so the sheet waits until the user is back on one of those screens.

Editing an expense never shows either sheet.

## Where it lives

`PaymentHandleAsk.kt` (rules, tested in `PaymentHandleAskTest`), `PaymentHandleAskSheet.kt` and
`NotificationPermissionSheet.kt` (UI), `AfterSaveAskRoutes.kt` (hand-off from the save via
`AfterSaveAskRequest`, gating, saving), hosted over the whole nav graph in `EvenlyNavHost.kt`.
