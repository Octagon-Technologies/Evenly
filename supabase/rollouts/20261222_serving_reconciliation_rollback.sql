-- Rollback of 20261222_serving_reconciliation.sql: the five-argument set_web_item_servings and the
-- itemized_split that charges an over line per unit and withholds the whole bill. Bodies from origin/main.
-- Roll the web-claim function back first: the restored RPC has no p_expected_* or p_undo parameters and
-- the checked edit/undo RPCs are gone, so the newer function's calls would fail. Shares and payments are
-- kept; bills that hold an over line are refreshed at the end so their ceilings are withheld again.

drop function if exists public.undo_web_bill_edit_checked(text, text, bigint, jsonb, integer);
drop function if exists public.apply_web_bill_edit_checked(text, text, text, text, text, integer, bigint, text, bigint, jsonb, integer);
drop function if exists public.set_web_item_servings(text, text, jsonb, text, bigint, jsonb, int, boolean);
drop function if exists private.web_item_stale(text, jsonb, int);
drop function if exists private.servings_within(jsonb, jsonb);
drop function if exists private.item_servings(text);
drop function if exists private.canonical_servings(jsonb);

-- A guest's per-serving assignment for one line, the web twin of the app's `BillRepository.setServings`
-- (decided 2026-12-10: the web claim screen copies the app's "Assign each serving" sheet, and a guest
-- may assign any serving to anyone on the bill, exactly as the phone holder can). One transaction:
-- every live claim and share on the line is tombstoned, then each non-empty serving becomes a
-- quantity-1 portion `<item>__slot<N>`. The ids are the app's (`shareId` + slot portion), so the app
-- and the web converge on the same rows and `ClaimItemUi.servingSlots()` reads the order back.
-- Members are checked against `bill_participants`: the bill token authorises this bill, never
-- arbitrary user ids. Service role only (the web-claim edge function authorises the caller).
create or replace function public.set_web_item_servings(
  p_expense_id text,
  p_item_id text,
  p_servings jsonb,
  p_actor text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_group_id text;
  v_quantity int;
  v_slot jsonb;
  v_index int := 0;
  v_uid text;
  v_portion_id text;
begin
  select ei.group_id, ei.quantity into v_group_id, v_quantity
    from public.expense_items ei
    where ei.id = p_item_id and ei.expense_id = p_expense_id and ei.deleted_at is null
    for update;
  if not found then
    raise exception 'set_web_item_servings: item not on this bill';
  end if;
  if jsonb_typeof(p_servings) <> 'array' or jsonb_array_length(p_servings) > greatest(v_quantity, 1) then
    raise exception 'set_web_item_servings: more servings than the line has';
  end if;
  if exists (
    select 1 from jsonb_array_elements(p_servings) s, jsonb_array_elements_text(s) m(uid)
    where not exists (
      select 1 from public.bill_participants bp
      where bp.expense_id = p_expense_id and bp.user_id = m.uid and bp.deleted_at is null)
  ) then
    raise exception 'set_web_item_servings: not a participant of this bill';
  end if;

  update public.item_claims set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
    where item_id = p_item_id and deleted_at is null;
  update public.item_shares set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
    where item_id = p_item_id and deleted_at is null;

  for v_slot in select value from jsonb_array_elements(p_servings) loop
    v_portion_id := p_item_id || '__slot' || v_index;
    for v_uid in select distinct value from jsonb_array_elements_text(v_slot) loop
      insert into public.item_shares
        (id, item_id, expense_id, group_id, user_id, portion_id, quantity, added_by, created_at, updated_at)
      values
        (p_item_id || '__' || v_uid || '__' || v_portion_id, p_item_id, p_expense_id, v_group_id, v_uid,
         v_portion_id, 1, p_actor, p_now, p_now)
      on conflict (id) do update set
        deleted_at = null, quantity = 1, added_by = p_actor, updated_at = p_now,
        row_version = item_shares.row_version + 1;
    end loop;
    v_index := v_index + 1;
  end loop;

  return jsonb_build_object('ok', true);
end;
$$;
revoke all on function public.set_web_item_servings(text, text, jsonb, text, bigint)
  from public, anon, authenticated;
grant execute on function public.set_web_item_servings(text, text, jsonb, text, bigint) to service_role;

-- Mirrors BillSplit.kt. Numeric intermediates prevent bigint multiplication overflow.
-- NULL is the unclaimed weight, ordered before all real IDs on tied remainders.
create or replace function private.itemized_split(p_id text)
returns jsonb language sql stable set search_path = pg_catalog, public as $$
with
bill as (select * from public.expenses where id=p_id and split_mode='ITEMIZED'),
items as (
  select i.id, greatest(i.line_total_subunits,0) as price, i.quantity as qty
  from public.expense_items i join bill b on b.id=i.expense_id and b.group_id=i.group_id
  where i.deleted_at is null
),
slices as (
  select s.item_id, s.portion_id, array_agg(distinct s.user_id) as people,
         max(s.quantity) as units, min(s.quantity) <> max(s.quantity) as inconsistent
  from public.item_shares s join bill b on b.id=s.expense_id and b.group_id=s.group_id
  where s.deleted_at is null group by s.item_id, s.portion_id
),
portions as (
  select * from slices x where x.portion_id is not null or not exists
    (select from slices y where y.item_id=x.item_id and y.portion_id is not null)
),
solo as (
  select c.item_id, c.user_id as key, c.quantity::bigint as units, array[c.user_id] as people
  from public.item_claims c join bill b on b.id=c.expense_id and b.group_id=c.group_id
  join items i on i.id=c.item_id
  where c.deleted_at is null and c.quantity>0 and not
    (i.qty=1 and exists (select from portions p where p.item_id=i.id and p.portion_id is null))
),
pieces as (
  select item_id, 0 as kind, key, units, people, false as inconsistent from solo
  union all
  select p.item_id, 1, p.portion_id,
    case when p.portion_id is not null then greatest(p.units,0)
      else greatest(i.qty-coalesce((select sum(s.units) from solo s where s.item_id=i.id),0),0) end,
    p.people, p.portion_id is not null and p.inconsistent
  from portions p join items i on i.id=p.item_id
),
ordered as (
  select i.*, p.*,
    coalesce(sum(units) over (partition by i.id order by kind,key collate "C"
      rows between unbounded preceding and 1 preceding),0) as consumed,
    sum(units) over (partition by i.id) as assigned
  from items i join pieces p on p.item_id=i.id
),
-- Each of the first price % qty units gets one extra penny. Count those units in
-- this interval, avoiding both per-unit rounding and a row per serving.
pools as (
  select people, case when assigned>qty then
      units * case when qty<=0 then price else div(price::numeric + qty/2,qty) end
    else units * div(price::numeric,qty) + least(units,greatest(price%qty-consumed,0)) end as pool
  from ordered where units>0
),
food as (
  select u.user_id as uid, sum(u.owed) as subtotal
  from pools p cross join lateral private.split_units(p.pool::bigint,p.people) u group by u.user_id
),
stats as (
  select coalesce(sum(price),0) as total,
    coalesce(bool_and(qty=coalesce(assigned,0) and (qty>0 or price=0)),false) as complete,
    coalesce(bool_or(coalesce(assigned,0)>qty or inconsistent or (qty<=0 and price>0)),false) as invalid
  from items i left join (select item_id,sum(units) assigned,bool_or(inconsistent) inconsistent
    from pieces group by item_id) p on p.item_id=i.id
),
roster as (
  select distinct bp.user_id as uid from public.bill_participants bp
  join bill b on b.id=bp.expense_id and b.group_id=bp.group_id where bp.deleted_at is null
),
weights as (
  select uid, case when total=0 then 1 else subtotal end as w from food cross join stats
  union all
  select null, greatest(total-(select coalesce(sum(subtotal),0) from food),0) from stats where total>0
),
extras as (
  select name,amount,uid,w,sum(w) over (partition by name) as denominator
  from bill b cross join stats cross join weights
  cross join lateral (values ('charges',b.tax_subunits::numeric+b.gratuity_subunits+b.other_charges_subunits),
    ('discount',greatest(0,least(total,b.discount_subunits))),
    ('tip',case when b.tip_split_mode='PROPORTIONAL' then b.tip_subunits else 0 end)) a(name,amount)
  where amount<>0
),
ranked as (
  select *,div(amount*w,denominator) as base,
    row_number() over (partition by name order by mod(amount*w,denominator) desc, uid collate "C" nulls first) as rank
  from extras where denominator>0
),
parts as (
  select uid, (case when name='discount' then -1 else 1 end) *
    (base + case when rank<=amount-sum(base) over (partition by name) then 1 else 0 end) as amount
  from ranked
  union all
  select u.user_id, u.owed from bill b cross join stats
  cross join lateral private.split_units(b.tip_subunits,coalesce(
    (select array_agg(uid) from roster),(select array_agg(uid) from food))) u
  where b.tip_split_mode='EVEN' and b.tip_subunits<>0 and exists(select from food)
    and (exists (select from food where uid=u.user_id) or (complete and u.owed<>0))
),
owed as (
  select uid,sum(amount)::bigint as amount from
    (select uid,subtotal as amount from food union all select uid,amount from parts) t
    where uid is not null group by uid
)
select jsonb_build_object('owed',coalesce((select jsonb_object_agg(uid,amount) from owed),'{}'::jsonb),
  'invalid',invalid,'subtotal',total) from stats
$$;
revoke all on function private.itemized_split(text) from public, anon;
grant execute on function private.itemized_split(text) to authenticated, service_role;

do $$
declare target text;
begin
  for target in
    select e.id from public.expenses e
     where e.deleted_at is null and e.split_mode = 'ITEMIZED'
       and (private.itemized_split(e.id)->>'invalid')::boolean
       and exists (select from public.shares s where s.expense_id = e.id and s.deleted_at is null)
     order by e.id
  loop
    perform private.refresh_itemized_shares(target);
  end loop;
end $$;
