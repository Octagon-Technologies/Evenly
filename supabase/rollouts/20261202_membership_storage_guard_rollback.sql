-- Rollback for 20261202_membership_storage_guard.sql: restores origin/main's resolve function, storage
-- policies, doorbell policy and DELETE grants, and drops the three guard triggers. Leaves the `private`
-- schema, its table and functions in place: they are additive and hold grant rows written after rollout.
drop trigger if exists members_guard on public.members;
drop trigger if exists users_guard on public.users;
drop trigger if exists groups_guard on public.groups;

create or replace function public.resolve_group_by_invite_token(p_token text)
returns setof public.groups
language sql
stable
security definer
set search_path = public, pg_temp
as $$
  select g.*
  from public.groups g
  where g.invite_token = p_token
    and g.deleted_at is null
  limit 1;
$$;

revoke all on function public.resolve_group_by_invite_token(text) from public, anon;
grant execute on function public.resolve_group_by_invite_token(text) to authenticated;

do $$
begin
  drop policy if exists receipts_obj_select on storage.objects;
  create policy receipts_obj_select on storage.objects for select to authenticated using (bucket_id = 'receipts');
  drop policy if exists receipts_obj_insert on storage.objects;
  create policy receipts_obj_insert on storage.objects for insert to authenticated with check (bucket_id = 'receipts');
  drop policy if exists receipts_obj_update on storage.objects;
  create policy receipts_obj_update on storage.objects for update to authenticated using (bucket_id = 'receipts');
  drop policy if exists receipts_obj_delete on storage.objects;
  create policy receipts_obj_delete on storage.objects for delete to authenticated using (bucket_id = 'receipts');
end $$;

drop policy if exists group_activity_member_read on public.group_activity;
create policy group_activity_member_read on public.group_activity
  for select to authenticated
  using (
    exists (
      select 1 from public.members m
      where m.group_id = group_activity.group_id
        and m.user_id = (select auth.uid())::text
    )
  );

grant delete on public.members, public.users, public.groups to authenticated, anon;
