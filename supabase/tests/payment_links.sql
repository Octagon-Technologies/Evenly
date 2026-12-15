-- Netted payments (docs/features/netted-balances.md): the rows of one payment share `link_id`, so this
-- proves the web writer cancels the smaller side in full and never takes more than the difference, that a
-- replay returns the first result, that the other person gets ONE push, that the link cannot be rewritten,
-- and that the guest takes the payment back whole or not at all.
--
-- Same contract as payment_edits.sql: it writes fixtures, asserts, and then ALWAYS raises, so every write
-- rolls back. "PAYMENT LINKS: ALL PASSED" is green; any other message names the first failed check.
do $$
declare
  g text := 'test-pl-' || gen_random_uuid()::text;
  ann text := gen_random_uuid()::text;
  joe text := gen_random_uuid()::text;
  sam text := gen_random_uuid()::text;
  e1 text := gen_random_uuid()::text;  -- Joe paid, Ann owes $20 (oldest)
  e2 text := gen_random_uuid()::text;  -- Joe paid, Ann owes $22
  e3 text := gen_random_uuid()::text;  -- Ann paid, Joe owes $10
  rid uuid := gen_random_uuid();
  r jsonb; again jsonb; v_link text; v_cash text; v_back text; v_text text; v_refused boolean;
  app1 text := gen_random_uuid()::text; app2 text := gen_random_uuid()::text;
begin
  -- Every push this test triggers is captured, not sent.
  create temp table _pushed (body jsonb) on commit drop;
  execute $f$create or replace function public.push_dispatch(p_body jsonb) returns void language sql
    security definer as 'insert into pg_temp._pushed values (p_body)'$f$;

  insert into public.users (id, display_name, created_at, updated_at) values (joe, 'Joe', 1, 1), (sam, 'Sam', 1, 1);
  insert into public.users (id, display_name, is_placeholder, created_at, updated_at) values (ann, 'Ann', true, 1, 1);
  insert into public.groups (id, name, invite_token, created_at, created_by, updated_at) values (g, 'Flat', g, 1, joe, 1);
  insert into public.members (id, group_id, user_id, joined_at, created_at, updated_at) values
    (gen_random_uuid()::text, g, ann, 1, 1, 1), (gen_random_uuid()::text, g, joe, 1, 1, 1), (gen_random_uuid()::text, g, sam, 1, 1, 1);
  insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode,
      payer_user_id, created_by, created_at, updated_at) values
    (e1, g, 'Rent', 4000, 'USD', '2026-12-01', 'EXACT', joe, joe, 1, 1),
    (e2, g, 'Power', 4400, 'USD', '2026-12-02', 'EXACT', joe, joe, 1, 1),
    (e3, g, 'Taxi', 2000, 'USD', '2026-12-03', 'EXACT', ann, joe, 1, 1);
  insert into public.shares (id, expense_id, user_id, share_owed_subunits, created_at, updated_at) values
    (gen_random_uuid()::text, e1, ann, 2000, 1, 1), (gen_random_uuid()::text, e2, ann, 2200, 1, 1),
    (gen_random_uuid()::text, e3, joe, 1000, 1, 1);
  delete from _pushed;

  -- 1 · The difference is the ceiling, and the wrong direction has none.
  r := public.record_web_net_payment_once(g, ann, joe, 'USD', 3201, null, 10, ann, gen_random_uuid());
  if r->>'reason' <> 'ABOVE_CEILING' or (r->>'ceiling')::bigint <> 3200 then raise exception 'FAIL 1a: %', r; end if;
  r := public.record_web_net_payment_once(g, joe, ann, 'USD', 1, null, 10, joe, gen_random_uuid());
  if r->>'reason' <> 'ABOVE_CEILING' or (r->>'ceiling')::bigint <> 0 then raise exception 'FAIL 1b: %', r; end if;
  r := public.record_web_net_payment_once(g, ann, joe, 'USD', 100, null, 10, sam, gen_random_uuid());
  if (r->>'ok')::boolean then raise exception 'FAIL 1c: a third member recorded it'; end if;

  -- 2 · A $5 part payment: Joe's $10 cancels in full, then $15 comes off Ann's oldest bill.
  r := public.record_web_net_payment_once(g, ann, joe, 'USD', 500, 'VENMO', 11, ann, rid);
  if not (r->>'ok')::boolean then raise exception 'FAIL 2a: %', r; end if;
  v_cash := r->>'settlement_id';
  select link_id into v_link from public.settlements where id = v_cash;
  select string_agg(payment_amount_subunits || ':' || coalesce(payment_app, '-'), ',' order by payment_amount_subunits desc)
    into v_text from public.settlements where link_id = v_link and deleted_at is null;
  if v_text is distinct from '1500:VENMO,1000:-' then raise exception 'FAIL 2b: %', v_text; end if;
  select string_agg((sh.expense_id = e1 and public._share_remaining(sh.id) = 500
           or sh.expense_id = e2 and public._share_remaining(sh.id) = 2200
           or sh.expense_id = e3 and public._share_remaining(sh.id) = 0)::text, ',') into v_text
    from (select id, expense_id from public.shares where expense_id in (e1, e2, e3)) sh;
  if v_text <> 'true,true,true' then raise exception 'FAIL 2c: %', v_text; end if;
  again := public.record_web_net_payment_once(g, ann, joe, 'USD', 500, 'VENMO', 12, ann, rid);
  if again is distinct from r then raise exception 'FAIL 2d: a replay gave %', again; end if;
  if (select count(*) from public.settlements where group_id = g) <> 2 then raise exception 'FAIL 2e: a replay wrote rows'; end if;
  again := public.record_web_net_payment_once(g, ann, joe, 'USD', 600, 'VENMO', 12, ann, rid);
  if again->>'reason' <> 'INVALID' then raise exception 'FAIL 2f: %', again; end if;

  -- 3 · One push, to Joe only, with no amount in it.
  if (select count(*) from _pushed) <> 1 then raise exception 'FAIL 3a: % pushes', (select count(*) from _pushed); end if;
  select body->>'title' || '|' || (body->'onlyUserIds')::text into v_text from _pushed;
  if v_text <> 'Ann recorded a payment with you|["' || joe || '"]' then raise exception 'FAIL 3b: %', v_text; end if;

  -- 4 · The link is fixed once written.
  update public.settlements set link_id = 'other' where id = v_cash;
  if (select link_id from public.settlements where id = v_cash) <> v_link then raise exception 'FAIL 4: link rewritten'; end if;

  -- 5 · The guest cannot re-amount one row, sees it marked, and takes it all back at once.
  r := public.edit_web_payment(e1, v_cash, ann, 1000, 13);
  if r->>'reason' <> 'LINKED' then raise exception 'FAIL 5a: %', r; end if;
  if (public.web_bill_payments(e1, ann)->'payments'->0->>'linked')::boolean is not true then raise exception 'FAIL 5b'; end if;
  r := public.edit_web_payment(e1, v_cash, ann, 0, 14);
  if not (r->>'ok')::boolean then raise exception 'FAIL 5c: %', r; end if;
  if exists (select 1 from public.settlements where link_id = v_link and deleted_at is null) then raise exception 'FAIL 5d: a row survived'; end if;
  if (select count(*) from public.expense_history where group_id = g and type = 'SETTLEMENT_REMOVED') <> 2 then
    raise exception 'FAIL 5e: history rows';
  end if;

  -- 6 · The app's rows arrive one request at a time through save_payment, and still push once.
  delete from _pushed;
  perform set_config('request.jwt.claims', json_build_object('sub', joe, 'role', 'authenticated')::text, true);
  select id into v_back from public.shares where expense_id = e3;
  perform public.save_payment(
    jsonb_build_object('id', app1, 'group_id', g, 'from_user_id', joe, 'to_user_id', ann, 'payment_currency', 'USD',
      'payment_amount_subunits', 1000, 'settled_at', 20, 'created_by', joe, 'created_at', 20, 'updated_at', 20, 'link_id', 'L-' || g),
    jsonb_build_array(jsonb_build_object('id', app1 || 'a', 'settlement_id', app1, 'group_id', g, 'share_id', v_back,
      'applied_amount_subunits', 1000, 'applied_currency', 'USD', 'created_at', 20)));
  select id into v_back from public.shares where expense_id = e1;
  perform public.save_payment(
    jsonb_build_object('id', app2, 'group_id', g, 'from_user_id', ann, 'to_user_id', joe, 'payment_currency', 'USD',
      'payment_amount_subunits', 2000, 'settled_at', 20, 'created_by', joe, 'created_at', 20, 'updated_at', 20, 'link_id', 'L-' || g),
    jsonb_build_array(jsonb_build_object('id', app2 || 'a', 'settlement_id', app2, 'group_id', g, 'share_id', v_back,
      'applied_amount_subunits', 2000, 'applied_currency', 'USD', 'created_at', 20)));
  if (select count(*) from public.settlements where link_id = 'L-' || g) <> 2 then raise exception 'FAIL 6a: link not saved'; end if;
  if (select count(*) from _pushed) <> 1 then raise exception 'FAIL 6b: % pushes', (select count(*) from _pushed); end if;
  if (select body->'onlyUserIds'->>0 from _pushed) <> ann then raise exception 'FAIL 6c'; end if;

  -- 7 · Nothing to cancel: one plain payment, no link.
  perform set_config('request.jwt.claims', '', true);
  r := public.record_web_net_payment_once(g, ann, joe, 'USD', 2200, null, 21, ann, gen_random_uuid());
  if (select link_id is not null from public.settlements where id = r->>'settlement_id') then raise exception 'FAIL 7: %', r; end if;

  raise exception 'PAYMENT LINKS: ALL PASSED';
end $$;
