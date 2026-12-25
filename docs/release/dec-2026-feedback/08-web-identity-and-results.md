# Session 08 · Web identity, headers and results

Follow the common instructions and evidence index in `/Users/DaChelimo/Documents/TechWork/ShareCost/docs/release/dec-2026-feedback/README.md`. Use isolated `codex/dec21-web-identity-results` from latest main. Research and create mockups now. Integrate after 07 if touching shared ClaimList/ExpenseSheet presentation.

First-time guests struggle to notice who they are viewing the bill as. The owner wants every in-session web page to have a consistent top bar, the Evenly logo on the left and a much wider "Viewing as" control on the right (roughly the current height). The web claim and results also feel zoomed in, especially for long KES amounts.

### Research and three mockups

Research mobile web navigation, identity switching, explicit mode/status controls and first-time-user recognition. Use reputable research (e.g. [NN/g usability heuristics](https://www.nngroup.com/articles/ten-usability-heuristics/) and [visibility of system status](https://www.nngroup.com/articles/visibility-system-status/)). Relate the findings to Evenly's guest identity flow, the specific issues in the provided screenshots and small phone viewports.

Show exactly three materially distinct interactive or high-fidelity header options, using the actual Evenly logo and style. Each option must show the claim page, results page, group page and where applicable the expense/one-time bill view. Show what happens when the control is tapped.

1. A balanced logo + wide two-line identity pill, name/avatar and chevron.
2. A wider labeled identity switch with explicit change affordance and a clearly visible active name.
3. A compact logo + prominent segmented/account-style switch affordance, designed for one-handed use and long names.

Evaluate options at typical phone width, 320px, large font and desktop width. Give an evidence-based recommendation. The owner will select an option before any implementation changes to the header.

### Results and claim readability

Screenshot 123640: increase the blue hero card's breathing room/height, reduce the oversized white amount, place Edit claims as a rounded control directly below the amount. Replace payer-specific "Your share of what you paid" with a clearer label such as "Your share" or "Your part of the bill" (confirm in mock); it is the payer's own allocated share, not the total they paid. Show payer/non-payer and paid/part-paid states with accurate numbers.

Screenshot 123658: decrease excessively large claim dock total and tune claim-list spacing and typography while preserving readability and interaction. Long KES values such as 7,652.88 should fit. Preserve the well-liked "What you had" item breakdown design and who-shared/tax details. Use 07's approved blue Edit expense control; do not recreate the edit flow.

### Acceptance

- Identity control is immediately noticeable with a meaningful name, accessible button label and dropdown/change indication. It visibly reflects the active session throughout guest routes; unauthenticated/name-pick pages cannot invent an identity. Switching reaches the appropriate existing name flow, keeps the bill/group context, safely releases/rebinds the session, and handles browser back/forward, reload and wrong-name recovery.
- Cover group pages, one-time and group bill pages, claim/results and nested edit/payment contexts where identity is applicable. Use a single shared header/ViewAs implementation where practical, maintain brand placement and navigational context. Header layout and hit targets hold up in narrow browsers and larger text.
- Result hero has balanced height, readable amount and actionable Edit claims beneath. Verify the results remain mathematically correct and the payment/remaining/paid flows and What you had breakdown still work. Check payer and guests, all-resolved and partial bill, KES/large amount, long names, and differing viewport sizes.
- Walk each header candidate cold as a first-time guest, show final side-by-side phone before/after and usability evidence. Run web typecheck, tests and build, and manually try name switching from bill and group with browser history.

Current leads: `web/src/components/ViewAs.svelte`, `BillCard.svelte`, `web/src/screens/ClaimList.svelte`, `Summary.svelte`, `OneTimeBill.svelte`, `group/GroupPage.svelte`, `group/ExpenseSheet.svelte`, `web/src/App.svelte`. Refer to earlier `design/web-claim-header-options.html`, `design/web-claim-header-c-variants.html`, and `design/web-claim-summary-directions.html`. Keep this branch focused on shared web presentation and existing identity navigation.
