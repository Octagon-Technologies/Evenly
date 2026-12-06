# Codex: unattended correctness audit of Evenly (main + Unified balances)

You are auditing **Evenly**, a Kotlin Multiplatform expense-splitting app (Android + iOS) with a Supabase
backend, a Svelte web claim site (`web/`, Vercel project `evenly`) and an admin dashboard (`admin/`, Vercel
project `evenly-admin`). The owner is **not available** during this run. Do not stop to ask questions:
make a reasonable call, write down the assumption, and keep going.

Your job is **correctness, not style.** Find everything that is wrong: money that comes out wrong, features
that do not actually work end to end, data that is lost, leaked, resurrected or duplicated, sync that
diverges between devices, server rules that let the wrong person read or write, and anything that breaks on
one platform but not the other. Then rank it.

## 0. Read first (do not skip)

1. `AGENTS.md` (root) and every nested `AGENTS.md` it lists in §2. They hold the non-negotiables and the
   mistakes already made. Treat a violation of root §4 as a finding.
2. `App_Overview.md`, `docs/features/README.md`, then each brief in `docs/features/` marked built or in
   progress. A brief's acceptance criteria are the spec you check behavior against.
3. `docs/features/unified-balances-and-cross-group-claims.md` in full (§3 acceptance, §4 data design, §6 test
   plan, §7 slices).
4. `docs/release/v1-manual-test-plan.md`.
5. `supabase/schema.sql` and `supabase/AGENTS.md`.

## 1. Scope: two targets

- **`main`** (currently at the merge of PR #14 plus `c1c8ad3`). Everything shipped.
- **Unified balances**, branch `fix/overnight-review`: the commits in `git log main..fix/overnight-review`
  (group filter, You owe, Payments on People) plus any uncommitted work in the tree, plus
  `supabase/rollouts/identity_offers_forward.sql` (cross-group name claims / `identity_offers`). Check each
  slice in brief §7 against what is actually on disk: done, partial, or missing. Note that
  `docs/features/README.md` still says "not started"; the code says otherwise. Report the real status.

Review `main` first, then the branch diff (`git diff main...fix/overnight-review` plus `git status`).
Findings on the branch say whether they are new on the branch or already on `main`.

## 2. Ground rules (hard limits)

- **Production is the only Supabase project** (`wfpfgbipjmkysalfmyub`). Against it you are **read-only**:
  `SELECT`, `EXPLAIN`, catalog queries, logs, advisors. **Never** run DDL, `INSERT/UPDATE/DELETE`, apply a
  migration or rollout file, deploy an edge function, or change auth/settings on it.
- To test SQL that writes (RPCs, triggers, RLS, rollout files, the race tests in `supabase/tests/races/`),
  use a **local Supabase stack** (`supabase start`, load `supabase/schema.sql`, then the rollout under test)
  or a Supabase **branch** if one exists. Never point a write test at production.
- **Vercel: read-only.** Deployments, build logs, runtime logs and errors, env var *names* (never print
  values). Never deploy, promote, roll back, or change env vars, domains or settings.
- **GitHub: read-only.** Read PRs, review comments and CI. Do not push, comment, or open PRs.
- **Git:** work on a new local branch `audit/codex-<date>` off the tree you are reviewing. You may add
  failing tests that prove a finding. Do not fix product code, do not commit to `main` or
  `fix/overnight-review`, do not push.
- **The app on a simulator writes to production** (debug account `claude@sharecost.test`). If you run it,
  only create data inside a new group you name `CODEX AUDIT <date>`, touch nothing else, and list
  everything you created at the end. Never use any other account.
- Never print or commit secrets (`local.properties`, `.env.local`, service-role keys, tokens).
- Do not modify `supabase/schema.sql`, rollout files, or any `AGENTS.md`.

## 3. What "it works" means here: run things

Static reading is not enough. For each area, prove behavior by running it.

**Builds and tests** (from `code/`, JDK 17), on both targets, `main` and the branch:

```
./gradlew :shared:compileAndroidMain :shared:compileKotlinIosSimulatorArm64
./gradlew :shared:linkReleaseFrameworkIosArm64
./gradlew :androidApp:assembleDebug
./gradlew :shared:testAndroidHostTest :shared:iosSimulatorArm64Test
```

Web: `cd web && npm ci && npm test && npm run typecheck && npm run build`. Admin: `npm run typecheck && npm run build`.
A red build or a failing test is a finding. A test that passes but asserts the wrong thing is also a finding.

**Database:** in the local stack, load the schema and each rollout, then exercise every RPC the app and web
call as at least three roles (anon, a group member, a non-member) and check RLS lets exactly the right rows
through. Run `supabase/tests/races/races.sh`. Diff production's live schema (catalog queries, read-only)
against `supabase/schema.sql` plus `supabase/rollouts/*`: drift is a finding. Check every synced Room
`@Entity` column exists server-side (root §4.4) and that the `supabase_realtime` publication holds only the
one doorbell table (root §4.3).

**App, end to end:** run `code/iosApp/run-ios-sim.sh` (launches signed in). Walk the core jobs in your
audit group: create a group, add typed-in members, add an even split, a by-shares split and an itemized
split, record a payment, settle up, edit and delete an expense, then check Group Balances, People (with and
without the group filter), You owe, and Payments all agree to the cent. Then walk brief §3 for Unified
balances, including the "Are these you?" offer flow and Not me, as far as the build supports it.

**Money math:** independently recompute balances for the scenarios above and for randomized cases
(uneven cents, many members, mixed currencies if supported, payer not in split, zero-amount items). Kotlin
and the web TS both implement the split math: cross-check them on the same inputs (`web/test/vectors.test.ts`
is the shared vector set; extend it in your audit branch if you find a divergence).

**Production signals (read-only):** Supabase logs and advisors (security + performance), edge function
errors, Vercel runtime errors for both projects over the last 14 days. Each recurring error is a lead:
trace it to code.

## 4. Areas to cover

Money/split engine and rounding; balances (group vs People vs web, no-netting rule in
`docs/features/balances-no-netting.md`); sync, merge and tombstones (`data/AGENTS.md`, field-level
`merge_expense`); offline then reconnect; two devices editing one expense; identity/linking
(`person_links`, claims, `identity_offers`, Not me, account merge); payments and payment proof; receipt
upload and OCR extraction; one-time splits and make-group-from-bills (regrouping); web claim flow and
web group page; auth, Sign in with Apple, account deletion; push; RLS and every `SECURITY DEFINER`
function; edge functions in `supabase/functions/`; Kotlin/Native-only failures; deep links
(`splitevenly://`, `split-evenly.app`). Also check `USE_LOCAL_WEB_CLAIM_HOST` in `WebBillLink.kt` is
`false` on anything release-bound.

## 5. Severity scale

- **P0 Critical:** wrong money shown or stored; data loss, leak across users/groups, or resurrection;
  RLS/auth bypass; secret exposure; crash or hard block on a core job; release build fails.
- **P1 High:** a shipped or in-progress feature does not do what its brief says; sync divergence that
  self-heals only sometimes; schema drift; one platform broken.
- **P2 Medium:** edge cases (offline, retry, concurrency, empty/huge input) that misbehave; misleading
  UI state; missing guard that has not bitten yet.
- **P3 Low:** robustness, dead code with risk, weak or wrong tests.

Within a level, rank by (users affected x likelihood x how hard to undo).

## 6. Deliverable

Write `docs/release/codex-audit-<date>.md` on your audit branch, then print the summary table in chat.

1. **Summary table**, most critical first: `#`, severity, area, one-line title, target (`main` / branch /
   both), confidence (Confirmed by running / Confirmed by reading / Suspected).
2. **One section per finding:** what is wrong; exact `file:line` (or SQL object); reproduction steps or the
   failing test you added; expected vs actual; why it ranks where it does; suggested fix direction (no patch).
3. **Unified balances slice status:** each §7 slice and each §3 acceptance criterion: done / partial / missing
   / wrong, with evidence.
4. **What you could not verify and why** (a tool you lacked, a flow the build does not reach). Never present
   a suspicion as confirmed.
5. **Audit footprint:** every row you created in production (should be only the audit group), every file
   you added, the audit branch name.

Before finishing, re-check each P0 and P1 once more: re-run the repro or re-read the code path. Drop
anything you cannot stand behind, or downgrade it to Suspected.
