-- Keep old callers compatible. New callers require this entry point and must
-- never fall back to wrappers that can silently ignore p_more after rollback.
create or replace function public.edit_web_expense_checked(p_write jsonb)
returns jsonb language plpgsql set search_path=pg_catalog,public as $$
declare
  result jsonb;
  fields jsonb := p_write->'p_more';
  saved public.expenses%rowtype;
begin
  result := public.write_web_expense_with_people(p_write,false);
  if result->>'ok'='true' and jsonb_typeof(fields)='object' then
    select * into saved from public.expenses
      where id=p_write->>'p_expense_id' and group_id=p_write->>'p_group_id' for update;
    if not found
      or (fields ? 'date' and saved.expense_date is distinct from btrim(fields->>'date'))
      or (fields ? 'category' and saved.category_id is distinct from btrim(fields->>'category'))
      or (fields ? 'tax' and saved.tax_subunits is distinct from (fields->>'tax')::bigint)
      or (fields ? 'tip' and saved.tip_subunits is distinct from (fields->>'tip')::bigint)
    then
      raise exception 'Expense details did not persist' using errcode='23514';
    end if;
  end if;
  return result;
end $$;
revoke all on function public.edit_web_expense_checked(jsonb) from public,anon,authenticated;
grant execute on function public.edit_web_expense_checked(jsonb) to service_role;
