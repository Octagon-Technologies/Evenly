# `web-claim` — claiming a bill from the web, no app, no account

The entire security boundary for `WEB_CLAIM_SPEC.md`. The browser bundle ships **no Supabase client and
no anon key**; every guest read and write goes through this one function, which holds the service key
and re-derives its own authorisation on every request, scoped to exactly the one bill its token names
(spec §4.1–§4.3). `supabase/config.toml` pins `verify_jwt = false` for this function — project-level JWT
verification would 401 every request before this function's own token check ever runs.

## Routing

One function, several actions, dispatched on the **last path segment** — `POST /web-claim/<action>`,
always a JSON body carrying `token` (the plaintext bill token from the QR/URL; never the session token
in a cookie, since identity here is a `localStorage` value the client sends explicitly, spec §2.2).

| Action              | Body                                                                 | What                                                              |
| -------------------- | --------------------------------------------------------------------- | ------------------------------------------------------------------ |
| `resolve`            | `{ token, sessionToken? }`                                            | Landing branch (spec §3.1): welcome-back / pick-name / name-entry / expired / gone |
| `name`                | `{ token, name, force? }`                                             | Submit a chosen name (spec §3.2): exact match blocks, fuzzy match suggests, otherwise creates a placeholder + session |
| `claim-placeholder`   | `{ token, placeholderUserId }`                                         | "That's me" on the evidence list (spec §2.3, §5.4)                |
| `bill`                | `{ token }`, or `{ token: <group invite>, expenseId, sessionToken }`    | Raw items/claims/shares/extras/participants **and `pendingEdits`** (spec §3.3) — **no computed total**, money is client-side (step 4). The change log ships with the rows (spec E19). Since Session 07 it comes from `web_bill_changes`: `pendingEdits` rows also carry `previous_line_total_subunits`, `proposed_line_total_subunits`, `request_id`, `changedSince` and `canUndo` (the rule Undo enforces), plus `webExpenseEdits` (details/charges edits, one row per field from a bill-editor save: `{ id, expenseId, actorUserId, before, after, createdAt, undone, undoneByUserId, undoneAt, requestId, changedSince, canUndo }`) and `expenseHistory` (the app's own `EDITED` rows, `{ id, actorUserId, createdAt, kind }`, web mirrors left out). `expense` gains `date` and `categoryId`. Before `web_bill_changes` is deployed the last two lists are empty. With the group invite token the bill must be itemized and in that group (`409 UNSUPPORTED`, `404 GONE`), and the session must be a member's (`401 SESSION_REQUIRED`; a read-only claimed-elsewhere session may read, as in `group-view`) |
| `version`             | `{ token }` (bill or invite token)                                      | `{ version }`: the group's `group_activity.bumped_at` in epoch ms. Pages ask every 3s and re-read only when it moves; `bill` and `group-view` carry the same field, and `servings` returns the fresh `bill` |
| `claim`               | `{ token, sessionToken, itemId, quantity }`                            | Solo claim / un-claim a line (spec "+ I had this")                |
| `join`                | `{ token, sessionToken, itemId, portionId?, overClaimAck? }`           | Join a line someone else already claimed (spec "+ Add me", §5.3)  |
| `share`               | `{ token, sessionToken, itemId, memberUserIds, overClaimAck? }`        | Declare who had a line together (spec §3.4, the share sheet). Walks each named member through `join_item_portion` server-side, caller first; members must already be on this bill |
| `leave`               | `{ token, sessionToken, itemId }`                                      | Take myself off a line (spec §2.7, E12). Soft-deletes only the caller's own claim/share rows, so it needs no RPC — the partition invariant is never in play |
| `edit`                | `{ token, sessionToken, kind, itemId?, label?, quantity?, unitPriceSubunits?, expenseId? }` | Add/relabel/reprice/requantify/remove a line (spec §2.7, §3.6); it applies at once and logs an `APPLIED` row. Bill token, or group invite token + `expenseId` (itemized bill of that group, writable member session). `add-once` (an `ADD`) still claims the dish for the caller, so it needs the caller on the bill |
| `servings`            | `{ token, sessionToken, itemId, servings, expected?, undo? }`          | Who had each serving of a line, via `set_web_item_servings`; returns the fresh `bill`. `expected: { quantity, slots }` is what the sheet showed: if the line moved, nothing is written and the answer is `200 { ok: false, stale: true, reason: "STALE", bill }`. A line with more servings than its quantity accepts only a take-off (a write without `expected` is STALE); `undo: true` puts one serving back. Adding past the quantity is `409 OVER_QUANTITY`. Bill token, or group invite token + `expenseId` (itemized bill of that group, writable member session); everyone named in `servings` must be on the bill either way |
| `bill-person-add`     | `{ token, sessionToken, expenseId?, userId \| name }`                    | "Add someone" on a dish or serving: puts a group member, or a new name, on the bill so `servings` accepts them. Opens no session. Returns `{ ok, userId, bill }`, or `NAME_TAKEN` (with who has it), `NOT_IN_GROUP`, `TOO_MANY_NAMES`. `bill` lists everyone it can offer as `groupMembers`. |
| `undo`                | `{ token, sessionToken, editId, expected?, expenseId? }`               | Take back a change: a line (`pending_item_edits`) or, since Session 07, a details/charges row (`web_expense_edits`). A later change to the same line or field answers `200 { ok: false, reason: "CHANGED_SINCE", changed: false, bill }`; every answer carries the fresh `bill`. Bill token, or group invite token + `expenseId`. `edit` and `undo` also take `expected: { quantity, slots }` (the servings sheet's "Make it N servings again" and its Undo): they then go through `apply_web_bill_edit_checked` / `undo_web_bill_edit_checked` and answer `200 { ok: false, stale: true, reason: "STALE" }` if the line moved |
| `bill-edit-once`      | `{ token, sessionToken, requestId, expenseId?, baseSplitVersion, details?, charges?, lines? }` | The bill editor's Save (Session 07), one transaction via `apply_web_bill_edits_once`. `details` `{ title?, date?, categoryId?, payerId? }` and `charges` `{ tax?, gratuity?, other?, tip?, discount? }` each `{ value, base }`; `lines` `[{ op: add\|edit\|remove, itemId?, label?, quantity?, unitSubunits? \| lineTotalSubunits?, base?: { label?, quantity?, lineTotalSubunits? } }]` (an edit needs `base` for each field it sets). Only changed fields are sent. Title/date/category always land; money needs `baseSplitVersion`. `200 { ok: true, changed, splitVersion, editIds, expenseEditIds, addedItemIds, bill }`; per-field stale: `200 { ok: false, reason: "STALE", conflicts: ["charges.tip", "details.payerId", "line.<id>", "line.<id>.quantity", ...], current: { details, charges, lines: [{ itemId, label, quantity, lineTotalSubunits }], splitVersion, actorName }, bill }` with nothing written (resend with the same `requestId`). A payer change with payments on the bill is `200 { ok: false, reason: "PAYMENTS", payments: [{ ids, fromUserId, toUserId, amountSubunits, currency, app, settledAt, alsoFor }], bill }` with nothing written until `details.payerId.voidPaymentIds` lists every id. `INVALID` (with `detail`), `NOT_A_MEMBER`, `UNSUPPORTED` (not itemized), `REQUEST_REUSED` (same id, other values) are `200 { ok: false, reason, bill }`. A replayed id answers as the first time. Bill token, or group invite token + `expenseId` |
| `add-line-once`       | `{ token, sessionToken, requestId, expenseId?, label, quantity, unitSubunits? \| lineTotalSubunits? }` | "Add what's missing" (Session 07) via `add_web_line_once`: the line lands with **nobody on it**; assign people through `servings`. `200 { ok: true, itemId, editId, bill }`, or `200 { ok: false, reason: INVALID\|NOT_A_MEMBER\|REQUEST_REUSED, detail?, bill }`. Older tabs keep `edit`/`add-once` kind `ADD`, which claims the dish for its guest. Bill token, or group invite token + `expenseId` |
| `done`                | `{ token, sessionToken, done }`                                        | "I'm done" / undo (a nudge-silencer, not a lock — spec E31)       |
| `payments`            | `{ token, sessionToken }`                                              | The guest's own live payments on this bill (`hereSubunits` = what each put on this bill), plus `owedSubunits` / `remainingSubunits` (one-time-splits B4). A read: no write guard |
| `pay`                 | `{ token, sessionToken, amountSubunits, app? }`                        | "I paid {payer}" on this bill only, via `record_web_payment`. Above what is owed is `200 { ok: false, reason: "ABOVE_CEILING", ceilingSubunits }`, not an error |
| `payment`             | `{ token, sessionToken, settlementId, amountSubunits }`                | Change the guest's OWN payment on this bill (`0` removes it), via `edit_web_payment`. Someone else's payment is `403 FORBIDDEN`; the person owed corrects it from the app. A row of a netted payment refuses a new amount with `reason: "LINKED"`; `0` removes the whole payment |
| `release`             | `{ token, sessionToken }`                                              | "Not Purity? Use a different name" (spec E4, E5) — revokes this browser's session and drops back to the landing branch |
| `invite-resolve`      | `{ token, sessionToken? }` (GROUP invite token)                        | The `/j/` join page's landing: `welcome_back` / `pick_name` / `name_entry` / `claimed_elsewhere`, with a header of group name, emoji, member count and the first four members' first names. Per-IP limit (`public_write_log`, kind `invite-resolve`) |
| `invite-name`         | `{ token, name, force? }`                                              | The bill `name` action with no bill: blocks/suggests/creates a placeholder member + session (`create_web_placeholder` with a NULL expense) |
| `invite-claim`        | `{ token, placeholderUserId }`                                         | "That's me" on the join page (`claim_web_placeholder`). Writes for these two are rate limited per invite token like a bill link |
| `invite-preview`      | `{ token }` (a GROUP invite token, not a bill token)                   | The `/j/` landing's group name. Always 200 `{ groupName: string \| null }`; unknown, malformed, deleted, rate-limited and failed lookups are all `null`. Per-IP limit via `public_write_log`. Not bill-scoped |
| `group-view`          | `{ token, sessionToken }` (GROUP invite token)                          | The web group page (docs/features/web-group-page.md): members, the newest 500 expenses with shares (remaining derived like the app), recent payments, guest edits, via `web_group_snapshot`. Also `billTokens` for itemized bills that list the guest, minting a bill link where none exists. A read: a claimed-elsewhere session gets `readOnly: true` |
| `home`                | `{ entries: [{ token, sessionToken }] }` (up to 20)                     | The web home page under a returning guest's group (`design/web-home-mockup.html`). Per entry, authorised like `group-view` (a bill token stays confined to its bill): group name, emoji, people and expense counts, `kind` `group`/`bill`, `quick`, bill title and payer for a bill, and the guest's `iOwe` / `owedToMe` per currency (each person at the difference, as the group page's Balances tab). A bad entry is `{ ok: false, reason: "gone" \| "session" \| "error" }`, never a failed call |
| `group-pay`           | `{ token, sessionToken, toUserId, currency, amountSubunits, app?, expenseId?, net?, requestId? }` | "I paid Joe". `net: true` (needs `requestId`): the amount is cash on the difference between the two, what Joe owes back cancels in full, via `record_web_net_payment_once`. `expenseId`: one bill. Neither: one direction, oldest first (older pages). Above what is owed is `200 { ok: false, reason: "ABOVE_CEILING", ceilingSubunits }` |
| `group-expense-create`| `{ token, sessionToken, title, amountSubunits, currency, date, payerUserId, splitMode, people, items? }` | EVEN / EXACT / PERCENT / ITEMIZED via `create_web_expense` (PERCENT: `people[].percent`, summing to 100); `people[].newName` creates a typed-in name first (`add_web_group_name`, `NAME_TAKEN` on a clash). ITEMIZED returns a `billToken` |
| `group-expense-edit`  | `{ token, sessionToken, expenseId, baseSplitVersion, title?, amountSubunits?, payerUserId?, splitMode?, people?, date?, categoryId?, taxSubunits?, tipSubunits?, voidPaymentIds? }` | Via `apply_web_expense_edit`. EVEN/EXACT/PERCENT: everything but tax/tip. ITEMIZED: title, date, category, payer, tax, tip only: applies at once, logged in `web_expense_edits`, payer pushed. `STALE` when the money moved since the page read it; `PAYMENTS` + `payments` as in `bill-edit-once` |
| `group-expense-undo`  | `{ token, sessionToken, editId }`                                       | Anyone in the group, first undo wins, `CHANGED_SINCE` when the money moved again after that edit |
| `group-member-add`    | `{ token, sessionToken, name }`                                         | The members bar's "+ Add": a placeholder via `add_web_group_name`. `NAME_TAKEN` (with `name`, `userId`) on a clash; refused on a one-bill link |

Every response is JSON; errors are `{ "error": "<CODE>", "detail"? }` with a matching HTTP status.
`GONE` (404) and `EXPIRED` (410) are both meant to be read as a dead link by the client — a rate-limit
trip also returns `EXPIRED` rather than a distinct error, per spec §4.5 ("exceeding a limit reads as
expired, not an error"). `CLAIMED_ELSEWHERE` (409) means the payer merged this placeholder into a real
account while the guest held the session (spec E10): she is still recognised, but the bill is read-only
from here on — `resolve` returns `state: "claimed_elsewhere"` and every write action refuses.

## Deliberately NOT implemented here

- **Payer-role assignment.** `expenses.payer_user_id` is Zone 2 of the `merge_expense` causal-version
  model (`supabase/AGENTS.md`) — a guest setting the payer needs to go through that RPC's semantics with
  the `split_version` they read, not a blind update. Needs its own careful pass.
- **Approving/rejecting a pending edit.** Landed in step 6 as the payer's in-app screen
  (`BillRepository.decidePendingEdit`). This function still only ever *inserts* proposals; it has no
  notion of a verdict, and an unapproved `ADD` deliberately has no `expense_items` row at all.
- **The QR/link lifecycle itself** (creating, extending, revoking `web_bill_links`). Landed in step 6
  as payer-only `security definer` RPCs (`supabase/AGENTS.md`). This function still only ever *reads* a
  link, never writes one, and never sees the plaintext token.

Payer-role assignment above is the one spec'd behaviour (§3.8, E24, E25) with no owner in any step.

## Security notes

- Every action re-resolves the token from scratch (`resolveLink`): exists, not revoked, not expired (legacy links only),
  bill not deleted, group not deleted (spec §4.2). Nothing is cached across requests.
- A session token resolves to a placeholder **scoped to the link's group**, not the bill — identity is
  group-scoped and durable (spec §2.2), so a guest recognised at Ramen night is still recognised in
  that group even after the Ramen night bill link is revoked.
- **The read-only gate lives in `resolveSession`, not in the landing action.** Once
  `members.placeholder_claim_completed_at` is stamped, every write path has to refuse (spec E10, §4.4);
  putting the check only where the landing screen is chosen left `claim`/`join`/`edit`/`done` writing as
  a placeholder that had already been folded into someone's account. Any new write action inherits the
  gate by going through `requireWritableSession`.
- **Identity writes are decided inside a lock, not around one.** `claim_web_placeholder` inserts the
  winning `web_sessions` row itself, and `create_web_placeholder` does the name check and all four
  inserts in one transaction. Both previously check-then-acted from here, so two browsers could become
  the same person, or both take the same new name (spec §2.4, §5.4, E3).
- `claim` writes only the caller's own `item_claims` row. `join` never writes another user's row
  directly — it calls the atomic `join_item_portion` RPC, same as the app (see `data/AGENTS.md`
  "Joining someone else's claim").
- Rate limits (spec §4.5): 120 writes/min per token (`web_claim_write_log`, best-effort — this is abuse
  mitigation, not a financial guardrail, so a logging hiccup must not lock a guest out of claiming their
  own dinner; each write also prunes that token's own rows older than 5 min, so the log doesn't grow with
  a permanent link), 40 placeholders **per group** (the schema scopes placeholders to a group, not
  a bill — see `supabase/AGENTS.md`), 200 items per bill (existing + unresolved pending `ADD`s).
- Every write checks its own error and reports it. A guest gets no offline mode and no optimistic
  success (spec §6): if a claim did not land, the response has to say so, or she walks away from the
  table believing she is done.

## Deploy

```bash
supabase functions deploy web-claim --project-ref wfpfgbipjmkysalfmyub
```
