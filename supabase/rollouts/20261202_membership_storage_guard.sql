-- Membership, payment-handle and receipt-storage hardening, phase 1 (branch fix/membership-storage-guard,
-- docs/features/membership-and-storage-hardening.md §9). Apply with MCP apply_migration. Every statement is
-- additive, create-or-replace, or drop-and-recreate of a policy, and safe to re-run. Join grants are recorded
-- but NOT enforced (private.join_grants_enforced() returns false): phase 3 is 20261202_enforce_join_grants.sql.
-- Rollback: 20261202_membership_storage_guard_rollback.sql. Text below is copied from schema.sql verbatim.

create schema if not exists private;
revoke all on schema private from public;
grant usage on schema private to authenticated;

drop policy if exists group_activity_member_read on public.group_activity;
create policy group_activity_member_read on public.group_activity
  for select to authenticated
  using (
    exists (
      select 1 from public.members m
      where m.group_id = group_activity.group_id
        and m.user_id = (select auth.uid())::text
        and m.status = 'ACTIVE'
    )
  );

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

revoke all on function public.resolve_group_by_invite_token(text) from public, anon;
grant execute on function public.resolve_group_by_invite_token(text) to authenticated;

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
