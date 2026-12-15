-- Extra money (docs/features/overpayments.md): a payment above what was owed keeps the rest, the next bill
-- uses it, deleting that bill gives it back, and the person who holds it can pay it back from the web. Also what
-- `save_payment` refuses, and that a build from before the column can still re-send a payment that has some.
--
-- Same contract as payment_links.sql: it writes fixtures, asserts, and then ALWAYS raises, so every write
-- rolls back. "EXTRA MONEY: ALL PASSED" is green; any other message names the first failed check.
do $$
declare
  g text := 'test-xm-' || gen_random_uuid()::text;
  ann text := gen_random_uuid()::text;
  joe text := gen_random_uuid()::text;
  sam text := gen_random_uuid()::text;
  e1 text := gen_random_uuid()::text;  -- Joe paid, Ann owes $20
  e2 text := gen_random_uuid()::text;  -- later: Joe paid, Ann owes $60
  s1 text := gen_random_uuid()::text;
  s2 text := gen_random_uuid()::text;
  p1 text := gen_random_uuid()::text;
  p2 text := gen_random_uuid()::text;
  pay jsonb; allocs jsonb; r jsonb; v text; n bigint; v_refused boolean; v_edit text;
begin
  create temp table _pushed (body jsonb) on commit drop;
  execute $f$create or replace function public.push_dispatch(p_body jsonb) returns void language sql
    security definer as 'insert into pg_temp._pushed values (p_body)'$f$;
  insert into public.users (id, display_name, created_at, updated_at) values (joe, 'Joe', 1, 1), (sam, 'Sam', 1, 1), (ann, 'Ann', 1, 1);
  insert into public.groups (id, name, invite_token, created_at, created_by, updated_at) values (g, 'Flat', g, 1, joe, 1);
  insert into public.members (id, group_id, user_id, joined_at, created_at, updated_at) values
    (gen_random_uuid()::text, g, ann, 1, 1, 1), (gen_random_uuid()::text, g, joe, 1, 1, 1), (gen_random_uuid()::text, g, sam, 1, 1, 1);
  insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode,
      payer_user_id, created_by, created_at, updated_at) values (e1, g, 'Groceries', 4000, 'USD', '2026-12-10', 'EXACT', joe, joe, 1, 1);
  insert into public.shares (id, expense_id, user_id, share_owed_subunits, created_at, updated_at) values (s1, e1, ann, 2000, 1, 1);

  pay := jsonb_build_object('id', p1, 'group_id', g, 'from_user_id', ann, 'to_user_id', joe, 'payment_currency', 'USD',
    'payment_amount_subunits', 10000, 'extra_subunits', 8000, 'settled_at', 5, 'created_by', ann, 'created_at', 5, 'updated_at', 5);
  allocs := jsonb_build_array(jsonb_build_object('id', gen_random_uuid()::text, 'settlement_id', p1, 'group_id', g, 'share_id', s1,
    'applied_amount_subunits', 2000, 'applied_currency', 'USD', 'created_at', 5));

  -- 1 · The parts have to add up, a missing extra is not guessed, and only the two people can pay ahead.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', ann, 'role', 'authenticated')::text, true);
  set local role authenticated;
  v_refused := false;
  begin perform public.save_payment(pay - 'extra_subunits', allocs); exception when check_violation then v_refused := true; end;
  if not v_refused then raise exception 'FAIL 1a: $80 went missing without a word'; end if;
  v_refused := false;
  begin perform public.save_payment(pay || '{"extra_subunits":7000}', allocs); exception when check_violation then v_refused := true; end;
  if not v_refused then raise exception 'FAIL 1b: the parts did not add up'; end if;
  v_refused := false;
  begin perform public.save_payment(pay || '{"extra_subunits":12000}', allocs); exception when check_violation then v_refused := true; end;
  if not v_refused then raise exception 'FAIL 1c: more extra than payment'; end if;
  perform public.save_payment(pay, allocs);
  perform public.save_payment(pay, allocs);
  reset role;
  perform set_config('request.jwt.claims', '', true);
  perform set_config('request.jwt.claims', jsonb_build_object('sub', sam, 'role', 'authenticated')::text, true);
  set local role authenticated;
  v_refused := false;
  begin
    insert into public.settlements (id, group_id, from_user_id, to_user_id, payment_currency, payment_amount_subunits,
      extra_subunits, settled_at, created_by, created_at, updated_at)
    values (gen_random_uuid()::text, g, ann, joe, 'USD', 500, 500, 5, sam, 5, 5);
  exception when insufficient_privilege then v_refused := true; end;
  if not v_refused then raise exception 'FAIL 1d: a third member paid ahead for someone else'; end if;
  reset role;
  perform set_config('request.jwt.claims', '', true);

  -- 2 · Joe owes Ann the $80 back.
  select string_agg(coalesce(expense_id, 'extra') || ':' || remaining, ',' order by remaining) into v from public._group_ledger(g) where remaining > 0;
  if v is distinct from 'extra:8000' then raise exception 'FAIL 2a: %', v; end if;
  select sum(remaining) into n from public._group_ledger(g) where debtor_user_id = joe and creditor_user_id = ann;
  if n <> 8000 then raise exception 'FAIL 2b: %', n; end if;
  r := public.web_group_snapshot(g, ann);
  if r->'extras' is distinct from jsonb_build_array(jsonb_build_object('fromUserId', ann, 'toUserId', joe, 'currency', 'USD', 'leftSubunits', 8000))
    then raise exception 'FAIL 2c: %', r->'extras'; end if;

  -- 3 · The next bill is paid by itself, so there is nothing left on it to pay twice.
  insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode,
      payer_user_id, created_by, created_at, updated_at) values (e2, g, 'Train tickets', 12000, 'USD', '2026-12-18', 'EXACT', joe, joe, 6, 6);
  insert into public.shares (id, expense_id, user_id, share_owed_subunits, created_at, updated_at) values (s2, e2, ann, 6000, 6, 6);
  if public._share_remaining(s2) <> 0 then raise exception 'FAIL 3a: %', public._share_remaining(s2); end if;
  r := public.web_bill_payments(e2, ann);
  if (r->>'remainingSubunits')::bigint <> 0 or (r->>'coveredSubunits')::bigint <> 6000 then raise exception 'FAIL 3b: %', r; end if;
  r := public.record_web_payment(e2, ann, 100, null, 7);
  if r->>'reason' is distinct from 'ABOVE_CEILING' or (r->>'ceiling')::bigint <> 0 then raise exception 'FAIL 3c: %', r; end if;
  select sum(remaining) into n from public._group_ledger(g) where share_id is null;
  if n <> 2000 then raise exception 'FAIL 3d: %', n; end if;

  -- 4 · Deleting that bill gives the money back; deleting the bill that was paid directly does not.
  update public.expenses set deleted_at = 8, updated_at = 8 where id = e2;
  select sum(remaining) into n from public._group_ledger(g);
  if n <> 8000 then raise exception 'FAIL 4a: %', n; end if;
  update public.expenses set deleted_at = 8, updated_at = 8 where id = e1;
  select sum(remaining) into n from public._group_ledger(g);
  if n <> 8000 then raise exception 'FAIL 4b: %', n; end if;
  update public.expenses set deleted_at = null, updated_at = 9 where id = e1;

  -- 5 · Joe gives $30 of it back on the web, and no more than the rest after that.
  r := public.record_web_net_payment_once(g, joe, ann, 'USD', 3000, 'VENMO', 10, joe, gen_random_uuid());
  if not (r->>'ok')::boolean then raise exception 'FAIL 5a: %', r; end if;
  select payment_amount_subunits || ':' || extra_subunits || ':' || (select count(*) from public.settlement_allocations a where a.settlement_id = st.id)
    into v from public.settlements st where id = r->>'settlement_id';
  if v is distinct from '3000:3000:0' then raise exception 'FAIL 5b: %', v; end if;
  r := public.record_web_net_payment_once(g, joe, ann, 'USD', 5001, null, 10, joe, gen_random_uuid());
  if r->>'reason' is distinct from 'ABOVE_CEILING' or (r->>'ceiling')::bigint <> 5000 then raise exception 'FAIL 5c: %', r; end if;
  r := public.record_web_net_payment_once(g, ann, joe, 'USD', 1, null, 10, ann, gen_random_uuid());
  if r->>'reason' is distinct from 'ABOVE_CEILING' then raise exception 'FAIL 5d: %', r; end if;

  -- 6 · A bill's own edit on the web leaves the extra alone.
  r := public.edit_web_payment(e1, p1, ann, 1500, 11);
  if not (r->>'ok')::boolean then raise exception 'FAIL 6a: %', r; end if;
  v_edit := r->>'settlement_id';
  select payment_amount_subunits || ':' || extra_subunits into v from public.settlements where id = v_edit;
  if v is distinct from '9500:8000' then raise exception 'FAIL 6b: %', v; end if;

  -- 7 · A build from before the column re-sends that payment, voided: it lands, and the extra is kept.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', ann, 'role', 'authenticated')::text, true);
  set local role authenticated;
  perform public.save_payment((select to_jsonb(st) - 'extra_subunits' || '{"deleted_at":12,"updated_at":12}' from public.settlements st where id = v_edit),
    (select jsonb_agg(to_jsonb(a)) from public.settlement_allocations a where settlement_id = v_edit));
  update public.settlements set extra_subunits = 0 where id = v_edit;
  reset role;
  perform set_config('request.jwt.claims', '', true);
  if (select extra_subunits from public.settlements where id = v_edit and deleted_at is not null) is distinct from 8000
    then raise exception 'FAIL 7: the extra was lost'; end if;

  -- 8 · A share lowered after it was paid: the rest joins the balance.
  update public.settlements set deleted_at = 13 where group_id = g;
  perform set_config('request.jwt.claims', jsonb_build_object('sub', ann, 'role', 'authenticated')::text, true);
  set local role authenticated;
  perform public.save_payment(pay || jsonb_build_object('id', p2, 'payment_amount_subunits', 2000, 'extra_subunits', 0),
    jsonb_build_array(allocs->0 || jsonb_build_object('id', gen_random_uuid()::text, 'settlement_id', p2)));
  reset role;
  perform set_config('request.jwt.claims', '', true);
  update public.shares set share_owed_subunits = 1500 where id = s1;
  select string_agg(coalesce(expense_id, 'extra') || ':' || debtor_user_id || ':' || remaining, ',') into v from public._group_ledger(g) where remaining > 0;
  if v is distinct from 'extra:' || joe || ':500' then raise exception 'FAIL 8: %', v; end if;

  raise exception 'EXTRA MONEY: ALL PASSED';
end $$;
