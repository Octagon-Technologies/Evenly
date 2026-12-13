-- Forward: web claim page can edit an itemized bill (docs/features/web-claim-edit-expense.md).
-- Extracted from supabase/schema.sql; hosted bodies must stay byte-equal to it. One transaction.
begin;
drop function if exists public.apply_web_expense_edit(text, text, text, bigint, text, bigint, text, text, jsonb, bigint);
create or replace function public._web_expense_state(p_expense_id text)
returns jsonb
language sql
stable
security definer
set search_path = public
as $$
  select jsonb_build_object(
    'title', e.title, 'amount', e.amount_subunits, 'payer', e.payer_user_id, 'split_mode', e.split_mode,
    'date', e.expense_date, 'category', e.category_id, 'tax', e.tax_subunits, 'tip', e.tip_subunits,
    'shares', coalesce((select jsonb_agg(jsonb_build_object('id', s.id, 'user_id', s.user_id,
                 'owed', s.share_owed_subunits, 'exact', s.share_exact_subunits, 'percent', s.share_percentage) order by s.user_id)
               from public.shares s where s.expense_id = e.id and s.deleted_at is null), '[]'::jsonb))
  from public.expenses e where e.id = p_expense_id;
$$;
revoke all on function public._web_expense_state(text) from public, anon, authenticated;

create or replace function public.apply_web_expense_edit(
  p_expense_id text,
  p_group_id text,
  p_actor text,
  p_base_split_version bigint,
  p_title text,
  p_amount bigint,
  p_payer text,
  p_split_mode text,
  p_people jsonb,
  p_now bigint,
  p_more jsonb default null
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_e public.expenses%rowtype;
  v_before jsonb;
  v_after jsonb;
  v_title text := nullif(left(btrim(coalesce(p_title, '')), 80), '');
  v_date text := nullif(btrim(coalesce(p_more->>'date', '')), '');
  v_category text := nullif(left(btrim(coalesce(p_more->>'category', '')), 40), '');
  v_tax bigint;
  v_tip bigint;
  v_itemized boolean;
  v_money boolean := p_amount is not null or p_payer is not null or p_people is not null;
  v_desired jsonb;
  v_edit_id text := gen_random_uuid()::text;
  v_actor_name text;
  v_payer text;
begin
  if not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  begin
    v_tax := (p_more->>'tax')::bigint;
    v_tip := (p_more->>'tip')::bigint;
  exception when others then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Tax and tip must be amounts');
  end;
  select * into v_e from public.expenses where id = p_expense_id and group_id = p_group_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  v_itemized := v_e.split_mode = 'ITEMIZED';

  if v_itemized then
    if p_amount is not null or p_split_mode is not null or p_people is not null then
      return jsonb_build_object('ok', false, 'reason', 'UNSUPPORTED');
    end if;
  elsif v_e.split_mode not in ('EVEN', 'EXACT', 'PERCENT') or (p_split_mode is not null and p_split_mode not in ('EVEN', 'EXACT', 'PERCENT'))
        or v_tax is not null or v_tip is not null then
    return jsonb_build_object('ok', false, 'reason', 'UNSUPPORTED');
  end if;
  if v_date is not null and v_date !~ '^\d{4}-\d{2}-\d{2}$' then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Pick a valid date');
  end if;
  if coalesce(v_tax, 0) < 0 or coalesce(v_tip, 0) < 0 then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Tax and tip cannot be negative');
  end if;
  if (v_money or v_tax is not null or v_tip is not null) and p_base_split_version is distinct from v_e.split_version then
    return jsonb_build_object('ok', false, 'reason', 'STALE', 'split_version', v_e.split_version);
  end if;
  if p_payer is not null and (
    (v_itemized and not exists (select 1 from public.bill_participants
                                 where expense_id = p_expense_id and user_id = p_payer and deleted_at is null))
    or (not v_itemized and not public._web_active_member(p_group_id, p_payer))
  ) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;

  -- Existing allocations are for the original recipient. Changing the payer cannot move that credit.
  if not v_itemized and p_payer is not null and p_payer is distinct from v_e.payer_user_id and exists (
    select 1 from public.shares s
      join public.settlement_allocations a on a.share_id = s.id
      join public.settlements st on st.id = a.settlement_id
    where s.expense_id = p_expense_id and st.deleted_at is null
  ) then
    return jsonb_build_object('ok', false, 'reason', 'INVALID',
      'detail', 'Remove or resolve recorded payments before changing who paid');
  end if;

  v_before := public._web_expense_state(p_expense_id);

  if v_title is not null and v_title <> v_e.title then
    update public.expenses set title = v_title, title_updated_at = greatest(coalesce(title_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = p_expense_id;
  end if;
  if v_date is not null and v_date <> v_e.expense_date then
    update public.expenses set expense_date = v_date, date_updated_at = greatest(coalesce(date_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = p_expense_id;
  end if;
  if v_category is not null and v_category is distinct from v_e.category_id then
    update public.expenses set category_id = v_category, subcategory_id = null,
      category_updated_at = greatest(coalesce(category_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = p_expense_id;
  end if;

  if v_itemized then
    if (p_payer is not null and p_payer is distinct from v_e.payer_user_id)
       or (v_tax is not null and v_tax <> v_e.tax_subunits)
       or (v_tip is not null and v_tip <> v_e.tip_subunits) then
      update public.expenses set
        payer_user_id = coalesce(p_payer, payer_user_id),
        payer_outside_name = case when p_payer is not null then null else payer_outside_name end,
        tax_subunits = coalesce(v_tax, tax_subunits),
        has_tax_row = has_tax_row or coalesce(v_tax, 0) <> 0,
        tip_subunits = coalesce(v_tip, tip_subunits)
       where id = p_expense_id;
      -- Recomputes the total from the lines plus extras and advances split_version.
      perform public._reprice_web_bill(p_expense_id, p_actor, p_now);
    end if;
  elsif v_money then
    select coalesce(jsonb_agg(jsonb_build_object('user_id', d.user_id, 'owed', d.owed, 'exact', d.exact, 'percent', d.percent)), '[]'::jsonb)
      into v_desired
      from public._web_desired_shares(p_group_id, coalesce(p_amount, v_e.amount_subunits),
             coalesce(p_split_mode, v_e.split_mode),
             coalesce(p_people, (select jsonb_agg(jsonb_build_object('user_id', s.user_id, 'exact', s.share_owed_subunits,
                                                                     'percent', s.share_percentage))
                                   from public.shares s where s.expense_id = p_expense_id and s.deleted_at is null))) d;
    perform public._web_write_shares(p_expense_id, v_desired, p_now);
    update public.expenses set
      amount_subunits = coalesce(p_amount, amount_subunits),
      payer_user_id = coalesce(p_payer, payer_user_id),
      split_mode = coalesce(p_split_mode, split_mode),
      split_version = split_version + 1,
      split_updated_by = p_actor,
      updated_at = greatest(updated_at + 1, p_now),
      row_version = row_version + 1
     where id = p_expense_id;
  end if;

  v_after := public._web_expense_state(p_expense_id);
  if v_after = v_before then
    return jsonb_build_object('ok', true, 'changed', false);
  end if;

  insert into public.web_expense_edits (id, expense_id, group_id, actor_user_id, before, after, split_version_after, created_at)
  values (v_edit_id, p_expense_id, p_group_id, p_actor, v_before, v_after,
          (select split_version from public.expenses where id = p_expense_id), p_now);
  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  values (gen_random_uuid()::text, p_expense_id, p_group_id, p_actor, 'EDITED', null, p_now);

  -- The payer hears about it (both of them, when the edit moved who paid). push_dispatch swallows its own
  -- failures, so a push outage can never refuse an edit.
  select coalesce(nullif(display_name, ''), 'Someone') into v_actor_name from public.users where id = p_actor;
  for v_payer in select distinct x from unnest(array[v_e.payer_user_id, (v_after->>'payer')]) x
                  where x is not null and x <> p_actor loop
    perform public.push_dispatch(jsonb_build_object(
      'groupId', p_group_id,
      'title', v_actor_name || ' changed ' || coalesce(v_after->>'title', 'an expense'),
      'body', push_money((v_after->>'amount')::bigint, v_e.currency) || ' now',
      'onlyUserIds', jsonb_build_array(v_payer),
      'pref', 'newExpenses',
      'data', jsonb_build_object('route', 'group', 'groupId', p_group_id, 'expenseId', p_expense_id)));
  end loop;
  return jsonb_build_object('ok', true, 'changed', true, 'edit_id', v_edit_id);
end;
$$;
revoke all on function public.apply_web_expense_edit(text, text, text, bigint, text, bigint, text, text, jsonb, bigint, jsonb) from public, anon, authenticated;

create or replace function public.write_web_expense_with_people(p_write jsonb, p_create boolean)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_group text := p_write->>'p_group_id';
  v_actor text := p_write->>'p_actor';
  v_expense text := p_write->>'p_expense_id';
  v_now bigint := (p_write->>'p_now')::bigint;
  v_people jsonb := case when jsonb_typeof(p_write->'p_people') = 'array' then '[]'::jsonb end;
  v_person jsonb;
  v_name jsonb;
  v_result jsonb;
  v_count integer;
begin
  if not public._web_active_member(v_group, v_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  perform pg_advisory_xact_lock(hashtextextended('web-expense-write:' || v_group, 0));
  if p_create and exists (select 1 from public.expenses where id = v_expense) then
    if exists (select 1 from public.expenses where id = v_expense and group_id = v_group and created_by = v_actor) then
      return jsonb_build_object('ok', true, 'expense_id', v_expense);
    end if;
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'That expense request is already in use');
  end if;
  select count(*) into v_count from public.users where placeholder_group_id = v_group and is_placeholder;
  begin
    for v_person in select value from jsonb_array_elements(case
        when v_people is null then '[]'::jsonb else p_write->'p_people' end)
    loop
      if v_person ? 'new_name' then
        if v_count >= 40 then
          raise exception 'web expense: too many names in this group';
        end if;
        v_name := public.add_web_group_name(v_group, v_person->>'new_name', gen_random_uuid()::text,
          gen_random_uuid()::text, v_actor, v_now);
        if not (v_name->>'created')::boolean then
          v_result := jsonb_build_object('ok', false, 'reason', 'NAME_TAKEN', 'detail', v_name->>'name');
          raise exception using errcode = 'P0102';
        end if;
        v_count := v_count + 1;
        v_person := (v_person - 'new_name') || jsonb_build_object('user_id', v_name->>'user_id');
      end if;
      v_people := v_people || jsonb_build_array(v_person);
    end loop;
    if p_create then
      v_result := public.create_web_expense(v_group, v_actor, v_expense, p_write->>'p_title',
        (p_write->>'p_amount')::bigint, p_write->>'p_currency', p_write->>'p_date', p_write->>'p_payer',
        p_write->>'p_split_mode', v_people, p_write->'p_items', p_write->>'p_category_id', v_now,
        nullif(p_write->'p_extras', 'null'));
    else
      v_result := public.apply_web_expense_edit(v_expense, v_group, v_actor,
        (p_write->>'p_base_split_version')::bigint, p_write->>'p_title', (p_write->>'p_amount')::bigint,
        p_write->>'p_payer', p_write->>'p_split_mode', v_people, v_now, nullif(p_write->'p_more', 'null'));
    end if;
    if (v_result->>'ok')::boolean is not true then raise exception using errcode = 'P0102'; end if;
  exception when sqlstate 'P0102' then
    return v_result;
  end;
  return v_result;
end;
$$;
revoke all on function public.write_web_expense_with_people(jsonb, boolean) from public, anon, authenticated;
grant execute on function public.write_web_expense_with_people(jsonb, boolean) to service_role;

create or replace function public.undo_web_expense_edit(
  p_edit_id text,
  p_group_id text,
  p_actor text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_edit public.web_expense_edits%rowtype;
  v_e public.expenses%rowtype;
  v_b jsonb;
  v_a jsonb;
  v_money_changed boolean;
  v_payer_moved boolean;
  v_tax_moved boolean;
  v_tip_moved boolean;
begin
  if not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  select * into v_edit from public.web_expense_edits where id = p_edit_id and group_id = p_group_id for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  if v_edit.undone_at is not null then return jsonb_build_object('ok', true, 'changed', false); end if;
  select * into v_e from public.expenses where id = v_edit.expense_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  v_b := v_edit.before;
  v_a := v_edit.after;

  if v_e.split_mode = 'ITEMIZED' then
    -- Never the shares: the app re-derives them from claims, and claims made since the edit do not move
    -- split_version, so a snapshot restore would silently drop them. Each money field is restored only if
    -- it still holds what the edit wrote; if one moved since, the whole undo is refused.
    v_payer_moved := (v_b->>'payer') is distinct from (v_a->>'payer');
    v_tax_moved := v_b ? 'tax' and (v_b->>'tax') is distinct from (v_a->>'tax');
    v_tip_moved := v_b ? 'tip' and (v_b->>'tip') is distinct from (v_a->>'tip');
    if (v_payer_moved and (v_b->>'payer' is null or v_e.payer_user_id is distinct from v_a->>'payer'))
       or (v_tax_moved and v_e.tax_subunits <> (v_a->>'tax')::bigint)
       or (v_tip_moved and v_e.tip_subunits <> (v_a->>'tip')::bigint) then
      return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
    end if;
    if v_payer_moved or v_tax_moved or v_tip_moved then
      update public.expenses set
        payer_user_id = case when v_payer_moved then v_b->>'payer' else payer_user_id end,
        payer_outside_name = case when v_payer_moved then null else payer_outside_name end,
        tax_subunits = case when v_tax_moved then (v_b->>'tax')::bigint else tax_subunits end,
        tip_subunits = case when v_tip_moved then (v_b->>'tip')::bigint else tip_subunits end
       where id = v_e.id;
      perform public._reprice_web_bill(v_e.id, p_actor, p_now);
    end if;
  else
    v_money_changed := (v_b - array['title', 'date', 'category']) is distinct from (v_a - array['title', 'date', 'category']);
    if v_money_changed and v_e.split_version <> v_edit.split_version_after then
      return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
    end if;

    if v_money_changed and (v_b->>'payer') is distinct from v_e.payer_user_id and exists (
      select 1 from public.shares s
        join public.settlement_allocations a on a.share_id = s.id
        join public.settlements st on st.id = a.settlement_id
      where s.expense_id = v_e.id and st.deleted_at is null
    ) then
      return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
    end if;
    if v_money_changed then
      perform public._web_write_shares(v_e.id, v_b->'shares', p_now);
      update public.expenses set
        amount_subunits = (v_b->>'amount')::bigint,
        payer_user_id = v_b->>'payer',
        split_mode = v_b->>'split_mode',
        split_version = split_version + 1,
        split_updated_by = p_actor,
        updated_at = greatest(updated_at + 1, p_now),
        row_version = row_version + 1
       where id = v_e.id;
    end if;
  end if;

  -- Zone 1: each field goes back only if nobody has changed it again since.
  if (v_b->>'title') is distinct from (v_a->>'title') and v_e.title = v_a->>'title' then
    update public.expenses set title = v_b->>'title',
      title_updated_at = greatest(coalesce(title_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = v_e.id;
  end if;
  if v_b ? 'date' and (v_b->>'date') is distinct from (v_a->>'date') and v_e.expense_date = v_a->>'date' then
    update public.expenses set expense_date = v_b->>'date',
      date_updated_at = greatest(coalesce(date_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = v_e.id;
  end if;
  if v_b ? 'category' and (v_b->>'category') is distinct from (v_a->>'category')
     and v_e.category_id is not distinct from v_a->>'category' then
    update public.expenses set category_id = v_b->>'category', subcategory_id = null,
      category_updated_at = greatest(coalesce(category_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = v_e.id;
  end if;

  update public.web_expense_edits set undone_at = p_now, undone_by = p_actor where id = p_edit_id;
  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  values (gen_random_uuid()::text, v_e.id, p_group_id, p_actor, 'EDITED', null, p_now);
  return jsonb_build_object('ok', true, 'changed', true);
end;
$$;
revoke all on function public.undo_web_expense_edit(text, text, text, bigint) from public, anon, authenticated;

create or replace function public.web_group_snapshot(p_group_id text, p_user_id text)
returns jsonb
language sql
stable
security definer
set search_path = public
as $$
  with ex as (
    select * from public.expenses
     where group_id = p_group_id and deleted_at is null and status = 'ACTIVE'
     order by expense_date desc, created_at desc limit 500
  ), alloc as (
    select sa.share_id, sum(sa.applied_amount_subunits) as paid
      from public.settlement_allocations sa join public.settlements st on st.id = sa.settlement_id
     where sa.group_id = p_group_id and st.deleted_at is null
     group by sa.share_id
  )
  select jsonb_build_object(
    'members', coalesce((
      select jsonb_agg(jsonb_build_object('userId', u.id, 'name', coalesce(nullif(btrim(u.display_name), ''), 'Someone'),
               'isPlaceholder', u.is_placeholder) order by m.joined_at)
        from public.members m join public.users u on u.id = m.user_id
       where m.group_id = p_group_id and m.status = 'ACTIVE'), '[]'::jsonb),
    'expenses', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', e.id, 'title', e.title, 'date', e.expense_date, 'createdAt', e.created_at,
        'amountSubunits', e.amount_subunits, 'currency', e.currency, 'payerUserId', e.payer_user_id,
        'payerOutsideName', e.payer_outside_name, 'splitMode', e.split_mode, 'categoryId', e.category_id,
        'splitVersion', e.split_version, 'createdBy', e.created_by,
        'taxSubunits', e.tax_subunits, 'tipSubunits', e.tip_subunits,
        'shares', coalesce((
          select jsonb_agg(jsonb_build_object('userId', s.user_id, 'owedSubunits', s.share_owed_subunits,
                   'exactSubunits', s.share_exact_subunits, 'percent', s.share_percentage,
                   'remainingSubunits', case when s.user_id = e.payer_user_id then 0
                                             else s.share_owed_subunits - coalesce(a.paid, 0) end))
            from public.shares s left join alloc a on a.share_id = s.id
           where s.expense_id = e.id and s.deleted_at is null), '[]'::jsonb),
        'participantIds', coalesce((
          select jsonb_agg(bp.user_id) from public.bill_participants bp
           where bp.expense_id = e.id and bp.deleted_at is null), '[]'::jsonb),
        'lineCount', (select count(*) from public.expense_items i where i.expense_id = e.id and i.deleted_at is null),
        'iClaimed', exists (select 1 from public.item_claims c where c.expense_id = e.id and c.user_id = p_user_id and c.deleted_at is null)
                 or exists (select 1 from public.item_shares c where c.expense_id = e.id and c.user_id = p_user_id and c.deleted_at is null),
        'iAmDone', exists (select 1 from public.bill_participants bp where bp.expense_id = e.id and bp.user_id = p_user_id
                             and bp.deleted_at is null and bp.done_at is not null),
        'receipts', coalesce((
          select jsonb_agg(jsonb_build_object('id', r.id, 'url', r.url, 'mimeType', r.mime_type) order by r.created_at)
            from public.receipts r where r.expense_id = e.id and r.deleted_at is null), '[]'::jsonb),
        'comments', coalesce((
          select jsonb_agg(jsonb_build_object('id', c.id, 'userId', c.user_id, 'body', c.body, 'createdAt', c.created_at)
                   order by c.created_at)
            from public.comments c where c.expense_id = e.id and c.deleted_at is null), '[]'::jsonb)
      ) order by e.expense_date desc, e.created_at desc) from ex e), '[]'::jsonb),
    'payments', coalesce((
      select jsonb_agg(jsonb_build_object('id', st.id, 'fromUserId', st.from_user_id, 'toUserId', st.to_user_id,
               'amountSubunits', st.payment_amount_subunits, 'currency', st.payment_currency, 'settledAt', st.settled_at,
               'paymentApp', st.payment_app, 'createdBy', st.created_by,
               'chainId', coalesce(st.original_settlement_id, st.id),
               -- What this payment put on each bill, for a bill's per-person payment history.
               'applied', coalesce((
                 select jsonb_agg(jsonb_build_object('expenseId', sh.expense_id, 'subunits', sa.applied_amount_subunits))
                   from public.settlement_allocations sa join public.shares sh on sh.id = sa.share_id
                  where sa.settlement_id = st.id), '[]'::jsonb),
               'proof', (
                 select jsonb_build_object('id', pp.id, 'url', pp.url, 'uploadedBy', pp.uploaded_by)
                   from public.payment_proofs pp
                  where pp.settlement_id = coalesce(st.original_settlement_id, st.id) and pp.deleted_at is null
                  order by pp.created_at desc limit 1))
               order by st.settled_at desc)
        from (select * from public.settlements where group_id = p_group_id and deleted_at is null
               order by settled_at desc limit 300) st), '[]'::jsonb),
    'edits', coalesce((
      select jsonb_agg(jsonb_build_object('id', w.id, 'expenseId', w.expense_id, 'actorUserId', w.actor_user_id,
               'before', w.before, 'after', w.after, 'createdAt', w.created_at, 'undone', w.undone_at is not null)
               order by w.created_at desc)
        from (select * from public.web_expense_edits where group_id = p_group_id
               order by created_at desc limit 50) w), '[]'::jsonb)
  );
$$;
revoke all on function public.web_group_snapshot(text, text) from public, anon, authenticated;
commit;
