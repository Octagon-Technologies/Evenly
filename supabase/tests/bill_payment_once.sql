begin;
do $$
declare
  request uuid := gen_random_uuid();
  g text := gen_random_uuid()::text;
  e text := g || '-dinner';
  first_result jsonb;
  replay jsonb;
begin
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values (g,'Dinner',g,1,'host',1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values (g||'a',g,'host','ACTIVE',true,1,1,1),(g||'b',g,'guest','ACTIVE',false,1,1,1);
  insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,created_by,created_at,updated_at)
    values(e,g,'Dinner',2400,'USD','2026-12-13','EVEN','host','host',1,1);
  insert into public.shares(id,expense_id,user_id,share_owed_subunits,created_at,updated_at) values (e||'b',e,'guest',2400,1,1);
  first_result := public.record_web_group_payment_once(g,'guest','host','USD',500,null,2,e,'guest',request);
  replay := public.record_web_group_payment_once(g,'guest','host','USD',500,null,3,e,'guest',request);
  if first_result->>'settlement_id' is null or first_result is distinct from replay
     or (select count(*) from public.settlement_allocations where group_id=g) <> 1
     or public._share_remaining(e||'b') is distinct from 1900 then
    raise exception 'Bill replay changed credit: % / %', first_result, replay;
  end if;
  if public.record_web_group_payment_once(g,'guest','host','USD',400,null,4,e,'guest',request)->>'reason'
     is distinct from 'INVALID' then raise exception 'Changed payload reused request'; end if;
  perform public.record_web_group_payment_once(g,'guest','host','USD',500,null,5,e,'guest',gen_random_uuid());
  if public._share_remaining(e||'b') is distinct from 1400 then raise exception 'New intent was lost'; end if;
end $$;
rollback;
