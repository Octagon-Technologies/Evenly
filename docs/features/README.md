# Feature briefs

One `.md` per feature: what it must do, what it must not touch, how each behavior is proven, and
what actually shipped. Start from [`_TEMPLATE.md`](_TEMPLATE.md).

**Why this exists.** `spec/` describes the app as a whole and `design/` is the visual source of
truth; neither is the place for the behavior contract of a single piece of work. This directory is.
Precedence is unchanged: the nearest `AGENTS.md` > root `AGENTS.md` > `design/` > a brief here.

**Conventions**

- Filename is the kebab-case feature slug: `recurring-expenses.md`, not `RECURRING_EXPENSES.md`.
- The brief is written and agreed **before** implementation, and updated in place as it changes.
  Corrections replace the wrong sentence; they are not appended below it.
- Index the feature in the table below in the same commit that creates its file.
- Feature docs written before this directory existed still live at the repo root as
  `*_SPEC.md` / `*_PLAN.md`. They migrate here when next substantially edited — not in a bulk move.

| Feature | Status | Brief |
| --- | --- | --- |
| Asking before a receipt goes to AI | Built, unreleased | [ai-receipt-consent.md](ai-receipt-consent.md) |
| Split by items flow | Ready for implementation | [split-by-items-flow.md](split-by-items-flow.md) |
| Tester feedback Oct 2026 (coordination) | Planned | [feedback-round-oct-2026.md](feedback-round-oct-2026.md) |
| Auth + onboarding polish (T1, T6, T8) | Planned | [auth-onboarding-polish.md](auth-onboarding-polish.md) |
| Group joining and live roster (December feedback 01) | Implemented; server functions live 2026-12-22 | [group-joining-and-roster.md](group-joining-and-roster.md) |
| Group members + sharing cleanup (T2, T9, T10) | Planned | [group-members-and-sharing.md](group-members-and-sharing.md) |
| Loading vs genuinely empty (T3) | Planned | [loading-vs-empty-states.md](loading-vs-empty-states.md) |
| Bill edit auto-save + Scan (T5a–c) | Planned | [bill-edit-autosave-and-scan.md](bill-edit-autosave-and-scan.md) |
| Expense detail: claim QR + cards (T4, T7) | Planned | [expense-detail-and-claim-qr.md](expense-detail-and-claim-qr.md) |
| Quick splits + two-party payment edits | Brief agreed, not started | [one-time-splits.md](one-time-splits.md) |
| Web group page (no app needed) | Live (server + site), merged | [web-group-page.md](web-group-page.md) |
| Bill dates + payments on the bill | In progress | [bill-dates-and-payments.md](bill-dates-and-payments.md) |
| People tab (who owes you, across groups) | In progress | [people-tab.md](people-tab.md) |
| Combine two people (same person typed twice) | Built, server change live | [combine-people.md](combine-people.md) |
| Unified balances + cross-group name claims | Brief agreed, not started | [unified-balances-and-cross-group-claims.md](unified-balances-and-cross-group-claims.md) |
| Payment proof + web bill parity | In progress | [payment-proof.md](payment-proof.md) |
| Tester feedback Nov 2026 (coordination, W1–W9) | Planned | [feedback-round-nov-2026.md](feedback-round-nov-2026.md) |
| App Store screenshots (6-frame strip) | Plan locked, capture not started | [app-store-screenshots.md](app-store-screenshots.md) |
| Make a group from one-time bills (W11) | Model revised with owner calls, one question open | [make-group-from-bills.md](make-group-from-bills.md) |
| Membership, payment-handle + receipt-storage hardening (audit 1–3) | Planned; server SQL prototyped locally | [membership-and-storage-hardening.md](membership-and-storage-hardening.md) |
| "Where are my books?" after sign-up (W9) | Future, not scheduled | [claim-your-books.md](claim-your-books.md) |
| Membership, payment-handle + receipt-storage hardening (audit 1–3) | Live on server; app change in PR | [membership-and-storage-hardening.md](membership-and-storage-hardening.md) |
| Pull to refresh (group tabs, expense details, Assign the items) | Built; Android verified, iOS not run | [pull-to-refresh.md](pull-to-refresh.md) |
| Payment handle and notification asks after an expense (replace onboarding steps) | Built | [payment-handle-ask.md](payment-handle-ask.md) |
| Overpayments (extra money pays the next bill) | Built, server change not applied | [overpayments.md](overpayments.md) |
| Netted balances (one amount per person, breakdown on their page) | Design locked, not started | [netted-balances.md](netted-balances.md) |
| Serving reconciliation after quantity changes | Implemented; server SQL ships with the release PR | [serving-reconciliation.md](serving-reconciliation.md) |
| Edit expense from the web claim page | DB + web-claim live 2026-12-13; web not deployed | [web-claim-edit-expense.md](web-claim-edit-expense.md) |
| Group emoji picker | Implemented | [group-emoji-picker.md](group-emoji-picker.md) |
| Mobile expense editor: participants, categories and prices | Implemented | [mobile-expense-editor-dec-2026.md](mobile-expense-editor-dec-2026.md) |
| Sign-in account decision, code entry and loading states | Implemented | [dec21-auth-loading.md](dec21-auth-loading.md) |
| Changing who paid after people have paid | Server and web live 2026-12-26; app not released | [payer-change-payments.md](payer-change-payments.md) |
| Display currency + converted payments | Built; server change live 2026-12-22 | [display-currency.md](display-currency.md) |
| Report and block (App Review) | Built; server live 2026-12-29, app release pending | [report-and-block.md](report-and-block.md) |
