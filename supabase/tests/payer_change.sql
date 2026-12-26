-- Changing who paid on a bill with payments: the agreed payments go with the change, or nothing happens.
-- Run on a throwaway database with the hosted default grants (supabase/AGENTS.md). Rolls itself back;
-- "PAYER CHANGE: ALL PASSED" is green.
begin;
create function pg_temp.act_as(p text) returns void language sql as $$
  select set_config('request.jwt.claims', json_build_object('sub', p, 'role', 'authenticated')::text, true) $$;

do $$
declare
  g text := gen_random_uuid()::text;
  host text := gen_random_uuid()::text;    -- the old payer
  kevin text := gen_random_uuid()::text;   -- paid the old payer
  sam text := gen_random_uuid()::text;     -- the new payer, and the editor: a party to none of the payments
  outsider text := gen_random_uuid()::text;
  e text; mode text; res jsonb; body jsonb; split jsonb; pay text; link1 text; link2 text; late text;
  sv bigint; n int; req uuid;
begin
  insert into public.users(id, display_name, created_at, updated_at)
    values (host,'host',1,1),(kevin,'kevin',1,1),(sam,'sam',1,1),(outsider,'outsider',1,1);
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values (g,'Trip',g,1,host,1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values (g||'a',g,host,'ACTIVE',true,1,1,1),(g||'b',g,kevin,'ACTIVE',false,1,1,1),(g||'c',g,sam,'ACTIVE',false,1,1,1);

  foreach mode in array array['EVEN','ITEMIZED'] loop
    e := gen_random_uuid()::text; pay := e||'-p1'; link1 := e||'-l1'; link2 := e||'-l2'; late := e||'-late';
    insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,created_by,created_at,updated_at)
      values (e,g,'Dinner '||mode,3000,'USD','2026-12-20',mode,host,host,1,1),
             (e||'-uber',g,'Uber '||mode,1000,'USD','2026-12-20','EVEN',host,host,1,1);
    insert into public.shares(id,expense_id,user_id,share_owed_subunits,created_at,updated_at)
      values (e||'k',e,kevin,1000,1,1),(e||'s',e,sam,1000,1,1),(e||'uk',e||'-uber',kevin,500,1,1);
    insert into public.bill_participants(id,expense_id,group_id,user_id,created_at,updated_at)
      select e||u,e,g,u,1,1 from unnest(array[host,kevin,sam]) u;
    -- One payment over two bills, and a netted payment of two rows of which only one touches this bill.
    insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_amount_subunits,payment_currency,settled_at,created_by,created_at,updated_at,link_id)
      values (pay,g,kevin,host,700,'USD',2,kevin,2,2,null),
             (link1,g,kevin,host,600,'USD',3,kevin,3,3,e||'-link'),
             (link2,g,host,kevin,200,'USD',3,kevin,3,3,e||'-link');
    insert into public.settlement_allocations(id,group_id,settlement_id,share_id,applied_amount_subunits,applied_currency,created_at)
      values (pay||'1',g,pay,e||'k',400,'USD',2),(pay||'2',g,pay,e||'uk',300,'USD',2),(link1||'1',g,link1,e||'k',600,'USD',3);

    select to_jsonb(x) into body from public.expenses x where id = e;
    select jsonb_agg(to_jsonb(x)) into split from public.shares x where expense_id = e;
    sv := (body->>'split_version')::bigint;
    body := body || jsonb_build_object('payer_user_id',sam,'split_version',sv+1,'updated_at',10);

    -- A bystander still cannot void a payment on their own.
    perform pg_temp.act_as(sam); set local role authenticated;
    begin
      update public.settlements set deleted_at = 9 where id = pay;
      raise exception '%: a bystander voided a payment outside a payer change', mode;
    exception when insufficient_privilege then null; end;
    -- A list that misses one removes nothing.
    res := public.merge_expense(body||jsonb_build_object('void_payment_ids',jsonb_build_array(pay)),split,sv,sam);
    if res->>'status' is distinct from 'superseded' or res->'kept_payments'->0->>'id' is distinct from pay then
      raise exception '%: partial list accepted: %', mode, res; end if;
    if (select count(*) from public.settlements where id in (pay,link1,link2) and deleted_at is null) <> 3 then
      raise exception '%: partial list removed a payment', mode; end if;
    -- An edit that leaves the payer alone ignores the list.
    res := public.merge_expense(body||jsonb_build_object('payer_user_id',host,'void_payment_ids',jsonb_build_array(pay,link1),
      'tax_subunits',(body->>'tax_subunits')::bigint+1),split,sv,sam);
    if res->>'status' is distinct from 'merged' or (select count(*) from public.settlements where id in (pay,link1,link2) and deleted_at is null) <> 3 then
      raise exception '%: a payment went without a payer change: %', mode, res; end if;
    -- A stale base removes nothing.
    res := public.merge_expense(body||jsonb_build_object('void_payment_ids',jsonb_build_array(pay,link1)),split,sv,sam);
    if res->>'status' is distinct from 'superseded' or (select count(*) from public.settlements where id in (pay,link1,link2) and deleted_at is null) <> 3 then
      raise exception '%: a stale edit removed payments: %', mode, res; end if;
    -- The whole list, from someone in neither payment: the payer moves and the netted sibling goes too.
    sv := sv + 1; body := body||jsonb_build_object('split_version',sv+1);
    res := public.merge_expense(body||jsonb_build_object('void_payment_ids',jsonb_build_array(pay,link1)),split,sv,sam);
    if res->>'status' is distinct from 'merged' or res->'expense'->>'payer_user_id' is distinct from sam
      or res->'kept_payments' is distinct from '[]'::jsonb then
      raise exception '%: payer change refused: %', mode, res; end if;
    if exists (select from public.settlements where id in (pay,link1,link2) and deleted_at is null) then
      raise exception '%: a payment to the old payer is still live', mode; end if;
    -- The device then pushes its own voided rows; as a bystander that must be accepted.
    update public.settlements set deleted_at = 10, updated_at = updated_at + 1 where id = pay;
    -- The permission ended with the change.
    reset role;
    insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_amount_subunits,payment_currency,settled_at,created_by,created_at,updated_at)
      values (late,g,kevin,host,100,'USD',4,kevin,4,4);
    perform pg_temp.act_as(sam); set local role authenticated;
    begin
      update public.settlements set deleted_at = 11 where id = late;
      raise exception '%: the permission outlived the payer change', mode;
    exception when insufficient_privilege then null; end;
    -- Nobody outside the group can use the helper.
    perform pg_temp.act_as(outsider);
    begin
      perform private.remove_payments_for_payer_change(e,'[]',12);
      raise exception '%: an outsider reached the helper', mode;
    exception when insufficient_privilege then null; end;
    reset role;
    perform set_config('request.jwt.claims','',true);

    -- The web: listed, refused, then removed with the change and logged on both bills.
    insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_amount_subunits,payment_currency,settled_at,created_by,created_at,updated_at,link_id)
      values (e||'-w1',g,kevin,sam,700,'USD',5,kevin,5,5,null),(e||'-w2',g,kevin,sam,200,'USD',6,kevin,6,6,e||'-wl'),
             (e||'-w3',g,sam,kevin,500,'USD',6,kevin,6,6,e||'-wl');
    insert into public.settlement_allocations(id,group_id,settlement_id,share_id,applied_amount_subunits,applied_currency,created_at)
      values (e||'-wa1',g,e||'-w1',e||'k',400,'USD',5),(e||'-wa2',g,e||'-w1',e||'uk',300,'USD',5),(e||'-wa3',g,e||'-w2',e||'k',200,'USD',6);
    select split_version into sv from public.expenses where id = e;
    res := public.apply_web_expense_edit(e,g,sam,sv,null,null,host,null,null,20);
    if res->>'reason' is distinct from 'PAYMENTS' or jsonb_array_length(res->'payments') <> 2
      or res->'payments'->0->'alsoFor' is distinct from jsonb_build_array('Uber '||mode)
      or (res->'payments'->0->>'amountSubunits')::bigint <> 700
      -- 200 out and 500 back is one payment of 300 from Sam.
      or res->'payments'->1->>'fromUserId' is distinct from sam or (res->'payments'->1->>'amountSubunits')::bigint <> 300 then
      raise exception '%: web list: %', mode, res; end if;
    if mode = 'EVEN' then
      res := public.edit_web_expense_checked(jsonb_build_object('p_expense_id',e,'p_group_id',g,'p_actor',sam,'p_base_split_version',sv,
        'p_payer',host,'p_now',21,'p_more',jsonb_build_object('void_payment_ids',jsonb_build_array(e||'-w1',e||'-w2'))));
    else
      req := gen_random_uuid();
      body := jsonb_build_object('payerId',jsonb_build_object('value',host,'base',sam));
      res := public.apply_web_bill_edits_once(e,g,sam,req,sv,body,null,null,21);
      if res->>'reason' is distinct from 'PAYMENTS' then raise exception 'bill editor did not ask: %', res; end if;
      -- The same request id may carry the agreement: a refusal is not journaled.
      res := public.apply_web_bill_edits_once(e,g,sam,req,sv,
        jsonb_set(body,'{payerId,voidPaymentIds}',jsonb_build_array(e||'-w1',e||'-w2')),null,null,21);
    end if;
    if res->>'ok' is distinct from 'true' or (select payer_user_id from public.expenses where id = e) <> host
      or exists (select from public.settlements where id like e||'-w%' and deleted_at is null) then
      raise exception '%: web change: %', mode, res; end if;
    select count(*) into n from public.expense_history where type='SETTLEMENT_REMOVED' and detail='removed:700:'||kevin
      and expense_id in (e,e||'-uber') and actor_user_id=sam;
    if n <> 2 then raise exception '%: % history rows for the removed payment', mode, n; end if;

    -- Undo works while nothing is paid, and is refused once today's payer has been paid.
    insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_amount_subunits,payment_currency,settled_at,created_by,created_at,updated_at)
      values (e||'-u',g,kevin,host,100,'USD',30,kevin,30,30);
    insert into public.settlement_allocations(id,group_id,settlement_id,share_id,applied_amount_subunits,applied_currency,created_at)
      values (e||'-ua',g,e||'-u',e||'k',100,'USD',30);
    res := public.undo_web_expense_edit((select id from public.web_expense_edits where expense_id=e order by created_at desc limit 1),g,sam,31);
    if res->>'reason' is distinct from 'CHANGED_SINCE' then raise exception '%: undo moved a payment: %', mode, res; end if;
    update public.settlements set deleted_at = 32 where id = e||'-u';
    res := public.undo_web_expense_edit((select id from public.web_expense_edits where expense_id=e order by created_at desc limit 1),g,sam,33);
    if res->>'ok' is distinct from 'true' or (select payer_user_id from public.expenses where id=e) <> sam then
      raise exception '%: undo: %', mode, res; end if;
  end loop;
  raise notice 'PAYER CHANGE: ALL PASSED';
end $$;
rollback;
