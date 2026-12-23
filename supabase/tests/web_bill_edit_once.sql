-- Session 07: the web bill editor's one save (apply_web_bill_edits_once), "Add what's missing"
-- (add_web_line_once), and CHANGED_SINCE on both undos. Rolls back; "WEB BILL EDIT ONCE: ALL PASSED" is green.
begin;
do $$
declare
  g text := gen_random_uuid()::text;
  e text := g || '-brunch';
  cro text := e || '-croissant';
  ame text := e || '-americano';
  r_add uuid := gen_random_uuid();
  r_dish uuid := gen_random_uuid();
  r_save uuid := gen_random_uuid();
  r_stale uuid := gen_random_uuid();
  res jsonb;
  res2 jsonb;
  chips text;
  rice text;
  juice text;
  sv bigint;
  n int;
  v_edit text;
  v_tip_edit text;
  v_grat_edit text;
  v_req_edit text;
  t0 bigint := 1000;
begin
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values (g,'Brunch',g,1,'host',1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at) values
    (g||'h',g,'host','ACTIVE',true,1,1,1),(g||'j',g,'joy','ACTIVE',false,1,1,1),
    (g||'a',g,'abel','ACTIVE',false,1,1,1),(g||'x',g,'gone','LEFT',false,1,1,1);
  insert into public.users(id,display_name,created_at,updated_at) values ('joy','Joy',1,1),('abel','Abel',1,1)
    on conflict (id) do nothing;
  insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,
      tax_subunits,created_by,created_at,updated_at)
    values (e,g,'Brunch',1800,'KES','2026-12-20','ITEMIZED','host',100,'host',1,1);
  insert into public.bill_participants(id,expense_id,group_id,user_id,created_at,updated_at) values
    (e||'h',e,g,'host',1,1),(e||'j',e,g,'joy',1,1),(e||'a',e,g,'abel',1,1);
  insert into public.expense_items(id,expense_id,group_id,label,quantity,unit_price_subunits,line_total_subunits,sort_order,created_at,updated_at)
    values (cro,e,g,'Croissant',2,450,900,0,1,1),(ame,e,g,'Americano',2,400,800,1,1,1);
  insert into public.item_claims(id,item_id,expense_id,group_id,user_id,quantity,created_at,updated_at) values
    (cro||'__joy',cro,e,g,'joy',1,1,1),(cro||'__abel',cro,e,g,'abel',1,1,1);

  -- 1. "Add what's missing": Chips × 2 at 350 each lands with nobody on it.
  res := public.add_web_line_once(e,g,'joy',r_add,'Chips',2,350,null,t0);
  chips := res->>'item_id';
  if not (res->>'ok')::boolean or chips is null then raise exception 'add line: %', res; end if;
  if (select count(*) from public.item_claims where item_id = chips) + (select count(*) from public.item_shares where item_id = chips) <> 0
    then raise exception 'add line wrote a claim'; end if;
  if (select line_total_subunits || '/' || quantity from public.expense_items where id = chips) <> '700/2'
    then raise exception 'add line total'; end if;
  if (select amount_subunits from public.expenses where id = e) <> 2500 then raise exception 'add line amount'; end if;
  if (select count(*) from public.pending_item_edits where item_id = chips and kind = 'ADD' and decision = 'APPLIED' and proposed_by = 'joy') <> 1
    then raise exception 'add line log row'; end if;
  if not exists (select 1 from public.group_activity where group_id = g) then raise exception 'add line: no doorbell'; end if;

  -- Replay returns the first answer and adds nothing; a changed payload under the same id is refused.
  res2 := public.add_web_line_once(e,g,'joy',r_add,'Chips',2,350,null,t0 + 1);
  if res2 is distinct from res or (select count(*) from public.expense_items where expense_id = e and label = 'Chips') <> 1
    then raise exception 'add line replay: % vs %', res2, res; end if;
  res2 := public.add_web_line_once(e,g,'joy',r_add,'Chips',3,350,null,t0 + 1);
  if res2->>'reason' is distinct from 'REQUEST_REUSED' then raise exception 'add line reuse: %', res2; end if;
  -- A line total that does not divide by the quantity keeps every penny.
  res2 := public.add_web_line_once(e,g,'joy',gen_random_uuid(),'Fries',3,null,1000,t0 + 2);
  if (select line_total_subunits from public.expense_items where id = res2->>'item_id') <> 1000 then raise exception 'add line penny'; end if;
  -- Quantity 0 and outsiders are refused, writing nothing.
  res2 := public.add_web_line_once(e,g,'joy',gen_random_uuid(),'Tea',0,100,null,t0 + 3);
  if res2->>'reason' is distinct from 'INVALID' then raise exception 'add line qty 0: %', res2; end if;
  res2 := public.add_web_line_once(e,g,'gone',gen_random_uuid(),'Tea',1,100,null,t0 + 3);
  if res2->>'reason' is distinct from 'NOT_A_MEMBER' then raise exception 'add line outsider: %', res2; end if;
  if exists (select 1 from public.expense_items where expense_id = e and label = 'Tea') then raise exception 'refused add wrote'; end if;

  -- 2. The old tab's add still claims the dish for its guest.
  res := public.add_web_dish_once(e,g,'joy',r_dish,'Rice',2,600,t0 + 4);
  rice := res->>'item_id';
  if (select quantity from public.item_claims where item_id = rice and user_id = 'joy' and deleted_at is null) is distinct from 2
    then raise exception 'old add did not claim'; end if;

  -- 3. One save: title, tip, Americano 2 → 3 at a new total, remove Croissant, add Juice. One bump.
  select split_version into sv from public.expenses where id = e;
  res := public.apply_web_bill_edits_once(e, g, 'joy', r_save, sv,
    jsonb_build_object('title', jsonb_build_object('value', 'Sunday brunch', 'base', 'Brunch')),
    jsonb_build_object('tip', jsonb_build_object('value', 300, 'base', 0)),
    jsonb_build_array(
      jsonb_build_object('op', 'edit', 'itemId', ame, 'quantity', 3, 'lineTotalSubunits', 1201,
                         'base', jsonb_build_object('label', 'Americano', 'quantity', 2, 'lineTotalSubunits', 800)),
      jsonb_build_object('op', 'remove', 'itemId', cro,
                         'base', jsonb_build_object('label', 'Croissant', 'quantity', 2, 'lineTotalSubunits', 900)),
      jsonb_build_object('op', 'add', 'label', 'Juice', 'quantity', 1, 'lineTotalSubunits', 450)),
    t0 + 10);
  if not (res->>'ok')::boolean or not (res->>'changed')::boolean then raise exception 'save: %', res; end if;
  juice := res->'added_item_ids'->>0;
  if (select split_version from public.expenses where id = e) <> sv + 1 then raise exception 'save: split_version not bumped once'; end if;
  if (select title || '|' || tip_subunits from public.expenses where id = e) <> 'Sunday brunch|300' then raise exception 'save: details'; end if;
  if (select quantity || '/' || line_total_subunits from public.expense_items where id = ame) <> '3/1201' then raise exception 'save: americano'; end if;
  if (select deleted_at from public.expense_items where id = cro) is distinct from t0 + 10 then raise exception 'save: croissant not removed'; end if;
  if exists (select 1 from public.item_claims where item_id = cro and deleted_at is distinct from t0 + 10) then raise exception 'save: claims not stamped'; end if;
  if (select count(*) from public.item_claims where item_id = juice) <> 0 then raise exception 'save: juice claimed'; end if;
  -- 700 + 1000 + 1200 (rice) + 1201 + 450 lines, + 100 tax + 300 tip
  if (select amount_subunits from public.expenses where id = e) <> 4951 then
    raise exception 'save: amount %', (select amount_subunits from public.expenses where id = e); end if;
  if (select count(*) from public.web_expense_edits where expense_id = e and request_id = r_save) <> 2 then raise exception 'save: field rows'; end if;
  if (select count(*) from public.pending_item_edits p join private.item_edit_results r on r.edit_id = p.id
       where p.expense_id = e and r.request_id = r_save) <> 3 then raise exception 'save: line rows'; end if;
  if (select count(*) from public.expense_history where expense_id = e and type = 'EDITED') <> 1 then raise exception 'save: history row'; end if;
  select id into v_tip_edit from public.web_expense_edits where expense_id = e and request_id = r_save and (after->>'tip') = '300';

  -- 4. Replay of the same save returns the first answer and writes nothing.
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', r_save, sv,
    jsonb_build_object('title', jsonb_build_object('value', 'Sunday brunch', 'base', 'Brunch')),
    jsonb_build_object('tip', jsonb_build_object('value', 300, 'base', 0)),
    jsonb_build_array(
      jsonb_build_object('op', 'edit', 'itemId', ame, 'quantity', 3, 'lineTotalSubunits', 1201,
                         'base', jsonb_build_object('label', 'Americano', 'quantity', 2, 'lineTotalSubunits', 800)),
      jsonb_build_object('op', 'remove', 'itemId', cro,
                         'base', jsonb_build_object('label', 'Croissant', 'quantity', 2, 'lineTotalSubunits', 900)),
      jsonb_build_object('op', 'add', 'label', 'Juice', 'quantity', 1, 'lineTotalSubunits', 450)),
    t0 + 11);
  if res2 is distinct from res or (select split_version from public.expenses where id = e) <> sv + 1
     or (select count(*) from public.expense_items where expense_id = e and label = 'Juice') <> 1
    then raise exception 'save replay: %', res2; end if;

  -- 5. The same id with other values is refused.
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', r_save, sv,
    jsonb_build_object('title', jsonb_build_object('value', 'Brunch!', 'base', 'Brunch')), null, null, t0 + 12);
  if res2->>'reason' is distinct from 'REQUEST_REUSED' or (select title from public.expenses where id = e) <> 'Sunday brunch'
    then raise exception 'save reuse: %', res2; end if;

  -- 6. STALE is per field. Abel moves the tip; Joy's save from the old read changes tip, title and gratuity.
  res2 := public.apply_web_bill_edits_once(e, g, 'abel', gen_random_uuid(), sv + 1, null,
    jsonb_build_object('tip', jsonb_build_object('value', 500, 'base', 300)), null, t0 + 20);
  if not (res2->>'ok')::boolean then raise exception 'abel tip: %', res2; end if;
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', r_stale, sv + 1,
    jsonb_build_object('title', jsonb_build_object('value', 'Late brunch', 'base', 'Sunday brunch')),
    jsonb_build_object('tip', jsonb_build_object('value', 400, 'base', 300),
                       'gratuity', jsonb_build_object('value', 50, 'base', 0)),
    null, t0 + 21);
  if res2->>'reason' is distinct from 'STALE' or res2->'conflicts' <> '["charges.tip"]'::jsonb
     or (res2->'current'->'charges'->>'tip')::bigint <> 500 or res2->'current'->>'actorName' <> 'Abel'
     or res2->'current'->'details'->>'title' <> 'Sunday brunch'
    then raise exception 'stale: %', res2; end if;
  if (select title || '|' || gratuity_subunits || '|' || tip_subunits from public.expenses where id = e) <> 'Sunday brunch|0|500'
    then raise exception 'stale save wrote something'; end if;
  -- The page re-applies the rest against `current`, with the same request id: a STALE answer is not journaled.
  -- Bases that still match land even though split_version moved since that read (the Americano rename).
  select split_version into sv from public.expenses where id = e;
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', r_stale, sv - 1,
    jsonb_build_object('title', jsonb_build_object('value', 'Late brunch', 'base', 'Sunday brunch')),
    jsonb_build_object('gratuity', jsonb_build_object('value', 50, 'base', 0)),
    jsonb_build_array(jsonb_build_object('op', 'edit', 'itemId', ame, 'label', 'Flat white',
      'base', jsonb_build_object('label', 'Americano', 'quantity', 3, 'lineTotalSubunits', 1201))),
    t0 + 22);
  if not (res2->>'ok')::boolean then raise exception 'rebased save: %', res2; end if;
  if (select title || '|' || gratuity_subunits || '|' || tip_subunits from public.expenses where id = e) <> 'Late brunch|50|500'
     or (select label from public.expense_items where id = ame) <> 'Flat white'
     or (select split_version from public.expenses where id = e) <> sv + 1
    then raise exception 'rebased save values'; end if;
  select id into v_grat_edit from public.web_expense_edits where expense_id = e and (after->>'gratuity') = '50' and (before->>'gratuity') = '0';

  -- 7. Remove soft-deleted the Croissant's claims with the save's stamp; Undo revives exactly those.
  select id into v_edit from public.pending_item_edits where item_id = cro and kind = 'REMOVE';
  res2 := public.undo_web_bill_edit(v_edit, 'abel', t0 + 30);
  if not (res2->>'ok')::boolean or not (res2->>'changed')::boolean then raise exception 'undo remove: %', res2; end if;
  if (select deleted_at from public.expense_items where id = cro) is not null
     or (select count(*) from public.item_claims where item_id = cro and deleted_at is null) <> 2
    then raise exception 'undo remove did not revive'; end if;

  -- 8. CHANGED_SINCE. The rename is a different field, so the Americano quantity change can still be undone...
  select id into v_req_edit from public.pending_item_edits where item_id = ame and kind = 'REQUANTITY';
  if not ((public.web_bill_changes(e)->'pendingEdits') @> jsonb_build_array(jsonb_build_object('id', v_req_edit, 'canUndo', true, 'changedSince', false)))
    then raise exception 'changes: requantity should be undoable'; end if;
  -- ...until a later change moves its price.
  select split_version into sv from public.expenses where id = e;
  res2 := public.apply_web_bill_edits_once(e, g, 'abel', gen_random_uuid(), sv, null, null,
    jsonb_build_array(jsonb_build_object('op', 'edit', 'itemId', ame, 'lineTotalSubunits', 1500,
      'base', jsonb_build_object('label', 'Flat white', 'quantity', 3, 'lineTotalSubunits', 1201))), t0 + 40);
  if not (res2->>'ok')::boolean then raise exception 'reprice: %', res2; end if;
  res2 := public.undo_web_bill_edit(v_req_edit, 'joy', t0 + 41);
  if res2->>'reason' is distinct from 'CHANGED_SINCE' or (select quantity || '/' || line_total_subunits from public.expense_items where id = ame) <> '3/1500'
    then raise exception 'undo over a later reprice: %', res2; end if;
  if not ((public.web_bill_changes(e)->'pendingEdits') @> jsonb_build_array(jsonb_build_object('id', v_req_edit, 'canUndo', false, 'changedSince', true)))
    then raise exception 'changes: requantity should read changed since'; end if;
  -- An app-side edit (no log row) blocks it too: the line no longer holds what the add left.
  update public.expense_items set line_total_subunits = 500 where id = juice;
  select id into v_edit from public.pending_item_edits where item_id = juice and kind = 'ADD';
  res2 := public.undo_web_bill_edit(v_edit, 'joy', t0 + 42);
  if res2->>'reason' is distinct from 'CHANGED_SINCE' then raise exception 'undo add over an app edit: %', res2; end if;
  -- The checked twin passes the refusal through.
  res2 := public.undo_web_bill_edit_checked(v_edit, 'joy', t0 + 42, '[]'::jsonb, 1);
  if (res2->>'ok')::boolean or res2->>'reason' is distinct from 'CHANGED_SINCE' then raise exception 'checked undo: %', res2; end if;
  -- Per-field rows: Joy's tip (300) was moved by Abel (500), so it is refused; her gratuity row goes back.
  res2 := public.undo_web_expense_edit(v_tip_edit, g, 'host', t0 + 43);
  if res2->>'reason' is distinct from 'CHANGED_SINCE' then raise exception 'undo tip: %', res2; end if;
  res2 := public.undo_web_expense_edit(v_grat_edit, g, 'host', t0 + 44);
  if not (res2->>'ok')::boolean or (select gratuity_subunits from public.expenses where id = e) <> 0
    then raise exception 'undo gratuity: %', res2; end if;
  res := public.web_bill_changes(e);
  if not (res->'webExpenseEdits' @> jsonb_build_array(jsonb_build_object('id', v_tip_edit, 'canUndo', false, 'changedSince', true)))
     or not (res->'webExpenseEdits' @> jsonb_build_array(jsonb_build_object('id', v_grat_edit, 'undone', true, 'undoneByUserId', 'host')))
    then raise exception 'changes: web rows %', res->'webExpenseEdits'; end if;
  -- Web saves and undos write EDITED mirrors; none of them read as an app edit.
  if jsonb_array_length(res->'expenseHistory') <> 0 then raise exception 'changes: mirrors leaked %', res->'expenseHistory'; end if;
  insert into public.expense_history(id,expense_id,group_id,actor_user_id,type,detail,created_at) values (e||'app',e,g,'host','EDITED',null,t0 + 50);
  if jsonb_array_length(public.web_bill_changes(e)->'expenseHistory') <> 1 then raise exception 'changes: app edit missing'; end if;

  -- 9. Quantity 0 is never accepted, in an edit or an add, and nothing is written.
  select split_version into sv from public.expenses where id = e;
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', gen_random_uuid(), sv, null, null,
    jsonb_build_array(jsonb_build_object('op', 'edit', 'itemId', ame, 'quantity', 0,
      'base', jsonb_build_object('label', 'Flat white', 'quantity', 3, 'lineTotalSubunits', 1500))), t0 + 60);
  if res2->>'reason' is distinct from 'INVALID' then raise exception 'qty 0 edit: %', res2; end if;
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', gen_random_uuid(), sv, null, null,
    jsonb_build_array(jsonb_build_object('op', 'add', 'label', 'Tea', 'quantity', 0, 'lineTotalSubunits', 100)), t0 + 60);
  if res2->>'reason' is distinct from 'INVALID' then raise exception 'qty 0 add: %', res2; end if;
  if (select split_version from public.expenses where id = e) <> sv or (select quantity from public.expense_items where id = ame) <> 3
    then raise exception 'qty 0 wrote'; end if;
  -- Money without a base version is refused; an outsider is refused.
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', gen_random_uuid(), null, null,
    jsonb_build_object('tax', jsonb_build_object('value', 0, 'base', 100)), null, t0 + 61);
  if res2->>'reason' is distinct from 'INVALID' then raise exception 'no base: %', res2; end if;
  res2 := public.apply_web_bill_edits_once(e, g, 'gone', gen_random_uuid(), sv,
    jsonb_build_object('title', jsonb_build_object('value', 'Mine', 'base', 'Late brunch')), null, null, t0 + 61);
  if res2->>'reason' is distinct from 'NOT_A_MEMBER' then raise exception 'outsider save: %', res2; end if;

  -- 10. A quantity below the servings already assigned is saved and the claims are left for Session 06's repair.
  res2 := public.apply_web_bill_edits_once(e, g, 'joy', gen_random_uuid(), sv, null, null,
    jsonb_build_array(jsonb_build_object('op', 'edit', 'itemId', rice, 'quantity', 1,
      'base', jsonb_build_object('label', 'Rice', 'quantity', 2, 'lineTotalSubunits', 1200))), t0 + 70);
  if not (res2->>'ok')::boolean or (select quantity || '/' || line_total_subunits from public.expense_items where id = rice) <> '1/1200'
     or (select quantity from public.item_claims where item_id = rice and user_id = 'joy' and deleted_at is null) is distinct from 2
    then raise exception 'qty below servings: %', res2; end if;

  -- 11. Edge-function only.
  if has_function_privilege('authenticated', 'public.apply_web_bill_edits_once(text,text,text,uuid,bigint,jsonb,jsonb,jsonb,bigint)', 'execute')
     or has_function_privilege('anon', 'public.apply_web_bill_edits_once(text,text,text,uuid,bigint,jsonb,jsonb,jsonb,bigint)', 'execute')
     or has_function_privilege('authenticated', 'public.add_web_line_once(text,text,text,uuid,text,integer,bigint,bigint,bigint)', 'execute')
     or has_function_privilege('anon', 'public.web_bill_changes(text)', 'execute')
     or has_function_privilege('authenticated', 'public.web_bill_changes(text)', 'execute')
     or not has_function_privilege('service_role', 'public.apply_web_bill_edits_once(text,text,text,uuid,bigint,jsonb,jsonb,jsonb,bigint)', 'execute')
     or not has_function_privilege('service_role', 'public.add_web_line_once(text,text,text,uuid,text,integer,bigint,bigint,bigint)', 'execute')
    then raise exception 'grants'; end if;

  raise exception 'WEB BILL EDIT ONCE: ALL PASSED';
end $$;
rollback;
