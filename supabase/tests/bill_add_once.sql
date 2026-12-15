begin;
do $$
declare
  g text := gen_random_uuid()::text;
  e text := g || '-dinner';
  r uuid := gen_random_uuid();
  saved jsonb;
  replay jsonb;
begin
  insert into public.groups(id,name,invite_token,created_at,created_by,updated_at) values (g,'Dinner',g,1,'host',1);
  insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values (g||'a',g,'host','ACTIVE',true,1,1,1),(g||'b',g,'guest','ACTIVE',false,1,1,1);
  insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,created_by,created_at,updated_at)
    values(e,g,'Dinner',2400,'USD','2026-12-13','ITEMIZED','host','host',1,1);
  insert into public.bill_participants(id,expense_id,group_id,user_id,created_at,updated_at) values (e||'u',e,g,'guest',1,1);
  insert into public.expense_items(id,expense_id,group_id,label,quantity,unit_price_subunits,line_total_subunits,sort_order,created_at,updated_at)
    values(e||'1',e,g,'Soup',1,2400,2400,0,1,1);
  saved := public.add_web_dish_once(e,g,'guest',r,'Rice',2,600,2);
  replay := public.add_web_dish_once(e,g,'guest',r,'Rice',2,600,3);
  if saved is distinct from replay or saved->>'item_id' is null or
     (select count(*) from public.expense_items where expense_id=e and label='Rice') <> 1 or
     (select amount_subunits from public.expenses where id=e) is distinct from 3600 or
     (select count(*) from public.pending_item_edits where expense_id=e) <> 1 or
     (select quantity from public.item_claims where item_id=saved->>'item_id' and user_id='guest' and deleted_at is null) is distinct from 2
     then raise exception 'duplicate or unclaimed dish % %', saved, replay; end if;
  begin
    perform public.add_web_dish_once(e,g,'guest',r,'Rice',2,700,4);
    raise exception 'payload mismatch accepted';
  exception when invalid_parameter_value then null;
  end;
  if has_function_privilege('authenticated','public.add_web_dish_once(text,text,text,uuid,text,integer,bigint,bigint)','execute')
    then raise exception 'direct client execution allowed'; end if;
end $$;
rollback;
