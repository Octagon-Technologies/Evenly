# Evenly correctness audit (second pass) · December 1, 2026

This is an independent run of `docs/release/codex-review-prompt.md` by Claude. It follows the Codex run in
`docs/release/codex-audit-2026-11-30.md`: it re-checks those findings and looks hardest where that run did not
reach. Those areas are the runtime role matrix for RLS and storage, the end-to-end app walk, and the server's
view of the money.

**Targets.** `main` is `origin/main` at `d316c88` (PR #16 merged), which is what is live now. The prompt's
`c1c8ad3` baseline predates PR #16. The branch is `fix/overnight-review` at `16d5fbd`. It differs from `main`
only in Kotlin UI/People code, docs, and `identity_offers` in `schema.sql`. Web, admin and edge functions are
identical on both.

Paths starting `mobile/` are under `code/shared/src/commonMain/kotlin/app/splitevenly/`.

## 1. Ranked findings

| # | Sev | Area | Finding | Target | Confidence |
|---|---|---|---|---|---|
| 1 | P0 | RLS / auth | Anyone can join any group by its id, a removed member can rejoin, and group ids are listable from storage | Both | Confirmed by running |
| 2 | P0 | RLS / payments | Any member can overwrite a real co-member's payment handles | Both | Confirmed by running |
| 3 | P0 | Storage | Any signed-in account can list, overwrite and delete every receipt and payment proof | Both | Confirmed by running |
| 4 | P0 | Money / web | JPY amounts are 100× apart between the app and the web (and push text) | Both | Confirmed by running |
| 5 | P0 | Money / server | App-made itemized bills have no `shares` on the server, so the web group page, CSV export and server ceilings leave them out | Both | Confirmed by running (prod, read-only) |
| 6 | P0 | Money / balances | Editing a paid bill down, or deleting it, makes the payer's credit vanish: Balances and People say "settled" | Both | Confirmed by running (simulator + prod rows) |
| 7 | P0 | Split math | Kotlin allocator overflows `Long` (Codex #5) | Both | Confirmed by running |
| 8 | P0 | Web claim | Payment ceiling can use an older share than the guest's tab (Codex #4); finding 5 is the wider cause | Both | Codex: confirmed by running; not re-run |
| 9 | P1 | Cost abuse | A user can delete their own `receipt_scan_log` rows and reset the paid-OCR rate limit | Both | Confirmed by running |
| 10 | P1 | Offline data | Room 37 → 38 destructive migration drops unsynced writes (Codex #2), now on shipped `main` too | Both | Confirmed by reading |
| 11 | P1 | Cross-group claims | No client reads, accepts or declines `identity_offers` (Codex #6) | Branch | Confirmed by reading |
| 12 | P1 | DB setup | `schema.sql` fails on a fresh database at line 1293 (Codex #7) | Both | Confirmed by running |
| 13 | P1 | Sync | `selectIn` never pages, so a chunk past 1,000 rows is silently cut (Codex #8) | Both | Confirmed by reading |
| 14 | P1 | People payments | Group-scoped Pay / Record payment picks the first currency (Codex #9) | Branch | Confirmed by reading |
| 15 | P1 | Offer math / race | Offer summaries net overpayments; losing offer returns a bare `void` (Codex #11, #12) | Branch | Codex: confirmed by running; not re-run |
| 16 | P1 | Retention | Expired groups are never purged although the app says they are (Codex #13) | Both | Confirmed (prod `cron.job`) |
| 17 | P2 | Grants drift | Production grants `TRUNCATE` to `anon`/`authenticated` on three tables | Prod | Confirmed by reading (catalog) |
| 18 | P2 | Sync cost | Every foreground device re-downloads every row of every table every 60 s | Both | Confirmed by reading + prod logs |
| 19 | P2 | Tokens | Invite tokens and ids use a non-cryptographic RNG | Both | Suspected |
| 20 | P2 | People payments | Payments entry hidden on an empty scope; blank scope label (Codex #14, #15) | Branch | Confirmed by reading (#14) |
| 21 | P3 | Grants drift | `claim_placeholder` is executable by `anon` in production | Prod | Confirmed by reading |
| 22 | P3 | Realtime | Removed members keep receiving the group's doorbell | Both | Confirmed by reading |
| 23 | P3 | UI | A bill's "You're owed back" nets one person's overpayment against another's debt | Both | Confirmed by running |

Codex #3 (removed web guest keeps a bill session) is **fixed on current `main`**: `resolveSession` now drops
a session whose member is not ACTIVE (`supabase/functions/web-claim/index.ts:173`–`:182`). Codex #10
(partial multi-group payment) is fixed on the branch, which wraps it in one transaction
(`mobile/data/repository/PeopleRepositoryImpl.kt:176`).

## 2. Findings

### 1. Anyone can join any group by id; removed members can rejoin; ids are enumerable (P0)

**What is wrong.** `members_member_rw` (`supabase/schema.sql:826`) allows any write where
`user_id = auth.uid()`. No trigger guards `status` or `is_admin` (production catalog: only
`preserve_member_join_ack`, `bump_activity_*`, `identity_offers_on_claim`). The comment at `:818` accepts
"anyone holding a group's id can add themselves" because ids are "never exposed to non-members". Three
things make that false:

- A member someone removed already knows the id. They can PATCH their own row back to `ACTIVE`.
- Every object in the public `receipts` bucket sits under `<groupId>/…`
  (`mobile/data/upload/ReceiptUploadManager.kt:202`, `:240`). The bucket's SELECT policy lets any
  authenticated caller list the root (finding 3). In production, 22 of 55 groups have a folder there.
- Anonymous sign-in is on, so "authenticated" costs nothing. The evidence: `config.toml:178`,
  `SupabaseAuthSession.kt:136` calls `signInAnonymously()`, production has 2 anonymous `auth.users`, and the
  security advisor raises `auth_allow_anonymous_sign_ins` on every member policy. I did not call
  production's signup endpoint, because that would create a user.

Once inserted as `ACTIVE`, the caller passes `is_group_member`. They can then read the whole ledger and every
co-member's payment handles, add, edit or delete expenses, rewrite `groups.invite_token`, claim placeholders
(`claim_placeholder` only checks ACTIVE membership), and move one-time bills with
`make_group_from_quick_splits`.

**Reproduction (local stack, production-equivalent grants and policies).** Anonymous signup → list
`receipts` root → `POST /rest/v1/members {group_id, user_id: self, status: ACTIVE, is_admin: true}` → `201`,
then reads of `expenses` and `users.venmo_handle` succeed. A removed member's `PATCH` back to `ACTIVE`
returned `200`. The rolled-back proof is `supabase/tests/audit_rls_holes.sql`; it currently ends with
`RLS HOLES: removed member can reactivate; outsider can join by group id; …`.

**Expected vs actual.** Joining should require a live invite token, and "Remove member" should stick.
Actually, an id or a past membership is enough.

**Why P0.** It is an RLS bypass that reads and writes other people's ledgers, and every link in the chain is
reachable with no credentials.

**Fix direction.** Move joining into a definer RPC that checks the invite token (or bill token for one-time
splits) and inserts the membership. Drop the INSERT arm for self. Add a trigger that refuses a client's
`LEFT → ACTIVE`, an `is_admin` change, or a membership insert outside that RPC. Make group ids
non-enumerable (finding 3). Decide whether anonymous sign-in is still needed.

### 2. Any member can overwrite a real co-member's payment handles (P0)

**What is wrong.** `users_member_rw` (`supabase/schema.sql:856`) checks the new row with
`id = auth.uid() OR (is_placeholder AND is_group_member(placeholder_group_id))`. A member who sets
`is_placeholder = true, placeholder_group_id = <their group>` in the same update passes the check on a
**real** account's row. The policy comment says it closed exactly this ("a route to being paid in their
place").

**Reproduction.** As Bob: `PATCH users?id=eq.<Alice> {"venmo_handle":"bob-venmo"}` → `403`. Then
`{"venmo_handle":"bob-venmo","is_placeholder":true,"placeholder_group_id":"g1"}` → `200`, and Alice's row now
holds Bob's handle. Combined with finding 1, an outsider can do it too. Also in `audit_rls_holes.sql`.

**Why P0.** Every "Pay Alice" deep link then sends money to the attacker.

**Fix direction.** Never allow a client to set `is_placeholder` from false to true. Restrict the placeholder
arm to rows that are already placeholders (`old.is_placeholder` via a trigger, since a policy cannot see
`old`).

### 3. Receipt storage: anyone signed in can list, overwrite and delete (P0)

Codex #1 covered public **reads**. The hosted policies are also bucket-wide for **write**:
`receipts_obj_update` and `receipts_obj_delete` are `using (bucket_id = 'receipts')` for `authenticated`
(`supabase/schema.sql:1103`–`:1109`, matching `pg_policies` in production). Locally, an account in no group
listed the root (`[{"name":"g1"}]`), overwrote a receipt with `x-upsert` (the public URL then served
`FORGED`), and deleted it. A payment-proof screenshot can be swapped the same way, and that is what the other
party looks at to believe a payment happened. Production holds 77 objects, 2 of them payment proofs, across
22 group folders.

**Fix direction.** Private bucket, signed URLs, and membership-checked object policies on `split_part(name,
'/', 1)` (as Codex suggested), with no LIST for non-members.

### 4. JPY amounts are 100× apart between the app and the web (P0, latent)

The repo's convention is that every currency is stored ×100: `supabase/functions/extract-receipt/amount.ts:22`
says "a JPY amount is stored x100 there too. Do not make this currency-aware here alone". The app follows it:
`parseAmountSubunits` (`mobile/ui/screen/expense/SplitLogic.kt:177`) and `moneySubunits` (`EvAmount.kt:68`).
The web and the push text do not. `web/src/lib/format.ts:10`–`:17` treats JPY/KRW/… as 0 decimals and
KWD/BHD/… as 3. `push_money` (`supabase/schema.sql:3908`) does the same.

**Reproduction (run).** Web `money(100000,'JPY')` → `¥100,000`. The app shows `¥1,000.00`.
`parseAmount('1000','JPY')` → `1000` subunits, which the app reads as `¥10.00`. `push_money(100000,'JPY')` →
`¥100,000`.

**Expected vs actual.** A ¥1,000 dinner should read ¥1,000 everywhere. On the web it reads ¥100,000. A guest
paying the amount the payer told them records 1/100 of it, and a guest-made expense lands 100× too small.

**Why P0, latent.** Wrong money shown and stored. JPY is in `SupportedCurrencies` and becomes the default on a
Japanese device. Production has 0 JPY rows today (USD 115, KES 1).

**Fix direction.** Pick one convention for the whole system. The safer change is the web and `push_money`
following the app's ×100, plus a JPY vector in `test-vectors/`.

### 5. App-made itemized bills have no `shares` on the server (P0)

**What is wrong.** By design an itemized bill's `shares` are "a local derived materialization, not
independently pushed" (`mobile/data/AGENTS.md`; `BillRepositoryImpl.materializeShares`, `:820`). The bill is
pushed before anyone is assigned, and later claim changes do not re-push it. So the server keeps zero shares,
while payment allocations point at `<expenseId>__<userId>` share ids that do not exist there. Every
server-side money view reads `shares`:

- the web group page (`web_group_snapshot`, `supabase/schema.sql:4926`; balances in
  `web/src/lib/group.svelte.ts:56`);
- `record_web_group_payment`'s ceiling (`:4279`);
- `export_group`'s CSV (`supabase/functions/export_group/index.ts:130`);
- `_share_remaining` / `identity_offer_cards` (`:3761`, `:5929`).

**Reproduction (production, read-only).** In the audit group, "Items lunch" ($45.83, Pizza shared 3 ways +
Salad for Blair + tax) has 0 `shares` rows. Its two allocations reference missing share ids.
`web_group_snapshot(<group>, <Alex>)` returns that bill with `shares: []`. The web group page would show Alex
owing $30.00 while the app shows $35.79. Across production, 15 of 22 live itemized bills have no live shares,
and 1 already has orphan allocations.

**Why P0.** The web shows the wrong debt for receipt-split bills, the core feature, and web payments are
refused against those debts. Codex #4 is one symptom.

**Fix direction.** Either push the materialized shares (they are deterministic, so `merge_expense` can carry
them whenever claims change), or give the server one shared derivation from items and claims, used by the
snapshot, ceilings, export and offers.

### 6. A payer's credit vanishes after a paid bill is edited down or deleted (P0)

**What is wrong.** Balances clamp a share's remaining at zero
(`mobile/data/repository/PeopleRepositoryImpl.kt:215`). The only overpayment signal is the double-payment
banner, which needs the last two payments to have the same amount (`mobile/domain/balance/Overpayment.kt`).
Its own comment admits any other overpayment "would just read as settled and the extra money would vanish".
The delete sheet ("Balances will update for everyone") never mentions money already paid on the bill.

**Reproduction (iOS simulator, audit group).** Blair settled everything with $67.59 across three bills. I then
edited "Even dinner" from $100 to $90 and deleted "Pct taxi". Blair has now paid $13.33 more than her bills.
In production, her dinner share remains `-333` and her $10 allocation sits on a deleted bill. Group
Balances shows "You owe $0.00" with Blair under "All settled", and so does People on All groups. Payments
lists "Blair paid you $67.59 · 2 bills" with no remainder. Only the dinner's detail page shows "$3.33 back".

**Expected vs actual.** I owe Blair $13.33 (payer credit), and it should show as such. Actually the money is
shown nowhere it can be acted on.

**Why P0.** Wrong money shown on the main balance surfaces, after an everyday correction.

**Fix direction.** Treat a pair's negative remaining as a debt in the other direction (or a "paid extra"
row) on Balances, People and Settle. Warn in the delete and edit sheets when payments are applied, and offer
to re-allocate or void them.

### 7. Kotlin allocator overflows (P0, Codex #5)

Reproduced. `testAndroidHostTest` on the branch tree fails `BillSplitVectorsTest.vectorsMatchTheKotlinEngine`
(`:259`) on Codex's uncommitted `largeProductPreservesExactAllocation` vector, and passes without it. The
web passes all 66 tests including it. I found no input cap that would keep the product under `Long`.

### 8.–16. Codex findings, re-checked

| Codex # | Re-check |
|---|---|
| #2 Room migration | `EvenlyDatabase.kt:125` is version 38 and `:222` is destructive on **`origin/main` too**, so the bump is already shipped in `main`. Mobile is not yet released, so I rank it P1 as a release blocker rather than P0. |
| #4 web claim ceiling | Not re-run. Finding 5 explains the wider cause. |
| #6 no offer client | `grep identity_offer code/shared/src` → 0 files. |
| #7 schema bootstrap | `psql -v ON_ERROR_STOP=1 -f supabase/schema.sql` stops at `:1293` (`_clamp_client_ts(bigint) does not exist`). It loads with `:1293`–`:1296` moved to the end. |
| #8 unpaged pulls | `SyncEngine.selectIn` has no range or order. The largest per-user pull in production today is 154 rows (`expense_history`). |
| #9 scoped currency | `PeopleRoutes.kt:232`/`:240` use `firstOrNull()`. |
| #11, #12 offers | Not re-run. |
| #13 purge | `cron.job` holds only `purge-deleted-accounts`. |
| #14 empty scope | `PeopleListScreen.kt:146`–`:158` returns before the Payments row at `:197`. |

### 9. Users can reset the paid-OCR rate limit (P1)

`"own scan log"` (`supabase/schema.sql:582`) is `for all`, and production grants DELETE and UPDATE on
`receipt_scan_log` to `authenticated`. `extract-receipt` counts the caller's own rows in the last hour
(`supabase/functions/extract-receipt/index.ts:387`–`:394`, limit 20). Locally, a user deleted all 20 of their
rows with one REST call. Any account, anonymous included (finding 1), can therefore run unlimited Claude
vision calls on the project's key, and can also rewrite the cost ledger columns. `supabase/AGENTS.md` names
this exact risk. **Fix:** make the policy `for select` only; writes already come from the service role.

### 17. Production grants `TRUNCATE` on three tables (P2)

`information_schema.role_table_grants` shows `TRUNCATE` for `anon` and `authenticated` on `payment_proofs`,
`person_links` and `web_expense_edits`. `supabase/AGENTS.md` says the sweep left zero. PostgREST exposes no
TRUNCATE, so it is not reachable today, but it is drift from a stated invariant. **Fix:** re-run the
`revoke truncate` sweep and add it to a drift check.

### 18. Full re-download every 60 s (P2)

`pull` has no `updated_at` cursor, and `SyncManager.FALLBACK_INTERVAL_MS = 60_000`. Production edge logs for
the last 24 h show the `claude@sharecost.test` simulator account doing about 2,950 full pulls of each of
23 tables (several simulators were left running). That is about 70k requests a day for one account.
Bandwidth and quota grow with data × devices, and it compounds Codex #8. **Fix:** an incremental pull
keyed on `updated_at` with a periodic full reconcile.

### 19. Bearer tokens from a non-cryptographic RNG (P2, suspected)

`uuidV7()` (`mobile/core/UuidV7.kt:49`) takes its 62 random bits from `kotlin.random.Random`, and
`invite_token = newId()` (`GroupRepositoryImpl.kt:181`). On the simulator the invite token was
`01a23032-fade-7000-…` for group `01a23032-fadd-7000-…`. Its first 48 bits are the creation time, the counter
is 0, and only the `Random` bits stand between a guesser and the link. I did not attempt prediction.
**Fix:** `Uuid.random()` (CSPRNG) for anything that authorises, or mint tokens server-side as bill tokens are.

### 21.–23. Low

- **21.** Production lets `anon` execute `claim_placeholder`, but `schema.sql:1767` grants only
  `authenticated`. The body refuses a null `auth.uid()`, so this is drift only.
- **22.** `group_activity_member_read` (`:962`) does not require `status = 'ACTIVE'`, so removed members keep
  getting the "pull now" signal (timing only).
- **23.** After the dinner edit, the bill card and list row say "You're owed back $26.67". That is Alex's
  $30.00 minus Blair's $3.33, netted across two people, while Balances correctly shows Alex at $30.00.

## 3. End-to-end walk (iOS simulator, signed in as `claude@sharecost.test`)

All amounts were recomputed by hand and agreed with the app to the cent except where noted.

| Step | App | Independent |
|---|---|---|
| Even $100.00 over 3 | You're owed $66.67 (Alex $33.34) | 10000/3 → one person 3334 |
| Percent 50/30/20 of $50.01 | You're owed $25.00 | 2500.5/1500.3/1000.2 → 2501/1500/1000 |
| Itemized: Pizza $30 shared ×3, Salad $12.50 Blair, tax $3.33 | $10.78 / $10.79 / $24.26 | weights 1000/1000/2250 of 333 → 78/79/176 (tie to Alex) |
| Alex pays $5 on lunch | $5.79 left | 1079 − 500 |
| Group Balances | Blair $67.59, Alex $54.13 | matches |
| Blair settles all | Nothing owed | matches |
| Dinner edited to $90 | Alex $30, Blair "$3.33 back" | matches; Balances hides the credit (finding 6) |
| Pct taxi deleted | Alex $35.79; Blair settled | Alex correct; Blair should show $13.33 credit |
| Alex pays snacks $12 even | Owe you Alex $35.79, You owe Alex $4.00 | no netting (D4) |
| Web view of the same group | `web_group_snapshot`: lunch has no shares | Alex would see $30.00, not $35.79 (finding 5) |

## 4. Unified balances status

I agree with Codex's slice table: slices 0–6 done or partial, 7 and 8 missing, 9 partial. Running the app
added this evidence:

| Item | Status | Evidence |
|---|---|---|
| Slice 4: People filter, both sections, scope labels | Done | All groups and the group scope both show "Owed to you / You owe in <group>". |
| Slice 5: Balances is scoped People | Done, with a gap | Same numbers in both, "See all groups" works, Payments row lists both payments. Credit after edits is missing (finding 6). |
| §3.1 no netting (D4) | Done | Alex appears under both sections. |
| §3.1 group numbers equal pairwise balance | Done in the app | Group Balances, the group-scoped People list and People on All agree. The web group page disagrees for itemized bills (finding 5). |
| §3.3 Two currencies | Not exercised | The audit group is USD only. |
| Slices 6–8 offers | Server only | Client references: 0. |
| Feature index | Wrong | `docs/features/README.md:32` still says "Brief agreed, not started". |

## 5. Builds, tests and signals

| Check | Result |
|---|---|
| `main` (`d316c88`, clean worktree) | All six §5 tasks green, including `linkReleaseFrameworkIosArm64` (21 min). |
| Branch (`16d5fbd`) | Compiles, links and assembles green on both targets. Host tests: 407, 1 failed (Codex's vector, finding 7). With the committed vectors, `testAndroidHostTest` and `iosSimulatorArm64Test` pass. |
| Web, admin | `npm ci`, 66/66 tests, typecheck and build green; admin typecheck and build green. Identical on both targets. |
| SQL fixtures (local) | `make_group`, `payment_edits`, `payment_proofs`, `web_group_page`, `web_join_ack`: all pass. `welcome_email_isolation` needs the `net` schema stub. `races.sh`: all passed. |
| Production advisors | 3 mutable search paths, 4 anon-executable definer functions, 23 for authenticated, leaked-password protection off, and `auth_allow_anonymous_sign_ins` on every member policy (finding 1). |
| Production logs (24 h to 12:00 UTC Dec 1) | No Postgres errors. One auth 500 (`context canceled` on refresh). No edge 5xx. Full-pull traffic as in finding 18. |
| Realtime publication | `public.group_activity` only. |

## 6. Not verified

- I did not call production's auth signup to prove anonymous sign-in end to end, because it would create a
  user. The evidence is config, client code, existing anonymous users and the advisor. The same chain ran
  locally with a real anonymous session.
- I did not open the web group page in a browser for the audit group. That needs a guest session written to
  production. Finding 5 relies on the read-only snapshot call plus `group.svelte.ts`.
- Codex #4, #11 and #12 were not re-run. Deployed `web-claim` source was not byte-compared with the repo.
- Not exercised: Android device runs, a signed App Store archive, Sign in with Apple, push delivery, account
  deletion past its grace period, live OCR, and deep-link opening on a device.
- No prediction attempt on finding 19.

## 7. Audit footprint

**Branch.** `audit/claude-2026-12-01` (local, off `16d5fbd`), nothing committed. The tree also still holds
Codex's uncommitted `test-vectors/bill-split.json` change and `docs/release/` inputs.

**Files added.** `docs/release/claude-audit-2026-12-01.md` and `supabase/tests/audit_rls_holes.sql`.

**Production rows created** (all in group **"CLAUDE AUDIT 2026-12-01"**, id
`01a23032-fadd-7000-8b6f-88b1fa7554cf`; created as "CLAUDE", then renamed, because the first save landed before
typing finished):

| Table | Rows |
|---|---|
| groups | 1 |
| group_activity | 1 |
| members | 3 |
| users (placeholders Alex, Blair) | 2 |
| expenses (one soft-deleted) | 4 |
| shares | 9 |
| expense_items | 2 |
| item_shares | 4 |
| bill_participants | 3 |
| settlements | 2 |
| settlement_allocations | 4 |
| expense_history | 10 |

**Other footprint.** No other production writes. Every SQL against production was a SELECT or a call to the
read-only `web_group_snapshot`. No Vercel or GitHub actions. The scratch worktree and the local Supabase stack used for testing have
been removed. The app is still running on the `Evenly-ShareCost` simulator.
