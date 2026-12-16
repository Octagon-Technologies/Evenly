-- Combining two people in one group (docs/features/combine-people.md).
-- Apply AFTER 20261215_extra_money.sql and BEFORE a mobile build that can combine people.
-- Extracted from schema.sql. Rollback: 20261216_combine_members_rollback.sql.
begin;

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
  -- A name combined into (or claimed by) someone stays that way: a device that has not pulled it yet
  -- would otherwise push its old full row and hand the money back to the retired name.
  if tg_op = 'UPDATE' then
    foreach v_col in array coalesce(tg_argv, '{}'::text[]) loop
      if v_new->>v_col is distinct from v_old->>v_col and exists (
        select 1 from public.members m
         where m.user_id = v_new->>v_col and m.placeholder_claimed_by = v_old->>v_col
      ) then
        v_new := jsonb_set(v_new, array[v_col], v_old->v_col);
        new := jsonb_populate_record(new, v_new);
      end if;
    end loop;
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
    select n.id
      from reach r
      cross join lateral (
        select case when l.user_id = r.id then l.person_id else l.user_id end as id
          from public.person_links l
         where l.owner_user_id = p_owner and l.kind = 'SAME' and l.deleted_at is null
           and (l.user_id = r.id or l.person_id = r.id)
        -- A claimed name is its account; a combined one is the name it went into, whose links carry on.
        union
        select m.placeholder_claimed_by from public.members m
         where m.user_id = r.id and m.placeholder_claimed_by is not null
      ) n
  )
  select array_agg(distinct u.id) into v_accounts
    from reach r
    join public.users u on u.id = r.id
   where not u.is_placeholder;
  if coalesce(array_length(v_accounts, 1), 0) <> 1 then
    return null;
  end if;
  return v_accounts[1];
end;
$$;
revoke all on function public._identity_cluster_account(text, text) from public, anon, authenticated;

create or replace function public.combine_members(p_pairs jsonb, p_now bigint)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_now bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint;
  v_pair record;
  v_tbl record;
  v_where text;
  v_winner text;
  v_from_name text;
  v_to_name text;
  v_to_placeholder boolean;
  v_touched text[];   -- every bill either of them is on or paid
  v_both text[];      -- the bills they are both on
  v_bill public.expenses%rowtype;
  v_old_sum bigint;
  v_done int := 0;
begin
  if v_uid is null then
    raise exception 'combine_members: sign in first' using errcode = '42501';
  end if;
  if jsonb_typeof(p_pairs) is distinct from 'array' or jsonb_array_length(p_pairs) not between 1 and 50 then
    return jsonb_build_object('ok', false, 'code', 'BAD_PAIRS');
  end if;
  perform 1 from public.groups where id in (select x->>'group_id' from jsonb_array_elements(p_pairs) x)
    order by id for update;

  for v_pair in
    select x->>'group_id' as g, x->>'from_user_id' as f, x->>'to_user_id' as t from jsonb_array_elements(p_pairs) x
  loop
    if v_pair.f is null or v_pair.t is null or v_pair.f = v_pair.t or not exists (
      select 1 from public.groups g where g.id = v_pair.g
         and g.deleted_at is null and g.merged_into_group_id is null and g.split_back_at is null) then
      raise exception 'combine_members: BAD_PAIRS' using errcode = '23514';
    end if;
    if not public._web_active_member(v_pair.g, v_uid) then
      raise exception 'combine_members: not an active member of this group' using errcode = '42501';
    end if;
    select m.placeholder_claimed_by into v_winner from public.members m
     where m.group_id = v_pair.g and m.user_id = v_pair.f for update;
    -- A retry after a lost answer, or two people combining the same pair: already done.
    continue when v_winner = v_pair.t;
    -- [from] may have been removed from the group: typing someone again after removing them is how a
    -- duplicate happens, and their old bills still name the first one.
    select u.display_name into v_from_name
      from public.users u join public.members m on m.user_id = u.id and m.group_id = v_pair.g
     where u.id = v_pair.f and u.is_placeholder and m.placeholder_claimed_by is null;
    if not found or not public._web_active_member(v_pair.g, v_pair.t) then
      -- Claimed or combined by someone else since the page was read. Raise so no pair lands.
      raise exception 'combine_members: CHANGED' using errcode = '23514';
    end if;
    select u.display_name, u.is_placeholder into v_to_name, v_to_placeholder from public.users u where u.id = v_pair.t;

    select coalesce(array_agg(distinct e.id), '{}') into v_touched
      from public.expenses e
     where e.group_id = v_pair.g and (e.payer_user_id = v_pair.f
        or exists (select 1 from public.shares s where s.expense_id = e.id and s.deleted_at is null and s.user_id = v_pair.f)
        or exists (select 1 from public.bill_participants b where b.expense_id = e.id and b.deleted_at is null and b.user_id = v_pair.f)
        or exists (select 1 from public.item_claims c where c.expense_id = e.id and c.deleted_at is null and c.user_id = v_pair.f)
        or exists (select 1 from public.item_shares i where i.expense_id = e.id and i.deleted_at is null and i.user_id = v_pair.f));
    select coalesce(array_agg(a.expense_id), '{}') into v_both
      from public.shares a join public.shares b on b.expense_id = a.expense_id
     where a.expense_id = any(v_touched) and a.deleted_at is null and b.deleted_at is null
       and a.user_id = v_pair.f and b.user_id = v_pair.t;

    perform set_config('evenly.regroup', '1', true);

    for v_bill in select * from public.expenses e where e.id = any(v_both) order by e.id for update loop
      select sum(s.share_owed_subunits) into v_old_sum
        from public.shares s where s.expense_id = v_bill.id and s.deleted_at is null;
      -- Payments follow the surviving share; the retired one would stop counting them.
      update public.settlement_allocations a set share_id = t.id, row_version = a.row_version + 1
        from public.shares f, public.shares t
       where a.share_id = f.id and f.expense_id = v_bill.id and t.expense_id = v_bill.id
         and f.deleted_at is null and t.deleted_at is null and f.user_id = v_pair.f and t.user_id = v_pair.t;
      -- Typed amounts, percentages and share counts belong to the two entries, so they add up.
      update public.shares t
         set share_owed_subunits = t.share_owed_subunits + f.share_owed_subunits,
             share_units = case when t.share_units is null then f.share_units else t.share_units + coalesce(f.share_units, 0) end,
             share_percentage = case when t.share_percentage is null then f.share_percentage else t.share_percentage + coalesce(f.share_percentage, 0) end,
             share_exact_subunits = case when t.share_exact_subunits is null then f.share_exact_subunits else t.share_exact_subunits + coalesce(f.share_exact_subunits, 0) end,
             updated_at = greatest(t.updated_at + 1, v_now), row_version = t.row_version + 1
        from public.shares f
       where f.expense_id = v_bill.id and t.expense_id = v_bill.id and f.deleted_at is null and t.deleted_at is null
         and f.user_id = v_pair.f and t.user_id = v_pair.t;
      update public.shares s set deleted_at = v_now, updated_at = greatest(s.updated_at + 1, v_now), row_version = s.row_version + 1
       where s.expense_id = v_bill.id and s.deleted_at is null and s.user_id = v_pair.f;
      -- An even split is between people, and there is one person fewer. Anyone who already paid more than
      -- the new share keeps the rest as extra (_group_ledger).
      if v_bill.split_mode = 'EVEN' and v_old_sum = v_bill.amount_subunits then
        update public.shares s
           set share_owed_subunits = w.owed, updated_at = greatest(s.updated_at + 1, v_now), row_version = s.row_version + 1
          from public._web_even_split(v_bill.amount_subunits,
                 (select array_agg(x.user_id) from public.shares x where x.expense_id = v_bill.id and x.deleted_at is null)) w
         where s.expense_id = v_bill.id and s.deleted_at is null and s.user_id = w.user_id and s.share_owed_subunits <> w.owed;
      end if;
    end loop;

    -- The itemized rows with one live row per person: units add up, a membership is not counted twice.
    update public.item_claims t
       set quantity = t.quantity + f.quantity, updated_at = greatest(t.updated_at + 1, v_now), row_version = t.row_version + 1
      from public.item_claims f
     where f.group_id = v_pair.g and f.item_id = t.item_id and f.deleted_at is null and t.deleted_at is null
       and f.user_id = v_pair.f and t.user_id = v_pair.t;
    update public.item_claims f set deleted_at = v_now, updated_at = greatest(f.updated_at + 1, v_now), row_version = f.row_version + 1
     where f.group_id = v_pair.g and f.deleted_at is null and f.user_id = v_pair.f and exists (
       select 1 from public.item_claims t where t.item_id = f.item_id and t.deleted_at is null and t.user_id = v_pair.t);
    update public.item_shares f set deleted_at = v_now, updated_at = greatest(f.updated_at + 1, v_now), row_version = f.row_version + 1
     where f.group_id = v_pair.g and f.deleted_at is null and f.user_id = v_pair.f and exists (
       select 1 from public.item_shares t where t.item_id = f.item_id and t.deleted_at is null and t.user_id = v_pair.t
          and t.portion_id is not distinct from f.portion_id);
    update public.bill_participants f set deleted_at = v_now, updated_at = greatest(f.updated_at + 1, v_now), row_version = f.row_version + 1
     where f.group_id = v_pair.g and f.deleted_at is null and f.user_id = v_pair.f and exists (
       select 1 from public.bill_participants t where t.expense_id = f.expense_id and t.deleted_at is null and t.user_id = v_pair.t);

    -- A payment between the two is now a payment to oneself.
    update public.settlements s set deleted_at = v_now, updated_at = greatest(s.updated_at + 1, v_now), row_version = s.row_version + 1
     where s.group_id = v_pair.g and s.deleted_at is null
       and ((s.from_user_id = v_pair.f and s.to_user_id = v_pair.t) or (s.from_user_id = v_pair.t and s.to_user_id = v_pair.f));

    -- Everything else that names them, from the one list of such tables. A web guest's browser follows a
    -- typed-in name but never becomes someone's account: that guest is told the name was taken, as after a
    -- claim. `conflicts` is one row per person per bill, so a name already there keeps its own row.
    for v_tbl in select * from public._regroup_tables() where cardinality(user_cols) > 0 loop
      continue when v_tbl.tbl = 'web_sessions' and not v_to_placeholder;
      select string_agg(format('t.%I = any($1)', c), ' or ') into v_where from unnest(v_tbl.user_cols) c;
      v_where := '(' || v_where || ')' || case v_tbl.tbl
        when 'shares' then ' and t.expense_id in (select id from public.expenses where group_id = $3)'
        when 'conflicts' then ' and t.group_id = $3 and not exists (select 1 from public.conflicts o where o.expense_id = t.expense_id and o.added_user_id = $2[1])'
        else ' and t.group_id = $3' end;
      execute format('update public.%I t set %s where %s', v_tbl.tbl,
                     public._regroup_set_clause(v_tbl.tbl, v_tbl.user_cols, v_pair.g, v_now), v_where)
        using array[v_pair.f], array[v_pair.t], v_pair.g;
    end loop;

    update public.expenses e
       set split_version = e.split_version + 1, split_updated_by = v_uid,
           updated_at = greatest(e.updated_at + 1, v_now), row_version = e.row_version + 1
     where e.id = any(v_touched);

    perform set_config('evenly.regroup', '', true);
    perform private.refresh_itemized_shares(x) from unnest(v_touched) x order by x;

    -- Its trigger settles any open "Are these you?" offer for the name.
    update public.members m
       set placeholder_claim_completed_at = v_now, placeholder_claimed_by = v_pair.t, status = 'LEFT', left_at = coalesce(m.left_at, v_now),
           is_admin = false, updated_at = greatest(m.updated_at + 1, v_now), row_version = m.row_version + 1
     where m.group_id = v_pair.g and m.user_id = v_pair.f;

    -- On record for the group: every bill that was split again, or else the newest bill the name was on.
    insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
    select gen_random_uuid()::text, x.id, v_pair.g, v_uid, 'PEOPLE_COMBINED',
           coalesce(v_from_name, 'Someone') || E'\n' || coalesce(v_to_name, 'Someone'), v_now
      from (select e.id from public.expenses e where e.deleted_at is null and e.id = any(v_both)
            union
            (select e.id from public.expenses e where e.deleted_at is null and e.id = any(v_touched) and cardinality(v_both) = 0
              order by e.expense_date desc, e.id limit 1)) x;
    v_done := v_done + 1;
  end loop;
  return jsonb_build_object('ok', true, 'combined', v_done);
exception when check_violation then
  return jsonb_build_object('ok', false, 'code', case when sqlerrm like 'combine_members: %' then substr(sqlerrm, 18) else 'REFUSED' end);
end;
$$;
revoke all on function public.combine_members(jsonb, bigint) from public, anon;
grant execute on function public.combine_members(jsonb, bigint) to authenticated;

commit;
