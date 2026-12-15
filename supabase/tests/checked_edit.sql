begin;
insert into public.groups(id,name,invite_token,created_at,created_by,updated_at)
  values ('checked-edit','Test','checked-edit',1,'host',1);
insert into public.members(id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
  values ('checked-edit','checked-edit','host','ACTIVE',true,1,1,1);
insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,payer_user_id,created_by,created_at,updated_at)
  values('checked-edit','checked-edit','Dinner',2400,'USD','2026-12-13','EVEN','host','host',1,1);
do $$
declare r jsonb;
begin
  r := public.edit_web_expense_checked('{"p_expense_id":"checked-edit","p_group_id":"checked-edit",
    "p_actor":"host","p_now":5,"p_more":{"date":"2026-12-12","category":"food"}}');
  if r->>'ok' is distinct from 'true' or not exists(select from public.expenses where id='checked-edit'
    and expense_date='2026-12-12' and category_id='food') then raise exception 'Date not persisted: %',r; end if;
end $$;
-- Emulate the old wrapper after a partial rollback. It only writes the title.
create or replace function public.write_web_expense_with_people(p_write jsonb,p_create boolean)
returns jsonb language plpgsql as $$
begin
  update public.expenses set title=p_write->>'p_title' where id=p_write->>'p_expense_id';
  return '{"ok":true,"changed":true}';
end $$;
do $$
begin
  begin
    perform public.edit_web_expense_checked('{"p_expense_id":"checked-edit","p_group_id":"checked-edit",
      "p_actor":"host","p_now":6,"p_title":"Changed","p_more":{"date":"2026-12-11"}}');
    raise exception 'Ignored date was confirmed';
  exception when check_violation then null; end;
  if (select title from public.expenses where id='checked-edit')<>'Dinner' then raise exception 'Partial edit survived'; end if;
end $$;
rollback;
