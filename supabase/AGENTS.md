# `supabase/` — schema, RLS, RPCs, edge functions

Project ref **`wjspolfipanxthyntrmd`** ("Evenly Backend"), which replaced `wfpfgbipjmkysalfmyub` ("ShareCost") in
December 2026; dated docs still name the old one. `schema.sql` is the canonical schema (23 tables,
verified 2026-08-01). The client half of these rules is in
`../code/shared/src/commonMain/kotlin/app/splitevenly/data/AGENTS.md`.

**Standing up another project:** a new project grants `anon`/`authenticated` every new table and function by
default. Revoke those defaults before loading a schema dump, or server-only RPCs end up public; then compare
grants on both sides. Keep local secret files out of `supabase/.env.local`: the CLI loads it on every command
and fails on a multi-line value.

## Applying changes

Migrations are **additive and idempotent** — `alter table … add column if not exists … default …`. Apply via
the dashboard SQL editor or the Supabase MCP `apply_migration`. First-time project setup is in `SETUP.md`
(same directory). A multi-function rollout keeps its forward and rollback SQL in `rollouts/`, both
extracted from `schema.sql` so the hosted bodies stay byte-equal to it. Before applying, compare hosted
function bodies with a local `main` build (strip comments: hosted bodies carry none) so a `create or
replace` cannot silently overwrite drift.

**A new column on a synced entity MUST land here first.** The client's full-row upsert sends every field, so
a column the server lacks breaks **all** sync for that table, not just that column. Server migration
before, or in the same change as, the Room entity edit.

## ⚠️ Realtime: publish exactly one table

The client ignores every realtime payload — an event only means "pull now". So the publication contains
**only `group_activity`** (one row per group, bumped once per writing transaction by statement-level
`AFTER INSERT/UPDATE` triggers). Its own membership RLS scopes delivery to that group's members.
The web guest pages read the same row without realtime: `web-claim` `version` returns its `bumped_at` and the
page re-reads only when it moved (`web/src/lib/changePoll.ts`), so a write that skips the doorbell is late on
the web too, by up to 30s.

**NEVER re-add app tables to the `supabase_realtime` publication.** Publishing all tables fanned out one
message *per row per connected client* and burned **13.9M messages against a 5M quota**. Triggers skip
`shares` (no `group_id`; covered by the same-transaction `expenses` bump) and real-account `users` (no single group scope). Placeholder-user writes ring the same doorbell for their group.

## `merge_expense` — the zone-aware merge RPC

`merge_expense(p_expense, p_shares, p_base_split_version, p_actor)` is how expenses reach the server. It
merges Zone-1 metadata per-field by newest `*_updated_at`, and guards the Zone-2 split with a **causal
`split_version`**: base matches ⇒ apply and advance; base stale ⇒ keep canonical and APPEND the loser to the
append-only `superseded_split_edits` audit. It returns the merged canonical `{expense, shares}` and
soft-deletes removed shares server-side.

**A payer or currency change with payments on the bill needs `void_payment_ids` in `p_expense`**
(`docs/features/payer-change-payments.md`), itemized bills included. `private.remove_payments_for_payer_change`
voids them in the same transaction, or removes nothing when the list misses a live payment. The answer's
`kept_payments` tells the device which to put back. That function is the only setter of the transaction-local
`evenly.payer_change`, which lets a pure void past `settlement_party_guard` for an editor outside the payment.
The web editors answer `PAYMENTS` with the list until it comes back as `voidPaymentIds`. Proof: `tests/payer_change.sql`.

Never replace this with a blind upsert or a whole-expense compare-and-swap. The full model and its rationale
are in the client-side `data/AGENTS.md`.

**A new defaulted column on `expenses` or `shares` must be added to `_expense_defaults()` /
`_share_defaults()` in the same migration.** Both RPCs insert via `jsonb_populate_record(base, payload)`,
which takes a field from the payload when the key is present and from `base` when it is absent. Passing
`null::public.expenses` as that base — which is what they did — turned every column an older client
doesn't send into an explicit NULL, so the column default never ran. Every defaulted column here is
`not null default X`, so that is not a quiet wrong number: it is a not-null violation that fails the
INSERT and takes that expense's sync down completely. It breaks the additive-migration promise at
exactly the moment it is being relied on — add the column server-side first, as the rule requires, and
every not-yet-updated client stops being able to create expenses.

**Client timestamps are untrusted; clamp them with `_clamp_client_ts()`.** Every timestamp in
`commit_expense`/`merge_expense` arrives inside the client payload and neither RPC authenticates
`p_actor`, so a wound-forward clock or a crafted payload stamping `title_updated_at = 2099` wins
`greatest(...)` **forever** — that field silently never accepts another edit from anyone. The clamp is
`min(value, server_now + 60s)`: the 60s absorbs ordinary device skew (clamping to exactly `now()` makes
a marginally-fast phone lose its own writes), and it turns permanent damage into a 60-second annoyance.
Any new client-supplied `*_updated_at` goes through it too.

The older `commit_expense` RPC and the `expense_edit_conflicts` parking table are **inert** — nothing
populates them, and they are slated for removal once the current branch settles. Don't build on them.

## `save_bill` — one bill, one round trip

`save_bill` sends one bill's unsent rows (its group's members, people and group row, the expense through
`merge_expense`, then its items, claims, item shares and participants) in one transaction, and with
`p_mint_link` returns the bill's link in the same answer. The share screen calls it the moment a one-time
split is saved, so it is not left waiting on the debounced push. It is **`security invoker` on purpose**:
every row goes through the same RLS and triggers as `SyncEngine`'s PostgREST upserts, in the same order (the
actor's own member rows first). It checks `p_actor = auth.uid()`, which `merge_expense` does not. A link
someone turned off is never minted again here; the answer carries its `revoked_at` and no token.
`_save_bill_upsert` is the PostgREST upsert for a fixed list of the bill's tables; a new column on one of them
needs nothing here. A new table a bill needs on the server before it can be claimed goes in both that list and
`SyncEngine.saveBill`. Test: `tests/save_bill.sql`.

When the server rejects a menu as superseded, return its item, claim, portion and participant rows
including tombstones in `canonical`. Do not write the losing children. Older clients ignore this extra
response member. Keep `tests/bill_conflicts.sql` and the mobile `SyncTransportTest` in step.

## Payments and group departure

New mobile payments use `save_payment` for the header and all allocations. Keep the per-row guards for
older clients. An allocation may be in its share's currency rather than the payment's, with `fx_rate_used`
set (`rollouts/20261222_converted_payments.sql`, `docs/features/display-currency.md`): both guards compare
`private.payment_value` sums within `private.conversion_slack`, which mirror the Kotlin `ConvertedAllocation.kt`. Check the ledger for incomplete headers before retrying a legacy payment. The
`leave_group` caller sends the pending handoff only after ledger sync. The five-argument function
applies pending group and successor fields under caller RLS. The locked function checks the signed-in
membership, its joining time and the server's current roster. Run `tests/leave_group.sql` for a stale
request, rollback and replay. Ship both RPCs before upgrading mobile.

## `claim_placeholder` — first claim wins

`claim_placeholder(p_group_id, p_placeholder_user_id, p_claimer_user_id, p_now)` stamps
`members.placeholder_claim_completed_at` **only where it is currently null** and returns
`{won, winner_user_id, winner_name}`. `security definer` with an explicit membership check, since
definer bypasses RLS. Two offline members can otherwise both merge the same placeholder and split its
history across two accounts silently.

The client calls it at **flush** time (an undone claim never reaches it) and **before** pushing the
merged rows — a loser then reverses rows no other client has pulled. Don't move it after the push.

## `invite_preview_group_name` — the group name for the `/j/` landing, nothing else

`invite_preview_group_name(p_token text) returns text` is `security definer`, executable by **`service_role`
only** (revoked from `anon` and `authenticated`, unlike `resolve_group_by_invite_token`). It returns
`groups.name` for a live invite token and NULL otherwise, so unknown and deleted-group tokens are
indistinguishable. Its only caller is the `web-claim` function's `invite-preview` action, which adds the
per-IP rate limit (`public_write_log`, kind `invite-preview`). Never grant it to `anon`: that skips the rate
limit, and never widen the return type past the name. (The `/j/` page now joins the group through the
function's `invite-*` actions; those read the group with the service key directly and do not go through
this RPC, so it stays name-only.) `create_web_placeholder` takes a NULL `p_expense_id` for that join and then
writes no `bill_participants` row.

## Account deletion — request/cancel/purge, never a direct delete of shared data

Three `security definer` RPCs replace the old hard-delete `delete_my_account()` (Play Store "Delete
account URL" requirement; full rationale in `data/AGENTS.md` Rule 9). `request_account_deletion()` and
`cancel_account_deletion()` only stamp/clear `users.deletion_requested_at` — caller-scoped, no other
table touched. `purge_deleted_accounts()` has no caller context and runs off a daily `pg_cron` job
(`purge-deleted-accounts`, `0 3 * * *`); it anonymizes any `users` row whose 30-day grace period has
elapsed (never deletes it), soft-leaves that user's active `members` rows, hands off group admin where
they were sole admin, hard-deletes their `device_tokens`, then removes the `auth.users` row. Each
target's purge runs in its own nested `BEGIN...EXCEPTION` block so one bad row can't abort the whole
nightly batch. All grace-period arithmetic is `bigint` epoch-millis (matching `users.created_at`/
`updated_at`) — seed the day-count constant as an explicit `::bigint` literal, since
`30 * 24 * 60 * 60 * 1000` overflows `int4` before Postgres ever promotes it.

## Group deletion — the only hard delete of user data in this schema

A group can be deleted **for everyone**, by any ACTIVE member, recoverable for 30 days from Home →
Recently deleted. The delete and the restore are **not RPCs**: they are local-first Room writes to
`groups.deleted_at` / `deleted_by` (added 2026-08-17) that ride the normal `SyncEngine` push, so both
work offline. Two existing properties are what carry them, and neither may be "tidied":

- **RLS never filters `deleted_at`** (rule 3 below), so a deleted group stays readable and writable by
  its members. That is what lets any of them restore it.
- **`members` rows stay ACTIVE through a delete.** Soft-leaving them is the obvious-looking move and
  breaks two things silently: `is_group_member` goes false, revoking the grant on the row the member
  needs to restore, and `pull`'s `activeGroupIds` drops the group, so no other device ever learns it
  was deleted.

Only the purge needs the server, because only the server can act 30 days later.
`purge_deleted_groups()` carries a `-- DESTRUCTIVE OPERATION` header with its pre-checks filled in per
Rule 8, is revoked from `anon` **and** `authenticated`, and hard-deletes the group plus all 23 of its
row sets, its placeholder `users` rows, and its receipt bytes under the `receipts/<group_id>/` prefix
(never bucket-wide).

**It exists but is NOT scheduled, on purpose, and it would fail if it were.** Supabase refuses SQL deletes on
`storage.objects`, so every group would roll back; the receipt bytes must go through the Storage API first
(checked live 2026-12-27, when the project also had no backups at all). Its own header forbids scheduling on a project without
PITR, and P0 #6 in `data/AGENTS.md` is still open; it was scheduled on the live project on 2026-08-17
and unscheduled the same day. Do not re-add the `cron.schedule` call to close the gap it leaves — the
one-liner to enable it, and what the gap costs, are commented at that spot in `schema.sql`. Until it
runs, tombstones simply accumulate past 30 days. Nothing user-facing breaks (the client still purges
its own copy on day 30), but the confirm sheet's promise that a group is "gone for good, including
from our servers" is not yet true server-side, which makes this a **launch blocker, not a nice-to-have**.

**Three tables are deliberately NOT purged**, and each for a different reason: `group_passes` (an
Evenly Pro pass is a *purchase* — support and finance need the record, and one member deleting a group
must never destroy what another paid for; the confirm sheet tells the deleter it is not refunded),
`receipt_scan_log` (per-USER cost ledger and rate-limit history; erasing it on group delete would also
hand anyone a way to reset their own scan quota), and `users`/`user_subscriptions` for real accounts
(per-person, shared across groups). `group_passes.group_id` is left dangling by design.

The client runs the **same 30-day rule on its own timer** (`GroupPurgeDao`, triggered from Home) rather
than following the server, because after the server purge there is nothing left to follow: the group
stops appearing in any pull response, and `land()` only ever upserts what came back. The two windows
are the same number in two places (`domain/group/RecentlyDeleted.WINDOW_DAYS`) and must move together.

## Make a group from one-time bills — rows move, ids never change (`docs/features/make-group-from-bills.md`)

`make_group_from_quick_splits` and `split_group_back` (definer, `authenticated` only) re-parent a one-time
bill's rows into a new group and back **in place**: same ids, new `group_id`, and folded hand-typed names
re-pointed. Links, QR codes, payments and history keep working because nothing is copied. Retired one-time
groups carry `merged_into_group_id`, a split-back group carries `split_back_at`; **neither is `deleted_at`**,
so they never reach Recently deleted or the purge. `group_merges` / `group_merge_bills` (RLS on, zero
policies) record who became whom and which bills came from where; the undo, the redirected
`claim_placeholder`, and "old links join the new group" all read them.

**`_regroup_tables()` is the one list of tables a move rewrites, with their person columns.** The move,
the undo and the guard all read it. **A new table with a `group_id`, or with a column naming a person on a
bill, must be added there**, or a move leaves its rows behind in a retired group.

**`regroup_guard` makes `group_id` and folded person ids immutable outside those two RPCs.** The client's
full-row upsert would otherwise push a moved row straight back from a stale device. Same reason it is a
trigger and not a policy as `settlement_party_guard`. The RPCs pass it, and `settlement_party_guard`, with
the transaction-local `evenly.regroup` flag and clear it before returning. `combine_members` is the only other
function that sets it (below). Never set that flag anywhere else.
It also takes `FOR KEY SHARE` on the row's group, which conflicts with the `FOR UPDATE` the move and undo
take: that lock is what stops an undo from stranding a bill written at the same moment. Keep it a key-share
lock so ordinary writes never queue behind a group rename.

Proof: `supabase/tests/make_group.sql` (rolls back; "MAKE GROUP: ALL PASSED" is green). Concurrency needs
two live sessions, so `supabase/tests/races/races.sh` runs against a throwaway database instead.

## Combining two people in one group (`docs/features/combine-people.md`)

`combine_members` merges a typed-in name into another member of the same group, for any ACTIVE member. It
reads `_regroup_tables()` too, so **a new person column needs no change here, but a new table with one live
row per person does**: say what happens when both already have a row, next to the claims and shares cases.
The retired name ends as a claim leaves it (`LEFT`, `placeholder_claimed_by` set), and that can now point at
another typed-in name: follow it to the end, never assume one hop reaches an account. `regroup_guard` keeps a
stale device from handing rows back to the old name.

Proof: `supabase/tests/combine_members.sql` ("COMBINE MEMBERS: ALL PASSED" is green).

## The guest's Zone-2 write path — the one thing `merge_expense` cannot do

`merge_expense` runs as the authenticated caller. The `web-claim` edge function has a service key and
**no `auth.uid()`**, so a guest changing a bill's money needs its own path. Three `security definer`
RPCs, all **service-role only** (`revoke ... from anon, authenticated`), sharing `_reprice_web_bill`:

- **`add_web_dish_once`** takes the bill lock, checks the private replay journal before the item
  limit, then calls `apply_web_bill_edit` and writes the guest's solo claim in the same transaction.
  Use `add-once` with the same request ID across browser retries. A second call must never reclaim a dish
  the guest subsequently unclaimed.
- **`apply_web_bill_edit`** — writes `expense_items` *and* the `pending_item_edits` log row in one
  transaction, stamped `APPLIED`. Captures `previous_*` server-side (they are what Undo restores, so a
  client-supplied value could restore the wrong price) and writes the created line's id back into
  `item_id` on an ADD (without it Undo has nothing to target).
- **`undo_web_bill_edit`** — first-undo-wins via a conditional update on `decision = 'APPLIED'`; a
  second call returns `changed: false` rather than raising. Undoing a REMOVE revives the claims that
  removal killed by matching its **exact `deleted_at` stamp** — widen that to a range and an undo
  resurrects claims people deliberately dropped in the same minute. Since Session 07 it answers
  `CHANGED_SINCE` (nothing written) when a later live log row touched the same line and field, or the line
  no longer holds what the change left (`private.item_edit_results`, which also catches app-side edits).
  `private.item_edit_changed_since` is that rule; `web_bill_changes` reports it as `changedSince`/`canUndo`
  so the page and the server never disagree. Its `_checked` twin must pass the answer through untouched.
- **`apply_web_bill_edits_once`** (Session 07) — the web bill editor's one Save: details, payer, charges and
  every line, all or nothing, ONE reprice and so one `split_version` bump. Lines go through
  `private.web_line_apply` (line total as truth, no reprice), never `apply_web_bill_edit` in a loop, which
  would bump once per line. Staleness is per field (each money field and each line field sent with its
  `base`); a mismatch answers `STALE` with `current` and writes nothing. One `web_expense_edits` row per
  changed field and one `pending_item_edits` row per line change, sharing the request id
  (`web_expense_edits.request_id`, `private.item_edit_results.request_id`: the synced table keeps its
  shape). Journal `private.bill_edit_requests`, ok answers only. `add_web_line_once` is
  `add_web_dish_once` without the claim (same lock, `bill_add_requests` journal, 200-line limit).
  Proof: `tests/web_bill_edit_once.sql`.
- **`set_web_bill_payer`** — the same causal rule as `merge_expense`: base matches ⇒ apply and advance;
  base stale ⇒ refuse and return who the payer now is (spec E25).

**Every one of them advances `split_version`.** Skipping the bump is not cosmetic: the payer's next push
would carry a base causally ahead of a change it never saw, `merge_expense` would apply the older split
on top, and the guest's edit would revert with nothing to show it ever happened.

Nothing in the app calls these. The payer's own undo is a local-first Room write that reaches the server
through `merge_expense` like every other in-app money edit.

## Ledger scale

Stored amounts use hundredths for every currency, including JPY. Whole yen can hide trailing zeros,
but uneven splits must display their fractional amount. Browser requests carry `ledgerScale: 2`.
Keep rejecting incompatible unversioned amounts in web-claim. Older bundles used ISO exponents.
Never rescale historical rows without evidence of how they were entered.

## Web group page (`docs/features/web-group-page.md`) — the guest's group-wide writes

Same shape as the bill-scoped guest RPCs below: all **service-role only**, all take the actor from the
`web-claim` session and re-check ACTIVE membership (`_web_active_member`) themselves.

- **`record_web_group_payment`** mirrors the app's `writeSettlement`: gross, never netted, oldest bill
  first, ceiling = what `from` owes `to` in that currency. An advisory lock per pair keeps two taps from
  both passing the ceiling. `p_actor` (default `from`) is `created_by`: a guest recording "Bob paid me" passes
  themselves as actor and `to`, so `notify_settlement_inserted` tells Bob. A guest is always one side.
  Both group and bill callers use `record_web_group_payment_once` with a stable request UUID.
  The bill action `pay-once` pins its expense to the link and payer to the displayed recipient. Retain
  the request record after correction or void. Do not route an old, unkeyed retry to `record_web_payment`. Its result and the ledger
  write commit together. A lost response replays the original result, and screenshot retries target its ID.
  Applied to the hosted project 2026-11-30; the web-claim function and web bundle that call it still deploy after it.
- **`settlements.link_id`** (netted balances): paying someone the difference writes one row per group and
  direction, and those rows share a link. Clients treat them as ONE payment. It is set on insert and
  `settlement_party_guard` keeps it fixed. The first linked row sends the only push, with no amount.
  `record_web_net_payment_once` is the web writer: it cancels the smaller side in full, with the difference
  as the ceiling. `edit_web_payment` refuses to re-amount a linked row (`LINKED`); 0 takes back every row.
  Apply `rollouts/20261215_payment_links.sql` after all `20261213_*` files and before any build that sends
  the column, in the order in `docs/release/netted-balances-rollout.md`. Proof: `supabase/tests/payment_links.sql`.
- **`settlements.extra_subunits`** (money paid beyond what was owed, `docs/features/overpayments.md`): allocations
  plus extra equal the payment, checked in `save_payment`, so a payment can have no allocations at all.
  `_group_ledger(group)` is the SQL twin of `spreadExtra`, and the only place the server works out what is still
  owed. Never subtract allocations from a share yourself: a bill that extra money paid for would read as open.
  Apply `rollouts/20261215_extra_money.sql` after `20261215_payment_links.sql` and before any build that sends
  the column. Its rollback keeps `save_payment`, because the older one writes null into the new column.
  The web can pay extra back but not pay ahead. Proof: `supabase/tests/extra_money.sql`.
- **`create_web_expense`** writes EVEN/EXACT/PERCENT shares (PERCENT stores `share_percentage` and splits like Kotlin's `splitOwed`; EVEN through `_web_even_split`, which matches Kotlin's
  `allocate`: leftover pennies to the lowest ids in `collate "C"` order). ITEMIZED writes lines and
  `bill_participants` and **no shares**: the app re-derives an itemized bill's shares on every pull. A scanned
  itemized bill passes `p_extras` (tax/tip/gratuity/discount/other) into the expense's own columns, so they
  split proportionally like an app-made bill.
- **Guest receipt scans** log to `receipt_scan_log` with `web_session_id` and a null `user_id` (exactly one
  is set). `extract-receipt` trusts `webGuest` only from a service-role bearer, i.e. from `web-claim`.
- **`apply_web_expense_edit` / `undo_web_expense_edit`**: title, date and category on any bill; on an
  ITEMIZED bill also payer, tax and tip (tax/tip re-price via `_reprice_web_bill`), never its shares.
  EVEN/EXACT/PERCENT: Money changes need the `split_version` the page read (STALE otherwise) and always advance it; shares are merged so a person who
  stays keeps their share id and their payments. The log is `web_expense_edits` (RLS on, zero policies, not
  synced); the app sees an `EDITED` history row. Undo refuses with `CHANGED_SINCE` by one rule,
  `private.web_expense_edit_changed_since`: a field it changed holds another value now (Zone-1 fields
  included, since 2026-12-22; they used to be skipped silently), the money moved again, or a later live edit
  changed the same field. An itemized undo restores payer and all five charges, never shares.
- **`web_group_snapshot`** is the page's one read. `remaining` is derived like the client, 0 for the payer.
  It also carries each bill's receipts and comments, and each payment's app, chain id, per-bill `applied`
  amounts and current proof (`payment_proofs`, keyed by chain id).
- **`payment_proofs`** (`docs/features/payment-proof.md`): a payment's screenshot, member-scoped like
  `receipts`, same bucket. `notify_payment_proof_inserted` pushes the other party once per chain.
  Proof: `supabase/tests/payment_proofs.sql`.

Proof: `supabase/tests/web_group_page.sql` (rolls back; "WEB GROUP PAGE: ALL PASSED" is green).

## Web claim (`WEB_CLAIM_SPEC.md`) — steps 1–6 landed

Additive per the spec's §11 build order. Step 2 (`BillRepository.joinItem` + a `setPortion` fix) wired
`join_item_portion` into the app; step 3 is the `web-claim` edge function (see its own README) — the
security boundary and CRUD surface, minus payer-role assignment and pending-edit approval (both
deferred, see that README). Step 4 is the TS money port + `test-vectors/bill-split.json` + its CI gate
(`web/AGENTS.md`); step 5 is the Svelte surface in `web/`; step 6 is the app's three payer screens
(review changes, who's still to claim, share/QR) and the link-lifecycle RPCs below.

**Step 6 confirmed the pattern below again:** building the review screen is what settled that an
unapproved `ADD` has no `expense_items` row at all (the edge function only ever inserts a proposal), so
spec E22's "claims on a rejected ADD are soft-deleted" describes a state that cannot occur.

**Building step 5 found three holes in step 3, now filled:** `share` (the share sheet names people who
are not holding a phone — `join` only ever adds the caller), `leave` (§2.7 promises joining is
reversible, and only solo claims could be undone), and `pendingEdits` on `/bill` plus `totalSubunits`
on the header (E19 needs a guest's own unapproved edit inside her total; §3.1 needs the bill's amount
before anyone is asked for a name). A screen is the only honest test of an API.

A fourth table, `web_claim_write_log` (insert-only, no grants — the `web-claim` function's per-token
rate-limit log, mirroring `receipt_scan_log`), landed with step 3.

- **`web_sessions`** — browser-to-placeholder binding, group-scoped and durable. RLS enabled, **zero**
  policies: only the `web-claim` edge function's service key ever touches it.
- **`web_bill_links`** — the permanent-until-revoked bill token and hash. RLS enabled, **zero policies,
  permanently.** Step 6 was planned to add a membership-scoped table policy and deliberately did not,
  and tightening the rest of the schema did **not** change that: `token_hash` is the entire
    authorisation check `web-claim` performs. Zero policies is the design, not a gap left to fill. The
    app reaches the table only through membership-checked `security definer` RPCs; the stable token is
    returned to active group members so every device can show the same QR, never through table reads.
- **`pending_item_edits`** — the bill's change log: a guest's add/relabel/reprice/requantify/remove,
  written **already `APPLIED`**. The name predates the drop of the approval gate
  (`WEB_CLAIM_PATCH_PLAN.md`) and the table is synced, so renaming it costs more than it explains.
  **Synced**, so it is membership-scoped by `group_id` like the rest of the schema, and is in the
  doorbell trigger loop. Its policy is declared at its own definition rather than in the RLS section's
  loop, because the table is created ~1100 lines after that loop runs — it carried the *permissive*
  policy for the same reason, and that is precisely how the first tightening pass nearly missed it.
  `previous_line_total_subunits` is what an undo restores;
  `previous_unit_price_subunits` is display only and rebuilding a line total from it loses a penny.
- **`join_item_portion(item_id, joiner_user_id, portion_id, now, over_claim_ack)`** — the write a
  client can never safely make itself: converting someone else's solo `item_claims` row into a shared
  `item_shares` portion. `security definer`; the caller-identity check only fires when `auth.uid()` is
  present, since this is called from both the app (real auth) and the edge function (service key, no
  JWT). Granted to `authenticated`; wired into the app in step 2 (`BillRepository.joinItem` +
  `BillRepositoryImpl.setPortion`), closing a live double-counting bug where adding someone to the
  app's fixed `"<item>__all"` shared portion never retired their pre-existing solo claim. `p_portion_id`
  may name a portion that isn't live yet (the app's own naming convention) — the RPC creates it under
  that exact id via the same conversion-or-fresh-portion path used when no name is given at all. It
  also retires the **joiner's own** live solo claim on that line, in every path and before units are
  counted: the app compensated for that half client-side, so the web path (no client mirror)
  double-counted anyone who claimed a line and then joined a portion of it.
- **`set_web_item_servings(expense_id, item_id, servings, actor, now)`** (2026-12-10) — the web claim
  screen's per-serving sheet: tombstones a line's live claims and shares, then writes one quantity-1
  portion `<item>__slotN` per non-empty serving, with the app's own `setServings` row ids so both sides
  converge. Any guest may assign anyone on the bill (owner's decision, matching the app); every member is
  checked against `bill_participants`. Service-role only. Proof: `tests/web_item_servings.sql`.
  Since 2026-12-22 it takes the `p_expected_servings`/`p_expected_quantity` the sheet showed and answers
  `STALE` without writing if either moved (compared as a multiset: order and empty slots ignored). A line
  over its quantity accepts only take-offs, and a write without expectations onto it is STALE, because an
  older sheet draws only `quantity` servings. `p_undo` may put back one serving. The `*_checked` twins of
  `apply_web_bill_edit`/`undo_web_bill_edit` carry the same check. Proof: `tests/serving_reconciliation.sql`.
- **`create_web_bill_link` / `extend_web_bill_link` / `revoke_web_bill_link` / `web_bill_link_status`
  (`expense_id, actor[, now, ttl_ms]`)** — step 6's payer-side link lifecycle. All four share
  `web_bill_link_guard`, which re-derives ACTIVE membership of the expense's group and refuses to act
  as anyone but `auth.uid()`. `create_web_bill_link` returns the existing active token, or mints a
  permanent one if needed. It takes an expense-row lock so simultaneous group-member opens converge on
  one token. New tokens are stored both hashed (for the edge lookup) and plaintext behind this RLS-closed
  table, so a membership-checked RPC can return the same token to every active group member:
  `gen_random_uuid()` through `base62_encode` (Kotlin/Native has no crypto-grade RNG in `commonMain`,
  and a guessable bill token is a public read of someone's bill). The hash is stored as
  `encode(sha256(convert_to(token,'utf8')),'hex')` — byte-identical to the edge function's `sha256Hex`,
  which is what makes a token resolve there. `web_bill_links` remains RLS-enabled with zero policies and
  no client table grants. The app caches the token in `SecureStorage`; another device recovers it through
  `create_web_bill_link`. Live legacy tokens were stored hash-only, so they remain valid while first
  use of the updated app creates one additional stable token for all future devices. `extend` is a
  no-op compatibility RPC; expiry is nullable and new links never expire. `web_bill_link_status` also
  returns per-participant `web_sessions` activity — the one fact Room cannot hold, since that table is
  service-key-only.
- **`claim_web_placeholder(group_id, placeholder_user_id, session_id, session_token_hash, now)`** —
  "first wins" for a web guest's "That's me", but unlike `claim_placeholder` it's a **5-second race
  window**, not a permanent lock: a guest may legitimately re-claim the same placeholder from a second
  device long after the first (spec E7). Despite the name it accepts any ACTIVE member, account holders included
  (spec §4.4), and leaves an account's member row untouched. Service-role only.
- **`create_web_placeholder(group_id, expense_id, name, user_id, member_id, session_id,
  session_token_hash, participant_id, now)`** — the §2.4 name-uniqueness decision re-taken under an
  advisory lock, plus the user/member/session/participant inserts in one transaction. The edge
  function's own matching still drives the UI copy and the suffix suggestions; only this decides.
  Service-role only.

**A write that settles a race must happen inside the lock that serialises it.** Returning a verdict and
letting the caller do the write leaves the deciding write outside the transaction, and the advisory lock
stops meaning anything — two callers each look, each see nothing, each win. Both web-claim identity RPCs
were written that way first. Check it in any new one.

**Anon must never gain EXECUTE by default.** Supabase auto-grants `EXECUTE` to `anon`/`authenticated`
at function-creation time, independent of `revoke ... from public` — confirmed via `get_advisors`
(`anon_security_definer_function_executable`). Any new `security definer` function needs an *explicit*
`revoke ... from anon` (and `from authenticated` if it's edge-function-only), not just `from public`.

## `group_passes` — the Pro entitlement, server-owned (`PRO_PASS_SPEC.md`)

RevenueCat says a purchase happened; **this table decides who is Pro**. It cannot be the buyer's
device-side `CustomerInfo`: the other five people in the group bought nothing and still need Pro.

Synced (Room mirror, `SyncEngine` pull, doorbell trigger) but **pull-only** — the client has SELECT and
nothing else. Writes come from `activate-pass` / `revenuecat-webhook` (service key) only. It is
deliberately **outside the permissive `_rw` loop** and must stay outside: under `using (true)` any
authenticated user could insert themselves a pass expiring in 2099, which is free unlimited paid
Claude-vision calls for anyone who reads the anon key out of the APK.

`(store, store_txn_id)` is unique — the **idempotency key**. The client's activate call, a webhook
retry, and the reconciliation sweep all race to insert the same purchase; one wins, the rest no-op.
Without it one $0.99 charge becomes three stacked passes.

**`store = 'test_store'` is RevenueCat's Test Store, and `PRO_ALLOW_TEST_STORE` is its off switch.**
The Test Store runs the whole purchase round trip over simulated money with no App Store Connect or Play
Console product, which is the only way this feature was verifiable end to end before those existed. Its
public SDK key ships inside every build configured with it, so `mapStore` refuses `test_store` unless
`PRO_ALLOW_TEST_STORE=true` — an ungated path would make a leaked test key worth unlimited paid vision
calls. **Unset that secret before launch**, and keep the value distinct from `promo`: a simulated pass
must never read as revenue, and must stay findable once the test config is gone.

**`user_subscriptions` is the second route to Pro** (`PRO_PASS_SPEC.md` §5.2): a personal, auto-renewing
subscription, one row per *person* (renewals update it; billing history stays in RevenueCat). Same
server-owned, pull-only, outside-the-`_rw`-loop shape as `group_passes`, but read is scoped to *people you
share a group with* — the badge names whoever is paying, and that must not leak a stranger's billing state.
Its doorbell is `bump_group_activity_subscriber`, which wakes **every** group the subscriber is active in,
because one renewal changes the badge in all of them.

`group_pro_status(group_id, now)` returns **at most one row, and no row means not Pro** — there is no
`is_pro = false` row. It is the **only** place that knows there are two routes: it unions the group's live
passes with the live subscriptions of its ACTIVE members and returns the latest-expiring candidate, with
`source` saying which answered. That ordering is also what makes stacking work: buying while Pro inserts a
row starting at the current expiry, so two friends who each buy a week give the group two weeks.
Membership is *joined*, never materialised into a grant row, so leaving a group drops it back to free at
the next pull. `expires_at > now` is strict. Adding `source` was a breaking signature change (drop +
create, not `create or replace`); it shipped alone safely only because both callers test whether a row came
back and never read a column. `group_free_scans_used(group_id)` counts
`receipt_scan_log` rows with `outcome = 'ok'` — the free allowance needed no new table. Both are
`security definer` and **revoked from `anon` and `authenticated`**: the app uses a Kotlin mirror of the
status rule so a badge costs no round trip, and only `extract-receipt` enforces.

**`revoke insert, update, delete` is not enough — RLS does not apply to TRUNCATE.** Supabase grants ALL
on a new public table to `anon`/`authenticated`, so a signed-in user could wipe the table in one
statement regardless of policies. The project-wide sweep (`revoke truncate on all tables in schema
public from anon, authenticated;`) now runs in the RLS section of `schema.sql`, and a live grants query
returns zero tables still granting it. **It is not automatic for a table you add later** — Supabase
grants ALL at creation time, so re-run the sweep, or revoke on the new table as `group_passes` does.

**`my_group_scan_usage(group_id)` is the only way a client learns its group's scan count.**
`receipt_scan_log`'s RLS is `user_id = auth.uid()`, so a member querying the table sees only the scans
*they* did; the group's total would come out wrong, not denied, which is the dangerous shape of failure.
The RPC is `security definer`, re-derives the caller's ACTIVE membership, and is granted to
`authenticated` only. `group_free_scans_used` stays revoked from every client role. Its `free_limit`
mirrors `extract-receipt`'s `FREE_SCANS_PER_GROUP`; the env var is the enforcing copy, so a divergence
mislabels a meter and never changes a refusal.

## The three Evenly Pro functions (`PRO_PASS_SPEC.md` §6)

All three are **thin HTTP shells over `_shared/revenuecat.ts`**, which holds `syncSubscription` and
`activatePass`. That is deliberate: the webhook has to re-run the *same* logic as the client-facing
calls, and a second copy would drift. It reads **v1 `/subscribers/{app_user_id}`** rather than the v2
customer endpoints the spec names: v2 returns subscriptions and entitlements only, and `activate-pass`
has to verify a **consumable**, which appears only in v1's `non_subscriptions`. The **secret** key lives
only in edge-function env; the apps carry the public SDK keys.

- **`sync-subscriber`** takes **no body**. It resolves the caller from their JWT, asks RevenueCat what
  that subscriber owns, and upserts `user_subscriptions`. With no client-supplied transaction id there is
  nothing to forge and nothing to make idempotent, which is what makes it safe on every launch and what
  lets it double as **Restore** with no separate code path. It **fails closed**: an unreachable
  RevenueCat is a 503, never "no entitlement found, so expire them", which would un-Pro every paying
  customer during an outage. A lapsed subscription **expires** the row rather than deleting it, because
  the row is also how the app says "ended 16 Aug".
- **`activate-pass`** is the one that must accept a client-supplied `groupId`: the group binding exists
  nowhere in the store's data model. Everything else is verified. It scopes the transaction lookup to
  **the caller's own** subscriber document, so a transaction id alone is not proof of ownership; it
  refuses a product that is not one of the three passes rather than guessing a duration; and the
  durations are **ours**, stamped on the server clock, because a consumable receipt says nothing about
  how long it lasts and a wound-back device clock would otherwise be a free month. Stacking starts at the
  group's current pass expiry, not at now. A unique-violation on `(store, store_txn_id)` is re-read and
  returned as **success** — that is the idempotency key doing its job, not a failure.
- **`revenuecat-webhook`** (`verify_jwt = false`, shared secret in the Authorization header, same pattern
  as `web-claim`). **It is not a switch over event types.** Every subscription lifecycle event resolves to
  one call to `syncSubscription`, driven by RevenueCat's *answer* rather than the event name, so an event
  type we have never seen cannot corrupt state. Refunds need no branch of their own: `refunded_at` comes
  back on the subscriber document and becomes `revoked_at`. `NON_RENEWING_PURCHASE` is the **pass
  backstop** for a client that died between the charge and its activate call; the group id rides on the
  `evenly_group_id` subscriber attribute and, when it is absent, the event is parked in
  `pro_orphan_purchases` and alerted, **never guessed** — picking a group would hand a paid entitlement to
  a different set of people. It answers **200 for anything understood and handled, including "nothing to
  do"**, because RevenueCat retries non-2xx for hours; 5xx is reserved for "we could not do the work and
  want the retry". Unconfigured means **refusing**, not accepting: an unauthenticated writer here could
  hand any account a subscription.

## RLS — membership-scoped

Every one of the 20 app tables is scoped to **ACTIVE** members of the row's group. This replaced a loop
generating `for all to authenticated using (true) with check (true)`, under which any signed-in account could
read, overwrite, or delete every other group's ledger. Proven, not assumed: as a signed-in non-member, all 20
tables return 0 rows of another group's data, and update/delete/insert against them affect 0 rows or raise.

Four rules govern anything you add here:

1. **Never add a permissive policy, not even "just for testing".** Permissive policies OR together, so one
   surviving `using (true)` silently defeats every policy beside it. That is also why the old `_rw` loop had
   to be deleted rather than supplemented.
2. **Go through `is_group_member(group_id)`**, the `security definer` helper with a pinned `search_path`.
   Definer is load-bearing: a membership policy *on* `members` that selects *from* `members` recurses
   forever. `shares` is the only table with no `group_id` and uses `can_access_expense(expense_id)` instead.
3. **Never filter `deleted_at is null` in a policy.** Deletions travel as soft-deleted rows; hiding
   tombstones stops them reaching other devices and the data resurrects on the next pull.
4. **Wrap `auth.uid()` as `(select auth.uid())`** so it is evaluated once per statement, not once per row.

Five tables are deliberately *not* plain membership scoping, and each arm is load-bearing:

- **`groups`** — insert also accepts `created_by = auth.uid()`. `SyncEngine.push` sends own member rows →
  other member rows → users → groups (`SyncEngine.kt`, roster comment), so the creator's membership usually
  lands first; this arm covers a group row that arrives without one.
- **`members`** — also accepts `user_id = auth.uid()`, which is what carries pull step 1 (it selects by
  user_id before knowing any group, and lands LEFT rows), joining, and leaving. The policy alone let anyone
  who knew a group id join it as admin, and a removed member re-activate, so `members_guard` (below)
  narrows the self-arm. A member may insert another person's row only for a placeholder.
- **`users`** write: `users_guard` pins `is_placeholder` and `placeholder_group_id` on client updates.
  Without it a member set both on a real co-member's row in the same write, which passed the
  placeholder arm of `with check`, and rewrote that person's payment handles.
- **`users`** — read is "me, or anyone I share a group with"; scoping it to `id = auth.uid()` would blank out
  every co-member and placeholder name in the app. The co-member arm does **not** filter the other side to
  ACTIVE: claimed placeholders and departed members are soft-left and their names still have to resolve on
  historical rows. Write is my own row, or a placeholder in one of my groups.
- **`group_activity`** (the doorbell) — readable only with an ACTIVE membership; the guard can now leave
  LEFT rows for outsiders, and those must not get pings.
- **`device_tokens`** — per-user (`user_id = auth.uid()`), never group-scoped. It is a route to one person's
  lock screen.
- **`person_links`** — per-owner (`owner_user_id = auth.uid()`), never group-scoped: one account's private
  "Pookie is Purity" for its own People tab (`docs/features/people-tab.md`). No other member may read it,
  it has no `group_id`, so it gets no doorbell trigger and rides the 60s pull tick. Delete is revoked;
  unlinking soft-deletes.
- **`identity_offers`** (`docs/features/unified-balances-and-cross-group-claims.md`) — "Are these you?" offers:
  a typed name offered to the real account someone linked it to. Readable by its two parties only
  (`target_user_id` or `linker_user_id`), **no client writes at all** (insert/update/delete/truncate revoked).
  Rows are created by triggers, never by a client: `identity_offers_on_link` (any `person_links` write) and
  `identity_offers_on_claim` (a `members.placeholder_claimed_by` stamp) both call `_refresh_identity_offers`.
  A linker must be an ACTIVE member of the name's group (D6), checked again at accept time, where any other
  current member with an equivalent live link can vouch instead (O4, `_identity_offer_voucher`). The card's
  numbers come from `identity_offer_cards()` at read time and carry only the offered name's own totals;
  `accept_identity_offer` joins the caller and writes the same first-claim-wins stamp as `claim_placeholder`;
  `decline_identity_offer` sets the permanent `NOT_ME`. No doorbell: the target is not a group member yet, so
  the 60s pull carries it. **Deliberately not in `_regroup_tables()`** even though it has a `group_id`: an
  offer whose one-time bill later moves just turns `VOID` at accept, while registering it would let a fold of
  two names collide on its `(placeholder_user_id, target_user_id)` unique index and abort the whole move.
  Proof: run as a rolled-back block on 2026-11-30 (offer on claim, D6, cards, accept, idempotent re-accept,
  stranger refused, NOT_ME survives a re-link, RLS read/write).

**Membership gates which group you may write to; a payment's money is its two parties' alone.** Any ACTIVE
member can edit or soft-delete any expense or comment in their groups. Settlements are the exception
(one-time-splits Part B): `settlement_party_guard` refuses a change to `payment_amount_subunits`,
`payment_currency`, or live/voided state unless `auth.uid()` is `from_user_id` or `to_user_id`, and an
edit's replacement row (one carrying `original_settlement_id`) must come from a party too. The one exception
is the payer-change void above. The guard is a
**trigger, not a policy**, because the push is a full-row upsert: a policy would also refuse the unchanged
rows a third member's device re-sends, and a placeholder claim's from/to reassignment. A refused row stays
dirty on that device, so the app checks party-ness itself before writing (`isPaymentParty`).
`settlement_chain_last_wins` voids every other live payment of the same chain when a replacement arrives,
so two parties editing at once leave one live payment (arrival order, not client time). Service-role
callers have no `auth.uid()` and skip the guard; `record_web_payment` / `edit_web_payment` do their own
party check. Proof: `supabase/tests/payment_edits.sql` (rolls itself back).

**`merge_expense` and `commit_expense` are SECURITY INVOKER**, so these policies are enforced *inside* them.
`can_access_expense` is a definer function and therefore sees the expense row the same transaction just
inserted. Check the security mode before assuming a new RPC bypasses anything.

**Join-by-link cannot be a policy.** An RLS predicate cannot see the query's `WHERE`, so nothing can express
"allow this row because they supplied its token" — any policy permitting that read permits reading every
group. `resolve_group_by_invite_token` (definer) is the only path, and
`SupabaseRemoteGroupGateway.resolveByToken` / `resolveForJoin` are its only callers. It is VOLATILE because it
also records the caller's join grant (above). A plain select on `groups` there returns zero
rows and breaks cross-device join silently.

**Mobile invite previews and confirmations.** `preview_mobile_group_invite` is read-only and token-scoped:
group name/emoji, active display names, and claimable-name summaries. `preview_mobile_invite_claim` gives
selected-name evidence only after verifying the same token and eligibility. The existing public name-only
landing RPC stays narrow. `confirm_mobile_group_invite` atomically checks the live token and returns the
caller's canonical active membership, preserving its id on retry/rejoin. The old grant-based path remains
callable for installed clients.

**Name creation crosses the same lock.** The app pushes typed names like any other row since 2026-12-29, so
`private.distinguish_queued_group_name` is its duplicate check; `add_mobile_group_name` stays for installed
builds and delegates to `add_web_group_name` under its
group/normalized-name advisory lock. A conflict returns the existing authorized user/member pair. Older
and offline clients may have already assigned money to a provisional identity when their members-first
push reaches a duplicate. `private.distinguish_queued_group_name` keeps the ID and its ledger references
and gives the incoming placeholder a visibly distinct review name. Never silently combine identities.
Placeholder user arrivals bump the existing group doorbell (statement-level); no user table publication.

**The `private` schema holds guards and helpers the REST API must never reach.** Only `public` and
`graphql_public` are exposed (calling a `private` function over REST returns `PGRST202`); `authenticated`
has USAGE only because the guard triggers run as the caller. `members_guard`, `users_guard` and
`groups_guard` are SECURITY INVOKER and act only when `current_user = 'authenticated'`, which is true for a
PostgREST write and false inside a definer RPC (runs as its owner), an edge function (`service_role`) or
cron (`postgres`). So no RPC needs a flag to bypass them, unlike `regroup_guard`. Rules, from
`docs/features/membership-and-storage-hardening.md` §4.1:
- **Your own row turns ACTIVE** only for a brand-new group id (no `groups` and no `members` rows), a group
  you created, or with a **join grant**: `resolve_group_by_invite_token` records a single-use, 7-day grant
  in `private.member_join_grants`. With no grant and `private.join_grants_enforced()` true, the row is
  stored `LEFT` (with `updated_at + 1`), never raised: a raise would wedge that device's whole membership
  batch. Self-promotion to admin and changes to `id`/`group_id`/`user_id` are coerced back the same way.
- **Nothing rotates the invite token** (owner, 2026-12-18, superseding D1): links stay valid as long as
  possible so the web opens a returning guest in one call. A removed real account's copy keeps working and
  can rejoin through it. `private.rotate_invite_token` is kept, unused, for a future "reset link"; bringing
  it back means changing the web with it (`web/AGENTS.md`, the `/j/` one-call open).
- `groups_guard` makes `invite_token`, `invite_token_rotated_at` and `created_by` server-owned; a stale
  full-row push keeps the server's values and gets a newer `updated_at` so the device re-pulls them.
- **Upsert gotcha:** `INSERT … ON CONFLICT DO UPDATE` fires `BEFORE INSERT` on the proposed row even when it
  resolves to an update, and `EXCLUDED` carries what that trigger returns. The insert branch therefore
  returns early when the row id exists (`private.member_row_exists`) and the update branch decides.
- **Push-order gotcha:** `SyncEngine.push` sends own member rows, then other members, then `users`, then
  `groups`. The creator's row arrives before its `groups` row, and a placeholder's membership before its
  `users` row. That is why "brand-new group id" is allowed and "not a real account" (rather than "is a
  placeholder") gates inserting someone else's row. Change the push order and re-run
  `tests/membership_guard.sql`.
Proof: `tests/membership_guard.sql` (rolls itself back, tests the enforced phase).

**Any view over an RLS-protected table needs `with (security_invoker = true)`.** A plain `create view`
defaults to `SECURITY DEFINER`, which runs as the view owner and bypasses the underlying table's RLS
entirely — every authenticated user sees every other user's rows through the view even though the table
itself is locked down. `get_advisors` catches this (`security_definer_view`, ERROR level); run it after
adding any view.

**Two tables are already exempt from the loop and must stay out of it:** `superseded_split_edits`
(insert-only; it holds full rejected money payloads no client may read) and
`placeholder_claim_answers` (membership-scoped read, insert/update as yourself only, delete revoked).
Adding either to the `_rw` array would grant exactly the access they exist to deny.

**The service-role key never appears in client or shared code** — edge functions only, via env vars.
`SupabaseConfig` ships the **anon** key, which is public and RLS-gated, and is safe to commit. Reaching for
the service-role client is never the default; if a task genuinely needs it, say so in a comment explaining
*why RLS cannot express the rule*, and keep it read-only or tightly scoped.

## Storage

Receipts live in a **public** bucket `receipts`, with each object under `<group_id>/…` (`<group>/<expense>/…`,
`<group>/payments/<chain>/…`). The four `receipts_obj_*` policies scope listing, upload and delete to members of
that first path segment's group, or of the group a one-time split moved into (`group_merges`, via
`private.can_use_receipt_object`). Only the uploader (`owner_id`) may overwrite, which the iOS background
upload's `x-upsert` retries rely on; any member may delete. They live at the end of `schema.sql` because they
need `group_merges`. Proof: `tests/storage_guard.sh` (Storage reports an RLS refusal as HTTP 400).

**Public reads are the last known read hole in the project:** `public = true` serves objects without
consulting those policies, so anyone holding an object URL reads that receipt photo without authenticating at all — names,
amounts, often a card's last four. Closing it means a private bucket plus signed URLs, and `publicUrl` has no
expiry to renew, so it is a **client** change and was deliberately left out of the RLS work rather than
half-done. The `receipts` *table* is membership-scoped; only the bytes are open.

A soft-deleted `receipts` row best-effort deletes its Storage object
(`ActivityRepositoryImpl.deleteReceipt`). **Never** issue a bucket-wide or prefix-wide delete.

## Edge functions

| Function                    | Status                                                     |
| --------------------------- | ---------------------------------------------------------- |
| `extract-receipt`           | Live — Claude vision → structured bill draft (multi-page)  |
| `web-claim`                 | Live — the web claim security boundary; `verify_jwt = false` (own token auth) |
| `push-notify`               | Wired to expense, payment and payment-screenshot triggers. Sends names, amounts and IDs on purpose; sign-out retires the device token. Delivers nothing until `FCM_SERVICE_ACCOUNT` is set |
| `dispatch_push`             | **Directory is EMPTY — never written or deployed**          |
| `export_group`              | Live — free group CSV export; membership-gated server-side  |
| `refresh_fx_rates`          | **Directory is EMPTY — never written or deployed**          |
| `notify_admin_of_conflicts` | **Directory is EMPTY**; legacy, tied to the retired conflicts model |
| `apple-link-token`          | Deployed but **inert** until `APPLE_*` secrets are set — see its README |
| `apple-revoke-token`        | Deployed but **inert** until `APPLE_*` secrets are set — see its README |
| `sync-subscriber`           | Deployed but **inert** until `REVENUECAT_SECRET_KEY` is set  |
| `activate-pass`             | Deployed but **inert** until `REVENUECAT_SECRET_KEY` is set  |
| `revenuecat-webhook`        | Deployed; **refuses every request** until `REVENUECAT_WEBHOOK_SECRET` is set; `verify_jwt = false` |
| `admin`                     | The admin dashboard's whole security boundary; `verify_jwt = false` (own gate) |
| `feedback`                  | Feedback submission from all three entry points; `verify_jwt = false` (two are anonymous) |
| `send-welcome-email`        | Live; called by the `welcome_email_on_signup` trigger on `auth.users`; `verify_jwt = false` (own `WELCOME_EMAIL_SECRET` check); sends nothing if `RESEND_API_KEY` is unset |

`admin` and `feedback` are `ADMIN_FEEDBACK_SPEC.md`, build-order steps 1 to 4. Both carry
`verify_jwt = false`, and for `admin` that is the opposite of what it looks like: platform-level
verification would 401 the CORS preflight before the function's own gate runs, and it accepts the
project **anon key** as a valid JWT, which proves nothing about who is calling. The real check is
`requireAdmin` — verify the token against the auth server, look the user up in `admin_users`, **403
before touching any data** — and it runs on every action with no exceptions. `admin_users` is an
**email allowlist, never a domain rule**: the owner account is a `gmail.com` address, so a domain rule
admits every Google account on earth. There is no bootstrap branch in code; the first row is inserted
by hand (`admin/README.md`).

`feedback` takes an **optional** Authorization header (in-app is signed in, `/feedback` and the claim
flow are strangers). A present-but-invalid token is a 401 and never a silent downgrade to anonymous,
so an expired session cannot file someone's bug report under "some stranger". `feedback_tickets` is
**write-only from the client** in v1 — nothing reads a ticket back — which is what keeps it out of the
sync engine entirely. A "your past tickets" screen would make it a synced entity under `data/AGENTS.md`'s
rules and root `AGENTS.md` non-negotiable #4 (server column first).

Rate limiting for the public endpoints (`waitlist`, `feedback`) is `_shared/rateLimit.ts`: 30 per hour
per principal, counted in `public_write_log`, mirroring `web_claim_write_log`. It stores
`sha256(kind:ip)` and never the address — an IP is PII and the only question the table answers is
"same caller again?". It **fails closed on a broken count and open on a missing IP**: a failed query
means the limiter cannot do its job, but turning a header quirk into a blanket refusal would take the
endpoint down for everyone rather than protecting it.

`_shared/slack.ts` is the two-channel webhook helper: `SLACK_ALERT_WEBHOOK_URL` for ops,
`SLACK_FEEDBACK_WEBHOOK_URL` for support, deliberately separate channels. **Feedback is never behind
the `ops_alerts` cooldown.** That cooldown exists so one failing receipt scan cannot spam a channel;
every ticket is a distinct human, and dropping the fifth because four arrived that minute is silently
losing your users' words. Inbound rate limiting is the lever for that. `extract-receipt` and
`revenuecat-webhook` still carry inline copies of the cooldown helper — migrate them next time either
is touched for its own reasons, not as a standalone redeploy.

`_shared/email.ts` is the Resend sender behind the waitlist and welcome emails (`RESEND_API_KEY`,
optional `RESEND_FROM`), same env-optional/best-effort/never-throws shape as `slack.ts`. The waitlist
email sends inline from `waitlist/index.ts`, gated on `.select()` actually returning an inserted row
(`ON CONFLICT DO NOTHING` returns nothing for a resubmit) so retrying the form never re-sends it. The
welcome email has no table write to hang off — an account is a Supabase Auth event, not a row this
project's own migrations create — so it lives behind `send-welcome-email`, called by the SQL trigger
`welcome_email_on_signup` on `auth.users` (`schema.sql`). The trigger reads its bearer from Vault
(`welcome_email_service_key`) and its per-project destination from `welcome_email_function_url`. The key
must equal the function's `WELCOME_EMAIL_SECRET`; neither value is tracked. **Do not go back to a Studio Database Webhook:** the one this replaced embedded the legacy
service-role JWT in its header and was refused with 403 on every call once the runtime
`SUPABASE_SERVICE_ROLE_KEY` stopped being that string. The function has no idempotency, so the trigger
fires only on insert or when an email first appears on an account, never on every update (sign-in
updates `auth.users`). Both templates live in `_shared/emailTemplates.ts`
as table-based, inline-styled HTML (the approved "Bloom" mockup, `design/waitlist-bevel.html`'s dark
ground and brand-blue bloom) — a browser-only CSS layout silently breaks in Outlook and the Gmail app.

**The sign-in email is separate from both:** Supabase Auth sends it, through Resend SMTP (`smtp.resend.com`, from
`signin@split-evenly.app`), using `templates/sign-in-code.html`. It carries a code and no link. The hosted
project needs the custom SMTP: Supabase's built-in sender ignores custom templates and stops at 2 emails an
hour. **`supabase config push` has no preview:** it applies as it prints the diff, and any setting missing
from the file goes back to the CLI's default. This repo's `config.toml` is for the local stack (its `site_url` is
localhost), so never push it to the hosted project.

`apple-link-token`/`apple-revoke-token` (Apple Sign In native plan §5 P4, Guideline 5.1.1(v)) exchange a
native Apple authorization code for a refresh token on sign-in and revoke it on account deletion, stored
in `apple_oauth_tokens` (RLS enabled, zero policies — service-role only, matching `web_sessions`). Both
share `_shared/appleClientSecret.ts`, an ES256 client-secret JWT signer.

**`extract-receipt` requires `groupId` (400 without it) and scans are unlimited.** Order of checks: user
→ groupId → ACTIVE membership (403) → per-user abuse cooldown (429), all before the model call. There is
no entitlement lookup, free allowance, or 402 quota response in the no-subscriptions product line.

`extract-receipt`'s two tiers share one `ANTHROPIC_API_KEY`, so a 401/403 or a credit-exhausted 400 from
Anthropic fails identically on both — that's not a bad photo, it's the account itself broken, and it
will stay broken for every user until a human fixes it. That case short-circuits past the escalation
tier and returns the same `{ configured: false }` shape as the "key not set" path, so the client's
existing unconfigured-service handling (no retry offered, straight to manual entry) covers it for free.
It also best-effort-posts to Slack via `SLACK_ALERT_WEBHOOK_URL` (optional; a no-op if unset) — inert
until configured, same pattern as `APPLE_*` above — so this doesn't go unnoticed until a user complains.
The cooldown (one post per `kind` per hour, so a burst of failing scans doesn't spam the channel) lives
in `ops_alerts` (RLS enabled, zero policies — service-role only, same as `receipt_opus_escalations`).

**A `mode: "both"` scan can answer with a `draft` line before `items`** (its README, "First draft"). A draft goes out
as `verified: true` only when its items add up to the printed total, and `items` always has the last word. Never
let a draft skip or replace the full read. Deploy the function before the app build that reads the line; older apps
ignore it.

Push targets the `device_tokens` table. `extract-receipt` only ever *pre-fills* an editable item list; a
human verifies before any money is computed.

**`extract-receipt` asks the model to transcribe and never to compute.** No field in its tool schema holds
a value the model has to work out, and its prompt contains no instruction to add, check, or balance
anything: amounts are the digits as printed (`"22.74"`), and every sum lives in `billMath.ts`. Two defects
on 2026-08-08 came from breaking that — an integer `*_subunits` field the model rescaled by truncation, and
a `subtotal` field defined as the sum of its own siblings, which made the reconciliation gate a check of the
model against itself and shipped a $9.50-short bill as `verified: true`. **Never add a gate whose two sides
both come from the model**; it cannot fail, and it reads like safety in the diff. Full account in
`RECEIPT_OCR_PLAN.md`.

## Destructive SQL

`DROP`, `TRUNCATE`, and unscoped `DELETE` are forbidden in any migration, RPC, or edge function. The rule
is about **rows**: `drop trigger`/`drop policy`/`drop function` on a superseded object destroys no user
data and is how this file already retires things (a stale overload left callable is worse). Today the
schema holds no `drop table`/`truncate`; the only `DELETE`s are per-user and scoped to one row's own
data: `purge_deleted_accounts()`'s `device_tokens`/`auth.users` cleanup (30 days after
`request_account_deletion`, see `data/AGENTS.md` Rule 9 — `expenses`/`shares`/`settlements`/`receipts`
are never touched, only anonymized in place), and `web-claim`'s prune of its own expired
`web_claim_write_log` rows, scoped to one token. Keep it that way. `DELETE` on `members`, `users` and
`groups` is revoked from `anon` and `authenticated`: no client or edge function deletes those rows, and a
leave or removal is a status change. The full production data-safety
ruleset (audit log, soft-delete cascade, PITR, irreversible
-operation headers) lives in the client-side `data/AGENTS.md`; it is gated on the app going live, but Rule 2
above applies now.

### Itemized payable shares

Changes to lines, claims, portions, participants and extras derive the payment ceiling in
`private.refresh_itemized_shares`. Preserve paid IDs when updating a split. Inconsistent headers
withhold the ceiling until corrected. A line with more servings than its quantity is charged to nobody
(the payer carries it, like an unassigned line) and the rest of the bill stays payable (20261222). Keep `private.itemized_split` aligned with BillSplit.kt
and run both itemized SQL suites when changing either implementation. See the read-only review query
in rollouts before enabling payments for older, untouched bills. The triggers only fire when a bill changes,
so any change to the split rules needs a backfill too (`20261216_itemized_backfill.sql`): without one, untouched
bills have no shares and the web page leaves them out of every balance.

## Reports and blocks

- **Reports are `feedback_tickets` rows of type `report`.** The caller names only the thing; `resolve_report_subject`
  finds who added it, snapshots it, and returns null to a non-member. `feedback` emails each one to `REPORTS_EMAIL`
  (default `feedback@split-evenly.app`). The app promises a person looks within 24 hours, so don't make that email optional.
- **Every push payload carries `actorUserId`**, and `push-notify` drops recipients who blocked that person. A new push
  trigger must send it too. If the block lookup fails, nothing is sent.
