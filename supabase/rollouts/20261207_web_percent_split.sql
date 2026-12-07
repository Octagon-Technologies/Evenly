-- Web add/edit by Percentage (2026-12-07). Extracted from schema.sql; apply before the web-claim function
-- that sends PERCENT. Rollback: 20261207_web_percent_split_rollback.sql.
begin;
drop function if exists public._web_desired_shares(text, bigint, text, jsonb);
create or replace function public._web_desired_shares(
  p_group_id text, p_amount bigint, p_split_mode text, p_people jsonb
) returns table (user_id text, owed bigint, exact bigint, percent double precision)
language plpgsql
stable
security definer
set search_path = public
as $$
declare
  v_ids text[];
  v_sum bigint;
begin
  select array_agg(p->>'user_id') into v_ids from jsonb_array_elements(coalesce(p_people, '[]'::jsonb)) p;
  if v_ids is null or array_length(v_ids, 1) = 0 then raise exception 'web expense: nobody to split with'; end if;
  if (select count(distinct x) from unnest(v_ids) x) <> array_length(v_ids, 1) then raise exception 'web expense: a person is listed twice'; end if;
  if exists (select 1 from unnest(v_ids) x where not public._web_active_member(p_group_id, x)) then
    raise exception 'web expense: everyone in the split must be in the group';
  end if;
  if p_split_mode = 'EVEN' then
    return query select s.user_id, s.owed, null::bigint, null::double precision from public._web_even_split(p_amount, v_ids) s;
  elsif p_split_mode = 'EXACT' then
    select sum((p->>'exact')::bigint) into v_sum from jsonb_array_elements(p_people) p;
    if exists (select 1 from jsonb_array_elements(p_people) p where coalesce((p->>'exact')::bigint, -1) < 0) or v_sum <> p_amount then
      raise exception 'web expense: exact amounts must add up to the total';
    end if;
    return query select p->>'user_id', (p->>'exact')::bigint, (p->>'exact')::bigint, null::double precision
      from jsonb_array_elements(p_people) p;
  elsif p_split_mode = 'PERCENT' then
    if exists (select 1 from jsonb_array_elements(p_people) p
               where jsonb_typeof(p->'percent') is distinct from 'number' or (p->>'percent')::numeric < 0) then
      raise exception 'web expense: every person needs a percentage';
    end if;
    select sum(round((p->>'percent')::numeric * 10000)) into v_sum from jsonb_array_elements(p_people) p;
    if v_sum <> 1000000 then raise exception 'web expense: the percentages must add up to 100'; end if;
    return query
      with w as (
        select p->>'user_id' as uid, (p->>'percent')::double precision as pct,
               round((p->>'percent')::numeric * 10000) as wt
          from jsonb_array_elements(p_people) p
      ), b as (
        select uid, pct, div(p_amount::numeric * wt, 1000000) as base, mod(p_amount::numeric * wt, 1000000) as frac from w
      ), r as (
        select uid, pct, base, row_number() over (order by frac desc, uid collate "C") as rn,
               p_amount - sum(base) over () as leftover
          from b
      )
      select r.uid, (r.base + case when r.rn <= r.leftover then 1 else 0 end)::bigint, null::bigint, r.pct from r;
  else
    raise exception 'web expense: unsupported split mode %', p_split_mode;
  end if;
end;
$$;
revoke all on function public._web_desired_shares(text, bigint, text, jsonb) from public, anon, authenticated;

create or replace function public.create_web_expense(
  p_group_id text,
  p_actor text,
  p_expense_id text,
  p_title text,
  p_amount bigint,
  p_currency text,
  p_date text,
  p_payer text,
  p_split_mode text,
  p_people jsonb,
  p_items jsonb,
  p_category_id text,
  p_now bigint,
  p_extras jsonb default null
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_title text := left(btrim(coalesce(p_title, '')), 80);
  v_amount bigint := p_amount;
  i record;
  v_sort int := 0;
  v_tax bigint := 0;
  v_tip bigint := 0;
  v_gratuity bigint := 0;
  v_discount bigint := 0;
  v_other bigint := 0;
begin
  if not public._web_active_member(p_group_id, p_actor) or not public._web_active_member(p_group_id, p_payer) then
    raise exception 'web expense: payer and author must be in the group';
  end if;
  if v_title = '' then raise exception 'web expense: title required'; end if;
  if p_currency !~ '^[A-Z]{3}$' then raise exception 'web expense: bad currency'; end if;
  if p_date !~ '^\d{4}-\d{2}-\d{2}$' then raise exception 'web expense: bad date'; end if;

  if p_split_mode = 'ITEMIZED' then
    if jsonb_array_length(coalesce(p_items, '[]'::jsonb)) = 0 then raise exception 'web expense: add at least one line'; end if;
    if jsonb_array_length(p_items) > 200 then raise exception 'web expense: too many lines'; end if;
    select sum((x->>'line_total')::bigint) into v_amount from jsonb_array_elements(p_items) x;
    if p_extras is not null then
      v_tax := coalesce((p_extras->>'tax')::bigint, 0);
      v_tip := coalesce((p_extras->>'tip')::bigint, 0);
      v_gratuity := coalesce((p_extras->>'gratuity')::bigint, 0);
      v_discount := coalesce((p_extras->>'discount')::bigint, 0);
      v_other := coalesce((p_extras->>'other')::bigint, 0);
      if least(v_tax, v_tip, v_gratuity, v_discount, v_other) < 0 then
        raise exception 'web expense: tax, tip and discount cannot be negative';
      end if;
      v_amount := v_amount + v_tax + v_tip + v_gratuity + v_other - v_discount;
    end if;
    if exists (select 1 from jsonb_array_elements(p_items) x
               where coalesce((x->>'line_total')::bigint, -1) < 0 or coalesce((x->>'quantity')::int, 0) < 1
                  or btrim(coalesce(x->>'label', '')) = '') then
      raise exception 'web expense: every line needs a name, a quantity and a price';
    end if;
  end if;
  if v_amount is null or v_amount <= 0 then raise exception 'web expense: amount must be above zero'; end if;

  insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, payer_user_id,
    split_mode, category_id, created_by, created_at, updated_at, title_updated_at, date_updated_at,
    category_updated_at, split_version, split_updated_by,
    tax_subunits, tip_subunits, gratuity_subunits, discount_subunits, other_charges_subunits)
  values (p_expense_id, p_group_id, v_title, v_amount, p_currency, p_date, p_payer,
    p_split_mode, p_category_id, p_actor, p_now, p_now, p_now, p_now, p_now, 1, p_actor,
    v_tax, v_tip, v_gratuity, v_discount, v_other);

  if p_split_mode = 'ITEMIZED' then
    for i in select x from jsonb_array_elements(p_items) x loop
      insert into public.expense_items (id, expense_id, group_id, label, quantity, unit_price_subunits,
        line_total_subunits, sort_order, created_at, updated_at)
      values (gen_random_uuid()::text, p_expense_id, p_group_id, left(btrim(i.x->>'label'), 80),
        (i.x->>'quantity')::int, round((i.x->>'line_total')::numeric / (i.x->>'quantity')::int)::bigint,
        (i.x->>'line_total')::bigint, v_sort, p_now, p_now);
      v_sort := v_sort + 1;
    end loop;
    insert into public.bill_participants (id, expense_id, group_id, user_id, created_at, updated_at)
    select gen_random_uuid()::text, p_expense_id, p_group_id, u, p_now, p_now
      from (select distinct p->>'user_id' as u from jsonb_array_elements(coalesce(p_people, '[]'::jsonb)) p
            union select p_payer) d
     where public._web_active_member(p_group_id, u);
  else
    insert into public.shares (id, expense_id, user_id, share_owed_subunits, remaining_subunits,
      share_exact_subunits, share_percentage, created_at, updated_at)
    select gen_random_uuid()::text, p_expense_id, d.user_id, d.owed, d.owed, d.exact, d.percent, p_now, p_now
      from public._web_desired_shares(p_group_id, v_amount, p_split_mode, p_people) d;
  end if;

  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  values (gen_random_uuid()::text, p_expense_id, p_group_id, p_actor, 'CREATED', null, p_now);
  return jsonb_build_object('ok', true, 'expense_id', p_expense_id, 'amount_subunits', v_amount);
end;
$$;
revoke all on function public.create_web_expense(text, text, text, text, bigint, text, text, text, text, jsonb, jsonb, text, bigint, jsonb) from public, anon, authenticated;

create or replace function public._web_expense_state(p_expense_id text)
returns jsonb
language sql
stable
security definer
set search_path = public
as $$
  select jsonb_build_object(
    'title', e.title, 'amount', e.amount_subunits, 'payer', e.payer_user_id, 'split_mode', e.split_mode,
    'shares', coalesce((select jsonb_agg(jsonb_build_object('id', s.id, 'user_id', s.user_id,
                 'owed', s.share_owed_subunits, 'exact', s.share_exact_subunits, 'percent', s.share_percentage) order by s.user_id)
               from public.shares s where s.expense_id = e.id and s.deleted_at is null), '[]'::jsonb))
  from public.expenses e where e.id = p_expense_id;
$$;
revoke all on function public._web_expense_state(text) from public, anon, authenticated;

create or replace function public._web_write_shares(p_expense_id text, p_shares jsonb, p_now bigint)
returns void
language plpgsql
security definer
set search_path = public
as $$
declare
  d record;
  v_existing text;
begin
  update public.shares set deleted_at = p_now, updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
   where expense_id = p_expense_id and deleted_at is null
     and user_id not in (select x->>'user_id' from jsonb_array_elements(p_shares) x);
  for d in select x->>'id' as id, x->>'user_id' as user_id, (x->>'owed')::bigint as owed,
                  (x->>'exact')::bigint as exact, (x->>'percent')::double precision as percent
             from jsonb_array_elements(p_shares) x loop
    select id into v_existing from public.shares
     where expense_id = p_expense_id and user_id = d.user_id and deleted_at is null;
    if v_existing is null and d.id is not null then
      select id into v_existing from public.shares where id = d.id and expense_id = p_expense_id and user_id = d.user_id;
    end if;
    if v_existing is not null then
      update public.shares set share_owed_subunits = d.owed, share_exact_subunits = d.exact,
        share_units = null, share_percentage = d.percent, deleted_at = null,
        updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
       where id = v_existing;
    else
      insert into public.shares (id, expense_id, user_id, share_owed_subunits, remaining_subunits,
        share_exact_subunits, share_percentage, created_at, updated_at)
      values (gen_random_uuid()::text, p_expense_id, d.user_id, d.owed, d.owed, d.exact, d.percent, p_now, p_now);
    end if;
  end loop;
end;
$$;
revoke all on function public._web_write_shares(text, jsonb, bigint) from public, anon, authenticated;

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
  p_now bigint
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
  v_money boolean := p_amount is not null or p_payer is not null or p_people is not null;
  v_desired jsonb;
  v_edit_id text := gen_random_uuid()::text;
  v_actor_name text;
  v_payer text;
begin
  if not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  select * into v_e from public.expenses where id = p_expense_id and group_id = p_group_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  if v_e.split_mode not in ('EVEN', 'EXACT', 'PERCENT') or (p_split_mode is not null and p_split_mode not in ('EVEN', 'EXACT', 'PERCENT')) then
    return jsonb_build_object('ok', false, 'reason', 'UNSUPPORTED');
  end if;
  if v_money and p_base_split_version is distinct from v_e.split_version then
    return jsonb_build_object('ok', false, 'reason', 'STALE', 'split_version', v_e.split_version);
  end if;
  if v_money and p_payer is not null and not public._web_active_member(p_group_id, p_payer) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;

  -- Existing allocations are for the original recipient. Changing the payer cannot move that credit.
  if p_payer is not null and p_payer is distinct from v_e.payer_user_id and exists (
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

  if v_money then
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
revoke all on function public.apply_web_expense_edit(text, text, text, bigint, text, bigint, text, text, jsonb, bigint) from public, anon, authenticated;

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
