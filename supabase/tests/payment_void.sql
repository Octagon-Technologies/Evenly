begin;
do $$
declare
  a text := gen_random_uuid()::text;
  g text := 'g-'||a;
  e text := 'e-'||a;
begin
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values(g,'Test',g,1,a,1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values(g,g,a,'ACTIVE',true,1,1,1);
  insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,created_by,created_at,updated_at)
    values(e,g,'Bill',2400,'USD','2026-12-13','EVEN','host',a,1,1);
  insert into public.shares(id,expense_id,user_id,share_owed_subunits,created_at,updated_at) values (e,e,a,2400,1,1);
  perform set_config('request.jwt.claim.sub',a,true);
  set local role authenticated;
  for n in 1..3 loop
    insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_currency,payment_amount_subunits,
      settled_at,created_by,created_at,updated_at,original_settlement_id)
      values (g||n,g,a,'host','USD',n*300,n,a,n,n,case when n<>1 then g||1 end);
    insert into public.settlement_allocations(id,settlement_id,group_id,share_id,applied_amount_subunits,applied_currency,created_at)
      values(g||n,g||n,g,e,n*300,'USD',n);
  end loop;
  -- A different device uploads the first edit again with a future device clock.
  insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_currency,payment_amount_subunits,
    settled_at,created_by,created_at,updated_at,original_settlement_id)
    values(g||2,g,a,'host','USD',600,2,a,2,9000000000000,g||1)
    on conflict (id) do update set deleted_at=null,updated_at=excluded.updated_at;
  reset role;
  if public._share_remaining(e) is distinct from 1500 or
      (select count(*) from public.settlements where group_id=g and deleted_at is null) <> 1
      or not exists(select from public.settlements where id=g||3 and deleted_at is null)
      or (select count(*) from public.settlement_allocations where group_id=g) <> 3 then
    raise exception 'Replay revived a replacement. Remaining %',public._share_remaining(e); end if;
end $$;
rollback;
