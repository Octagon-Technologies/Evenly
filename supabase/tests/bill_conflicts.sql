begin;
do $$
declare
  actor text := gen_random_uuid()::text;
  g text := 'g-'||actor;
  e text := 'e-'||actor;
  x jsonb;
  item jsonb;
  r jsonb;
begin
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values(g,'Test',g,1,actor,1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values(g,g,actor,'ACTIVE',true,1,1,1);
  insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,created_by,created_at,updated_at,split_version)
    values(e,g,'Bill',4000,'USD','2026-12-13','ITEMIZED',actor,1,2,2);
  insert into public.expense_items(id,group_id,expense_id,label,quantity,unit_price_subunits,line_total_subunits,sort_order,created_at,updated_at)
    values(g,g,e,'Dinner',1,4000,4000,1,1,2);
  select to_jsonb(b) into x from public.expenses b where b.id=e;
  select to_jsonb(i) into item from public.expense_items i where i.id=g;
  perform set_config('request.jwt.claim.sub',actor,true);
  set local role authenticated;
  for n in 1..2 loop
    r := public.save_bill(actor,e,4,false,
      p_expense=>x||'{"amount_subunits":3000,"updated_at":4}', p_base_split_version=>1,
      p_items=>jsonb_build_array(item||'{"line_total_subunits":3000,"unit_price_subunits":3000,"updated_at":4}'));
    if r#>>'{expense,status}' is distinct from 'superseded' then raise exception 'No rejection: %',r; end if;
  end loop;
  if r#>>'{canonical,items,0,line_total_subunits}' is distinct from '4000' then
    raise exception 'Missing winner after supersession'; end if;
  -- Same price, different dishes is still a conflict. Identical retries are safe.
  r := public.save_bill(actor,e,5,false,p_expense=>x,p_base_split_version=>1,
    p_items=>jsonb_build_array(item||'{"label":"Different"}'));
  if r#>>'{expense,status}' is distinct from 'superseded' then raise exception 'Same total replaced winner'; end if;
  r := public.save_bill(actor,e,6,false,p_expense=>x,p_base_split_version=>1,p_items=>jsonb_build_array(item));
  if r#>>'{expense,status}' is distinct from 'merged' then raise exception 'Identical retry refused'; end if;
  reset role;
  if not exists(select from public.expense_items where id=g and line_total_subunits=4000 and label='Dinner')
    or (select amount_subunits from public.expenses where id=e) <> 4000
    or (select count(*) from public.superseded_split_edits where expense_id=e) <> 1 then
    raise exception 'The losing write changed the winner or failed to record the audit'; end if;
end $$;
rollback;
