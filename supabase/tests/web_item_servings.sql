-- set_web_item_servings (the web claim screen's "Assign each serving" sheet): a line's claims and portions
-- are rebuilt into one quantity-1 portion per assigned serving, re-saving lands on the same rows, a
-- stranger or too many servings is refused with nothing written, and only the service role may call it.
-- Writes fixtures, asserts, and ALWAYS raises so every write rolls back. "SERVINGS: ALL PASSED" is green.
begin;

create temp table fails (c text);

insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode, created_by, created_at, updated_at)
  values ('ws-e', 'ws-g', 'Ramen', 1350, 'USD', '2026-12-10', 'ITEMIZED', 'ws-a', 1, 1);
insert into public.expense_items (id, expense_id, group_id, label, quantity, unit_price_subunits, line_total_subunits, sort_order, created_at, updated_at)
  values ('ws-i', 'ws-e', 'ws-g', 'Edamame', 3, 450, 1350, 0, 1, 1);
insert into public.bill_participants (id, expense_id, group_id, user_id, created_at, updated_at) values
  ('ws-e__a', 'ws-e', 'ws-g', 'ws-a', 1, 1),
  ('ws-e__b', 'ws-e', 'ws-g', 'ws-b', 1, 1),
  ('ws-e__c', 'ws-e', 'ws-g', 'ws-c', 1, 1);
-- A solo claim and a legacy joined portion that the rebuild must retire.
insert into public.item_claims (id, item_id, expense_id, group_id, user_id, quantity, created_at, updated_at)
  values ('ws-i__a', 'ws-i', 'ws-e', 'ws-g', 'ws-a', 1, 1, 1);
insert into public.item_shares (id, item_id, expense_id, group_id, user_id, portion_id, quantity, added_by, created_at, updated_at)
  values ('ws-i__b__ws-i__joined_b', 'ws-i', 'ws-e', 'ws-g', 'ws-b', 'ws-i__joined_b', 1, 'ws-b', 1, 1);

-- V1 · Serving 1 to A, serving 2 to A + B, serving 3 left empty.
do $$ begin
  perform public.set_web_item_servings('ws-e', 'ws-i', '[["ws-a"],["ws-a","ws-b"],[]]', 'ws-c', 100);
  if exists (select 1 from public.item_claims where item_id = 'ws-i' and deleted_at is null) then
    insert into fails values ('V1: a solo claim survived');
  end if;
  if exists (select 1 from public.item_shares where portion_id = 'ws-i__joined_b' and deleted_at is null) then
    insert into fails values ('V1: the old portion survived');
  end if;
  if (select string_agg(portion_id || ':' || user_id, ',' order by portion_id, user_id)
        from public.item_shares where item_id = 'ws-i' and deleted_at is null)
     is distinct from 'ws-i__slot0:ws-a,ws-i__slot1:ws-a,ws-i__slot1:ws-b' then
    insert into fails values ('V1: wrong portions');
  end if;
  if exists (select 1 from public.item_shares where item_id = 'ws-i' and deleted_at is null and (quantity <> 1 or added_by <> 'ws-c')) then
    insert into fails values ('V1: quantity or added_by wrong');
  end if;
exception when others then insert into fails values ('V1: raised: ' || sqlerrm);
end $$;

-- V2 · Re-saving reuses the same row ids (undeletes, bumps row_version) instead of duplicating.
do $$ begin
  perform public.set_web_item_servings('ws-e', 'ws-i', '[["ws-a"],["ws-a","ws-b"],["ws-c"]]', 'ws-a', 200);
  if (select count(*) from public.item_shares where item_id = 'ws-i' and portion_id like 'ws-i__slot%') <> 4 then
    insert into fails values ('V2: rows duplicated');
  end if;
  if (select row_version from public.item_shares where id = 'ws-i__ws-a__ws-i__slot0') < 3 then
    insert into fails values ('V2: row_version not bumped across tombstone + revive');
  end if;
exception when others then insert into fails values ('V2: raised: ' || sqlerrm);
end $$;

-- V3 · Someone not on the bill is refused, and nothing changes.
do $$ begin
  perform public.set_web_item_servings('ws-e', 'ws-i', '[["ws-stranger"]]', 'ws-a', 300);
  insert into fails values ('V3: a stranger was accepted');
exception when others then
  if sqlerrm not like '%not a participant%' then insert into fails values ('V3: wrong error: ' || sqlerrm); end if;
end $$;

-- V4 · More servings than the line has is refused.
do $$ begin
  perform public.set_web_item_servings('ws-e', 'ws-i', '[["ws-a"],["ws-a"],["ws-a"],["ws-a"]]', 'ws-a', 400);
  insert into fails values ('V4: four servings on a line of three');
exception when others then
  if sqlerrm not like '%more servings%' then insert into fails values ('V4: wrong error: ' || sqlerrm); end if;
end $$;

-- V5 · Neither anon nor authenticated may call it directly.
do $$ begin
  if has_function_privilege('authenticated', 'public.set_web_item_servings(text,text,jsonb,text,bigint,jsonb,integer,boolean)', 'execute')
     or has_function_privilege('anon', 'public.set_web_item_servings(text,text,jsonb,text,bigint,jsonb,integer,boolean)', 'execute') then
    insert into fails values ('V5: callable outside the service role');
  end if;
end $$;

do $$ declare msg text; begin
  select string_agg(c, E'\n') into msg from fails;
  if msg is null then raise exception 'SERVINGS: ALL PASSED'; end if;
  raise exception E'SERVINGS: FAILED\n%', msg;
end $$;
