-- Under PostgREST the child triggers run as the writer. Only the pure allocator
-- needs a definer bridge, since the existing web helper is service-only. It reads no tables.
grant usage on schema private to service_role;
create or replace function private.split_units(total bigint, people text[])
returns table(user_id text, owed bigint) language sql immutable security definer set search_path=pg_catalog as $$
  select * from public._web_even_split(total,people)
$$;
revoke all on function private.split_units(bigint,text[]) from public, anon;
grant execute on function private.split_units(bigint,text[]) to authenticated, service_role;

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

-- Serialize with the payment allocator. Run as the writer so a client never gains
-- access to a bill it cannot see. Reuse a moved or previously paid ID on reactivation.
create or replace function private.refresh_itemized_shares(p_id text)
returns void language plpgsql set search_path = pg_catalog, public as $$
declare
  b public.expenses%rowtype;
  calc jsonb;
  amounts jsonb;
  stamp bigint := (extract(epoch from clock_timestamp())*1000)::bigint;
begin
  select * into b from public.expenses where id=p_id and split_mode='ITEMIZED' and deleted_at is null for update;
  if not found then return; end if;
  calc := private.itemized_split(p_id);
  amounts := calc->'owed';
  -- During an older phone's multi-request edit the header can arrive before the lines.
  -- Withhold payment ceilings until the inputs agree. Keep every ID and allocation.
  if (calc->>'invalid')::boolean or (calc->>'subtotal')::numeric + b.tax_subunits + b.gratuity_subunits
      + b.other_charges_subunits + b.tip_subunits - b.discount_subunits <> b.amount_subunits then
    amounts := '{}'::jsonb;
  end if;
  update public.shares sh set deleted_at=stamp, updated_at=stamp, row_version=sh.row_version+1
    where sh.expense_id=p_id and sh.deleted_at is null and not (amounts ? sh.user_id);
  insert into public.shares as sh(id,expense_id,user_id,share_owed_subunits,created_at,updated_at)
    select coalesce(prior.id,p_id||'__'||x.key),p_id,x.key,x.value::bigint,stamp,stamp
    from jsonb_each_text(amounts) x
    left join lateral (
      select s.id from public.shares s where s.expense_id=p_id and s.user_id=x.key
      order by (s.deleted_at is null) desc, exists(
        select from public.settlement_allocations a where a.share_id=s.id) desc,
        s.updated_at desc, s.id limit 1
    ) prior on true
  on conflict (id) do update set share_owed_subunits=excluded.share_owed_subunits,
    deleted_at=null, updated_at=stamp, row_version=sh.row_version+1
    where sh.expense_id=excluded.expense_id and sh.user_id=excluded.user_id
      and (sh.deleted_at is not null or sh.share_owed_subunits<>excluded.share_owed_subunits);
end;
$$;
revoke all on function private.refresh_itemized_shares(text) from public, anon;
grant execute on function private.refresh_itemized_shares(text) to authenticated, service_role;

-- Transition tables cover direct mobile upserts, save_bill, join, web edits and undo.
-- One pass per affected bill per statement. Regroup changes IDs together and preserves
-- already-computed shares, so never derive from an intermediate regroup state.
create or replace function private.refresh_changed_bills()
returns trigger language plpgsql set search_path = pg_catalog, public as $$
declare target text;
begin
  if current_setting('evenly.regroup', true) = '1' then return null; end if;
  for target in select distinct expense_id from changed order by expense_id loop
    perform private.refresh_itemized_shares(target);
  end loop;
  return null;
end;
$$;
revoke all on function private.refresh_changed_bills() from public, anon, authenticated;

do $$
declare t text; op text;
begin
  foreach t in array array['expense_items','item_claims','item_shares','bill_participants'] loop
    foreach op in array array['insert','update'] loop
      execute format('drop trigger if exists refresh_bill_%s on public.%I',op,t);
      execute format('create trigger refresh_bill_%s after %s on public.%I referencing new table as changed
        for each statement execute function private.refresh_changed_bills()',op,op,t);
    end loop;
  end loop;
end $$;

create or replace function private.refresh_bill_extras()
returns trigger language plpgsql set search_path = pg_catalog, public as $$
begin
  if new.split_mode='ITEMIZED' and current_setting('evenly.regroup', true) is distinct from '1' then
    perform private.refresh_itemized_shares(new.id);
  end if;
  return null;
end;
$$;
revoke all on function private.refresh_bill_extras() from public, anon, authenticated;
drop trigger if exists refresh_bill_extras on public.expenses;
create trigger refresh_bill_extras after update of amount_subunits, tax_subunits, tip_subunits,
  tip_split_mode, gratuity_subunits, discount_subunits, other_charges_subunits, split_mode
  on public.expenses for each row
  when ((old.amount_subunits,old.tax_subunits,old.tip_subunits,old.tip_split_mode,old.gratuity_subunits,
      old.discount_subunits,old.other_charges_subunits,old.split_mode) is distinct from
    (new.amount_subunits,new.tax_subunits,new.tip_subunits,new.tip_split_mode,new.gratuity_subunits,
      new.discount_subunits,new.other_charges_subunits,new.split_mode))
  execute function private.refresh_bill_extras();

create or replace function public._replace_expense_shares(p_expense_id text, p_shares jsonb, p_now bigint)
returns void language plpgsql as $$
declare
  v_ids text[];
begin
  -- Never replace a moved, paid ID with the generated ID from an old client.
  -- Until the first items arrive, retain the original create payload.
  if exists (select from public.expenses e where e.id=p_expense_id and e.split_mode='ITEMIZED'
      and exists (select from public.expense_items i where i.expense_id=e.id)) then
    perform private.refresh_itemized_shares(p_expense_id);
    return;
  end if;
  select coalesce(array_agg(s->>'id'), array[]::text[]) into v_ids
    from jsonb_array_elements(p_shares) s;

  update public.shares
     set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
   where expense_id = p_expense_id
     and deleted_at is null
     and id <> all(v_ids);

  -- Base row, not null: see _expense_defaults() for why. `shares.row_version` is `not null default 1`,
  -- so a payload without it becomes an explicit NULL and the whole share set fails to insert.
  insert into public.shares as sh
    select * from jsonb_populate_recordset(public._share_defaults(), p_shares)
  on conflict (id) do update set
    user_id              = excluded.user_id,
    share_owed_subunits  = excluded.share_owed_subunits,
    share_units          = excluded.share_units,
    share_percentage     = excluded.share_percentage,
    share_exact_subunits = excluded.share_exact_subunits,
    updated_at           = excluded.updated_at,
    deleted_at           = excluded.deleted_at,
    row_version          = sh.row_version + 1;
end;
$$;
