-- Run with psql from the repository root. All rows are private to this transaction.
begin;
do $$
declare
  g text := gen_random_uuid()::text;
  e text := g || '-dinner';
  i text;
  r jsonb;
  sid text;
begin
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values (g,'Dinner',g,1,'host',1);
  insert into public.users(id,display_name,created_at,updated_at) values ('host','Host',1,1),('guest','Guest',1,1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values (g||'a',g,'host','ACTIVE',true,1,1,1),(g||'b',g,'guest','ACTIVE',false,1,1,1);
  r := public.create_web_expense(g,'guest',e,'Dinner',0,'USD','2026-12-13','host','ITEMIZED',
    '[{"user_id":"guest"}]', '[{"label":"Soup","quantity":1,"line_total":2400}]', null,1);
  select id into strict i from public.expense_items where expense_id=e;
  perform public.set_web_item_servings(e,i,'[["guest"]]','guest',2);
  select id into sid from public.shares where expense_id=e and user_id='guest' and deleted_at is null;
  if sid is null or public._share_remaining(sid) is distinct from 2400 then
    raise exception 'Missing payable share after committed serving'; end if;
  r := public.record_web_payment(e,'guest',500,null,3);
  if r->>'settlement_id' is null or public._share_remaining(sid) is distinct from 1900 then
    raise exception 'Payment did not count: %',r; end if;
  perform public._replace_expense_shares(e,jsonb_build_array(jsonb_build_object(
    'id','different-id','expense_id',e,'user_id','guest','share_owed_subunits',123,'created_at',3,'updated_at',3)),3);
  if public._share_remaining(sid) is distinct from 1900 or exists (
    select from public.shares where expense_id=e and user_id='guest' and id<>sid and deleted_at is null
  ) then raise exception 'Legacy merge replaced a paid ID'; end if;
  perform public.set_web_item_servings(e,i,'[["host","guest"]]','host',4);
  if public._share_remaining(sid) is distinct from 700 or not exists (
    select from jsonb_array_elements(public.web_group_snapshot(g,'guest')->'expenses') x,
      jsonb_array_elements(x->'shares') s where x->>'id'=e and s->>'userId'='guest'
      and (s->>'remainingSubunits')::bigint=700
  ) then raise exception 'Serving replacement lost the credit'; end if;
  update public.expenses set tip_subunits=1000,tip_split_mode='EVEN',amount_subunits=3400 where id=e;
  perform public.set_web_item_servings(e,i,'[["guest"]]','host',5);
  if public._share_remaining(sid) is distinct from 2400 then raise exception 'Wrong even tip or lost share ID'; end if;
  insert into public.item_shares(id,item_id,expense_id,group_id,user_id,portion_id,quantity,added_by,created_at,updated_at)
    values ('legacy',i,e,g,'host',i||'__all',1,'host',5,5);
  r := public.record_web_group_payment(g,'guest','host','USD',1,null,6,e);
  if r->>'ok' is distinct from 'false' then raise exception 'Overclaim is payable: %',r; end if;
  -- A write onto an over line must say what it saw; the take-off then repairs it.
  if public.set_web_item_servings(e,i,'[["guest"]]','host',7)->>'reason' is distinct from 'STALE' then
    raise exception 'Blind write onto an overclaim was accepted'; end if;
  perform public.set_web_item_servings(e,i,'[["guest"]]','host',7,'[["guest"],["host"]]',1);
  if public._share_remaining(sid) is distinct from 2400 then raise exception 'Repair lost payment'; end if;
end $$;
rollback;
