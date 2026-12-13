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
  declare original jsonb; split jsonb; change jsonb;
  begin
    select to_jsonb(b) into original from public.expenses b where id=e;
    select jsonb_agg(to_jsonb(s)) into split from public.shares s where expense_id=e;
    for change in select * from jsonb_array_elements('[{"currency":"EUR"},{"payer_user_id":"other"}]') loop
      replay := public.merge_expense(original||change||'{"updated_at":5,"split_version":2}',split,1,'guest');
      if replay->>'status' is distinct from 'superseded' or (select currency from public.expenses where id=e)<>'USD'
        or (select payer_user_id from public.expenses where id=e)<>'host'
        or public._share_remaining(e||'b') is distinct from 1900 then
        raise exception 'Moved a live credit: %', change; end if;
    end loop;
    begin
      update public.expenses set currency='EUR' where id=e;
      raise exception 'Direct legacy write moved a live credit';
    exception when check_violation then null;
    end;
    update public.settlements set deleted_at=6 where id=first_result->>'settlement_id';
    replay := public.merge_expense(original||'{"currency":"EUR","updated_at":7,"split_version":2}',split,1,'guest');
    if (select currency from public.expenses where id=e) <> 'EUR' then raise exception 'Void still blocks edit'; end if;
  end;
end $$;
rollback;
