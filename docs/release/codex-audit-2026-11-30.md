# Evenly correctness audit · November 30, 2026

The baseline is local `main` at `c1c8ad35`, after PR #14. Unified balances is `fix/overnight-review` at `16d5fbd5`. The cached remote `origin/main` was `d316c887` (PR #16), an intermediate revision. Findings labelled **main** refer to the requested local baseline. The branch also contains the intervening overnight fixes. The pre-existing untracked release inputs were the prompt and manual test plan.

In source references, `mobile/` stands for `code/shared/src/commonMain/kotlin/app/splitevenly/`. Line numbers refer to the branch unless a finding explicitly cites main.

## Ranked findings

| # | Severity | Area | Finding | Target | Confidence |
|---|---|---|---|---|---|
| 1 | P0 | Receipt and proof privacy | Receipt and screenshot storage lacks group authorization | Both | Confirmed by running |
| 2 | P0 | Offline data | Updating Room 37 → 38 erases unsynced ledger changes and upload jobs | Both, with a new upgrade on branch | Confirmed by reading |
| 3 | P0 | Web claim access | Removed guests can retain bill-link session access | Main, fixed in branch source | Confirmed by reading |
| 4 | P0 | Web itemized payments | The payment ceiling can use an older share than the tab currently shown to the guest | Both | Confirmed by running |
| 5 | P0 | Split math | Kotlin can overflow valid integer inputs and disagree with the web allocator | Both | Confirmed by running |
| 6 | P1 | Cross-group claims | The client has no offer read, decision, or reconciliation flow | Branch | Confirmed by reading |
| 7 | P1 | Database setup | The canonical schema fails on a fresh database before financial RPCs are installed | Both | Confirmed by running |
| 8 | P1 | Sync completeness | One capped REST response can leave a ledger only partly hydrated | Both | Confirmed by running |
| 9 | P1 | People payments | One multicurrency group presents only a single currency for payment from the Person page | Branch | Confirmed by reading |
| 10 | P1 | People payments | A failed multi-group payment can leave earlier groups recorded | Main, fixed in branch source | Confirmed by reading |
| 11 | P1 | Offer balances | Offer summaries subtract an overpayment on one bill from debt on other bills | Branch server | Confirmed by running |
| 12 | P1 | Offer claims | A losing offer can return “void” without the winner required by the brief | Branch server | Confirmed by running |
| 13 | P1 | Group deletion | The 30-day promise includes server deletion, but the purge has no active job | Both | Confirmed by running |
| 14 | P2 | People payments | The Payments entry disappears when its current scope has zero records | Branch | Confirmed by reading |
| 15 | P2 | People filter | A scoped Payments page can show a blank group label after its group ages out of the picker | Branch | Confirmed by reading |

### 1. Receipt and screenshot bytes are public

The production catalog reports `storage.buckets.public = true` for `receipts`. The schema creates that bucket at `supabase/schema.sql:1096`. Both receipts and payment screenshots are given public URLs by `mobile/data/upload/ReceiptUploadManager.kt:363` and `:404`. The intended group boundary covers the ledger metadata, while object delivery bypasses it. The hosted receipt-object policies also match the bucket-wide write policies at `supabase/schema.sql:1104`–`:1109`. Those policies do not check membership. Anyone who receives an existing object URL can read the image after losing membership or without joining. I verified the policy metadata without retrieving a production object. P0 because images can contain account and transaction information. Use a private bucket, authorize each read in group or bill-session context, and issue expiring URLs. [Supabase storage access model](https://supabase.com/docs/guides/storage/buckets/fundamentals)

### 2. Upgrading Room drops the only copy of pending work

`mobile/data/db/EvenlyDatabase.kt:125` moves 37 on main to 38 on branch. The shared Room builder opts into `fallbackToDestructiveMigration(dropAllTables = true)` at `:222` on both targets. Trace a user who logs or deletes an expense offline on 37, then opens 38 before syncing. The upgrade removes the pending row or tombstone and the outboxes. The fresh pull cannot reconstruct a write that never reached the server. P0 for lost data and the return of locally deleted expenses. Add and test populated migrations, including pending files and writes.

### 3. A removed web guest's bill session remains valid on main

Main `supabase/functions/web-claim/index.ts:156` resolves a session by group and token and checks the claim stamp at `:171`–`:178`. It admits a missing or inactive membership. The shared write gate at `:183` only sees whether the session exists and whether a name was claimed by an account. Expected behavior is that removing the member ends their ability to use bill-link session actions. The branch adds an ACTIVE membership requirement and a narrow claimed-elsewhere state at `supabase/functions/web-claim/index.ts:170`. P0 because the access remains after explicit removal. Keep the shared guard and ensure read-only claimed-elsewhere views return only the promised data. This was a source review of the boundary.

### 4. The bill tab and server payment ceiling can disagree after a web claim

`supabase/functions/web-claim/index.ts:578` updates claim sources without updating the corresponding `shares` row. The same applies to the menu edit path through `_reprice_web_bill` (`supabase/schema.sql:2538`, `:2542`). A mobile pull derives the shares later (`mobile/data/remote/supabase/SyncEngine.kt:590`). In the meantime, the browser recomputes the tab and `record_web_payment` reads the old share or finds none (`supabase/schema.sql:3789`–`:3796`). A guest who claims items and immediately pays with the payer's phone offline can see a valid tab and get a refusal. If the old ceiling is greater, an amount above the current tab can be stored. With a synthetic $10 claim and no materialized share, the local payment RPC returned `NOT_OWED` and a zero ceiling. P0 because the discrepancy can land on the payment ledger. Compute and validate the amount on the same authoritative revision as the claim. Regression case: a fully unclaimed itemized bill, the first web claim, and an immediate exact payment before any mobile pull.

### 5. The Kotlin allocator overflows before division

`mobile/core/Allocator.kt:19` multiplies the total by each weight in a signed `Long`; `web/src/lib/money/allocate.ts:24` uses `BigInt`. With 4,000,000,000 subunits and weights 4,000,000,000 and 2,000,000,000, the correct allocation is 2,666,666,667 and 1,333,333,333. TypeScript matches the exact rational result. Kotlin returned −407,790,677 and 1,333,333,334. This is reachable through large itemized proportional extras, where weights are item subtotals (`mobile/domain/expense/BillSplit.kt:274`). P0 for wrong money, with low frequency at these magnitudes. Use overflow-safe multiply/divide and preserve the existing fractional tie order. The audit vector pins the two outputs' expected agreement.

### 6. No app flow reaches identity offers

The branch schema and `supabase/rollouts/identity_offers_forward.sql:255`, `:324`, and `:402` expose card, accept and decline operations. The mobile source has no references to these RPCs or to `identity_offers`. There is no Room mirror, sync, sign-out wipe, offline decision queue, Groups home card, claim continuation, or linker-side disposition note. The initial group claim can trigger the server work, but a claimer has no route to act on it. P1 because cross-group claims are an in-progress feature. Wire fetching and durable decisions first, then the join → hydrate → merge → push continuation and the unlink outcome.

### 7. Schema bootstrap aborts on forward function references

`supabase/schema.sql:1293`–`:1295` on branch and `:1280`–`:1282` on main alter three functions before their first definitions. Running each source file with `psql -v ON_ERROR_STOP=1` in the isolated stack failed with `function public._clamp_client_ts(bigint) does not exist`. Both ran after moving those three statements to the end of temporary copies. P1 because a fresh environment or rebuild cannot load the canonical schema as written. Declare the search path on each definition and add a clean-load check.

### 8. Chunking filter IDs leaves results capped

`mobile/data/remote/supabase/SyncEngine.kt:328`–`:336` loads expenses, settlements and allocations by group. `selectIn` at `:846`–`:852` chunks filter values and issues one unpaged result per chunk. A local group with 1,001 synthetic expenses returned exactly 1,000 from one request, matching the configured cap (`supabase/config.toml:18`). The app can mark a partial pull hydrated and produce incomplete balances or apparent missing expenses after a fresh install. In production, the largest individual group in the tables checked had 21 expenses and 22 allocations, and the largest expense had 8 shares. This check does not bound the total for a chunk spanning several groups. P1 for silent divergence beyond a data boundary. Page on a stable unique ordering and complete each result before advancing hydration.

### 9. The scoped Person page picks a currency for the user

In a group scope, Pay and Record payment both call `firstOrNull()` for the selected direction, then pass that currency into the settle route (`mobile/ui/navigation/PeopleRoutes.kt:231`–`:244`). That route filters both sides to the passed currency (`mobile/ui/navigation/SettleRoutes.kt:73`–`:85`). A person who owes both EUR and USD sees both figures but has no way to pick the second currency through that group's Person flow. The across-groups sheet already has currency selection. P1 because the replacement group tab drops a supported settlement choice. Pass the selected currency from a currency-specific action or present the picker before navigation.

### 10. Main can record only part of one payment

Main `mobile/data/repository/PeopleRepositoryImpl.kt:148`–`:170` calls the settlement repository once per group. For a payment split across two groups, if the second group changed since the preview and rejects the allocation, the first transaction has already committed. The form reports one failed save although part of it is recorded. P1 because the payer may try again without knowing which part landed. Branch `PeopleRepositoryImpl.kt:175`–`:198` wraps all allocations in one local transaction and rolls back on error. A regression case should assert that neither group retains a settlement after a stale second allocation is refused.

### 11. The offer summary nets overpayments against separate debts

`identity_offer_cards` sums raw `_share_remaining` per currency in both directions (`supabase/rollouts/identity_offers_forward.sql:282`–`:294`). `_share_remaining` subtracts all live allocations and can be negative (`supabase/schema.sql:3748`–`:3759`). The local RPC returned 400 USD subunits for one share overpaid by $6 and a separate share owing $10. People shows $10 outstanding for the same remaining amounts and handles the credit separately (`mobile/data/repository/PeopleRepositoryImpl.kt:214`–`:215`). P1 because the server result is incorrect and the card is not wired to the mobile client yet. Clamp each share for outstanding balances before summing and keep credits separate.

### 12. A settled losing offer returns a generic result

`identity_offers_on_claim` changes the losing target's pending offer to `VOID` at `supabase/rollouts/identity_offers_forward.sql:204`–`:207`. For a client holding that older card, `accept_identity_offer` returns `void` at `:346`–`:348` before consulting the winner at `:349`–`:356`. A local first-claim test returned `void` without a name to the target holding the old card. The specified outcome tells the user who got the name and clears the row. P1 for a required race-state outcome that is currently unavailable. Persist the reason and winner for voided offers or check the claim before the generic exit.

### 13. Expired groups are not purged from production

`mobile/ui/screen/settings/GroupSettingsScreen.kt:480` promises server deletion when the recovery window expires. `purge_deleted_groups` exists, but the active hosted `cron.job` count for it was zero. `supabase/schema.sql:3629` documents the disabled schedule and `supabase/AGENTS.md` records why it was withdrawn. P1 for the mismatch between promised and actual retention. Keep the copy aligned with retention while establishing and rehearsing the restore path required before scheduling.

### 14. Empty scopes hide the Payments destination

`mobile/ui/screen/people/PeopleListScreen.kt:146`–`:158` exits on the empty balance state. It only appends Payments at `:197`–`:199` when the count is positive. The brief requires an entry on every filter, including empty cases. P2 because existing views with activity can open it. Render the entry in both empty and populated states and let the destination own its empty state.

### 15. A valid fixed group scope can have a blank Payments label

`PaymentsRoute` keeps its initial group ID at `mobile/ui/navigation/PeopleRoutes.kt:374`–`:381` but supplies only qualifying filter options at `:397`–`:401`. `PeopleScopeBar.kt:74` constructs an option with no name when that group is absent, and `:53` renders the empty name. A group with only older settled activity can still open Payments from Group Balances. The list stays scoped, but the bar does not say which group. P2 for an ambiguous scope. Supply the active group label even when it does not qualify as a general filter option.

## Unified balances status

### Slices from §7

| Slice | Status | Evidence |
|---|---|---|
| 0. Reconcile checkout | Done | Local main is the requested baseline. Main already has W1, the claimed-name alias, and bidirectional People domain. The remote contains the later overnight work. |
| 1. Alias claimed placeholders | Done | Commit `2c62e54` on main. `People.kt:207` resolves old placeholder IDs before grouping. |
| 2. Directional scoped domain | Done | Commit `c1c8ad35` on main. `People.kt:260`–`:282` aggregates by direction, group, and currency. `PeopleDirectionsTest.kt` covers no-netting and scope. |
| 3. Mockup | Done | The owner’s sign-off is recorded in the brief, with the dropdown in `design/brainstorm/unified-balances.html`. |
| 4. People UI | Partial | `44f62fa4` adds the filter, both directions, and payment wiring. Scoped currency choice and empty Payments entry are incomplete. |
| 5. Group Balances uses People | Partial | `560b42db`; `GroupTabRoutes.kt:456` and `PeopleRoutes.kt:346` use the scoped list and carry the double-payment alert. Findings 9, 14 and 15 affect the replacement. |
| 6. Server offers | Partial | `16d5fbd5`; the hosted table, card RPC, decision RPCs and triggers match the branch. The implemented read RPC is `identity_offer_cards()`; the brief calls it `identity_offer_summaries()`. Findings 11 and 12 affect the contract. |
| 7. Client data | Missing | No entity, DAO, poll, sign-out integration or linker-side disposition bridge. |
| 8. Offer UI and accept flow | Missing | No Groups home card, Yes/Later/Not me actions, offer continuation, or linker outcome row. |
| 9. Documentation follow-through | Partial | The brief checks off 0–6. The feature index still says “not started” and `people-tab.md` still lists “Who you owe” as out of v1 and links as private in effect. |

### Acceptance criteria from §3

| Criterion | Status in branch | Evidence |
|---|---|---|
| All groups shows both directions across groups and one-time splits | Done | `PeopleScope.All` and `People.kt:260`–`:282` feed both sections at `PeopleListScreen.kt:177`–`:187`. |
| Opposite directions stay separate ($100 owed, $30 you owe) | Done | Separate accumulator maps and `PeopleDirectionsTest.kt`. |
| Group filter agrees with that group's pairwise remaining | Done | `PeopleScope.kt:19`–`:23`, `PeopleDao.kt:30`–`:40`; payment adjustments are applied to the same share balances. |
| Group Balances fixes scope and See all groups opens People | Done | `GroupPeopleRoute` fixes the scope and `EvenlyNavHost.kt:203` requests the People tab. The root People route defaults to All. |
| A person opened from a filter keeps that scope | Partial | `PeopleRoutes.kt:201`–`:214` preserves the key, and `PersonScreen.kt:100`–`:105` uses scoped items. The label relies on the option remaining eligible. |
| Totals display by currency with the scope named | Done | `PeopleListScreen.kt:135`–`:166` derives the scope label for the cards. |
| Payments entry on every filter, view only my payments, newest by month, Change | Partial | Viewer-only sorting and edit actions are wired in `ViewerPayments.kt:72`–`:104` and `PaymentsScreen.kt`. Findings 14 and 15 affect entry and labelling. |
| Both payment directions, oldest-first editable allocation and validation | Partial | Direction-aware local transaction and the across-groups split sheet are present. The fixed-group flow skips currency selection. |
| Only outstanding or recently settled groups in the filter | Done in source | `PeopleScope.kt:54`–`:86` uses positive balance or a viewer payment dated within 30 days. |
| First group claim creates offers for linked DC and NJ names | Partial | The server claim trigger refreshes linked clusters. No home card receives them. |
| Later link creates the Lisbon offer | Partial | The link trigger refreshes offers. No client consumption. |
| Only active members can produce an offer | Done in server source | `_identity_link_holds` checks an ACTIVE membership before cluster resolution. |
| Offer row shows group, name, linker, expense count, amounts by currency | Partial | The RPC returns these fields. The arithmetic issue in finding 11 and missing UI remain. |
| Yes joins, merges history, and opens a populated group | Partial | The RPC joins and stamps a claim. The app never performs the hydration and history merge. |
| Yes reports the first claimant if another account won | Wrong | Finding 12. |
| Later dismisses for this session and reappears on next open | Missing | No offer UI or session-local dismissal. |
| Not me is permanent and splits the linker's People row with a note | Partial | The RPC persists `NOT_ME`. The app has no Undo, split, or outcome note. |
| Already-confirmed same-group name stays quiet | Done in server source | `_identity_offerable_group` excludes claimed names. |
| A different same-group name prompts and merges onto the existing member | Partial | The server allows the different unclaimed name and reuses active membership. The prompt and client merge are missing. |
| Left linker falls back to an eligible linker or shows the void message | Partial | `_identity_offer_voucher` finds another linker and the RPC can void. The app has no action or message. |
| Nobody owes anyone shows an empty state without totals | Partial | An empty list has the expected empty state. When settled history remains, inspect the settled section alongside the scope's Payments reachability. |
| Initial hydration does not falsely show empty balances | Done in source | `PeopleRoutes.kt:65`–`:69` checks readiness before treating an empty Room result as final. |
| Two currencies each display separately and payment asks which | Partial | People totals and rows separate currencies. Fixed-group payment and the offer UI are incomplete. |
| Offline shows cached balances and offers and queues decisions | Partial | Balance reads are Room-backed. No offer cache or queue. |
| Yes losing the race clears the row and names the winner | Wrong | Finding 12, plus the missing UI. |
| Deleted target group's offer disappears | Partial | The summary RPC excludes deleted groups via `_identity_offerable_group`. There is no UI. |
| Successful accept followed by failed pull shows pending and retry | Missing | No client accept or hydration continuation. |

## Verification and production signals

| Check | Result |
|---|---|
| Android and iOS on both baselines | JDK 17. Both completed shared Android and iOS simulator compilation, the iOS arm64 release framework link, Android debug APK assembly, Android host tests, and iOS simulator tests. Some tasks used a matching cached result. The release framework link does not exercise Xcode signing or App Store packaging. |
| Web and admin on both baselines | Web install, tests, typecheck and build passed. After building, all 64 original main tests and all 66 branch tests including the new vector passed. Admin typecheck and build passed with the same local build configuration. |
| Independent money checks | Both engines agreed with rational-arithmetic expectations for 400 seeded randomized allocations and 250 seeded randomized fully assigned itemized bills, with odd subunits, up to 120 allocation participants, varied extras and comped lines. The new large-product vector then failed in Kotlin on each revision and passed in TypeScript. Existing tests also cover directed debt and per-currency separation. |
| Local database | Unmodified schema load failed on both baselines. Temporary reordered schema files loaded. Main's four checked-in fixture suites passed. The three forward rollouts, branch fixture suites, and all five race checks passed locally. The welcome-email suite uses its documented auth, vault, and network stubs. The overnight rollback loaded inside a transaction that rolled back. Table API grants in the isolated stack were seeded from hosted metadata because its default exposure differs. |
| Role boundaries | Local fixtures exercised member, unrelated authenticated caller, and service paths. The offer-specific test found that the linker sees the row, the unrelated account sees zero rows, the target can read the card, and anon lacks execute on the cards RPC. The hosted catalog audit enumerated 68 public definer functions, with execute available to anon for 4 and authenticated for 23. The callable count includes intended signed-in or pre-auth entry points. |
| Hosted schema | Compared normalized function bodies and metadata, tables and column definitions, policies, triggers, indexes, constraints and views against the branch schema with the rollouts in the local stack. Matched 82 functions, 45 tables, 36 policies, 70 triggers, 124 indexes, 75 constraints and 1 view in those catalog queries. The hosted project includes the branch's rollouts. Synced Room columns were checked against the hosted column catalog. `public.group_activity` was the sole Realtime publication member. |
| GitHub | PR #14 and PR #16 match the requested baseline and intervening fixes. Their discussion timelines were available. No matching workflow runs were returned by the commit-filtered connector for the queried SHAs. [PR #14](https://github.com/Octagon-Technologies/Evenly/pull/14) · [PR #16](https://github.com/Octagon-Technologies/Evenly/pull/16) |
| Supabase production logs | Read-only 14-day query ending November 30 at 7:25 p.m. ET. Observed 9,833 Postgres error events, of which 9,790 matched row-level security denials. Sampled historical denial bursts include `groups`, `members`, and `users`, all tables in the mobile upsert path. The aggregate data does not identify which caller action generated them. No missing-column or deadlock events matched the searches. The returned function sources had 650 invocation records and 594 function log entries, with zero errors in the queried severity and status fields. [Supabase log field reference](https://supabase.com/docs/guides/observability/log-field-reference) |
| Supabase advisors | Security advisories included 3 mutable function search paths, callable definer functions, and leaked password protection disabled. Performance advisories included 4 auth init-plan warnings, 3 unindexed foreign keys and 10 unused-index notices. These checks surface review candidates. Existing service-only tables intentionally have RLS enabled with no client policy. [Supabase database advisors](https://supabase.com/docs/guides/database/database-linter) |
| Vercel | Read-only deployment and runtime-error checks for `evenly` and `evenly-admin`. Both had READY production deployments. The queried runtime-error windows returned no clusters. The connector's empty result does not establish full-window retention, and the frontends can have browser failures absent from server logs. [Vercel runtime logs](https://vercel.com/docs/logs/runtime) |
| Release link configuration | `WebBillLink.kt:58` sets `USE_LOCAL_WEB_CLAIM_HOST` to false. The Android manifest and iOS URL schemes use `splitevenly`; iOS associates `split-evenly.app`. |

## Coverage limits

- The device release framework linked, but a signed App Store archive and a physical Android or iOS device were outside the verification.
- Existing SQL suites, a role check on the offer surface, and selected synthetic failure cases ran locally. A runtime role matrix for every public RPC, an exhaustive edge-function walk, and an independent hosted restore rehearsal remain unverified.
- Media access findings use hosted catalog and source evidence. No production receipt objects were retrieved. Protected-service access controls were reviewed from source and configuration.
- Apple sign-in and token revocation, remote push delivery, account deletion through its grace period, OCR against a live provider, and device handling of verified deep links were not exercised end to end. The app's only permitted simulator account was the existing debug account. Invitation and cross-group claim scenarios requiring another account were kept to SQL fixtures.
