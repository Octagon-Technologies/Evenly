-- The request key follows the bill across regrouping. No client can read this journal.
create table if not exists private.bill_add_requests (
  expense_id text not null,
  actor_id text not null,
  request_id uuid not null,
  payload jsonb not null,
  result jsonb not null,
  primary key (expense_id, actor_id, request_id)
);
alter table private.bill_add_requests enable row level security;
revoke all on private.bill_add_requests from public, anon, authenticated;

-- Only web-claim can authenticate a browser session. Add the attributed line and all of the
-- guest's units together, or roll back the price, claim, journal and history together.
create or replace function public.add_web_dish_once(
  p_expense_id text, p_group_id text, p_actor text, p_request_id uuid,
  p_label text, p_quantity integer, p_unit_price_subunits bigint, p_now bigint
) returns jsonb language plpgsql security definer set search_path = public as $$
declare
  v_payload jsonb := jsonb_build_array(p_label, p_quantity, p_unit_price_subunits);
  v_last private.bill_add_requests%rowtype;
  v_result jsonb;
  v_item text;
begin
  perform 1 from public.expenses where id = p_expense_id and group_id = p_group_id
    and split_mode = 'ITEMIZED' and deleted_at is null for update;
  if not found or not exists (select 1 from public.bill_participants
    where expense_id = p_expense_id and user_id = p_actor and deleted_at is null) then
    raise exception 'Not on this bill' using errcode = '22023';
  end if;
  select * into v_last from private.bill_add_requests
    where expense_id = p_expense_id and actor_id = p_actor and request_id = p_request_id;
  if found then
    if v_last.payload is distinct from v_payload then
      raise exception 'Changed dish request' using errcode = '22023';
    end if;
    return v_last.result;
  end if;
  if p_request_id is null or nullif(btrim(p_label), '') is null or coalesce(p_quantity, 0) <= 0
      or coalesce(p_unit_price_subunits, -1) < 0
      or (select count(*) from public.expense_items where expense_id = p_expense_id and deleted_at is null) >= 200 then
    raise exception 'Invalid dish or item limit reached' using errcode = '22023';
  end if;
  v_result := public.apply_web_bill_edit(p_expense_id, p_group_id, 'ADD', null,
    p_label, p_quantity, p_unit_price_subunits, p_actor, p_now);
  v_item := v_result->>'item_id';
  insert into public.item_claims(id, item_id, expense_id, group_id, user_id, quantity, created_at, updated_at)
    values (v_item || '__' || p_actor, v_item, p_expense_id, p_group_id, p_actor, p_quantity, p_now, p_now);
  insert into private.bill_add_requests(expense_id, actor_id, request_id, payload, result)
    values (p_expense_id, p_actor, p_request_id, v_payload, v_result);
  return v_result;
end;
$$;
revoke all on function public.add_web_dish_once(text, text, text, uuid, text, integer, bigint, bigint)
  from public, anon, authenticated;
grant execute on function public.add_web_dish_once(text, text, text, uuid, text, integer, bigint, bigint) to service_role;
