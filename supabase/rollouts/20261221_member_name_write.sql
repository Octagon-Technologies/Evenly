-- A mobile online add uses the same atomic lock/check/insert as the web. The returned rows are
-- membership-scoped, and so can be landed into Room immediately (including a conflicting existing name).
create or replace function public.add_mobile_group_name(
  p_group_id text, p_name text, p_user_id text, p_member_id text, p_now bigint
) returns jsonb
language plpgsql security definer set search_path = ''
as $$
declare
  v_actor text := (select auth.uid())::text;
  v_result jsonb;
  v_user public.users%rowtype;
  v_member public.members%rowtype;
begin
  if v_actor is null or not public._web_active_member(p_group_id, v_actor)
    or not exists (select 1 from public.groups g where g.id = p_group_id and g.deleted_at is null) then
    raise exception 'not an active member' using errcode = '42501';
  end if;
  -- Retrying after a lost response must return the same identity rather than a false duplicate.
  select * into v_user from public.users u
    where u.id = p_user_id and u.is_placeholder and u.placeholder_group_id = p_group_id
      and u.created_by = v_actor;
  if found then
    select * into v_member from public.members m where m.group_id = p_group_id and m.user_id = v_user.id;
    if found then
      return jsonb_build_object('created',true,'user',to_jsonb(v_user),'member',to_jsonb(v_member));
    end if;
  end if;
  v_result := public.add_web_group_name(p_group_id,p_name,p_user_id,p_member_id,v_actor,p_now);
  select * into strict v_user from public.users where id = v_result->>'user_id';
  select * into strict v_member from public.members where group_id = p_group_id and user_id = v_user.id;
  return jsonb_build_object('created',(v_result->>'created')::boolean,'user',to_jsonb(v_user),'member',to_jsonb(v_member));
end $$;
revoke all on function public.add_mobile_group_name(text,text,text,text,bigint) from public, anon;
grant execute on function public.add_mobile_group_name(text,text,text,text,bigint) to authenticated;

-- Legacy clients and offline additions already have their own ID, possibly used in expenses.
-- Never collapse or discard that identity. A conflicting new name is assigned a unique visible
-- review name, under the same advisory lock the online web/mobile name RPCs use.
create or replace function private.distinguish_queued_group_name()
returns trigger language plpgsql security definer set search_path = ''
as $$
declare
  v_basis text;
  v_name text;
  v_suffix text;
  v_n int := 1;
begin
  if not new.is_placeholder or new.placeholder_group_id is null then return new; end if;
  if tg_op = 'UPDATE' then
    if new.display_name is not distinct from old.display_name then return new; end if;
  elsif exists (select 1 from public.users u where u.id = new.id) then
    -- The UPDATE arm of INSERT ... ON CONFLICT handles an existing row.
    return new;
  end if;
  v_basis := left(regexp_replace(btrim(new.display_name), '\s+', ' ', 'g'), 40);
  v_name := v_basis;
  loop
    perform pg_advisory_xact_lock(hashtextextended(new.placeholder_group_id || ':' || lower(v_name),0));
    exit when not exists (
      select 1 from public.members m join public.users u on u.id = m.user_id
      where m.group_id = new.placeholder_group_id and m.status = 'ACTIVE' and u.id <> new.id
        and lower(left(regexp_replace(btrim(u.display_name), '\s+', ' ', 'g'),40)) = lower(v_name)
    );
    v_n := v_n + 1;
    v_suffix := ' (review ' || v_n || ')';
    v_name := left(v_basis,40-length(v_suffix)) || v_suffix;
  end loop;
  if v_n > 1 then
    new.display_name := v_name;
    new.updated_at := greatest(new.updated_at, (extract(epoch from clock_timestamp()) * 1000)::bigint) + 1;
    new.row_version := new.row_version + 1;
  end if;
  return new;
end $$;
revoke all on function private.distinguish_queued_group_name() from public, anon, authenticated;
create or replace trigger zz_distinguish_queued_group_name before insert or update on public.users
  for each row execute function private.distinguish_queued_group_name();

-- A legacy/offline mobile push sends the member row first, then its display name. Ring the existing
-- per-group doorbell when the placeholder user record becomes visible too. One bump per transaction/group.
create or replace function private.bump_group_activity_placeholder_users()
returns trigger language plpgsql security definer set search_path = ''
as $$
begin
  begin
    insert into public.group_activity (group_id,bumped_at)
      select distinct n.placeholder_group_id,now() from new_rows n
      where n.is_placeholder and n.placeholder_group_id is not null
      on conflict (group_id) do update set bumped_at = excluded.bumped_at
        where group_activity.bumped_at is distinct from excluded.bumped_at;
  exception when others then null;
  end;
  return null;
end $$;
revoke all on function private.bump_group_activity_placeholder_users() from public, anon, authenticated;
create or replace trigger bump_placeholder_activity_ins after insert on public.users
  referencing new table as new_rows for each statement execute function private.bump_group_activity_placeholder_users();
create or replace trigger bump_placeholder_activity_upd after update on public.users
  referencing new table as new_rows for each statement execute function private.bump_group_activity_placeholder_users();
