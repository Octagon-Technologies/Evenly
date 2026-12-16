begin;
do $$
declare
  handoff jsonb;
  nominees jsonb;
  a text := gen_random_uuid()::text;
  g text := 'group-'||a;
begin
  insert into public.groups(id,name,invite_token,admin_user_id,created_at,created_by,updated_at) values(g,'House',g,a,1,a,1);
  insert into public.members(id,group_id,user_id,joined_at,created_at,updated_at,is_admin)
    values(g,g,a,1,1,1,true),(g||'1',g,'friend',2,1,1,false),(g||'2',g,'later',3,1,1,false);
  perform set_config('request.jwt.claim.sub',a,true);
  set local role authenticated;
  insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,created_by,created_at,updated_at)
    values(g,g,'Dinner',3000,'USD','2026-12-13','EVEN',a,a,1,1);
  select jsonb_agg(to_jsonb(r)||'{"name":"Cabin","admin_user_id":"later"}'::jsonb)
    into handoff from public.groups r where id=g;
  select jsonb_agg(to_jsonb(r)||'{"is_admin":true}'::jsonb)
    into nominees from public.members r where id=g||'2';
  begin
    perform public.leave_group(g,999,5,handoff,nominees);
    raise exception 'Allowed stale departure after rejoin';
  exception when insufficient_privilege then null; end;
  if not exists(select from public.groups where id=g and name='House') then
    raise exception 'Failed leave committed partial handoff'; end if;
  perform public.leave_group(g,1,5,handoff,nominees);
  perform public.leave_group(g,1,5,handoff,nominees);
  reset role;
  if not exists(select from public.expenses where id=g and amount_subunits=3000)
    or not exists(select from public.members where id=g and status='LEFT' and not is_admin)
    or not exists(select from public.groups where id=g and admin_user_id='friend' and name='Cabin')
    or (select count(*) from public.members where group_id=g and is_admin and status='ACTIVE') <> 1
    or not exists(select from public.members where id=g||'1' and is_admin and row_version=2) then
    raise exception 'Missing ledger, duplicate promotion or wrong successor'; end if;
end $$;
rollback;
