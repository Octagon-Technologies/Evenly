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
  update public.settlements set deleted_at=3 where id=g||1;
  snapshot := public.export_group_snapshot(g,'guest');
  if snapshot is null or jsonb_array_length(snapshot->'members')<>2
    or jsonb_array_length(snapshot->'expenses')<>1001 or jsonb_array_length(snapshot->'shares')<>1001
    or jsonb_array_length(snapshot->'settlements')<>301 or snapshot#>>'{settlements,0,deleted_at}' <> '3'
    then raise exception 'Incomplete export'; end if;
  if public.export_group_snapshot(g,'other') is not null or
    has_function_privilege('authenticated','public.export_group_snapshot(text,text)','execute') then
    raise exception 'Export escaped caller scope'; end if;
end $$;
rollback;
