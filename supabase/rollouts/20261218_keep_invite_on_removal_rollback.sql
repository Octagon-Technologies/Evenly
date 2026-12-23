-- Rollback of 20261218_keep_invite_on_removal.sql: removing a real account rotates the invite link again.
-- Extracted from schema.sql before that change.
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
