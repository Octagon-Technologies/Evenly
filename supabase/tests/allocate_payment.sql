begin;
do $$
declare
  other_user text := gen_random_uuid()::text; h jsonb; allocations jsonb;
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
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at) values(g||13,g,other_user,'ACTIVE',false,1,1,1);
  perform set_config('request.jwt.claim.sub',a,true);
  set local role authenticated;
  insert into public.settlements(id,group_id,from_user_id,to_user_id,payment_currency,payment_amount_subunits,
    settled_at,created_by,created_at,updated_at) values (g,g,a,'host','USD',500,1,a,1,1);
  perform set_config('request.jwt.claim.sub',other_user,true);
  begin
    insert into public.settlement_allocations(id,settlement_id,group_id,share_id,applied_amount_subunits,applied_currency,created_at)
      values(g,g,g,e,500,'USD',1);
    raise exception 'Third member allocated another payment';
  exception when insufficient_privilege then null; end;
  perform set_config('request.jwt.claim.sub',a,true);
  select to_jsonb(st) into h from public.settlements st where id=g;
  allocations := jsonb_build_array(jsonb_build_object('id',g,'settlement_id',g,'group_id',g,'share_id',e,
    'applied_amount_subunits',500,'applied_currency','USD','created_at',2,'row_version',1));
  perform public.save_payment(h,allocations);
  perform public.save_payment(h,allocations);
  -- A stale peer tries to apply a full 2400 independently. Its header must also roll back.
  begin
    perform public.save_payment(h||jsonb_build_object('id',e,'payment_amount_subunits',2400),
      jsonb_build_array(allocations->0 || jsonb_build_object('id',e,'settlement_id',e,'applied_amount_subunits',2400)));
    raise exception 'Peer overpaid';
  exception when check_violation then null; end;
  begin
    perform public.save_payment(h||jsonb_build_object('id',e),'[]');
    raise exception 'Empty payment accepted';
  exception when check_violation then null; end;
  begin
    perform public.save_payment(h||jsonb_build_object('id',e),
      jsonb_build_array(allocations->0 || jsonb_build_object('id',e,'settlement_id',e,'applied_currency','JPY')));
    raise exception 'Currency mismatch accepted';
  exception when check_violation then null; end;
  reset role;
  if public._share_remaining(e) is distinct from 1900
    or (select count(*) from public.settlements where group_id=g)<>1
    or (select count(*) from public.settlement_allocations where group_id=g)<>1 then
    raise exception 'Partial settlement persisted'; end if;
end $$;
rollback;
