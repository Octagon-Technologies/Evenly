# Membership, payment-handle and receipt-storage hardening

**Status:** slices 0–3 committed on `fix/membership-storage-guard`; production phases 1–3 applied 2026-12-01; join grants enforced (§9, §11). The server SQL in §4.2 was prototyped on a throwaway local stack on
2026-12-01 and every scenario in §6.2 passed there. Nothing from the prototype is in the repo.
**Owner agent/session:** the implementing session (written for Opus 5.5 at medium effort).
**Source:** `docs/release/claude-audit-2026-12-01.md`, findings 1, 2 and 3 (plus 22, one line).
**Mockup:** none needed. The only UI change is one inline error line on the existing join screen (§4.3).

---

## 0. Read this first (implementing agent)

1. Read root `AGENTS.md`, `supabase/AGENTS.md`, `code/shared/src/commonMain/kotlin/app/splitevenly/data/AGENTS.md`
   and `.../ui/AGENTS.md`. They hold the non-negotiables this brief assumes.
2. **Never write to production.** Production is the only Supabase project (`wfpfgbipjmkysalfmyub`). All SQL in
   this brief is tested on a local stack (§6.1). Applying it to production is §9 and needs the owner's explicit
   "go" for each phase. Read-only catalog queries against production are fine.
3. Work in a git worktree on a new branch `fix/membership-storage-guard` cut from **`origin/main`** (not from
   `fix/overnight-review`). The owner runs parallel sessions in the main checkout. This brief,
   `docs/release/claude-audit-2026-12-01.md` and `supabase/tests/audit_rls_holes.sql` are **untracked** files in
   the main checkout (`~/Documents/TechWork/ShareCost`), so a new worktree will not have them: copy all three
   into the worktree at the same paths before starting slice 0.
4. Line numbers below are for `origin/main` at `d316c88` and were checked. Still locate edits by the quoted
   anchor text, not by number.
5. Do the slices in §8 in order. Each slice is one commit, green on both platforms (root `AGENTS.md` §5–§6).

---

## 1. Behavior brief

**Problem.**
1. Any signed-in account (anonymous sign-in is on) can make itself an `ACTIVE` admin of any group whose id it
   knows, by writing its own `members` row. A member someone removed can flip their own row back to `ACTIVE`.
   A user can also move their own membership row into another group by changing `group_id`.
2. Any member can overwrite a real co-member's payment handles by marking that row a placeholder in the same
   write, which gets past the `users` policy's `with check`.
3. Every signed-in account can list the `receipts` bucket (whose top-level folders are group ids), overwrite any
   receipt or payment screenshot, and delete any of them.

**User outcome.** You can only get into a group through its invite link (or a one-time bill link). Removing
someone keeps them out. Nobody can change your payment handles. Only your group can touch your receipts.

**Non-goals.**
- Public **reads** of receipt images (Codex audit #1: private bucket + signed URLs). That is a client and web
  change of its own.
- Turning off anonymous sign-in. That is the owner's call and is not needed for this fix.
- Who may edit a *placeholder's* payment handle (any member, unchanged).
- Re-activating a claimed placeholder, `placeholder_claimed_by` stamping, `is_admin` on rows other than your
  own (the leave-handoff path writes those).
- One-time-split bill links still let anyone holding the link join that split, by design
  (`docs/features/one-time-splits.md`).

**Platforms and systems affected.** `supabase/` (schema, RLS, storage policies, one RPC body, new `private`
schema), Android and iOS shared code (`data/remote/supabase/RemoteGroupGateway.kt`,
`data/repository/GroupRepositoryImpl.kt`, `ui/navigation/JoinRoute.kt`, `ui/screen/home/JoinGroupSheet.kt`).
No Room entity changes. No `web/` or `admin/` changes. No edge-function changes.

---

## 2. Decisions (defaults; the owner may override before slice 1)

| # | Decision | Default |
|---|---|---|
| D1 | **Reversed 2026-12-18 (owner): removal no longer rotates the link**, so links stay valid as long as possible and the web opens a returning guest in one call; a removed real account can rejoin through its copy (`rollouts/20261218_keep_invite_on_removal.sql`). Originally: when a member removes a **real account** (not a typed-in name), the group's invite link rotates server-side, so the removed person's copy stops working. Others re-share the new link from Group settings. | **Yes.** Without it, "remove" never sticks, because the app has no way to reset a link (`invite_token_rotated_at` exists but nothing writes it). |
| D2 | Joining is authorised by a **join grant**, recorded server-side when the joiner's device resolves the invite token (`resolve_group_by_invite_token`). The grant is single-use and lasts 7 days. | Yes, 7 days. |
| D3 | A self-join with no grant is stored as `LEFT`, not rejected with an error. A rejected row would sit in the device's push batch and block that user's other membership changes forever. | Yes. |
| D4 | Phased rollout. Phase 1 ships every server change with grant enforcement **off**, so a self-join without a grant still works as it does today and no installed build breaks. Phase 2 is the client build. Phase 3 turns enforcement on once every tester has the phase 2 build. | Yes. |
| D5 | Revoke `DELETE` on `members`, `users`, `groups` from `anon` and `authenticated`. No client or edge function deletes these rows; soft delete is the rule (root `AGENTS.md` §4.5). | Yes. |
| D6 | The doorbell (`group_activity`) read policy requires an `ACTIVE` membership (audit finding 22). D3 can now create `LEFT` rows for outsiders, so this keeps them from getting pings. | Yes. |

---

## 3. Acceptance criteria

Each line is proven by the named case in §6.2 (SQL suite) or §6.3 (Kotlin).

**Membership (finding 1)**
- Given a signed-in account that is not in group G and holds no grant, when it upserts its own `members` row for
  G with `status = ACTIVE`, then the stored row is `LEFT`, `is_admin = false`, and `updated_at` is one more
  than sent. *(enforcement on)* — `M2`
- Given that account first calls `resolve_group_by_invite_token(<G's token>)`, when it upserts its own row, then
  the row is `ACTIVE` with `is_admin = false`, and the grant is marked used. — `M3`
- Given a creator pushing in `SyncEngine` order (own row, placeholder rows, `users`, then `groups`) for a group
  id that does not exist yet, then all four writes succeed and the creator is `ACTIVE` admin. — `M1`
- Given a member's own `ACTIVE` row, when they upsert it with `is_admin = true`, then it stays `false`. — `M4`
- Given any own row, when it is upserted with a different `group_id`, `user_id` or `id`, then the stored values
  do not change. — `M5`
- Given member A removes real account B (`ACTIVE` → `LEFT`), then G's `invite_token` changes,
  `invite_token_rotated_at` is set, and B's old token resolves to nothing. — `M6`, `M8`
- Given removed B upserts their own row back to `ACTIVE` with no grant, then it stays `LEFT`. — `M7`
- Given someone who left voluntarily resolves the **current** token, then their own `LEFT → ACTIVE` upsert
  succeeds, once. — `M9`
- Given a member removes a placeholder, or leaves themselves, or `claim_placeholder` retires a placeholder,
  then the invite token does not change. — `M10`, `M11`, `M12`
- Given a member inserts a membership for an existing **real** account, then it is refused
  (`MEMBERSHIP_ONLY_PLACEHOLDERS`). A placeholder, including one whose `users` row is not pushed yet, is
  accepted. — `M13`, `M1`
- Given a write made inside a `security definer` RPC (for example `make_group_from_quick_splits`,
  `accept_identity_offer`), then the guard does not interfere. — `M14`, plus the existing suites
- Given any signed-in caller, then `DELETE` on `members`, `users` or `groups` is denied. — `M15`

**Payment handles (finding 2)**
- Given member C, when C updates real member A's `users` row with `is_placeholder = true,
  placeholder_group_id = G, venmo_handle = …`, then the request fails RLS and A's row is unchanged. — `U1`
- Given A updates their own handle, or a member updates a placeholder's handle, then it succeeds. — `U2`
- Given a member updates `groups.invite_token`, `invite_token_rotated_at` or `created_by`, then those keep
  their stored values (other columns still update). — `G1`

**Storage (finding 3)**
- Given a signed-in account in no group, when it lists the `receipts` root, then it gets `[]`. — `S1`
- Given a non-member, when it uploads, overwrites or deletes under `<G>/…`, then it is refused. — `S2`
- Given member A uploaded `<G>/e/r.jpg`, then A can re-upload the same key (`x-upsert`, which the iOS
  background session retries rely on). Member E cannot overwrite it, but can delete it (the app deletes the
  object when any member removes a receipt). — `S3`, `S4`, `S5`
- Given a bill that moved from one-time split Q into group G, then G's members can still read and delete objects
  under `<Q>/…`. — `S6`

**Client**
- Given a device that has group G cached but is not an `ACTIVE` member, when the user taps Join, then the app
  asks the server (`resolve_group_by_invite_token`) before writing the membership. — `K1`, `K5`
- Given the server says the link is unknown (rotated or deleted), then no membership is written and the join
  screen shows "This invite link no longer works. Ask someone in the group for the current link." — `K3`
- Given the device is offline, then no membership is written and the join screen shows "You're offline.
  Connect to the internet, then tap Join again." — `K4`
- Given the user is already an `ACTIVE` member, then no server call is made. — `K2`

**States that are not the happy path**

| State | Expected behavior |
| --- | --- |
| Offline at Join | Error line on the join screen, Join stays tappable, nothing written (`K4`). |
| Link rotated after a removal | Server finds nothing, so the join screen shows the "no longer works" line (`K3`). |
| Old app build, cached group, phase 3 | Membership lands as `LEFT`; that push does not fail. On the next pull the group drops off that device. Testers must update before phase 3 (§5). |
| Stale device re-pushes an old invite token | Server keeps the rotated token and bumps `updated_at`, so the device picks up the new link on its next pull (`G1`). |
| Permission denied (real account inserted by a member) | Request refused. No app path does this (verified: "People you know → Add" creates a placeholder). |

---

## 4. Design

### 4.1 Who may write a `members` row (direct client writes only)

The guard runs only when `current_user = 'authenticated'`, which is true for a PostgREST table write.
Statements inside a `security definer` function run as the function's owner. Edge functions run as
`service_role`, and cron runs as `postgres`. So every existing RPC, edge function and job keeps working
without edits (prototype case `M14` proved this). It deliberately differs from `regroup_guard`, which is
`security definer` and trusts a transaction flag (`evenly.regroup`) that its two RPCs set. A flag here would
need an edit in every RPC that writes `members` (`claim_placeholder`, `make_group_from_quick_splits`,
`split_group_back`, `accept_identity_offer`, …), and missing one would silently break that RPC. Leave
`regroup_guard` as it is.

| Write | Allowed when | Otherwise |
|---|---|---|
| Insert **own** row | group id is brand new (no `groups` row and no `members` rows), **or** you are `groups.created_by`, **or** you hold a live join grant | phase 1: allowed as today but `is_admin` forced false. Phase 3: stored as `LEFT`, `left_at = coalesce(left_at, updated_at)`, `updated_at + 1` (D3). |
| Insert **someone else's** row | target is not an existing real account (placeholders, including ones whose `users` row is not pushed yet, because `SyncEngine` pushes members before users) | raise `MEMBERSHIP_ONLY_PLACEHOLDERS` (`42501`) |
| Update own row `LEFT → ACTIVE` | you hold a live join grant (consumed) | phase 3: keep old `status` and `left_at`, `updated_at + 1` |
| Update own row `is_admin false → true` | never | keep `false`, `updated_at + 1` |
| Update `id`, `group_id` or `user_id` | never | keep old values, `updated_at + 1` |
| Update someone else's real-account row `ACTIVE → not ACTIVE` | allowed (policy already requires you to be an `ACTIVE` member) | side effect: rotate the group's invite token (D1) |

**Upsert gotcha (why `private.member_row_exists` exists).** `SyncEngine` writes with
`INSERT … ON CONFLICT DO UPDATE`. Postgres fires `BEFORE INSERT` on the proposed row even when the statement
resolves to an update. The insert branch therefore returns early when a row with that `id` already exists,
and the update branch makes the real decision.

**Push order (why "brand new group id" is allowed).** `SyncEngine.push` sends the actor's own member rows
first, then other members' rows, then `users`, then `groups` (`SyncEngine.kt:677`–`:691`, comment explains
the RLS reason). When a creator's own row arrives, the `groups` row does not exist yet. When a placeholder's
membership arrives, its `users` row does not exist yet either. The prototype failed both of these until the
rules above were adopted.

### 4.2 Server SQL

**Edits in place in `supabase/schema.sql`:**

1. **Fix the fresh-load failure (Codex #7, required for local testing).** Move the four lines starting
   `alter function public._clamp_client_ts(bigint)      set search_path = '';` (lines 1293–1296) so they sit
   immediately after the definition of the last of the four functions they name. Simplest: move them to just
   before the line `-- ── Web claim (WEB_CLAIM_SPEC.md) — §11 step 1: schema + RPCs`. Verify with step 3 of
   §6.1: the file must load with `ON_ERROR_STOP=1`.
2. **Create the `private` schema near the top.** Insert directly before
   `create table if not exists public.groups (` (line 38):
   ```sql
   -- Helpers and guards that must not be callable through the REST API (only `public` and `graphql_public`
   -- are exposed). `authenticated` needs USAGE because the guard triggers below run as the caller.
   create schema if not exists private;
   revoke all on schema private from public;
   grant usage on schema private to authenticated;
   ```
3. **Rewrite the `members_member_rw` comment** above `create policy members_member_rw` (lines 818–824).
   In its `insert` bullet, replace "Costs: anyone holding a group's id … That is the join mechanism." with:
   "The `members_guard` trigger narrows this: your own row turns ACTIVE only for a brand-new group, a group
   you created, or with a join grant from `resolve_group_by_invite_token` (hardening section at the end of
   this file)." The policy text itself stays.
4. **Doorbell policy (D6).** In `create policy group_activity_member_read` (line 962), add
   `and m.status = 'ACTIVE'` to the `exists` subquery.
5. **Storage block.** Replace the `do $$ … $$;` block that creates the four `receipts_obj_*` policies
   (lines 1100–1110) with a one-line comment: `-- receipts_obj_* policies: see the hardening section at the
   end of this file (they need group_merges, created later).` Keep the `insert into storage.buckets` statement
   and update the comment above it: writes are now membership-scoped, and public reads remain open (Codex #1).
6. **`resolve_group_by_invite_token`** (line 898): replace the whole `create or replace function` (keep the
   existing `revoke`/`grant` lines after it) with the body below. It is plpgsql, so it may reference
   `private.record_join_grant` before that function is created further down the file.
   ```sql
   -- Resolving a token is also what authorises joining: it records a single-use, 7-day join grant for the
   -- caller, which `members_guard` requires before the caller's own membership can turn ACTIVE.
   -- VOLATILE because it writes; the app calls it with POST (supabase-kt `rpc` default).
   create or replace function public.resolve_group_by_invite_token(p_token text)
   returns setof public.groups
   language plpgsql
   volatile
   security definer
   set search_path = public, pg_temp
   as $$
   declare v_group public.groups%rowtype;
   begin
     select g.* into v_group from public.groups g
      where g.invite_token = p_token and g.deleted_at is null
      limit 1;
     if not found then return; end if;
     perform private.record_join_grant(v_group.id);
     return next v_group;
   end $$;
   ```

**Append to the end of `supabase/schema.sql`** (after the last statement, which on `origin/main` is
`grant execute on function public.split_group_back(text, bigint) to authenticated;`). This is the prototype
that passed every scenario in §6.2, verbatim except for comments:

```sql
-- ── Membership, payment-handle and receipt-storage hardening ──────────────────────────────────────
-- docs/features/membership-and-storage-hardening.md. Guards run only for direct client writes
-- (current_user = 'authenticated'); definer RPCs run as their owner, edge functions as service_role.

create table if not exists private.member_join_grants (
  group_id text not null,
  user_id text not null,
  granted_at bigint not null,
  expires_at bigint not null,
  used_at bigint,
  primary key (group_id, user_id)
);
revoke all on private.member_join_grants from public, anon, authenticated;

-- Phase switch (D4). Phase 3 replaces the body with `select true`.
create or replace function private.join_grants_enforced() returns boolean
language sql stable set search_path = '' as $$ select false $$;

create or replace function private.record_join_grant(p_group_id text) returns void
language plpgsql security definer set search_path = '' as $$
declare
  v_uid text := (select auth.uid())::text;
  v_now bigint := (extract(epoch from now()) * 1000)::bigint;
begin
  if v_uid is null then return; end if;
  insert into private.member_join_grants (group_id, user_id, granted_at, expires_at, used_at)
  values (p_group_id, v_uid, v_now, v_now + 604800000::bigint, null)
  on conflict (group_id, user_id)
    do update set granted_at = excluded.granted_at, expires_at = excluded.expires_at, used_at = null;
end $$;

create or replace function private.take_join_grant(p_group_id text) returns boolean
language plpgsql security definer set search_path = '' as $$
declare
  v_uid text := (select auth.uid())::text;
  v_now bigint := (extract(epoch from now()) * 1000)::bigint;
  v_n int;
begin
  if v_uid is null then return false; end if;
  update private.member_join_grants set used_at = v_now
   where group_id = p_group_id and user_id = v_uid and used_at is null and expires_at > v_now;
  get diagnostics v_n = row_count;
  return v_n > 0;
end $$;

create or replace function private.is_fresh_group_id(p_group_id text) returns boolean
language sql stable security definer set search_path = '' as $$
  select not exists (select 1 from public.groups g where g.id = p_group_id)
     and not exists (select 1 from public.members m where m.group_id = p_group_id)
$$;

create or replace function private.created_group(p_group_id text) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (select 1 from public.groups g
                  where g.id = p_group_id and g.created_by = (select auth.uid())::text)
$$;

create or replace function private.member_row_exists(p_member_id text) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (select 1 from public.members m where m.id = p_member_id)
$$;

create or replace function private.is_real_account(p_user_id text) returns boolean
language sql stable security definer set search_path = '' as $$
  select exists (select 1 from public.users u where u.id = p_user_id and not u.is_placeholder)
$$;

-- D1: a removed real account's copy of the link stops working. Bumps updated_at so every device pulls it.
create or replace function private.rotate_invite_token(p_group_id text) returns void
language plpgsql security definer set search_path = '' as $$
declare v_now bigint := (extract(epoch from now()) * 1000)::bigint;
begin
  update public.groups
     set invite_token = gen_random_uuid()::text,
         invite_token_rotated_at = v_now,
         updated_at = greatest(updated_at + 1, v_now),
         row_version = row_version + 1
   where id = p_group_id;
  update private.member_join_grants set used_at = v_now where group_id = p_group_id and used_at is null;
end $$;

-- An object's first path segment is its group (ReceiptUploadManager: `<group>/<expense>/…`,
-- `<group>/payments/<chain>/…`). A one-time split's objects stay under the old group id after
-- make_group_from_quick_splits, so members of the group it merged into keep access.
create or replace function private.can_use_receipt_object(p_name text) returns boolean
language sql stable security definer set search_path = '' as $$
  select public.is_group_member(split_part(p_name, '/', 1))
      or exists (select 1 from public.group_merges gm
                  where gm.old_group_id = split_part(p_name, '/', 1)
                    and gm.undone_at is null
                    and public.is_group_member(gm.new_group_id))
$$;

-- Functions default to EXECUTE for PUBLIC. Lock all of them down, then open only what the
-- caller-run triggers and storage policies call. record_join_grant is only called by a definer RPC.
do $$ declare f text; begin
  foreach f in array array[
    'private.join_grants_enforced()', 'private.record_join_grant(text)', 'private.take_join_grant(text)',
    'private.is_fresh_group_id(text)', 'private.created_group(text)', 'private.member_row_exists(text)',
    'private.is_real_account(text)', 'private.rotate_invite_token(text)', 'private.can_use_receipt_object(text)']
  loop execute format('revoke all on function %s from public, anon, authenticated', f); end loop;
  foreach f in array array[
    'private.join_grants_enforced()', 'private.take_join_grant(text)', 'private.is_fresh_group_id(text)',
    'private.created_group(text)', 'private.member_row_exists(text)', 'private.is_real_account(text)',
    'private.rotate_invite_token(text)', 'private.can_use_receipt_object(text)']
  loop execute format('grant execute on function %s to authenticated', f); end loop;
end $$;

-- SECURITY INVOKER on purpose: current_user tells a direct client write ('authenticated') apart from a
-- write inside a definer RPC (the owner). Trigger functions need no EXECUTE grant to fire.
create or replace function private.members_guard() returns trigger
language plpgsql security invoker set search_path = '' as $$
declare v_uid text;
begin
  if current_user <> 'authenticated' then return new; end if;
  v_uid := (select auth.uid())::text;

  if tg_op = 'INSERT' then
    -- An upsert fires BEFORE INSERT even when it resolves to an update; the update branch decides.
    if private.member_row_exists(new.id) then return new; end if;
    if new.user_id = v_uid then
      -- SyncEngine pushes the creator's own row before the groups row exists.
      if private.is_fresh_group_id(new.group_id) or private.created_group(new.group_id) then return new; end if;
      new.is_admin := false;
      if private.take_join_grant(new.group_id) then
        new.status := 'ACTIVE'; new.left_at := null; return new;
      end if;
      if not private.join_grants_enforced() then return new; end if;
      -- Stored as LEFT rather than raised: a raise would fail the device's whole own-membership batch.
      new.status := 'LEFT';
      new.left_at := coalesce(new.left_at, new.updated_at);
      new.updated_at := new.updated_at + 1;
      return new;
    end if;
    -- Placeholders only; their users row may not be pushed yet (members go first).
    if private.is_real_account(new.user_id) then
      raise exception 'MEMBERSHIP_ONLY_PLACEHOLDERS' using errcode = '42501';
    end if;
    new.is_admin := false;
    return new;
  end if;

  if new.id is distinct from old.id or new.group_id is distinct from old.group_id
     or new.user_id is distinct from old.user_id then
    new.id := old.id; new.group_id := old.group_id; new.user_id := old.user_id;
    new.updated_at := greatest(new.updated_at, old.updated_at) + 1;
  end if;
  if old.user_id = v_uid then
    if old.status <> 'ACTIVE' and new.status = 'ACTIVE'
       and not private.take_join_grant(new.group_id) and private.join_grants_enforced() then
      new.status := old.status; new.left_at := old.left_at;
      new.updated_at := greatest(new.updated_at, old.updated_at) + 1;
    end if;
    if new.is_admin and not old.is_admin then
      new.is_admin := false;
      new.updated_at := greatest(new.updated_at, old.updated_at) + 1;
    end if;
  elsif old.status = 'ACTIVE' and new.status <> 'ACTIVE' and private.is_real_account(old.user_id) then
    perform private.rotate_invite_token(new.group_id);
  end if;
  return new;
end $$;
revoke all on function private.members_guard() from public, anon, authenticated;
create or replace trigger members_guard before insert or update on public.members
  for each row execute function private.members_guard();

-- Finding 2: no client may turn a real account into a placeholder or move a placeholder between groups.
-- With is_placeholder kept false, the users policy's with check refuses edits to a co-member's real row.
create or replace function private.users_guard() returns trigger
language plpgsql security invoker set search_path = '' as $$
begin
  if current_user <> 'authenticated' then return new; end if;
  new.is_placeholder := old.is_placeholder;
  new.placeholder_group_id := old.placeholder_group_id;
  return new;
end $$;
revoke all on function private.users_guard() from public, anon, authenticated;
create or replace trigger users_guard before update on public.users
  for each row execute function private.users_guard();

-- The invite token is server-owned now (rotated on removal); created_by vouches for the creator bootstrap.
-- A stale full-row push keeps the server's values and gets a newer updated_at so it re-pulls them.
create or replace function private.groups_guard() returns trigger
language plpgsql security invoker set search_path = '' as $$
begin
  if current_user <> 'authenticated' then return new; end if;
  if new.invite_token is distinct from old.invite_token
     or new.invite_token_rotated_at is distinct from old.invite_token_rotated_at
     or new.created_by is distinct from old.created_by then
    new.invite_token := old.invite_token;
    new.invite_token_rotated_at := old.invite_token_rotated_at;
    new.created_by := old.created_by;
    new.updated_at := greatest(new.updated_at, old.updated_at) + 1;
  end if;
  return new;
end $$;
revoke all on function private.groups_guard() from public, anon, authenticated;
create or replace trigger groups_guard before update on public.groups
  for each row execute function private.groups_guard();

-- D5: soft delete only. No client or edge function deletes these rows.
revoke delete on public.members, public.users, public.groups from anon, authenticated;

-- Finding 3: membership-scoped writes and listing; only the uploader may overwrite (retries use x-upsert).
do $$ begin
  drop policy if exists receipts_obj_select on storage.objects;
  create policy receipts_obj_select on storage.objects for select to authenticated
    using (bucket_id = 'receipts' and private.can_use_receipt_object(name));
  drop policy if exists receipts_obj_insert on storage.objects;
  create policy receipts_obj_insert on storage.objects for insert to authenticated
    with check (bucket_id = 'receipts' and private.can_use_receipt_object(name));
  drop policy if exists receipts_obj_update on storage.objects;
  create policy receipts_obj_update on storage.objects for update to authenticated
    using (bucket_id = 'receipts' and owner_id = (select auth.uid())::text and private.can_use_receipt_object(name))
    with check (bucket_id = 'receipts' and owner_id = (select auth.uid())::text and private.can_use_receipt_object(name));
  drop policy if exists receipts_obj_delete on storage.objects;
  create policy receipts_obj_delete on storage.objects for delete to authenticated
    using (bucket_id = 'receipts' and private.can_use_receipt_object(name));
end $$;
```

**Rollout files.** `supabase/rollouts/` holds forward and rollback SQL for multi-function changes
(`supabase/AGENTS.md`, "Applying changes"). Create:
- `supabase/rollouts/20261202_membership_storage_guard.sql`: the `private` schema statements from edit 2, the
  doorbell policy from edit 4 (as a `drop policy if exists` + `create policy`), the new
  `resolve_group_by_invite_token` from edit 6, and the whole appended section. Same text as `schema.sql`,
  byte for byte, so hosted bodies stay equal to the canonical file.
- `supabase/rollouts/20261202_membership_storage_guard_rollback.sql`:
  `drop trigger if exists members_guard on public.members;`, the same for `users_guard` and `groups_guard`;
  the old `resolve_group_by_invite_token` (copy it from `git show origin/main:supabase/schema.sql`, lines
  898–910); the old four storage policies (lines 1100–1110 of the same file); the old doorbell policy;
  `grant delete on public.members, public.users, public.groups to authenticated, anon;` (restores today's
  grants). Leave the `private` schema, its table and functions in place: they are additive and hold grant
  rows. `supabase/AGENTS.md` allows `drop trigger` and `drop policy` on superseded objects.
- `supabase/rollouts/20261202_enforce_join_grants.sql` (phase 3): one statement, the `join_grants_enforced`
  function with body `select true`. Its rollback is the same statement with `select false`; put it in a
  trailing comment rather than a separate file.

### 4.3 Client changes

**`RemoteGroupGateway` (`data/remote/supabase/RemoteGroupGateway.kt`).** Add a resolver that reports
failures instead of turning them into "not found". Keep `resolveByToken` as it is, because other callers rely
on it.

```kotlin
interface RemoteGroupGateway {
    // …existing…
    /**
     * [resolveByToken] for the join path. A failed call is an error rather than "not found", because the
     * server records this account's join grant on the same call, so a join must never proceed without it.
     */
    suspend fun resolveForJoin(token: String): AppResult<GroupEntity?> = AppResult.Ok(resolveByToken(token))
}
```
In `SupabaseRemoteGroupGateway`, override it with the same RPC call and caching as `resolveByToken`, but
`catch (e: Exception) { AppResult.Err(SyncEngine.classifySyncError(e)) }` (rethrow
`CancellationException` first, as the file already does). `classifySyncError` is `internal` in
`SyncEngine`'s companion (`SyncEngine.kt:901`) and maps timeouts and IO to `AppError.Network`.

**`GroupRepositoryImpl.joinByToken` (`data/repository/GroupRepositoryImpl.kt:204`).** Today it resolves from
the local Room cache first and only asks the server when the group is not cached. After the change:

1. `val cached = groupDao.findByInviteToken(trimmed)`.
2. If `cached != null` and `memberDao.getMember(cached.id, userId.value)?.status == ACTIVE`, use `cached`
   with no server call (unchanged behaviour for "already in the group").
3. Else if `remoteGroups == null` (offline-only build with `StubAuthSession`), keep today's behaviour: use
   `cached`, or return `GROUP_NOT_FOUND`.
4. Else call `remoteGroups.resolveForJoin(trimmed)`. On `Err`, return it and write nothing. On `Ok(null)`,
   return the existing `GROUP_NOT_FOUND` `AppError.Backend`. On `Ok(group)`, continue with **that** group.
5. Everything after (membership upsert, placeholder claim, analytics, hydration) is unchanged, but must use
   the resolved group's id. Re-read `existing` with that id.

Update the comment at the top of the function. Joining now always reaches the server unless you are already
a member, and the reason is the join grant.

**Join screen error (`ui/navigation/JoinRoute.kt:95`–`:109`, `ui/screen/home/JoinGroupSheet.kt`).** Today
`is AppResult.Err -> Unit` is a silent dead end, which root `AGENTS.md` §7 forbids.
- `JoinRoute`: add `var joinError by remember(token) { mutableStateOf<String?>(null) }`. Clear it at the
  start of `join(...)`. On `Err`, set it:
  - `AppError.Network` → `You're offline. Connect to the internet, then tap Join again.`
  - `AppError.Backend` with `code == "GROUP_NOT_FOUND"` → `This invite link no longer works. Ask someone in the group for the current link.`
  - anything else → `Couldn't join right now. Try again in a moment.`
- `JoinGroupSheet`: add `errorText: String? = null`. When non-null, render it under the subtitle, centered, 13.sp,
  colour `c.danger` (`ui/theme/ExtendedColors.kt:50`). Keep Join tappable.
- No em dashes in these strings (the `em-dash-guard` hook enforces it). Run the `ux-firsttimer` skill on the
  join screen before calling the slice done (root `AGENTS.md` §7).

Nothing else on the client changes. Uploads (`PUT` with `x-upsert`, user token) and deletes
(`client.storage.from("receipts").delete`) already match the new storage policies. A failed upload by a
removed member already surfaces as an upload failure.

---

## 5. Constraints

- **Compatibility with builds already on testers' phones.**
  - Phase 1 (enforcement off): no visible change. The two coerced cases (self-promotion, `group_id` moves)
    are never written by the app. Group creation and placeholder adds were replayed in the exact push order
    and pass.
  - Phase 3 (enforcement on): an old build that joins a group it already has cached never calls the server,
    so it has no grant and its membership lands as `LEFT`. That covers one-time-split links:
    `resolveQuickSplitByBillToken` caches the group, then `JoinRoute` finds it locally. Ship phase 2 to every
    tester first. The owner decides when (§9).
- **Data model.** No Room entity or column changes, so the `schema-before-entity` hook does not apply. The
  new table lives in `private`, is not synced, and is not in `SyncEngine.SYNCED_TABLES`.
- **Realtime.** No publication change (root `AGENTS.md` §4.3).
- **Soft delete.** `rotate_invite_token` and the grant table use `update`, never `delete`.
- **Privacy / auth.** `private` must stay out of the API's exposed schemas. The hosted default is `public` and
  `graphql_public`, and `supabase/config.toml:13` matches. §9 verifies it with a `PGRST202` probe.
- **Rollback.** §4.2 rollback file. Grant rows written meanwhile stay in `private.member_join_grants`, which
  is harmless.

---

## 6. Test plan

### 6.1 Local stack that matches production's grants

A fresh `supabase start` (CLI 2.108) does **not** grant table or function privileges to
`anon`/`authenticated`, so every RLS probe returns 403 and looks safe when it is not. Set the hosted default
privileges **before** loading the schema. Verified on 2026-12-01: this reproduces the hosted grants,
including the drift (`members` gets the same six privileges, and `anon` can execute `claim_placeholder`).

1. Start a stack with its own ports so it cannot collide with another session's: copy `supabase/config.toml`
   into a scratch `supabase/` folder, change `project_id` and every `5442x` port to `5562x`, then
   `supabase start -x studio,imgproxy,edge-runtime,logflare,vector,supavisor,postgres-meta,mailpit,realtime`.
2. `psql "$DB" -c "alter default privileges in schema public grant all on tables to anon, authenticated, service_role; alter default privileges in schema public grant all on functions to anon, authenticated, service_role; alter default privileges in schema public grant all on sequences to anon, authenticated, service_role;"`
3. `psql "$DB" -v ON_ERROR_STOP=1 -f supabase/schema.sql` must exit 0. This fails on `origin/main` until edit 1
   of §4.2.
4. `docker restart supabase_rest_<project_id>` so PostgREST sees the new schema.
5. To start over: `supabase db reset --local`, then repeat steps 2–4.

REST checks need user tokens. Mint HS256 JWTs with the local secret
(`super-secret-jwt-token-with-at-least-32-characters-long`), claims `{"sub":"<uuid>","role":"authenticated",
"aud":"authenticated"}`. `sub` must be a UUID because `auth.uid()` casts it. Write with
`Prefer: resolution=merge-duplicates,return=minimal`, which is what `SyncEngine` sends. Asking for
`return=representation` on a brand-new group fails RLS by design.

### 6.2 SQL suite: `supabase/tests/membership_guard.sql`

Start from the audit's `supabase/tests/audit_rls_holes.sql` (rolled-back block, ends with a `raise` that
reports pass or fail, like the other suites). Rename it, and delete the old file in the same commit. Inside the
transaction, call `create or replace function private.join_grants_enforced() … select true` so phase 3
behaviour is tested (the rollback undoes it). Act as users with `set local role authenticated` +
`set_config('request.jwt.claims', '{"sub":"<uuid>","role":"authenticated"}', true)`. Seed as `postgres`
before switching role. End with `raise exception 'MEMBERSHIP GUARD: ALL PASSED'` when every assertion held, or
name the first failure.

| Case | Setup → action | Expect |
|---|---|---|
| M1 | A, as authenticated, inserts in push order: own member row for new group `g5` (admin), placeholder member row, placeholder `users` row, `groups` row | all succeed; A `ACTIVE` admin |
| M2 | C (no grant) inserts own row in existing `g1` with `status ACTIVE, is_admin true` | row stored `LEFT`, `is_admin false`, `updated_at` = sent + 1 |
| M3 | C calls `resolve_group_by_invite_token('<g1 token>')`, then inserts own row (use a different group from M2, or a fresh user) | `ACTIVE`, `is_admin false`, grant `used_at` set |
| M4 | B (member) updates own row `is_admin true` | stays false |
| M5 | B updates own row `group_id = 'g5'` | `group_id` unchanged |
| M6 | A sets B's row `LEFT` | `g1.invite_token` changed, `invite_token_rotated_at` set |
| M7 | B updates own row back to `ACTIVE` | stays `LEFT` |
| M8 | B calls resolve with the **old** token | zero rows |
| M9 | D leaves `g1` (own row `LEFT`), resolves the current token, updates own row `ACTIVE`; then repeats the update without resolving after leaving again | first succeeds; second stays `LEFT` |
| M10 | A sets a placeholder's row `LEFT` | token unchanged |
| M11 | D sets own row `LEFT` | token unchanged |
| M12 | C calls `claim_placeholder` for a placeholder | `won = true`, token unchanged |
| M13 | A inserts a member row for real account E | raises `MEMBERSHIP_ONLY_PLACEHOLDERS` |
| M14 | A definer function (created inside the test) inserts the caller's own `ACTIVE` row in `g1` with no grant | `ACTIVE` (guard skipped) |
| M15 | `has_table_privilege('authenticated', 'public.members', 'DELETE')`, same for `users`, `groups` | all false |
| U1 | C updates A's `users` row with `is_placeholder true, placeholder_group_id 'g1', venmo_handle 'x'` | RLS error; A unchanged |
| U2 | A updates own `venmo_handle`; A updates a placeholder's `venmo_handle` | both succeed |
| G1 | C updates `g1` with new `invite_token` and new `name` | token unchanged, name changed, `updated_at` bumped |
| S1–S6 | storage, below | |

**Storage cases.** Test them through the Storage HTTP API, which goes through the real policy path. Run them
from a small script next to the suite, `supabase/tests/storage_guard.sh`, modelled on `races/races.sh`, with
`STORAGE_URL` and minted tokens.
S1: a non-member lists the root and gets `[]`.
S2: a non-member's `PUT` / `DELETE` under `g1/` is refused, and the object still exists.
S3: the uploader repeats `PUT` with `x-upsert: true` and gets 200.
S4: another member's overwrite is refused.
S5: another member's delete succeeds.
S6: insert a `group_merges` row (`old_group_id = q1`, `new_group_id = g1`) as `postgres`, then a `g1` member
can read an object under `q1/`.
The Storage API reports RLS refusals as HTTP 400, not 403.

**Also run, unchanged, and expect green:** `make_group.sql`, `payment_edits.sql`, `payment_proofs.sql`,
`web_group_page.sql`, `web_join_ack.sql`, and `races/races.sh` (needs a database with no seed rows; reset
first). All of these passed against the prototype.

### 6.3 Kotlin

In `code/shared/src/iosTest/kotlin/app/splitevenly/data/repository/GroupRepositoryTest.kt` (where the existing
`joinByToken_*` tests and `FakeRemoteGroupGateway` live), extend the fake to record calls and to return a
configurable `AppResult` from `resolveForJoin`. Add:

| Case | Expect |
|---|---|
| K1 `joinByToken_cachedGroupNotMember_asksServer` | gateway called once; member written `ACTIVE` |
| K2 `joinByToken_alreadyActive_skipsServer` | gateway not called |
| K3 `joinByToken_serverNotFound_writesNothing` | `Err(Backend GROUP_NOT_FOUND)`; no member row |
| K4 `joinByToken_offline_writesNothing` | `Err(Network)`; no member row |
| K5 `joinByToken_leftMemberRejoin_asksServer` | gateway called; row back to `ACTIVE` |

`joinByToken_addsMemberFromLocalCache` builds the repo without a gateway. It must still pass (step 3 of the
repository change).

### 6.4 Green and ran

- `./gradlew :shared:compileAndroidMain :shared:compileKotlinIosSimulatorArm64 :shared:testAndroidHostTest :shared:iosSimulatorArm64Test :androidApp:assembleDebug`
  and `./gradlew :shared:linkReleaseFrameworkIosArm64` (root `AGENTS.md` §5).
- `code/iosApp/run-ios-sim.sh` from the worktree. On the simulator, which talks to **production**: create a group
  named `HARDENING CHECK <date>`, add two names, remove one, rename the group. Confirm no push errors in
  `$TMPDIR/evenly-console-<folder>.log`. Before phase 1 is applied, this only proves the client still syncs.
  After phase 1, repeat it to prove the server change did not break the app (§9).
- `ux-firsttimer` on the join screen's error states. Use a Compose preview of `JoinGroupSheet(errorText = …)`
  for the visual check.

---

## 7. Scout findings (verified 2026-12-01)

- `members_member_rw` (`schema.sql:826`) allows any write where `user_id = auth.uid()`. The comment at
  `:818` relies on group ids being secret. `members` is not in `_regroup_tables()`, so nothing stops a
  `group_id` change. The only `members` triggers today are `preserve_member_join_ack`, `bump_activity_*` and
  `identity_offers_on_claim`.
- `users_member_rw` (`schema.sql:856`) `with check` accepts `is_placeholder and is_group_member(placeholder_group_id)`
  on any row.
- Storage policies (`schema.sql:1100`–`:1110`) are bucket-wide. Production `storage.objects` has `owner_id`,
  set on all 77 `receipts` objects.
- `SyncEngine.push` order and its RLS rationale: `SyncEngine.kt:677`–`:691`. The bootstrap picks rows where
  `userId == actor` (`:221`).
- `joinByToken` (`GroupRepositoryImpl.kt:204`) resolves locally first. `resolveQuickSplitByBillToken` caches
  the group, and `QuickSplitRoutes.kt:279` then navigates to `Route.Join(group.inviteToken)`. So today a
  one-time-split join never calls `resolve_group_by_invite_token`.
- `addKnownPerson` (`ui/screen/group/GroupMembers.kt:73`) adds a placeholder. No app path inserts a real
  account's membership on someone else's behalf.
- `removeMember` (`GroupRepositoryImpl.kt:435`) is open to any member (`GroupSettingsScreen.kt:200`). The
  confirm copy promises nothing about returning.
- No client, web or edge-function code deletes from `members`, `users` or `groups`.
- Prototype facts: a SECURITY INVOKER trigger sees `current_user = 'authenticated'` for PostgREST writes and
  the owner inside a definer function. RLS `with check` runs after `BEFORE` triggers. Upserts fire
  `BEFORE INSERT` on conflicting rows. Calling a `private` function over REST returns `PGRST202`.

---

## 8. Slices (one commit each, green on both platforms)

- [x] **0. Groundwork.** Branch and worktree, and copy the three untracked files in (§0 step 3). Edit 1 of
  §4.2 (fresh-load fix). Add this brief and its
  `docs/features/README.md` row. Prove `schema.sql` loads with `ON_ERROR_STOP=1` on a fresh stack (§6.1).
  Commit: `fix(db): load schema.sql on an empty database`.
- [x] **1. Server guard and storage.** Edits 2–6 plus the appended section. The rollout and rollback files.
  `supabase/tests/membership_guard.sql` and `storage_guard.sh` (§6.2). Every existing suite and race test
  green. Update `supabase/AGENTS.md` in the same commit (rule 7): the RLS section's `members` and `users`
  bullets, a new paragraph on the `private` schema and `current_user` guards (with the upsert and push-order
  gotchas), the Storage section, and the "Destructive SQL" note on revoked deletes. Commit:
  `fix(db): guard memberships, payment handles and receipt storage`.
- [x] **2. Client join path.** §4.3 gateway and repository changes, tests K1–K5, the join-screen error line,
  `ux-firsttimer`, and the simulator check. In `data/AGENTS.md`, add one sentence under "Placeholders,
  members, and names": joining always asks the server unless already an active member, because the server
  records the join grant on that call. Commit: `fix(join): resolve on the server before writing a membership`.
- [x] **3. Enforcement switch.** `supabase/rollouts/20261202_enforce_join_grants.sql` and the matching change
  to `join_grants_enforced` in `schema.sql` (`select true`). The suite already tests enforced behaviour.
  Commit: `fix(db): require a join grant for self-joins`. Do **not** apply it to production until the owner
  confirms testers run the slice 2 build (§9).

---

## 9. Production rollout (each step needs the owner's explicit go)

**Phase 1** (slice 1 SQL, after slices 0–1 are merged or approved):
1. Drift check, read-only. Compare the hosted definitions with `origin/main`: `pg_get_functiondef` of
   `resolve_group_by_invite_token`, `pg_policies` for `members`, `users`, `groups`, `group_activity`, and
   `storage.objects`, plus the triggers on those tables. Stop on any difference you cannot explain.
2. Apply `20261202_membership_storage_guard.sql` with the Supabase MCP `apply_migration`.
3. Verify, read-only:
   - the three triggers exist;
   - `has_table_privilege('authenticated','public.members','DELETE')` is false;
   - `curl -X POST <project>/rest/v1/rpc/take_join_grant` with the anon key returns `PGRST202`;
   - `get_advisors` (security) shows no new ERROR;
   - Postgres logs show no `42501` or `MEMBERSHIP_` errors for 30 minutes while the simulator app syncs.
   Then repeat the §6.4 simulator check.

**Phase 2:** ship the slice 2 build to every tester.

**Phase 3:** owner confirms phase 2 is everywhere. Apply `20261202_enforce_join_grants.sql`, then watch the
logs as in step 3.

**Rollback:** `20261202_membership_storage_guard_rollback.sql` for phase 1. The `select false` statement
for phase 3.

---

## 10. Out of scope, recorded

- Public receipt reads (Codex audit #1), anonymous sign-in, JPY minor units (audit #4), itemized shares
  missing on the server (audit #5), overpayment credit (audit #6). Each is its own brief.
- An explicit "Reset invite link" button. Rotation happens only on removal here.
- Members editing placeholders' payment handles, and other-row `is_admin` changes during the leave handoff.

---

## 11. Completion report

**Verification:** fresh local stack (§6.1, ports 5562x) with hosted default privileges; `schema.sql` loads
with `ON_ERROR_STOP=1`. `membership_guard.sql`, `storage_guard.sh`, `make_group.sql`, `payment_edits.sql`,
`payment_proofs.sql`, `web_group_page.sql`, `web_join_ack.sql` and `races/races.sh` pass on both the phase 1 and
the enforced schema. Negative controls: with the three guard triggers dropped the membership suite reports 17
failures, and with the old bucket-wide storage policies the storage script fails at S1. The phase 1 rollout was
applied onto slice 0's schema, rolled back (suite fails again) and re-applied (suite passes). `private.*` over
REST returns `PGRST202`/`PGRST106`. Gradle: `compileAndroidMain`, `compileKotlinIosSimulatorArm64`,
`testAndroidHostTest`, `iosSimulatorArm64Test` (K1–K5 included), `assembleDebug`,
`linkReleaseFrameworkIosArm64` all green. Simulator against production: created `HARDENING CHECK 2026-12-01`,
added Hank and Iris, removed Hank, renamed; all four writes are on the server.
**Acceptance criteria checked:** M1–M15, U1–U2, G1, S1–S6, K1–K5 as specified.
**Production rollout (§9):**
- Phase 1 applied 2026-12-01 17:27 UTC (migration `20261202_membership_storage_guard`). The drift check beforehand
  matched `origin/main` except the `identity_offers_on_claim` trigger on `members` (commit 16d5fbd, not yet on
  main): it is SECURITY DEFINER and phase 1 does not touch it. After the apply: the three guard triggers exist,
  DELETE is revoked on members/users/groups, `join_grants_enforced()` is false, `rpc/take_join_grant` returns
  `PGRST202`, security advisors show no ERROR (same findings as before the apply), and Postgres and API logs show
  no `42501` or `MEMBERSHIP_` errors. Simulator against production: created `P1 CHECK`, added Jade and K, removed
  K, renamed to `P1 CHECK OK`; the server shows K `LEFT` and the token unrotated (K was a placeholder).
- Phase 2: the owner's device is the only tester and runs the slice 2 build (owner confirmed 2026-12-01).
- Phase 3 applied 2026-12-01 17:40 UTC (migration `20261202_enforce_join_grants`). `join_grants_enforced()` is
  true. A probe in a rolled-back transaction, as a fresh `authenticated` account on `P1 CHECK OK`: a self-join
  with no grant lands `LEFT`; after `resolve_group_by_invite_token` the same join lands `ACTIVE`, with the
  `is_admin` it asked for stripped. Nothing from the probe persisted. Simulator: created `P3 CHECK`; the
  creator's row is `ACTIVE` and admin on the server, no push errors. Postgres and API logs for the 30 minutes
  after the apply show no `42501` or `MEMBERSHIP_` errors.

**Known gaps / unverified:**
- The join-screen error line was not seen on a device (it needs a cached group whose link the server no longer
  knows); K3/K4 cover the logic and `JoinGroupSheet` has offline and dead-link previews.
- S6 checks the old folder through listing and delete, not GET: the bucket is public, so a GET never consults
  the policies (Codex #1).
- `welcome_email_isolation.sql` was not run green locally (needs `pg_net`); it is not in §6.2's list.
- The audit's `receipt_scan_log` hole (finding 4) was a case in `audit_rls_holes.sql`, which this brief replaced;
  it is not in the new suite.
**Discovered but out of scope:**
- `ux-firsttimer` on the join screen found that Join, now a network call, gave no feedback and a double tap could
  write two membership rows. Fixed in slice 2 ("Joining…", repeat taps ignored).
- Group settings: a long group name squeezes the "Emoji & name" label into a column of single letters.
- The join preview's "isn't available on this device yet" copy also shows when the device is just offline.
- `supabase/AGENTS.md` said `SyncEngine.push` sends users → groups → members; corrected in slice 1 to the real
  order.
