-- Too many servings after a quantity drop (Session 06, option C). A line with more servings than its
-- quantity is held out of the money while the rest of the bill stays payable; set_web_item_servings
-- refuses stale writes, writes that add a serving past the quantity, and anything but a take-off while
-- a line is over; Undo puts one serving back; "Make it N again" and its Undo are stale-checked too; an
-- older five-argument caller still works on a normal line.
-- psql -Xv ON_ERROR_STOP=1 -f supabase/tests/serving_reconciliation.sql
-- Writes fixtures, asserts, and ALWAYS raises so every write rolls back. "SERVING RECONCILIATION: ALL PASSED" is green.
begin;

create temp table fails (c text);
create temp table t (k text primary key, v text);

-- Juice 3 x 500, Rice 1 x 1000, Wine 3 x 300; tax 250, an EVEN tip of 400. Four people on the bill.
insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode, created_by,
    created_at, updated_at, tax_subunits, tip_subunits, tip_split_mode)
  values ('sr-e', 'sr-g', 'Lunch', 4050, 'USD', '2026-12-22', 'ITEMIZED', 'a', 1, 1, 250, 400, 'EVEN');
insert into public.expense_items (id, expense_id, group_id, label, quantity, unit_price_subunits, line_total_subunits, sort_order, created_at, updated_at) values
  ('sr-juice', 'sr-e', 'sr-g', 'Passion Juice', 3, 500, 1500, 0, 1, 1),
  ('sr-rice',  'sr-e', 'sr-g', 'Rice',          1, 1000, 1000, 1, 1, 1),
  ('sr-wine',  'sr-e', 'sr-g', 'Wine',          3, 300,  900, 2, 1, 1);
insert into public.bill_participants (id, expense_id, group_id, user_id, created_at, updated_at) values
  ('sr-e__a', 'sr-e', 'sr-g', 'a', 1, 1), ('sr-e__b', 'sr-e', 'sr-g', 'b', 1, 1),
  ('sr-e__c', 'sr-e', 'sr-g', 'c', 1, 1), ('sr-e__d', 'sr-e', 'sr-g', 'd', 1, 1);

create function pg_temp.live(p_item text) returns text language sql as $$
  select coalesce(string_agg(portion_id || ':' || user_id, ',' order by portion_id, user_id), '')
  from public.item_shares where item_id = p_item and deleted_at is null
$$;
create function pg_temp.owed() returns jsonb language sql as $$
  select coalesce(jsonb_object_agg(user_id, share_owed_subunits), '{}'::jsonb)
  from public.shares where expense_id = 'sr-e' and deleted_at is null
$$;
create function pg_temp.fail(p text) returns void language sql as $$ insert into fails values (p) $$;

-- R0 · A new client assigns from an empty sheet (expected = what it showed). Fully assigned: everyone,
-- d included, carries an even tip slice.
do $$ declare r jsonb; begin
  r := public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["b"],["c"]]', 'a', 10, '[[],[],[]]', 3);
  if r->>'ok' <> 'true' then perform pg_temp.fail('R0: juice refused: ' || r::text); end if;
  perform public.set_web_item_servings('sr-e', 'sr-rice', '[["a"]]', 'a', 11, '[]', 1);
  perform public.set_web_item_servings('sr-e', 'sr-wine', '[["a","b"],["c"],["d"]]', 'a', 12, '[]', 3);
  if pg_temp.owed() is distinct from '{"a":1871,"b":798,"c":959,"d":422}'::jsonb then
    perform pg_temp.fail('R0: wrong shares ' || pg_temp.owed()::text);
  end if;
exception when others then perform pg_temp.fail('R0: raised: ' || sqlerrm);
end $$;

-- R1 · Quantity 3 -> 2 on Juice and Wine (web REQUANTITY keeps per-unit). Every serving stays; only those
-- two lines are held, Rice and the extras stay payable. Rice 1000 of 2600 items: tax 250 * 1000/2600 = 96,
-- tip only for people holding a charged line (the bill is not fully assigned).
do $$ declare r jsonb; begin
  perform public.apply_web_bill_edit('sr-e', 'sr-g', 'REQUANTITY', 'sr-juice', null, 2, null, 'b', 20);
  perform public.apply_web_bill_edit('sr-e', 'sr-g', 'REQUANTITY', 'sr-wine', null, 2, null, 'b', 21);
  if pg_temp.live('sr-juice') <> 'sr-juice__slot0:a,sr-juice__slot1:b,sr-juice__slot2:c' then
    perform pg_temp.fail('R1: a quantity drop touched the servings: ' || pg_temp.live('sr-juice'));
  end if;
  r := private.itemized_split('sr-e');
  if (r->>'invalid')::boolean then perform pg_temp.fail('R1: over line still invalidates the bill'); end if;
  if pg_temp.owed() is distinct from '{"a":1196}'::jsonb or r->'owed' is distinct from '{"a":1196}'::jsonb then
    perform pg_temp.fail('R1: over lines not held alone: ' || pg_temp.owed()::text || ' split ' || (r->'owed')::text);
  end if;
exception when others then perform pg_temp.fail('R1: raised: ' || sqlerrm);
end $$;

insert into t select 'juice_stamp', max(updated_at)::text from public.item_shares where item_id = 'sr-juice';

-- R2 · Stale writes change nothing: wrong servings, wrong quantity, and an older caller (no expected
-- servings) on an over line, whose sheet would have shown only two of the three.
do $$ declare r jsonb; begin
  r := public.set_web_item_servings('sr-e', 'sr-juice', '[["a"]]', 'a', 30, '[["a"],["b"]]', 2);
  if r->>'reason' is distinct from 'STALE' or r->'servings' <> '[["a"],["b"],["c"]]'::jsonb or (r->>'quantity')::int <> 2 then
    perform pg_temp.fail('R2: wrong servings not stale: ' || r::text);
  end if;
  r := public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["b"]]', 'a', 31, '[["c"],["a"],["b"]]', 3);
  if r->>'reason' is distinct from 'STALE' then perform pg_temp.fail('R2: wrong quantity not stale: ' || r::text); end if;
  r := public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["b"]]', 'a', 32);
  if r->>'reason' is distinct from 'STALE' then perform pg_temp.fail('R2: older caller wrote onto an over line: ' || r::text); end if;
  if (select max(updated_at)::text from public.item_shares where item_id = 'sr-juice') <> (select v from t where k = 'juice_stamp')
     or pg_temp.live('sr-juice') <> 'sr-juice__slot0:a,sr-juice__slot1:b,sr-juice__slot2:c' then
    perform pg_temp.fail('R2: a stale write changed the line');
  end if;
exception when others then perform pg_temp.fail('R2: raised: ' || sqlerrm);
end $$;

-- R3 · While over, a write may only keep or take off whole servings.
do $$ begin
  perform public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["d"]]', 'a', 33, '[["a"],["b"],["c"]]', 2);
  perform pg_temp.fail('R3: swapped a person on an over line');
exception when others then
  if sqlerrm not like '%only taking one off%' then perform pg_temp.fail('R3: wrong error: ' || sqlerrm); end if;
end $$;

-- R4 · 3 servings on quantity 2 holds only that line (Wine is still over too, so it stays held as well);
-- take Juice's serving c off: Juice resolves at 2, slots renumber, c stays on the bill and owes nothing for it.
do $$ declare r jsonb; begin
  r := public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["b"]]', 'a', 40, '[["b"],["a"],["c"]]', 2);
  if r->>'ok' <> 'true' then perform pg_temp.fail('R4: take-off refused: ' || r::text); end if;
  if pg_temp.live('sr-juice') <> 'sr-juice__slot0:a,sr-juice__slot1:b' then
    perform pg_temp.fail('R4: wrong slots after take-off: ' || pg_temp.live('sr-juice'));
  end if;
  if not exists (select from public.bill_participants where expense_id = 'sr-e' and user_id = 'c' and deleted_at is null) then
    perform pg_temp.fail('R4: c left the bill');
  end if;
  -- Items 1500 of 2600 charged (a 1500 = rice + juice, b 500): tax a 144 b 48, tip 100 each claimant.
  if pg_temp.owed() is distinct from '{"a":1744,"b":648}'::jsonb then
    perform pg_temp.fail('R4: wrong shares after take-off ' || pg_temp.owed()::text);
  end if;
exception when others then perform pg_temp.fail('R4: raised: ' || sqlerrm);
end $$;

-- R5 · Adding a serving past the quantity is refused, as a plain write and as an undo that does more than
-- put one serving back onto what the sheet showed. An undo without its expectations is refused.
do $$ begin
  perform public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["b"],["d"]]', 'a', 50, '[["a"],["b"]]', 2);
  perform pg_temp.fail('R5: a third serving on quantity 2 was accepted');
exception when others then
  if sqlerrm not like '%more servings than the line has%' then perform pg_temp.fail('R5: wrong error: ' || sqlerrm); end if;
end $$;
do $$ begin
  perform public.set_web_item_servings('sr-e', 'sr-juice', '[["d"],["b"],["c"]]', 'a', 51, '[["a"],["b"]]', 2, true);
  perform pg_temp.fail('R5: an undo replaced a serving');
exception when others then
  if sqlerrm not like '%past the quantity%' then perform pg_temp.fail('R5: wrong undo error: ' || sqlerrm); end if;
end $$;
do $$ begin
  perform public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["b"],["c"]]', 'a', 52, null, null, true);
  perform pg_temp.fail('R5: an undo without expectations was accepted');
exception when others then
  if sqlerrm not like '%undo needs%' then perform pg_temp.fail('R5: wrong error: ' || sqlerrm); end if;
end $$;

-- R6 · Undo the take-off: c's serving comes back and Juice is held again.
do $$ declare r jsonb; begin
  r := public.set_web_item_servings('sr-e', 'sr-juice', '[["a"],["b"],["c"]]', 'a', 60, '[["a"],["b"]]', 2, true);
  if r->>'ok' <> 'true' then perform pg_temp.fail('R6: undo refused: ' || r::text); end if;
  if pg_temp.live('sr-juice') <> 'sr-juice__slot0:a,sr-juice__slot1:b,sr-juice__slot2:c' then
    perform pg_temp.fail('R6: undo did not revive the same rows: ' || pg_temp.live('sr-juice'));
  end if;
  if pg_temp.owed() is distinct from '{"a":1196}'::jsonb then perform pg_temp.fail('R6: line not held again ' || pg_temp.owed()::text); end if;
exception when others then perform pg_temp.fail('R6: raised: ' || sqlerrm);
end $$;

-- R7 · "Make it 3 servings again" is stale-checked, then applies; its Undo is stale-checked, then returns
-- the line to the over state.
do $$ declare r jsonb; v_edit text; begin
  r := public.apply_web_bill_edit_checked('sr-e', 'sr-g', 'REQUANTITY', 'sr-juice', null, 3, null, 'a', 70, '[["a"],["b"]]', 2);
  if r->>'reason' is distinct from 'STALE' or (select quantity from public.expense_items where id = 'sr-juice') <> 2 then
    perform pg_temp.fail('R7: stale "make it 3" applied: ' || r::text);
  end if;
  r := public.apply_web_bill_edit_checked('sr-e', 'sr-g', 'REQUANTITY', 'sr-juice', null, 3, null, 'a', 71, '[["a"],["b"],["c"]]', 2);
  v_edit := r->>'edit_id';
  if r->>'ok' <> 'true' or v_edit is null or (select quantity from public.expense_items where id = 'sr-juice') <> 3 then
    perform pg_temp.fail('R7: "make it 3" refused: ' || r::text);
  end if;
  if not (pg_temp.owed() ? 'c') then perform pg_temp.fail('R7: Juice not payable at 3 ' || pg_temp.owed()::text); end if;
  -- The line was 1000 at 2 servings. Restoring keeps that total, though it does not divide by 3.
  if (select line_total_subunits from public.expense_items where id = 'sr-juice') <> 1000 then
    perform pg_temp.fail('R7: "make it 3" changed the line total to ' ||
      (select line_total_subunits from public.expense_items where id = 'sr-juice'));
  end if;
  r := public.undo_web_bill_edit_checked(v_edit, 'a', 72, '[["a"],["b"]]', 3);
  if r->>'reason' is distinct from 'STALE' or (select quantity from public.expense_items where id = 'sr-juice') <> 3 then
    perform pg_temp.fail('R7: stale undo applied: ' || r::text);
  end if;
  r := public.undo_web_bill_edit_checked(v_edit, 'a', 73, '[["a"],["b"],["c"]]', 3);
  if r->>'changed' <> 'true' or (select quantity from public.expense_items where id = 'sr-juice') <> 2 then
    perform pg_temp.fail('R7: undo of "make it 3" did not apply: ' || r::text);
  end if;
  if pg_temp.owed() is distinct from '{"a":1196}'::jsonb then perform pg_temp.fail('R7: not over again ' || pg_temp.owed()::text); end if;
exception when others then perform pg_temp.fail('R7: raised: ' || sqlerrm);
end $$;

-- R8 · A shared serving comes off whole: Wine's "a + b" goes, c and d renumber to slot0 and slot1.
do $$ declare r jsonb; begin
  r := public.set_web_item_servings('sr-e', 'sr-wine', '[["c"],["d"]]', 'b', 80, '[["a","b"],["c"],["d"]]', 2);
  if r->>'ok' <> 'true' or pg_temp.live('sr-wine') <> 'sr-wine__slot0:c,sr-wine__slot1:d' then
    perform pg_temp.fail('R8: shared take-off wrong: ' || coalesce(r::text, '') || ' ' || pg_temp.live('sr-wine'));
  end if;
exception when others then perform pg_temp.fail('R8: raised: ' || sqlerrm);
end $$;

-- R9 · An older caller (five arguments, positional and named as PostgREST sends them) still works on a
-- normal line.
do $$ declare r jsonb; begin
  r := public.set_web_item_servings('sr-e', 'sr-rice', '[["b"]]', 'b', 90);
  if r->>'ok' <> 'true' or pg_temp.live('sr-rice') <> 'sr-rice__slot0:b' then
    perform pg_temp.fail('R9: positional older call failed: ' || r::text);
  end if;
  r := public.set_web_item_servings(p_expense_id => 'sr-e', p_item_id => 'sr-rice', p_servings => '[["a"]]',
    p_actor => 'a', p_now => 91);
  if r->>'ok' <> 'true' or pg_temp.live('sr-rice') <> 'sr-rice__slot0:a' then
    perform pg_temp.fail('R9: named older call failed: ' || r::text);
  end if;
exception when others then perform pg_temp.fail('R9: raised: ' || sqlerrm);
end $$;

-- R10 · Legacy rows read as servings: a solo claim of 2 is two servings of one person, so a sheet that
-- showed [[a],[a]] is current and its take-off rewrites the line into __slot form.
do $$ declare r jsonb; begin
  update public.item_shares set deleted_at = 100 where item_id = 'sr-wine' and deleted_at is null;
  insert into public.item_claims (id, item_id, expense_id, group_id, user_id, quantity, created_at, updated_at)
    values ('sr-wine__a', 'sr-wine', 'sr-e', 'sr-g', 'a', 2, 100, 100), ('sr-wine__d', 'sr-wine', 'sr-e', 'sr-g', 'd', 1, 100, 100);
  r := public.set_web_item_servings('sr-e', 'sr-wine', '[["a"],["d"]]', 'a', 101, '[["a"],["a"],["d"]]', 2);
  if r->>'ok' <> 'true' or pg_temp.live('sr-wine') <> 'sr-wine__slot0:a,sr-wine__slot1:d'
     or exists (select from public.item_claims where item_id = 'sr-wine' and deleted_at is null) then
    perform pg_temp.fail('R10: legacy take-off wrong: ' || coalesce(r::text, '') || ' ' || pg_temp.live('sr-wine'));
  end if;
exception when others then perform pg_temp.fail('R10: raised: ' || sqlerrm);
end $$;

-- R11 · Only the service role may call the new entry points.
do $$
declare f text;
begin
  foreach f in array array[
    'public.set_web_item_servings(text,text,jsonb,text,bigint,jsonb,integer,boolean)',
    'public.apply_web_bill_edit_checked(text,text,text,text,text,integer,bigint,text,bigint,jsonb,integer)',
    'public.undo_web_bill_edit_checked(text,text,bigint,jsonb,integer)'] loop
    if has_function_privilege('anon', f, 'execute') or has_function_privilege('authenticated', f, 'execute')
       or not has_function_privilege('service_role', f, 'execute') then
      perform pg_temp.fail('R11: wrong grants on ' || f);
    end if;
  end loop;
  if exists (select from pg_proc where proname = 'set_web_item_servings' and pronargs = 5) then
    perform pg_temp.fail('R11: the five-argument overload is still there');
  end if;
end $$;

do $$ declare msg text; begin
  select string_agg(c, E'\n') into msg from fails;
  if msg is null then raise exception 'SERVING RECONCILIATION: ALL PASSED'; end if;
  raise exception E'SERVING RECONCILIATION: FAILED\n%', msg;
end $$;
