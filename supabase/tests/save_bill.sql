-- save_bill (one bill, one round trip): a brand-new one-time split lands with its link in one call, a
-- second call returns the same link, a turned-off link stays off, and an outsider or a mismatched actor
-- writes nothing. Same shape as membership_guard.sql: needs the schema with the hosted grants, writes
-- fixtures, asserts, and ALWAYS raises so every write rolls back. "SAVE BILL: ALL PASSED" is green.
begin;

create temp table fails (at timestamptz default clock_timestamp(), c text);
create temp table ctx (k text primary key, v text);
grant insert, select on fails to authenticated;
grant insert, select, update on ctx to authenticated;

insert into public.users (id, display_name, created_at, updated_at, is_placeholder) values
  ('00000000-0000-4000-8000-0000000005a1', 'Alice', 1, 1, false),
  ('00000000-0000-4000-8000-0000000005c1', 'Carol', 1, 1, false);

set local role authenticated;

-- S1 · A saves a brand-new one-time split (group, both member rows, the friend's placeholder row, the
-- expense, one item, both participants) and asks for the link, in one call.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000005a1","role":"authenticated"}', true);
do $$ declare r jsonb; begin
  r := public.save_bill(
    p_actor => '00000000-0000-4000-8000-0000000005a1',
    p_expense_id => 'sb-e1',
    p_now => 1000,
    p_mint_link => true,
    p_users => '[{"id":"sb-p1","display_name":"Ben","created_at":10,"updated_at":10,"is_placeholder":true,"placeholder_group_id":"sb-g1"}]',
    p_groups => '[{"id":"sb-g1","name":"Quick split","invite_token":"sb-tok-g1","created_at":10,"created_by":"00000000-0000-4000-8000-0000000005a1","updated_at":10}]',
    p_members => '[{"id":"sb-m-p1","group_id":"sb-g1","user_id":"sb-p1","status":"ACTIVE","joined_at":10,"created_at":10,"updated_at":10},
                   {"id":"sb-m-a","group_id":"sb-g1","user_id":"00000000-0000-4000-8000-0000000005a1","status":"ACTIVE","is_admin":true,"joined_at":10,"created_at":10,"updated_at":10}]',
    p_expense => '{"id":"sb-e1","group_id":"sb-g1","title":"Dinner","amount_subunits":2000,"currency":"USD","expense_date":"2026-12-07","split_mode":"ITEMIZED","created_by":"00000000-0000-4000-8000-0000000005a1","created_at":10,"updated_at":10,"split_version":1,"row_version":1}',
    p_base_split_version => 1,
    p_items => '[{"id":"sb-i1","expense_id":"sb-e1","group_id":"sb-g1","label":"Pasta","quantity":1,"unit_price_subunits":2000,"sort_order":0,"created_at":10,"updated_at":10}]',
    p_participants => '[{"id":"sb-e1__a","expense_id":"sb-e1","group_id":"sb-g1","user_id":"00000000-0000-4000-8000-0000000005a1","created_at":10,"updated_at":10},
                        {"id":"sb-e1__p1","expense_id":"sb-e1","group_id":"sb-g1","user_id":"sb-p1","created_at":10,"updated_at":10}]');
  if r->'expense'->>'status' is distinct from 'created' then insert into fails (c) values ('S1: expense not created: ' || r); end if;
  if r->'link'->>'token' is null then insert into fails (c) values ('S1: no link token: ' || r); end if;
  if (r->'link'->>'created_at')::bigint is distinct from 1000 then insert into fails (c) values ('S1: created_at: ' || r); end if;
  insert into ctx values ('token', r->'link'->>'token');
  if (select count(*) from public.expense_items where id = 'sb-i1') <> 1
     or (select count(*) from public.bill_participants where expense_id = 'sb-e1') <> 2
     or (select count(*) from public.members where group_id = 'sb-g1') <> 2 then
    insert into fails (c) values ('S1: bill rows missing');
  end if;
exception when others then insert into fails (c) values ('S1: raised: ' || sqlerrm);
end $$;

-- S2 · A second call with nothing new to send hands back the same link and mints nothing.
do $$ declare r jsonb; begin
  r := public.save_bill(p_actor => '00000000-0000-4000-8000-0000000005a1', p_expense_id => 'sb-e1', p_now => 2000, p_mint_link => true);
  if r->'expense' <> 'null'::jsonb then insert into fails (c) values ('S2: expense merged without a payload'); end if;
  if r->'link'->>'token' is distinct from (select v from ctx where k = 'token') then
    insert into fails (c) values ('S2: a different token: ' || r);
  end if;
  if (r->'link'->>'created_at')::bigint is distinct from 1000 then insert into fails (c) values ('S2: created_at moved: ' || r); end if;
exception when others then insert into fails (c) values ('S2: raised: ' || sqlerrm);
end $$;

-- S3 · Once turned off, the link stays off: no token, the revoke stamp, no new live link.
do $$ declare r jsonb; begin
  perform public.revoke_web_bill_link('sb-e1', '00000000-0000-4000-8000-0000000005a1', 3000);
  r := public.save_bill(p_actor => '00000000-0000-4000-8000-0000000005a1', p_expense_id => 'sb-e1', p_now => 4000, p_mint_link => true);
  if r->'link'->>'token' is not null or r->'link'->>'revoked_at' is null then
    insert into fails (c) values ('S3: a revoked link came back live: ' || r);
  end if;
exception when others then insert into fails (c) values ('S3: raised: ' || sqlerrm);
end $$;

-- S4 · Acting as someone else is refused before anything is written.
do $$ begin
  perform public.save_bill(p_actor => '00000000-0000-4000-8000-0000000005c1', p_expense_id => 'sb-e1', p_now => 5000,
    p_items => '[{"id":"sb-i-x","expense_id":"sb-e1","group_id":"sb-g1","label":"Forged","quantity":1,"unit_price_subunits":1,"sort_order":1,"created_at":10,"updated_at":10}]');
  insert into fails (c) values ('S4: a mismatched actor was accepted');
exception when others then null;
end $$;

-- S5 · An outsider is refused, and the whole call rolls back (no item, no link).
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000005c1","role":"authenticated"}', true);
do $$ begin
  perform public.save_bill(p_actor => '00000000-0000-4000-8000-0000000005c1', p_expense_id => 'sb-e1', p_now => 6000, p_mint_link => true,
    p_items => '[{"id":"sb-i-c","expense_id":"sb-e1","group_id":"sb-g1","label":"Forged","quantity":1,"unit_price_subunits":1,"sort_order":1,"created_at":10,"updated_at":10}]');
  insert into fails (c) values ('S5: an outsider was accepted');
exception when others then null;
end $$;

reset role;
do $$ begin
  if exists (select 1 from public.expense_items where id in ('sb-i-x', 'sb-i-c')) then
    insert into fails (c) values ('S4/S5: a refused call left an item behind');
  end if;
  if (select count(*) from public.web_bill_links where expense_id = 'sb-e1' and revoked_at is null) <> 0 then
    insert into fails (c) values ('S3/S5: a live link exists after the revoke');
  end if;
end $$;

do $$ declare v text; n int; begin
  select count(*) into n from fails;
  select c into v from fails order by at limit 1;
  if n = 0 then raise exception 'SAVE BILL: ALL PASSED'; end if;
  raise exception 'SAVE BILL: % FAILED, first: %', n, v;
end $$;
rollback;
