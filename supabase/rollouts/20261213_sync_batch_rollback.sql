revoke execute on function public.leave_group(text,bigint,bigint) from authenticated;
create or replace function public.save_bill(
  p_actor text,
  p_expense_id text,
  p_now bigint,
  p_mint_link boolean default false,
  p_users jsonb default '[]',
  p_groups jsonb default '[]',
  p_members jsonb default '[]',
  p_expense jsonb default null,
  p_shares jsonb default '[]',
  p_base_split_version bigint default null,
  p_items jsonb default '[]',
  p_claims jsonb default '[]',
  p_item_shares jsonb default '[]',
  p_participants jsonb default '[]'
) returns jsonb
language plpgsql
set search_path = public
as $$
declare
  v_merge jsonb;
  v_advanced boolean := false;
  v_payload jsonb;
  v_table text;
  v_matches boolean;
  v_status jsonb;
  v_created jsonb;
  v_link jsonb;
begin
  -- merge_expense trusts p_actor for its audit trail; this entry point does not.
  if auth.uid() is null or auth.uid()::text is distinct from p_actor then
    raise exception 'save_bill: caller may only act as themselves';
  end if;

  perform public._save_bill_upsert('members', (
    select coalesce(jsonb_agg(m), '[]'::jsonb) from jsonb_array_elements(coalesce(p_members, '[]'::jsonb)) m
     where m->>'user_id' = p_actor));
  perform public._save_bill_upsert('members', (
    select coalesce(jsonb_agg(m), '[]'::jsonb) from jsonb_array_elements(coalesce(p_members, '[]'::jsonb)) m
     where m->>'user_id' is distinct from p_actor));
  perform public._save_bill_upsert('users', p_users);
  perform public._save_bill_upsert('groups', p_groups);

  if p_expense is not null and jsonb_typeof(p_expense) = 'object' then
    if p_expense->>'id' is distinct from p_expense_id then
      raise exception 'save_bill: expense id does not match' using errcode = '22023';
    end if;
    select split_version > coalesce(p_base_split_version,0) into v_advanced
      from public.expenses where id=p_expense_id for update;
    v_merge := public.merge_expense(p_expense, coalesce(p_shares, '[]'::jsonb), p_base_split_version, p_actor);
  end if;

  -- The merge compares header and money. Two different menus can have the same total.
  -- A replay from an older base must match every supplied child, without advancing timestamps.
  if v_advanced and v_merge->>'status' = 'merged' then
    for v_table,v_payload in select * from (values
      ('expense_items',p_items), ('item_claims',p_claims),
      ('item_shares',p_item_shares), ('bill_participants',p_participants)) as inputs(t,rows)
    loop
      execute format('select not exists (
        select from jsonb_array_elements($1) incoming where not exists (
          select from public.%I c where c.expense_id=$2 and c.id=incoming->>''id''
            and to_jsonb(c) @> (incoming - ''created_at'' - ''updated_at'' - ''row_version'')
        ))', v_table) into v_matches using v_payload, p_expense_id;
      if not v_matches then
        v_merge := jsonb_set(v_merge,'{status}','"superseded"');
        insert into public.superseded_split_edits(id,group_id,expense_id,base_split_version,server_split_version,
          superseded_by,rejected_expense,rejected_shares,created_at)
        values (p_expense_id||':'||coalesce(p_base_split_version,0)::text||':'||p_actor,
          p_expense->>'group_id',p_expense_id,coalesce(p_base_split_version,0),(v_merge->>'split_version')::bigint,
          p_actor,p_expense::text,p_shares::text,p_now)
        on conflict do nothing;
        exit;
      end if;
    end loop;
  end if;

  if v_merge->>'status' = 'superseded' then
    return jsonb_build_object('expense',v_merge,'link',null);
  end if;
  if not coalesce(v_advanced,false) and coalesce(v_merge->>'status','') <> 'deleted' then
    if exists (select from jsonb_array_elements(coalesce(p_items,'[]') || coalesce(p_claims,'[]')
          || coalesce(p_item_shares,'[]') || coalesce(p_participants,'[]')) r
        where r->>'expense_id' is distinct from p_expense_id) then
      raise exception 'save_bill: inconsistent child expense' using errcode='22023';
    end if;
    perform public._save_bill_upsert('expense_items', p_items);
    perform public._save_bill_upsert('item_claims', p_claims);
    perform public._save_bill_upsert('item_shares', p_item_shares);
    perform public._save_bill_upsert('bill_participants', p_participants);

  end if;

  if p_mint_link then
    v_status := public.web_bill_link_status(p_expense_id, p_actor);
    if (v_status->>'exists')::boolean and v_status->>'revoked_at' is not null then
      v_link := jsonb_build_object(
        'token', null,
        'created_at', v_status->'created_at',
        'expires_at', v_status->'expires_at',
        'revoked_at', v_status->'revoked_at');
    else
      v_created := public.create_web_bill_link(p_expense_id, p_actor, p_now, null);
      v_link := jsonb_build_object(
        'token', v_created->'token',
        'created_at', case when (v_status->>'exists')::boolean then v_status->'created_at' else to_jsonb(p_now) end,
        'expires_at', v_created->'expires_at',
        'revoked_at', null);
    end if;
  end if;

  return jsonb_build_object('expense', v_merge, 'link', v_link);
end;
$$;
revoke execute on function public.leave_group(text,bigint,bigint,jsonb,jsonb) from authenticated;
