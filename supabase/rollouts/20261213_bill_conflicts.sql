create or replace function public.merge_expense(
  p_expense jsonb,
  p_shares jsonb,
  p_base_split_version bigint,
  p_actor text
) returns jsonb
language plpgsql
as $$
declare
  -- Sanitise the client's clocks ONCE, before anything reads them (#19). Everything below uses
  -- v_exp, never p_expense, so the create path gets the same clamp as the merge path.
  v_exp jsonb := public._clamp_expense_payload(p_expense);
  v_id text := v_exp->>'id';
  v_group_id text := v_exp->>'group_id';
  v_now bigint := coalesce((v_exp->>'updated_at')::bigint, 0);
  v_cur public.expenses%rowtype;
  v_client_split_ver bigint := coalesce((v_exp->>'split_version')::bigint, 1);
  v_client_changed boolean;
  v_server_advanced boolean;
  v_status text;
  v_title text; v_title_at bigint;
  v_notes text; v_notes_at bigint;
  v_cat text; v_subcat text; v_cat_at bigint;
  v_date text; v_date_at bigint;
  v_same boolean;                        -- #6: is a "superseded" edit actually identical to canonical?
  v_current_shares jsonb;
  v_incoming_shares jsonb;
begin
  select * into v_cur from public.expenses where id = v_id for update;

  if not found then
    insert into public.expenses select * from jsonb_populate_record(public._expense_defaults(), v_exp);
    update public.expenses set split_updated_by = p_actor where id = v_id;
    perform public._replace_expense_shares(v_id, p_shares, v_now);
    return jsonb_build_object(
      'status', 'created',
      'split_version', coalesce((v_exp->>'split_version')::bigint, 1),
      'expense', (select to_jsonb(e) from public.expenses e where e.id = v_id),
      'shares',  (select coalesce(jsonb_agg(to_jsonb(s)), '[]'::jsonb) from public.shares s where s.expense_id = v_id));
  end if;

  if (v_exp->>'deleted_at') is not null then
    if v_now >= v_cur.updated_at or (
      v_cur.deleted_at is null and exists (
        select 1 from public.group_merge_bills b where b.expense_id = v_id
          and v_group_id in (b.old_group_id, b.new_group_id)
          and v_cur.updated_at = coalesce(b.undone_at, b.merged_at)
          and v_now < v_cur.updated_at
      )
    ) then
      -- Older W11 moves used the move time as the expense update time. Do not consume a queued delete
      -- solely because it predates that structural stamp.
      update public.expenses
         set deleted_at = (v_exp->>'deleted_at')::bigint, status = 'DELETED',
             updated_at = greatest(v_now, v_cur.updated_at), row_version = v_cur.row_version + 1
       where id = v_id;
    end if;
    return jsonb_build_object(
      'status', case when (select deleted_at from public.expenses where id = v_id) is null
                     then 'superseded' else 'deleted' end,
      'split_version', v_cur.split_version,
      'expense', (select to_jsonb(e) from public.expenses e where e.id = v_id),
      'shares',  (select coalesce(jsonb_agg(to_jsonb(s)), '[]'::jsonb) from public.shares s where s.expense_id = v_id and s.deleted_at is null));
  end if;

  if coalesce((v_exp->>'title_updated_at')::bigint, 0) > coalesce(v_cur.title_updated_at, 0) then
    v_title := v_exp->>'title'; v_title_at := coalesce((v_exp->>'title_updated_at')::bigint, 0);
  else v_title := v_cur.title; v_title_at := v_cur.title_updated_at; end if;

  if coalesce((v_exp->>'notes_updated_at')::bigint, 0) > coalesce(v_cur.notes_updated_at, 0) then
    v_notes := v_exp->>'notes'; v_notes_at := coalesce((v_exp->>'notes_updated_at')::bigint, 0);
  else v_notes := v_cur.notes; v_notes_at := v_cur.notes_updated_at; end if;

  if coalesce((v_exp->>'category_updated_at')::bigint, 0) > coalesce(v_cur.category_updated_at, 0) then
    v_cat := v_exp->>'category_id'; v_subcat := v_exp->>'subcategory_id'; v_cat_at := coalesce((v_exp->>'category_updated_at')::bigint, 0);
  else v_cat := v_cur.category_id; v_subcat := v_cur.subcategory_id; v_cat_at := v_cur.category_updated_at; end if;

  if coalesce((v_exp->>'date_updated_at')::bigint, 0) > coalesce(v_cur.date_updated_at, 0) then
    v_date := v_exp->>'expense_date'; v_date_at := coalesce((v_exp->>'date_updated_at')::bigint, 0);
  else v_date := v_cur.expense_date; v_date_at := v_cur.date_updated_at; end if;

  v_client_changed := v_client_split_ver > p_base_split_version;
  v_server_advanced := v_cur.split_version > p_base_split_version;

  if v_client_changed and not v_server_advanced then
    v_status := 'merged';
    update public.expenses set
      amount_subunits    = (v_exp->>'amount_subunits')::bigint,
      currency           = v_exp->>'currency',
      split_mode         = v_exp->>'split_mode',
      payer_user_id      = v_exp->>'payer_user_id',
      payer_outside_name = v_exp->>'payer_outside_name',
      has_tax_row        = coalesce((v_exp->>'has_tax_row')::boolean, false),
      tax_subunits       = coalesce((v_exp->>'tax_subunits')::bigint, 0),
      tip_subunits       = coalesce((v_exp->>'tip_subunits')::bigint, 0),
      tip_split_mode     = coalesce(v_exp->>'tip_split_mode', 'PROPORTIONAL'),
      gratuity_subunits  = coalesce((v_exp->>'gratuity_subunits')::bigint, 0),
      discount_subunits  = coalesce((v_exp->>'discount_subunits')::bigint, 0),
      other_charges_subunits = coalesce((v_exp->>'other_charges_subunits')::bigint, 0),
      split_version      = v_cur.split_version + 1,
      split_updated_by   = p_actor
    where id = v_id;
    perform public._replace_expense_shares(v_id, p_shares, v_now);
  elsif v_client_changed and v_server_advanced then
    -- Causally stale split edit. But before logging it, check whether the incoming split is materially
    -- IDENTICAL to canonical (#6): if so this is a SELF-supersede — a stale re-push after a lost response,
    -- or two overlapping push loops sending the same edit. Logging it would spam the append-only audit AND
    -- raise a false "your change was superseded" notice to the author whose edit actually won. Treat an
    -- identical payload as a merged no-op (adopt canonical, no audit), mirroring commit_expense's v_same.
    select coalesce(jsonb_object_agg(user_id, share_owed_subunits), '{}'::jsonb)
      into v_current_shares from public.shares where expense_id = v_id and deleted_at is null;
    select coalesce(jsonb_object_agg(s->>'user_id', (s->>'share_owed_subunits')::bigint), '{}'::jsonb)
      into v_incoming_shares from jsonb_array_elements(p_shares) s where s->>'deleted_at' is null;
    v_same := v_cur.amount_subunits    is not distinct from (v_exp->>'amount_subunits')::bigint
      and v_cur.currency           is not distinct from v_exp->>'currency'
      and v_cur.split_mode         is not distinct from v_exp->>'split_mode'
      and v_cur.payer_user_id      is not distinct from v_exp->>'payer_user_id'
      and v_cur.payer_outside_name is not distinct from v_exp->>'payer_outside_name'
      and v_cur.tax_subunits       is not distinct from coalesce((v_exp->>'tax_subunits')::bigint, 0)
      and v_cur.tip_subunits       is not distinct from coalesce((v_exp->>'tip_subunits')::bigint, 0)
      and v_cur.tip_split_mode     is not distinct from coalesce(v_exp->>'tip_split_mode', 'PROPORTIONAL')
      and v_cur.gratuity_subunits  is not distinct from coalesce((v_exp->>'gratuity_subunits')::bigint, 0)
      and v_cur.discount_subunits  is not distinct from coalesce((v_exp->>'discount_subunits')::bigint, 0)
      and v_cur.other_charges_subunits is not distinct from coalesce((v_exp->>'other_charges_subunits')::bigint, 0)
      and v_current_shares = v_incoming_shares;
    if v_same then
      v_status := 'merged'; -- canonical already equals the incoming split; adopt it, log nothing
    else
      v_status := 'superseded';
      insert into public.superseded_split_edits(
        id, group_id, expense_id, base_split_version, server_split_version, superseded_by,
        rejected_expense, rejected_shares, created_at)
      values (
        v_id || ':' || p_base_split_version::text || ':' || p_actor,
        v_group_id, v_id, p_base_split_version, v_cur.split_version, p_actor,
        v_exp::text, p_shares::text, v_now)
      -- This audit is insert-only. Naming the arbiter requires SELECT under RLS.
      on conflict do nothing;
    end if;
  else
    v_status := 'merged';
  end if;

  update public.expenses set
    title = v_title, title_updated_at = v_title_at,
    notes = v_notes, notes_updated_at = v_notes_at,
    category_id = v_cat, subcategory_id = v_subcat, category_updated_at = v_cat_at,
    expense_date = v_date, date_updated_at = v_date_at,
    updated_at = greatest(v_cur.updated_at, v_now),
    row_version = v_cur.row_version + 1
  where id = v_id;

  return jsonb_build_object(
    'status', v_status,
    'split_version', (select split_version from public.expenses where id = v_id),
    'expense', (select to_jsonb(e) from public.expenses e where e.id = v_id),
    'shares',  (select coalesce(jsonb_agg(to_jsonb(s)), '[]'::jsonb) from public.shares s where s.expense_id = v_id and s.deleted_at is null));
end;
$$;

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
