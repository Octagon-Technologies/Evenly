begin;
do $$
declare
  g text := gen_random_uuid()::text;
  snapshot jsonb;
  r jsonb;
begin
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values(g,'Test',g,1,'host',1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values(g,g,'host','ACTIVE',true,1,1,1),(g||'u',g,'guest','ACTIVE',false,1,1,1);
  insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,created_by,created_at,updated_at)
    select g||i,g,'Bill',2400,'USD','2026-12-13','EVEN','host','host',i,i from generate_series(1,1001) i;
  insert into public.shares(id,expense_id,user_id,share_owed_subunits,created_at,updated_at)
    select g||i,g||i,case when i=1 then 'guest' else 'host' end,2400,i,i from generate_series(1,1001) i;
  insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_currency,payment_amount_subunits,
    settled_at,created_by,created_at,updated_at)
    select g||i,g,'guest','host','USD',1,i,'guest',i,i from generate_series(1,301) i;
  insert into public.settlement_allocations(id,settlement_id,group_id,share_id,applied_amount_subunits,applied_currency,created_at)
    select g||i,g||i,g,g||1,1,'USD',i from generate_series(1,301) i;
  snapshot := public.web_group_snapshot(g,'guest');
  if jsonb_array_length(snapshot->'payments')<>301 or jsonb_array_length(snapshot->'expenses')<>1001
    or not exists (select from jsonb_array_elements(snapshot->'expenses') e where e->>'id'=g||1
      and e#>>'{shares,0,remainingSubunits}'='2099') then
    raise exception 'Incomplete ledger, expenses %, payments %',jsonb_array_length(snapshot->'expenses'),
        jsonb_array_length(snapshot->'payments'); end if;
  r := public.record_web_group_payment(g,'guest','host','USD',2099,null,500);
  if r->>'ok' is distinct from 'true' or public._share_remaining(g||1) is distinct from 0 then
    raise exception 'Visible balance differs from allocation: %',r; end if;
end $$;
rollback;
