-- Netted balances: one payment written as several rows (docs/features/netted-balances.md, O1 + O2).
-- Apply AFTER every 20261213_*.sql file and BEFORE a mobile build or web-claim that knows `link_id`.
-- Extracted from schema.sql. Rollback: 20261215_payment_links_rollback.sql.
begin;

alter table public.settlements add column if not exists link_id text;
create index if not exists settlements_link_idx on public.settlements (link_id) where link_id is not null;

create or replace function public.settlement_party_guard()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
begin
  -- A void is final. An old full-row upsert must never resurrect a corrected payment,
  -- even from one of its parties or with a timestamp ahead of the server clock.
  if tg_op='UPDATE' and old.deleted_at is not null and new.deleted_at is null then
    return old;
  end if;
  -- Which rows make up one payment is fixed when they are written; no later upsert can regroup them.
  if tg_op='UPDATE' then
    new.link_id := old.link_id;
  end if;
  if tg_op='INSERT' and new.deleted_at is null then
    perform pg_advisory_xact_lock(hashtextextended(coalesce(new.original_settlement_id,new.id), 73));
    -- A legacy client may upload a replacement before the root in the same batch.
    if new.original_settlement_id is null and exists (
        select from public.settlements s where s.original_settlement_id=new.id and s.group_id=new.group_id
          and s.deleted_at is null) then
      new.deleted_at := (extract(epoch from clock_timestamp())*1000)::bigint;
      new.updated_at := greatest(new.updated_at+1,new.deleted_at);
    end if;
  end if;
  -- Making a group from one-time bills (or undoing it) re-points a payment's people when it folds two
  -- hand-typed names; it never changes an amount, and its own checks stand in for this one.
  if v_uid is null or current_setting('evenly.regroup', true) = '1' then
    return new;
  end if;
  if tg_op = 'INSERT' then
    -- A replacement is an edit, so it carries the same rule. A brand-new payment does not.
    if new.original_settlement_id is not null and v_uid not in (new.from_user_id, new.to_user_id) then
      raise exception 'only the two people in a payment can change it' using errcode = '42501';
    end if;
    return new;
  end if;
  if (new.payment_amount_subunits is distinct from old.payment_amount_subunits
      or (old.deleted_at is null) <> (new.deleted_at is null)
      or new.payment_currency is distinct from old.payment_currency)
     and v_uid not in (old.from_user_id, old.to_user_id) then
    raise exception 'only the two people in a payment can change it' using errcode = '42501';
  end if;
  if (new.from_user_id is distinct from old.from_user_id or new.to_user_id is distinct from old.to_user_id)
     and v_uid not in (new.from_user_id, new.to_user_id) then
    raise exception 'only the two people in a payment can change it' using errcode = '42501';
  end if;
  return new;
end;
$$;
revoke all on function public.settlement_party_guard() from public, anon, authenticated;

create or replace function public.edit_web_payment(
  p_expense_id text,
  p_settlement_id text,
  p_actor text,
  p_new_amount bigint,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_old public.settlements%rowtype;
  v_share_id text;
  v_here bigint;
  v_others bigint;
  v_room bigint;
  v_new_total bigint;
  v_new_id text := gen_random_uuid()::text;
begin
  select * into v_old from public.settlements where id = p_settlement_id for update;
  if not found or v_old.deleted_at is not null then
    return jsonb_build_object('ok', false, 'reason', 'GONE', 'ceiling', 0);
  end if;
  -- The guest is the one who paid. The person owed corrects it from the app.
  if v_old.from_user_id <> p_actor then
    return jsonb_build_object('ok', false, 'reason', 'NOT_YOURS', 'ceiling', 0);
  end if;
  -- One row of a netted payment has no amount of its own to correct: the other rows cancelled against it.
  -- It can only be taken back whole.
  if v_old.link_id is not null then
    if p_new_amount is distinct from 0 then
      return jsonb_build_object('ok', false, 'reason', 'LINKED', 'ceiling', 0);
    end if;
    perform 1 from public.settlements
     where link_id = v_old.link_id and deleted_at is null
       and ((from_user_id, to_user_id) = (v_old.from_user_id, v_old.to_user_id)
         or (from_user_id, to_user_id) = (v_old.to_user_id, v_old.from_user_id))
     order by id for update;
    with gone as (
      update public.settlements
         set deleted_at = p_now, updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
       where link_id = v_old.link_id and deleted_at is null
         and ((from_user_id, to_user_id) = (v_old.from_user_id, v_old.to_user_id)
           or (from_user_id, to_user_id) = (v_old.to_user_id, v_old.from_user_id))
      returning id, group_id, from_user_id, payment_amount_subunits
    )
    insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
    select gen_random_uuid()::text, b.expense_id, g.group_id, p_actor, 'SETTLEMENT_REMOVED',
           'removed:' || g.payment_amount_subunits || ':' || g.from_user_id, p_now
      from gone g cross join lateral (
        select distinct sh.expense_id from public.settlement_allocations sa join public.shares sh on sh.id = sa.share_id
         where sa.settlement_id = g.id) b;
    return jsonb_build_object('ok', true, 'settlement_id', null);
  end if;
  select sh.id into v_share_id from public.shares sh
   where sh.expense_id = p_expense_id and sh.user_id = v_old.from_user_id and sh.deleted_at is null;
  select coalesce(sum(sa.applied_amount_subunits) filter (where sa.share_id = v_share_id), 0),
         coalesce(sum(sa.applied_amount_subunits) filter (where sa.share_id is distinct from v_share_id), 0)
    into v_here, v_others
    from public.settlement_allocations sa where sa.settlement_id = p_settlement_id;
  if v_share_id is null or v_here = 0 then
    return jsonb_build_object('ok', false, 'reason', 'NOT_COVERED', 'ceiling', 0);
  end if;
  v_room := v_here + greatest(coalesce(public._share_remaining(v_share_id), 0), 0);
  if p_new_amount is null or p_new_amount < 0 or p_new_amount > v_room then
    return jsonb_build_object('ok', false, 'reason', 'ABOVE_CEILING', 'ceiling', v_room);
  end if;
  v_new_total := v_others + p_new_amount;

  update public.settlements
     set deleted_at = p_now, updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
   where id = p_settlement_id;

  if v_new_total > 0 then
    insert into public.settlements (id, group_id, from_user_id, to_user_id, payment_currency,
      payment_amount_subunits, payment_app, deep_link_attempted, deep_link_succeeded, settled_at, notes,
      created_by, created_at, updated_at, original_settlement_id)
    values (v_new_id, v_old.group_id, v_old.from_user_id, v_old.to_user_id, v_old.payment_currency,
      v_new_total, v_old.payment_app, v_old.deep_link_attempted, v_old.deep_link_succeeded, p_now, v_old.notes,
      p_actor, p_now, p_now, coalesce(v_old.original_settlement_id, v_old.id));
    insert into public.settlement_allocations (id, settlement_id, group_id, share_id, applied_amount_subunits,
      applied_currency, fx_rate_used, fx_rate_date, created_at)
    select gen_random_uuid()::text, v_new_id, sa.group_id, sa.share_id,
           case when sa.share_id = v_share_id then p_new_amount else sa.applied_amount_subunits end,
           sa.applied_currency, sa.fx_rate_used, sa.fx_rate_date, p_now
      from public.settlement_allocations sa
     where sa.settlement_id = p_settlement_id
       and (sa.share_id <> v_share_id or p_new_amount > 0);
    insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
    values (gen_random_uuid()::text, p_expense_id, v_old.group_id, p_actor, 'SETTLEMENT_EDITED',
      'edit:' || v_old.payment_amount_subunits || ':' || v_new_total || ':' || v_old.from_user_id || ':' || p_new_amount,
      p_now);
  else
    insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
    values (gen_random_uuid()::text, p_expense_id, v_old.group_id, p_actor, 'SETTLEMENT_REMOVED',
      'removed:' || v_old.payment_amount_subunits || ':' || v_old.from_user_id, p_now);
  end if;
  return jsonb_build_object('ok', true, 'settlement_id', case when v_new_total > 0 then v_new_id end);
end;
$$;
revoke all on function public.edit_web_payment(text, text, text, bigint, bigint) from public, anon, authenticated;

create or replace function public.notify_settlement_inserted()
returns trigger language plpgsql security definer set search_path = public as $$
declare
  v_from  text;
  v_to    text;
  v_group text;
  v_amt   text;
begin
  if new.deleted_at is not null or new.original_settlement_id is not null then
    return new;
  end if;
  if new.link_id is not null then
    -- Rows of one payment can arrive in separate requests; only one may see itself as the first.
    perform pg_advisory_xact_lock(hashtextextended('payment-link:' || new.link_id, 0));
    if exists (select 1 from settlements s where s.link_id = new.link_id and s.id <> new.id) then
      return new;
    end if;
  end if;
  select name into v_group from groups where id = new.group_id and deleted_at is null;
  if v_group is null then
    return new;
  end if;
  select coalesce(nullif(display_name, ''), 'Someone') into v_from from users where id = new.from_user_id;
  select coalesce(nullif(display_name, ''), 'Someone') into v_to   from users where id = new.to_user_id;
  v_amt := push_money(new.payment_amount_subunits, new.payment_currency);

  if new.link_id is not null then
    perform push_dispatch(jsonb_build_object(
      'groupId',     new.group_id,
      'title',       (case when new.created_by = new.to_user_id then v_to else v_from end) || ' recorded a payment with you',
      'body',        'In ' || v_group,
      'onlyUserIds', (select jsonb_agg(u) from unnest(array[new.from_user_id, new.to_user_id]) u
                       where u is distinct from new.created_by),
      'pref',        'payments',
      'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', new.id)
    ));
    return new;
  end if;
  if new.to_user_id is distinct from new.created_by then
    perform push_dispatch(jsonb_build_object(
      'groupId',     new.group_id,
      'title',       coalesce(v_from, 'Someone') || ' paid you ' || v_amt,
      'body',        'In ' || v_group,
      'onlyUserIds', jsonb_build_array(new.to_user_id),
      'pref',        'payments',
      'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', new.id)
    ));
  end if;
  if new.from_user_id is distinct from new.created_by then
    perform push_dispatch(jsonb_build_object(
      'groupId',     new.group_id,
      'title',       coalesce(v_to, 'Someone') || ' recorded your ' || v_amt || ' payment',
      'body',        'In ' || v_group,
      'onlyUserIds', jsonb_build_array(new.from_user_id),
      'pref',        'payments',
      'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', new.id)
    ));
  end if;
  return new;
exception when others then
  raise warning 'notify_settlement_inserted: %', sqlerrm;
  return new;
end $$;
revoke execute on function public.notify_settlement_inserted() from public, anon, authenticated;

create or replace function public.notify_payment_proof_inserted()
returns trigger language plpgsql security definer set search_path = public as $$
declare
  v_st      record;
  v_group   text;
  v_by      text;
  v_other   text;
  v_title   text;
begin
  if new.deleted_at is not null then
    return new;
  end if;
  if exists (select 1 from payment_proofs p where p.settlement_id = new.settlement_id and p.id <> new.id) then
    return new;
  end if;
  select * into v_st from settlements s
   where (s.id = new.settlement_id or s.original_settlement_id = new.settlement_id) and s.deleted_at is null
   order by s.created_at desc limit 1;
  if v_st.id is null then
    return new;
  end if;
  select name into v_group from groups where id = new.group_id and deleted_at is null;
  if v_group is null then
    return new;
  end if;
  select coalesce(nullif(display_name, ''), 'Someone') into v_by from users where id = new.uploaded_by;
  if new.uploaded_by = v_st.from_user_id then
    v_other := v_st.to_user_id;
    v_title := v_by || ' added a screenshot of the ' || push_money(v_st.payment_amount_subunits, v_st.payment_currency)
               || ' they paid you';
  elsif new.uploaded_by = v_st.to_user_id then
    v_other := v_st.from_user_id;
    v_title := v_by || ' added a screenshot of your ' || push_money(v_st.payment_amount_subunits, v_st.payment_currency)
               || ' payment';
  else
    return new;
  end if;
  if v_st.link_id is not null then
    v_title := v_by || ' added a screenshot of a payment with you';
  end if;
  perform push_dispatch(jsonb_build_object(
    'groupId',     new.group_id,
    'title',       v_title,
    'body',        'In ' || v_group,
    'onlyUserIds', jsonb_build_array(v_other),
    'pref',        'payments',
    'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', v_st.id)
  ));
  return new;
exception when others then
  raise warning 'notify_payment_proof_inserted: %', sqlerrm;
  return new;
end $$;
revoke execute on function public.notify_payment_proof_inserted() from public, anon, authenticated;

drop function if exists public.record_web_group_payment(text, text, text, text, bigint, text, bigint, text, text);
create or replace function public.record_web_group_payment(
  p_group_id text,
  p_from text,
  p_to text,
  p_currency text,
  p_amount bigint,
  p_payment_app text,
  p_now bigint,
  p_expense_id text default null,
  p_actor text default null,
  p_link_id text default null
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_total bigint := 0;
  v_left bigint;
  v_id text := gen_random_uuid()::text;
  r record;
  v_apply bigint;
  v_actor text := coalesce(p_actor, p_from);
begin
  if p_from = p_to or not public._web_active_member(p_group_id, p_from) or not public._web_active_member(p_group_id, p_to) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_OWED', 'ceiling', 0);
  end if;
  -- One payment between this pair at a time, so two taps cannot both pass the ceiling check.
  perform pg_advisory_xact_lock(hashtextextended('web-pay:' || p_group_id || ':' || p_from || ':' || p_to, 0));

  -- Serialize an allocation with an edit that changes who is entitled to receive it.
  perform 1 from public.expenses e
    where e.group_id = p_group_id and e.deleted_at is null and e.payer_user_id = p_to
      and e.currency = p_currency and (p_expense_id is null or e.id = p_expense_id)
    order by e.id for update;

  create temp table if not exists _web_pay_out (share_id text, expense_id text, remaining bigint, ord bigint) on commit drop;
  truncate _web_pay_out;
  insert into _web_pay_out
  select s.id, e.id, public._share_remaining(s.id),
         row_number() over (order by e.expense_date, e.id, s.id)
    from public.shares s join public.expenses e on e.id = s.expense_id
   where e.group_id = p_group_id and e.deleted_at is null and s.deleted_at is null
     and e.payer_user_id = p_to and s.user_id = p_from and e.currency = p_currency
     and (p_expense_id is null or e.id = p_expense_id);
  delete from _web_pay_out where remaining <= 0;
  select coalesce(sum(remaining), 0) into v_total from _web_pay_out;

  if p_amount is null or p_amount <= 0 or p_amount > v_total then
    return jsonb_build_object('ok', false, 'reason', 'ABOVE_CEILING', 'ceiling', v_total);
  end if;

  insert into public.settlements (id, group_id, from_user_id, to_user_id, payment_currency,
    payment_amount_subunits, payment_app, deep_link_attempted, settled_at, created_by, created_at, updated_at, link_id)
  values (v_id, p_group_id, p_from, p_to, p_currency, p_amount, p_payment_app, false, p_now, v_actor, p_now, p_now, p_link_id);

  v_left := p_amount;
  for r in select * from _web_pay_out order by ord loop
    exit when v_left <= 0;
    v_apply := least(v_left, r.remaining);
    insert into public.settlement_allocations (id, settlement_id, group_id, share_id, applied_amount_subunits,
      applied_currency, created_at)
    values (gen_random_uuid()::text, v_id, p_group_id, r.share_id, v_apply, p_currency, p_now);
    insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
    values (gen_random_uuid()::text, r.expense_id, p_group_id, v_actor, 'SETTLED', 'amt:' || v_apply, p_now);
    v_left := v_left - v_apply;
  end loop;
  return jsonb_build_object('ok', true, 'settlement_id', v_id);
end;
$$;
revoke all on function public.record_web_group_payment(text, text, text, text, bigint, text, bigint, text, text, text) from public, anon, authenticated;

create or replace function public.record_web_net_payment_once(
  p_group_id text, p_from text, p_to text, p_currency text, p_amount bigint,
  p_payment_app text, p_now bigint, p_actor text, p_request_id uuid
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  -- 'net' keeps a net attempt from replaying a one-bill attempt that reused its request id.
  v_payload jsonb := jsonb_build_array('net', p_from, p_to, p_currency, p_amount, p_payment_app);
  v_previous_payload jsonb;
  v_result jsonb;
  v_back jsonb;
  v_owed bigint;
  v_cancel bigint;
  v_link text;
begin
  if p_request_id is null or p_actor is null or (p_actor <> p_from and p_actor <> p_to) or p_from = p_to
     or not public._web_active_member(p_group_id, p_from) or not public._web_active_member(p_group_id, p_to) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_OWED', 'ceiling', 0);
  end if;

  perform pg_advisory_xact_lock(hashtextextended(
    'web-payment-request:' || p_group_id || ':' || p_actor || ':' || p_request_id::text, 0));
  select payload, result into v_previous_payload, v_result
    from public.web_group_payment_requests
    where group_id = p_group_id and actor_id = p_actor and request_id = p_request_id;
  if found then
    if v_previous_payload is distinct from v_payload then
      return jsonb_build_object('ok', false, 'reason', 'INVALID',
        'detail', 'This payment attempt already recorded a different amount or recipient');
    end if;
    return v_result;
  end if;

  -- Both directions, in an order that does not depend on who is paying, so two people settling with each
  -- other at once wait instead of deadlocking.
  perform pg_advisory_xact_lock(hashtextextended(
    'web-pay:' || p_group_id || ':' || least(p_from, p_to) || ':' || greatest(p_from, p_to), 0));
  perform pg_advisory_xact_lock(hashtextextended(
    'web-pay:' || p_group_id || ':' || greatest(p_from, p_to) || ':' || least(p_from, p_to), 0));
  perform 1 from public.expenses e
    where e.group_id = p_group_id and e.deleted_at is null and e.payer_user_id in (p_from, p_to)
      and e.currency = p_currency
    order by e.id for update;

  select coalesce(sum(r.remaining) filter (where r.debtor = p_from), 0),
         coalesce(sum(r.remaining) filter (where r.debtor = p_to), 0)
    into v_owed, v_cancel
    from (
      select s.user_id as debtor, greatest(public._share_remaining(s.id), 0) as remaining
        from public.shares s join public.expenses e on e.id = s.expense_id
       where e.group_id = p_group_id and e.deleted_at is null and s.deleted_at is null and e.currency = p_currency
         and ((s.user_id = p_from and e.payer_user_id = p_to) or (s.user_id = p_to and e.payer_user_id = p_from))
    ) r;
  if p_amount is null or p_amount <= 0 or p_amount > v_owed - v_cancel then
    return jsonb_build_object('ok', false, 'reason', 'ABOVE_CEILING', 'ceiling', greatest(v_owed - v_cancel, 0));
  end if;

  if v_cancel > 0 then
    v_link := gen_random_uuid()::text;
  end if;
  v_result := public.record_web_group_payment(
    p_group_id, p_from, p_to, p_currency, p_amount + v_cancel, p_payment_app, p_now, null, p_actor, v_link);
  if not (v_result->>'ok')::boolean then
    raise exception 'record_web_net_payment_once: refused after its own check (%)', v_result;
  end if;
  if v_cancel > 0 then
    v_back := public.record_web_group_payment(
      p_group_id, p_to, p_from, p_currency, v_cancel, null, p_now, null, p_actor, v_link);
    if not (v_back->>'ok')::boolean then
      raise exception 'record_web_net_payment_once: cancel-out refused (%)', v_back;
    end if;
  end if;
  insert into public.web_group_payment_requests (group_id, actor_id, request_id, payload, result)
  values (p_group_id, p_actor, p_request_id, v_payload, v_result);
  return v_result;
end;
$$;
revoke all on function public.record_web_net_payment_once(text, text, text, text, bigint, text, bigint, text, uuid)
  from public, anon, authenticated;
grant execute on function public.record_web_net_payment_once(text, text, text, text, bigint, text, bigint, text, uuid)
  to service_role;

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
     order by expense_date desc, created_at desc, id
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
               'chainId', coalesce(st.original_settlement_id, st.id), 'linkId', st.link_id,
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
               order by settled_at desc, id) st), '[]'::jsonb),
    'edits', coalesce((
      select jsonb_agg(jsonb_build_object('id', w.id, 'expenseId', w.expense_id, 'actorUserId', w.actor_user_id,
               'before', w.before, 'after', w.after, 'createdAt', w.created_at, 'undone', w.undone_at is not null)
               order by w.created_at desc)
        from (select * from public.web_expense_edits where group_id = p_group_id
               order by created_at desc limit 50) w), '[]'::jsonb)
  );
$$;
revoke all on function public.web_group_snapshot(text, text) from public, anon, authenticated;

create or replace function public.web_bill_payments(p_expense_id text,p_user_id text)
returns jsonb language sql stable set search_path = pg_catalog, public as $$
  select jsonb_build_object(
    'owedSubunits', s.share_owed_subunits,
    'remainingSubunits', greatest(s.share_owed_subunits-coalesce(sum(a.applied_amount_subunits)
      filter (where st.id is not null),0),0),
    'payments', coalesce(jsonb_agg(jsonb_build_object(
      'id', st.id, 'amountSubunits', st.payment_amount_subunits,
      'hereSubunits', a.applied_amount_subunits, 'app', st.payment_app, 'settledAt', st.settled_at,
      'linked', st.link_id is not null
    ) order by st.settled_at desc, st.id) filter (where st.from_user_id=p_user_id),'[]'::jsonb)
  )
  from public.shares s
  left join public.settlement_allocations a on a.share_id=s.id
  left join public.settlements st on st.id=a.settlement_id and st.deleted_at is null
  where s.expense_id=p_expense_id and s.user_id=p_user_id and s.deleted_at is null
  group by s.id
$$;
revoke all on function public.web_bill_payments(text,text) from public, anon, authenticated;
grant execute on function public.web_bill_payments(text,text) to service_role;

commit;
notify pgrst, 'reload schema';
