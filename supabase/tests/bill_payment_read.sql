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
  if has_function_privilege('authenticated','public.web_bill_payments(text,text)','execute') or
     has_function_privilege('anon','public.web_bill_payments(text,text)','execute') then
    raise exception 'Guest payment read leaked outside edge'; end if;
  replay := public.web_bill_payments(e,'guest');
  if (replay->>'remainingSubunits')::bigint is distinct from 1900 or
    (replay#>>'{payments,0,hereSubunits}')::bigint is distinct from 500 then
    raise exception 'Missing payment: %', replay; end if;
  if public.web_bill_payments(e,'other') is not null then raise exception 'Missing share became paid'; end if;
  update public.settlements set deleted_at=3 where id=first_result->>'settlement_id';
  replay := public.web_bill_payments(e,'guest');
  if (replay->>'remainingSubunits')::bigint is distinct from 2400 or replay->'payments' <> '[]' then
    raise exception 'Voided payment still counted: %', replay; end if;
end $$;
rollback;
