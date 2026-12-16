-- Removes combine_members and restores the two functions 20261216_combine_members.sql replaced. People already
-- combined stay combined: the rows were rewritten in place and the retired names are marked claimed.
begin;

drop function if exists public.combine_members(jsonb, bigint);
create or replace function public.regroup_guard()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  v_new jsonb;
  v_old jsonb;
  v_col text;
  v_target text;
  v_changed boolean := false;
  v_has_group boolean := tg_table_name <> 'shares';
begin
  if current_setting('evenly.regroup', true) = '1' then
    return new;
  end if;
  v_new := to_jsonb(new);
  if tg_op = 'UPDATE' then v_old := to_jsonb(old); end if;
  if v_has_group then
    -- Serialize structural changes against ledger writes, even on a group's first move.
    perform 1 from public.groups where id in (v_new->>'group_id', v_old->>'group_id') order by id for key share;
    if tg_op = 'INSERT' and exists (
      select 1 from public.groups where id = v_new->>'group_id' and split_back_at is not null
    ) then
      -- Existing rows can still be retried by id. A new group-level row has no safe destination.
      execute format('select exists (select 1 from public.%I where id = $1)', tg_table_name)
        into v_changed using v_new->>'id';
      if not v_changed then
        raise exception 'This group was split back. Refresh before saving new work.' using errcode = '23514';
      end if;
      v_changed := false;
    end if;
  end if;
  -- Some moves have no placeholder identities, so look for moved bills.
  -- tg_argv is NULL, not '{}', on a trigger attached with no columns (expense_items,
  -- settlement_allocations), and FOREACH over NULL raises, failing every update to those tables.
  if not exists (select 1 from public.group_merge_bills limit 1) then return new; end if;
  if tg_op = 'UPDATE' then
    if v_has_group and v_new->>'group_id' is distinct from v_old->>'group_id' then
      v_new := jsonb_set(v_new, '{group_id}', v_old->'group_id');
      v_changed := true;
    end if;
    foreach v_col in array coalesce(tg_argv, '{}'::text[]) loop
      if v_new->>v_col is distinct from v_old->>v_col and exists (
        select 1 from public.group_merges gm
        where (gm.old_user_id = v_new->>v_col and gm.new_user_id = v_old->>v_col)
           or (gm.new_user_id = v_new->>v_col and gm.old_user_id = v_old->>v_col)
      ) then
        v_new := jsonb_set(v_new, array[v_col], v_old->v_col);
        v_changed := true;
      end if;
    end loop;
  elsif v_has_group then
    -- A row created offline in a group that has since moved goes where its bill went.
    select g.merged_into_group_id into v_target
      from public.groups g where g.id = v_new->>'group_id' and g.merged_into_group_id is not null;
    if v_target is not null then
      perform 1 from public.groups where id = v_target for key share;
      foreach v_col in array coalesce(tg_argv, '{}'::text[]) loop
        v_new := jsonb_set(v_new, array[v_col], coalesce(to_jsonb((
          select gm.new_user_id from public.group_merges gm
          where gm.old_group_id = v_new->>'group_id' and gm.old_user_id = v_new->>v_col
            and gm.undone_at is null limit 1)), v_new->v_col));
      end loop;
      v_new := jsonb_set(v_new, '{group_id}', to_jsonb(v_target));
      v_changed := true;
    end if;
  end if;
  if v_changed then
    new := jsonb_populate_record(new, v_new);
  end if;
  return new;
end;
$$;
revoke all on function public.regroup_guard() from public, anon, authenticated;

create or replace function public._identity_cluster_account(p_owner text, p_node text)
returns text
language plpgsql
stable
security definer
set search_path = public
as $$
declare
  v_accounts text[];
begin
  with recursive reach(id) as (
    select p_node
    union
    select case when l.user_id = r.id then l.person_id else l.user_id end
      from reach r
      join public.person_links l
        on l.owner_user_id = p_owner and l.kind = 'SAME' and l.deleted_at is null
       and (l.user_id = r.id or l.person_id = r.id)
  )
  select array_agg(distinct acct) into v_accounts
    from (
      select case
               when u.is_placeholder = false then u.id
               else (select m.placeholder_claimed_by from public.members m
                      where m.user_id = r.id and m.placeholder_claimed_by is not null limit 1)
             end as acct
        from reach r
        join public.users u on u.id = r.id
    ) x
   where acct is not null;
  if coalesce(array_length(v_accounts, 1), 0) <> 1 then
    return null;
  end if;
  return v_accounts[1];
end;
$$;
revoke all on function public._identity_cluster_account(text, text) from public, anon, authenticated;

commit;
