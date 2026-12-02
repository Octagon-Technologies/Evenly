# Payment handle ask after you pay

**Status:** Built (2026-12-01). Mockups: `design/payment-handle-after-expense-mockup.html`
(option B chosen), `design/payment-handle-sheet-variants-mockup.html` (B1 chosen),
`design/payment-handle-preview-card-mockup.html` (preview card option 2 chosen).

## What it must do

- Onboarding no longer asks for a payment handle. It is name, analytics, notifications.
- After a plain (non-itemized) expense is saved in a group, where **you paid** and **someone else owes a
  share**, the group screen shows a dimmed sheet: "<title> saved", who owes you, "Let them pay you in one
  tap", app chips (Venmo, Cash App, Zelle, PayPal), one handle field, a preview of where a friend lands
  after tapping Pay, "Add <app>" and "Not now".
- The preview shows your typed handle and the friend's share. It names someone with the app when there
  is one. Zelle has no deep link, so its preview says the handle is copied for their bank app.
- "Add <app>" validates on tap (empty or invalid says what to fix), saves the handle merged into any
  existing ones, and makes it the preferred app.
- Dismissable: "Not now", swipe down, tap outside, Back. No ✕ (sheets never draw one, `ui/AGENTS.md`).

## When it shows

Only with no handle saved, and at most `HANDLE_ASK_MAX_SHOWS` (3) times per device, whatever the answer
(`payment_handle_ask_shown` in `SecureStorage`). Logic: `ui/screen/expense/PaymentHandleAsk.kt`, tested
in `PaymentHandleAskTest`.

## Not covered yet

- **Itemized bills** (By items) and **quick splits** don't show it: the save goes to the bill flow or the
  share screen, not the group, and an itemized bill has no per-person amount until items are picked.

## Where it lives

`PaymentHandleAskSheet.kt` (UI), `PaymentHandleAskRoutes.kt` (hand-off from the save via
`PaymentHandleAskRequest`, gating, saving), hosted over `GroupHomeScreen` in `EvenlyNavHost.kt`.
