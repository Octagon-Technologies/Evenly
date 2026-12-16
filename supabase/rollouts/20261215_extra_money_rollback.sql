-- Restores the readers and web functions 20261215_extra_money.sql replaced. Redeploy the older web-claim first.
-- The column stays (it is what people paid ahead), and so do `save_payment`, `check_mobile_allocation` and
-- `settlement_party_guard`: the older save_payment writes null into this not-null column, which would stop every
-- phone's payments from syncing. While rolled back the web ignores extra money; nothing is lost.
begin;

create or replace function public._share_remaining(p_share_id text)
returns bigint
language sql
stable
security definer
set search_path = public
as $$
  select sh.share_owed_subunits - coalesce((
    select sum(sa.applied_amount_subunits) from public.settlement_allocations sa
    join public.settlements st on st.id = sa.settlement_id
    where sa.share_id = sh.id and st.deleted_at is null), 0)
  from public.shares sh where sh.id = p_share_id;
$$;
revoke all on function public._share_remaining(text) from public, anon, authenticated;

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

create or replace function public.split_group_back(p_group_id text, p_now bigint)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_now bigint := public._clamp_client_ts(p_now);
  v_sources text[];
  v_src text;
  v_tbl record;
  v_where text;
  v_from text[];   -- the group's ids ...
  v_to text[];     -- ... and the ids they were on this bill
  v_bills text[];
  v_pays text[];
  v_homes text[];  -- names whose own bill this was (guest sessions follow them)
begin
  if v_uid is null then
    raise exception 'split_group_back: sign in first' using errcode = '42501';
  end if;
  if not exists (select 1 from public.members m
                 where m.group_id = p_group_id and m.user_id = v_uid and m.status = 'ACTIVE') then
    return jsonb_build_object('ok', false, 'code', 'NOT_MEMBER');
  end if;
  select array_agg(distinct old_group_id order by old_group_id) into v_sources
    from public.group_merge_bills where new_group_id = p_group_id and undone_at is null;
  if v_sources is null then
    if exists (select 1 from public.groups where id = p_group_id and split_back_at is not null) then
      return jsonb_build_object('ok', true, 'group_id', p_group_id);
    end if;
    return jsonb_build_object('ok', false, 'code', 'NOT_MADE_FROM_BILLS');
  end if;
  perform 1 from public.groups where id = any(v_sources || p_group_id) order by id for update;

  -- Used as a group: an expense that did not come from the bills (deleted ones count), or a payment
  -- (voided ones count) that covered two of them. Either way the option has gone for good.
  if exists (select 1 from public.expenses e
             where e.group_id = p_group_id
               and not exists (select 1 from public.group_merge_bills b
                               where b.new_group_id = p_group_id and b.expense_id = e.id))
     or exists (select 1 from public.settlement_allocations a
                  join public.shares s on s.id = a.share_id
                 where a.group_id = p_group_id
                 group by a.settlement_id having count(distinct s.expense_id) > 1) then
    return jsonb_build_object('ok', false, 'code', 'IN_USE');
  end if;

  -- A later real-account claim has its only active membership here. Also refuse unknown allocation
  -- targets: undo cannot safely decide which source bill, payment history or screenshot owns them.
  if exists (
    select 1 from public.members m
    join public.users u on u.id = m.placeholder_claimed_by and not u.is_placeholder
    join public.group_merges gm on gm.new_group_id = m.group_id and gm.new_user_id = m.user_id
    where m.group_id = p_group_id and gm.undone_at is null
      and m.placeholder_claim_completed_at is not null
      and m.placeholder_claim_completed_at >= gm.merged_at
  ) or exists (
    select 1 from public.group_merge_bills b
    join public.expenses e on e.id = b.expense_id and e.deleted_at is null
    cross join lateral (
      select e.payer_user_id as user_id
      union select sh.user_id from public.shares sh where sh.expense_id = e.id and sh.deleted_at is null
      union select bp.user_id from public.bill_participants bp where bp.expense_id = e.id and bp.deleted_at is null
    ) person
    left join public.group_merges gm on gm.new_group_id = b.new_group_id and gm.old_group_id = b.old_group_id
      and gm.new_user_id = person.user_id and gm.undone_at is null
    where b.new_group_id = p_group_id and b.undone_at is null and person.user_id is not null
      and not exists (
        select 1 from public.members m where m.group_id = b.old_group_id
          and m.user_id = coalesce(gm.old_user_id, person.user_id)
      )
  ) or exists (
    select 1 from public.settlement_allocations a left join public.shares s on s.id = a.share_id
    where a.group_id = p_group_id and s.id is null
  ) then
    return jsonb_build_object('ok', false, 'code', 'IN_USE');
  end if;

  perform set_config('evenly.regroup', '1', true);

  foreach v_src in array v_sources loop
    select coalesce(array_agg(new_user_id), '{}'), coalesce(array_agg(old_user_id), '{}')
      into v_from, v_to
      from public.group_merges
     where new_group_id = p_group_id and old_group_id = v_src and undone_at is null;
    select coalesce(array_agg(old_user_id), '{}') into v_homes
      from public.group_merges
     where new_group_id = p_group_id and old_group_id = v_src and undone_at is null and old_user_id = new_user_id;
    select coalesce(array_agg(expense_id), '{}') into v_bills
      from public.group_merge_bills where new_group_id = p_group_id and old_group_id = v_src and undone_at is null;
    -- Payments go with the single bill they cover.
    select coalesce(array_agg(distinct a.settlement_id), '{}') into v_pays
      from public.settlement_allocations a join public.shares s on s.id = a.share_id
     where a.group_id = p_group_id and s.expense_id = any(v_bills);

    for v_tbl in select * from public._regroup_tables() loop
      v_where := case v_tbl.tbl
        when 'expenses' then 't.id = any($5)'
        when 'shares' then 't.expense_id = any($5)'
        when 'settlements' then 't.id = any($6)'
        when 'settlement_allocations' then 't.group_id = $4 and t.settlement_id = any($6)'
        when 'payment_proofs' then
          't.group_id = $4 and (t.settlement_id = any($6) or t.settlement_id in '
          '(select original_settlement_id from public.settlements where id = any($6)))'
        when 'web_sessions' then 't.group_id = $4 and t.user_id = any($7)'
        else 't.group_id = $4 and t.expense_id = any($5)' end;
      execute format('update public.%I t set %s where %s', v_tbl.tbl,
                     public._regroup_set_clause(v_tbl.tbl, v_tbl.user_cols, v_src, v_now), v_where)
        using v_from, v_to, v_src, p_group_id, v_bills, v_pays, v_homes;
    end loop;

    update public.users
       set placeholder_group_id = v_src, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
     where id = any(v_to);
  end loop;

  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  select gen_random_uuid()::text, b.expense_id, b.old_group_id, v_uid, 'MOVED_BACK', null, v_now
    from public.group_merge_bills b join public.expenses e on e.id = b.expense_id
   where b.new_group_id = p_group_id and b.undone_at is null and e.deleted_at is null;

  update public.group_merges set undone_at = v_now where new_group_id = p_group_id and undone_at is null;
  update public.group_merge_bills set undone_at = v_now where new_group_id = p_group_id and undone_at is null;
  update public.groups
     set merged_into_group_id = null, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
   where id = any(v_sources);
  update public.groups
     set split_back_at = v_now, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
   where id = p_group_id;

  perform set_config('evenly.regroup', '', true);
  return jsonb_build_object('ok', true, 'group_id', p_group_id);
end;
$$;
revoke all on function public.split_group_back(text, bigint) from public, anon;
grant execute on function public.split_group_back(text, bigint) to authenticated;

create or replace function public.identity_offer_cards()
returns jsonb
language plpgsql
stable
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_offer public.identity_offers;
  v_voucher text;
  v_out jsonb := '[]'::jsonb;
  v_owes jsonb;
  v_owed jsonb;
  v_count int;
begin
  if v_uid is null then
    raise exception 'identity_offer_cards: not signed in';
  end if;
  for v_offer in
    select * from public.identity_offers o
     where o.target_user_id = v_uid and o.status = 'PENDING' and o.deleted_at is null
     order by o.created_at
  loop
    continue when public._identity_offerable_group(v_offer.placeholder_user_id) is distinct from v_offer.group_id;
    v_voucher := public._identity_offer_voucher(v_offer);
    continue when v_voucher is null;
    -- What the name owes: its shares on bills someone else paid. What it is owed: others' shares on bills it paid.
    select coalesce(jsonb_object_agg(cur, amt), '{}'::jsonb) into v_owes from (
      select e.currency as cur, sum(public._share_remaining(s.id)) as amt
        from public.shares s join public.expenses e on e.id = s.expense_id
       where e.group_id = v_offer.group_id and e.deleted_at is null and s.deleted_at is null
         and s.user_id = v_offer.placeholder_user_id and e.payer_user_id is distinct from v_offer.placeholder_user_id
       group by e.currency having sum(public._share_remaining(s.id)) > 0) x;
    select coalesce(jsonb_object_agg(cur, amt), '{}'::jsonb) into v_owed from (
      select e.currency as cur, sum(public._share_remaining(s.id)) as amt
        from public.shares s join public.expenses e on e.id = s.expense_id
       where e.group_id = v_offer.group_id and e.deleted_at is null and s.deleted_at is null
         and e.payer_user_id = v_offer.placeholder_user_id and s.user_id <> v_offer.placeholder_user_id
       group by e.currency having sum(public._share_remaining(s.id)) > 0) y;
    select count(distinct e.id) into v_count
      from public.expenses e
      left join public.shares s on s.expense_id = e.id and s.deleted_at is null
     where e.group_id = v_offer.group_id and e.deleted_at is null
       and (e.payer_user_id = v_offer.placeholder_user_id or s.user_id = v_offer.placeholder_user_id);
    v_out := v_out || jsonb_build_array(jsonb_build_object(
      'offer_id', v_offer.id,
      'group_id', v_offer.group_id,
      'group_name', (select g.name from public.groups g where g.id = v_offer.group_id),
      'group_emoji', (select g.emoji from public.groups g where g.id = v_offer.group_id),
      'one_time', (select g.kind = 'quick' from public.groups g where g.id = v_offer.group_id),
      'typed_name', (select u.display_name from public.users u where u.id = v_offer.placeholder_user_id),
      'placeholder_user_id', v_offer.placeholder_user_id,
      'linker_name', (select u.display_name from public.users u where u.id = v_voucher),
      'already_member', exists (select 1 from public.members m where m.group_id = v_offer.group_id
                                  and m.user_id = v_uid and m.status = 'ACTIVE'),
      'expense_count', v_count,
      'owes', v_owes,
      'owed', v_owed));
  end loop;
  return v_out;
end;
$$;
revoke all on function public.identity_offer_cards() from public, anon;
grant execute on function public.identity_offer_cards() to authenticated;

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

drop function if exists public._group_ledger(text);
commit;
notify pgrst, 'reload schema';
