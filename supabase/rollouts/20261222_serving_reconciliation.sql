-- Too many servings after a quantity drop (Session 06, option C; docs/release/dec-2026-feedback/
-- 06-serving-reconciliation.md). Bodies extracted from schema.sql so the hosted copies stay byte-equal.
--  1. private.itemized_split: a line with more servings than its quantity is charged to nobody (its price
--     stays unclaimed, so the payer carries it) and no longer withholds the whole bill's shares. Twin of
--     BillSplit.kt; test-vectors/bill-split.json is the truth for both.
--  2. set_web_item_servings: up to max(quantity, servings held) servings, never adds one past the
--     quantity, optional stale check (p_expected_servings, p_expected_quantity) and p_undo. The old
--     five-argument form is dropped; five-argument calls resolve to the new one through its defaults,
--     so the deployed web-claim function keeps working before and after its own deploy.
--  3. apply_web_bill_edit_checked / undo_web_bill_edit_checked: the same stale check for the sheet's
--     "Make it N servings again" and its Undo. New functions; nothing calls them until web-claim does.
--  4. Backfill: bills whose shares were withheld only because of an overclaim get their payable shares.
--
-- Order: this file, then the web-claim function that forwards the new parameters, then the web bundle.
-- Before applying, compare the hosted itemized_split and set_web_item_servings bodies with origin/main
-- (supabase/AGENTS.md). Rollback: 20261222_serving_reconciliation_rollback.sql.

-- ==== extracted from schema.sql ====
-- A line's servings as a comparable value: empty servings dropped, each serving's people distinct and
-- sorted, the servings sorted. Order and empty slots are display detail (the empties follow from the
-- quantity, which is checked on its own), so two clients that list the same servings differently agree.
create or replace function private.canonical_servings(p_servings jsonb)
returns jsonb language sql immutable set search_path = pg_catalog as $$
  select coalesce(jsonb_agg(slot order by slot::text collate "C"), '[]'::jsonb)
  from (
    select (select jsonb_agg(m order by m collate "C")
              from (select distinct value as m from jsonb_array_elements_text(s.value)) d) as slot
    from jsonb_array_elements(case when jsonb_typeof(p_servings) = 'array' then p_servings else '[]' end) s
    where jsonb_typeof(s.value) = 'array' and jsonb_array_length(s.value) > 0
  ) x
$$;
revoke all on function private.canonical_servings(jsonb) from public, anon, authenticated;

-- The servings a line holds now, read the way the web's `servingSlots` (web/src/lib/lines.ts) and the
-- app's `servingSlots()` draw them: a solo claim of n is n servings of one person, a portion is its
-- quantity of servings of its members, and a legacy no-portion set (only when the line has no portions)
-- fills what the solo claims left. Nothing is capped at the quantity, so an over line reads in full.
create or replace function private.item_servings(p_item_id text)
returns jsonb language sql stable set search_path = pg_catalog, public as $$
  with item as (
    select quantity from public.expense_items where id = p_item_id
  ), portions as (
    select jsonb_agg(distinct s.user_id) as members, greatest(max(s.quantity), 0) as n
    from public.item_shares s where s.item_id = p_item_id and s.deleted_at is null and s.portion_id is not null
    group by s.portion_id
  ), claims as (
    -- A one-unit line shared by a legacy set ignores solo claims, as itemized_split does.
    select jsonb_build_array(c.user_id) as members, greatest(c.quantity, 0) as n
    from public.item_claims c where c.item_id = p_item_id and c.deleted_at is null
      and not ((select quantity from item) = 1 and not exists (select from portions) and exists (
        select from public.item_shares s where s.item_id = p_item_id and s.deleted_at is null and s.portion_id is null))
  ), legacy as (
    select jsonb_agg(distinct s.user_id) as members,
      greatest((select quantity from item) - coalesce((select sum(n) from claims), 0), 0) as n
    from public.item_shares s where s.item_id = p_item_id and s.deleted_at is null and s.portion_id is null
    having count(*) > 0 and not exists (select from portions)
  ), rows as (
    select * from claims union all select * from portions union all select * from legacy
  )
  select private.canonical_servings(coalesce(jsonb_agg(r.members), '[]'::jsonb))
  from rows r cross join lateral generate_series(1, r.n)
$$;
revoke all on function private.item_servings(text) from public, anon, authenticated;

-- True when every serving in p_part is also in p_whole, counting repeats. Both canonical.
create or replace function private.servings_within(p_part jsonb, p_whole jsonb)
returns boolean language sql immutable set search_path = pg_catalog as $$
  select not exists (
    select from (select value::text as k, count(*) as n from jsonb_array_elements(p_part) group by 1) a
    left join (select value::text as k, count(*) as n from jsonb_array_elements(p_whole) group by 1) b using (k)
    where a.n > coalesce(b.n, 0))
$$;
revoke all on function private.servings_within(jsonb, jsonb) from public, anon, authenticated;

-- NULL when the line still has the quantity and servings a sheet showed (a NULL expectation is not
-- checked), else the answer a stale write returns. The caller holds the line's row lock.
create or replace function private.web_item_stale(p_item_id text, p_expected_servings jsonb, p_expected_quantity int)
returns jsonb language sql stable set search_path = pg_catalog, public as $$
  select jsonb_build_object('ok', false, 'reason', 'STALE', 'quantity', i.quantity, 'servings', s.servings)
  from public.expense_items i cross join lateral (select private.item_servings(i.id) as servings) s
  where i.id = p_item_id
    and ((p_expected_quantity is not null and p_expected_quantity <> i.quantity)
      or (p_expected_servings is not null and private.canonical_servings(p_expected_servings) <> s.servings))
$$;
revoke all on function private.web_item_stale(text, jsonb, int) from public, anon, authenticated;

-- A guest's per-serving assignment for one line, the web twin of the app's `BillRepository.setServings`
-- (decided 2026-12-10: the web claim screen copies the app's "Assign each serving" sheet, and a guest
-- may assign any serving to anyone on the bill, exactly as the phone holder can). One transaction:
-- every live claim and share on the line is tombstoned, then each non-empty serving becomes a
-- quantity-1 portion `<item>__slot<N>`, N its position in `p_servings`. The ids are the app's
-- (`shareId` + slot portion), so the app and the web converge on the same rows and
-- `ClaimItemUi.servingSlots()` reads the order back.
-- Members are checked against `bill_participants`: the bill token authorises this bill, never
-- arbitrary user ids. Service role only (the web-claim edge function authorises the caller).
--
-- Too many servings (docs/release/dec-2026-feedback/06-serving-reconciliation.md, option C): a quantity
-- drop never touches servings, so a line can hold more than its quantity. Such a line is charged to
-- nobody (private.itemized_split) until someone takes a serving off or raises the quantity again.
--  - `p_expected_servings` / `p_expected_quantity` are what the sheet showed. If either no longer matches,
--    nothing is written and the answer is `{ok:false, reason:'STALE', quantity, servings}`, so a pick
--    made elsewhere is never overwritten. Both default to NULL, so an older caller keeps working on a
--    normal line; on a line that is over, a write without `p_expected_servings` is answered STALE,
--    because an older sheet draws only `quantity` servings and its write would drop the rest.
--  - While a line is over, a write may only keep or take off whole servings (no one is added or swapped).
--    The rest are renumbered `__slot0..n-1` in the order sent.
--  - No write may add a serving past the quantity, except `p_undo`, which puts back exactly one serving
--    on top of what the sheet showed (the Undo of a take-off) and needs both expected values.
-- The five-argument form is dropped, not kept beside this one: with both, a five-argument call is
-- ambiguous and fails.
drop function if exists public.set_web_item_servings(text, text, jsonb, text, bigint);
create or replace function public.set_web_item_servings(
  p_expense_id text,
  p_item_id text,
  p_servings jsonb,
  p_actor text,
  p_now bigint,
  p_expected_servings jsonb default null,
  p_expected_quantity int default null,
  p_undo boolean default false
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_group_id text;
  v_quantity int;
  v_stale jsonb;
  v_current jsonb;
  v_held int;
  v_next jsonb;
  v_count int;
  v_over boolean;
  v_list jsonb := p_servings;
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
  if jsonb_typeof(p_servings) <> 'array' or exists (
    select 1 from jsonb_array_elements(p_servings) s where jsonb_typeof(s) <> 'array') then
    raise exception 'set_web_item_servings: servings must be a list of member lists';
  end if;

  v_stale := private.web_item_stale(p_item_id, p_expected_servings, p_expected_quantity);
  if v_stale is not null then
    return v_stale;
  end if;
  v_current := private.item_servings(p_item_id);
  v_held := jsonb_array_length(v_current);
  v_over := v_held > v_quantity;
  if p_expected_servings is null and v_over then
    return jsonb_build_object('ok', false, 'reason', 'STALE', 'quantity', v_quantity, 'servings', v_current);
  end if;
  if p_undo and (p_expected_servings is null or p_expected_quantity is null) then
    raise exception 'set_web_item_servings: undo needs the servings and quantity it undoes';
  end if;

  if exists (
    select 1 from jsonb_array_elements(p_servings) s, jsonb_array_elements_text(s) m(uid)
    where not exists (
      select 1 from public.bill_participants bp
      where bp.expense_id = p_expense_id and bp.user_id = m.uid and bp.deleted_at is null)
  ) then
    raise exception 'set_web_item_servings: not a participant of this bill';
  end if;
  if jsonb_array_length(p_servings) > greatest(v_quantity, v_held + case when p_undo then 1 else 0 end, 1) then
    raise exception 'set_web_item_servings: more servings than the line has';
  end if;

  v_next := private.canonical_servings(p_servings);
  v_count := jsonb_array_length(v_next);
  if p_undo then
    if not ((not v_over and v_count <= v_quantity)
            or (v_count = v_held + 1 and private.servings_within(v_current, v_next))) then
      raise exception 'set_web_item_servings: adds a serving past the quantity';
    end if;
  elsif v_over then
    if not private.servings_within(v_next, v_current) then
      raise exception 'set_web_item_servings: too many servings, only taking one off is allowed';
    end if;
  elsif v_count > v_quantity then
    raise exception 'set_web_item_servings: adds a serving past the quantity';
  end if;

  -- Over the quantity, every serving is held, so an empty entry can only be one taken off: drop it so
  -- the rest renumber `__slot0..n-1`.
  if v_over or v_count > v_quantity then
    select coalesce(jsonb_agg(s.value order by s.ord), '[]'::jsonb) into v_list
      from jsonb_array_elements(p_servings) with ordinality s(value, ord)
      where jsonb_array_length(s.value) > 0;
  end if;

  update public.item_claims set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
    where item_id = p_item_id and deleted_at is null;
  update public.item_shares set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
    where item_id = p_item_id and deleted_at is null;

  for v_slot in select value from jsonb_array_elements(v_list) loop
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
revoke all on function public.set_web_item_servings(text, text, jsonb, text, bigint, jsonb, int, boolean)
  from public, anon, authenticated;
grant execute on function public.set_web_item_servings(text, text, jsonb, text, bigint, jsonb, int, boolean)
  to service_role;

-- The servings sheet's "Make it N servings again" and its Undo (Session 06 option C) with the same stale
-- check as set_web_item_servings: the line is locked, and if its quantity or servings no longer match what
-- the sheet showed, nothing is written and the STALE answer comes back. Otherwise these are exactly
-- apply_web_bill_edit / undo_web_bill_edit in the same transaction. The edge function calls them only
-- when the page sends what it showed, so older pages keep using the unchecked RPCs.
create or replace function public.apply_web_bill_edit_checked(
  p_expense_id text,
  p_group_id text,
  p_kind text,
  p_item_id text,
  p_label text,
  p_quantity integer,
  p_unit_price_subunits bigint,
  p_actor text,
  p_now bigint,
  p_expected_servings jsonb,
  p_expected_quantity integer
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_stale jsonb;
begin
  if p_expected_servings is null or p_expected_quantity is null then
    raise exception 'apply_web_bill_edit_checked: expected servings and quantity required';
  end if;
  perform 1 from public.expense_items
    where id = p_item_id and expense_id = p_expense_id and deleted_at is null for update;
  if not found then
    raise exception 'apply_web_bill_edit: item not on this bill';
  end if;
  v_stale := private.web_item_stale(p_item_id, p_expected_servings, p_expected_quantity);
  if v_stale is not null then
    return v_stale;
  end if;
  return public.apply_web_bill_edit(p_expense_id, p_group_id, p_kind, p_item_id, p_label, p_quantity,
    p_unit_price_subunits, p_actor, p_now) || jsonb_build_object('ok', true);
end;
$$;
revoke all on function public.apply_web_bill_edit_checked(text, text, text, text, text, integer, bigint, text, bigint, jsonb, integer)
  from public, anon, authenticated;
grant execute on function public.apply_web_bill_edit_checked(text, text, text, text, text, integer, bigint, text, bigint, jsonb, integer)
  to service_role;

-- Locks the log row before the line, the order undo_web_bill_edit takes them in.
create or replace function public.undo_web_bill_edit_checked(
  p_edit_id text,
  p_actor text,
  p_now bigint,
  p_expected_servings jsonb,
  p_expected_quantity integer
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_item_id text;
  v_stale jsonb;
begin
  if p_expected_servings is null or p_expected_quantity is null then
    raise exception 'undo_web_bill_edit_checked: expected servings and quantity required';
  end if;
  select item_id into v_item_id from public.pending_item_edits where id = p_edit_id for update;
  if v_item_id is not null then
    perform 1 from public.expense_items where id = v_item_id for update;
    v_stale := private.web_item_stale(v_item_id, p_expected_servings, p_expected_quantity);
    if v_stale is not null then
      return v_stale || jsonb_build_object('changed', false);
    end if;
  end if;
  return public.undo_web_bill_edit(p_edit_id, p_actor, p_now) || jsonb_build_object('ok', true);
end;
$$;
revoke all on function public.undo_web_bill_edit_checked(text, text, bigint, jsonb, integer)
  from public, anon, authenticated;
grant execute on function public.undo_web_bill_edit_checked(text, text, bigint, jsonb, integer)
  to service_role;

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
-- A line with more servings assigned than its quantity is charged to nobody, like an
-- unassigned line: its price stays in the unclaimed weight below and its people get no row
-- from it (not a zero row, which would hand them an EVEN tip slice).
pools as (
  select people, units * div(price::numeric,qty) + least(units,greatest(price%qty-consumed,0)) as pool
  from ordered where units>0 and assigned<=qty
),
food as (
  select u.user_id as uid, sum(u.owed) as subtotal
  from pools p cross join lateral private.split_units(p.pool::bigint,p.people) u group by u.user_id
),
stats as (
  select coalesce(sum(price),0) as total,
    coalesce(bool_and(qty=coalesce(assigned,0) and (qty>0 or price=0)),false) as complete,
    coalesce(bool_or(inconsistent or (qty<=0 and price>0)),false) as invalid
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
-- ==== end of extracted bodies ====

-- 4. Backfill. Same shape as 20261216_itemized_backfill.sql: a bill that does not add up is skipped, never
-- guessed, and a bill whose stored shares already match is left alone, so this is safe to run again.
-- Review first with 20261213_itemized_review.sql: the rows it lists that hold an over line are the ones
-- this changes. Paid share ids are reused by refresh_itemized_shares.
do $$
declare
  target text;
  left_over integer;
begin
  for target in
    select e.id from public.expenses e cross join lateral (select private.itemized_split(e.id) as calc) c
     where e.deleted_at is null and e.split_mode = 'ITEMIZED'
       and not (c.calc->>'invalid')::boolean
       and (c.calc->>'subtotal')::numeric + e.tax_subunits + e.gratuity_subunits + e.other_charges_subunits
           + e.tip_subunits - e.discount_subunits = e.amount_subunits
       and c.calc->'owed' <> coalesce((select jsonb_object_agg(s.user_id, s.share_owed_subunits)
             from public.shares s where s.expense_id = e.id and s.deleted_at is null), '{}'::jsonb)
     order by e.id
  loop
    perform private.refresh_itemized_shares(target);
    if private.itemized_split(target)->'owed' <> coalesce((select jsonb_object_agg(s.user_id, s.share_owed_subunits)
         from public.shares s where s.expense_id = target and s.deleted_at is null), '{}'::jsonb) then
      raise exception 'serving reconciliation backfill: % did not converge', target;
    end if;
  end loop;

  select count(*) into left_over from public.settlement_allocations a
    join public.settlements st on st.id = a.settlement_id and st.deleted_at is null
    left join public.shares s on s.id = a.share_id where s.id is null;
  if left_over > 0 then raise exception 'serving reconciliation backfill: % payments have no share', left_over; end if;
end $$;
