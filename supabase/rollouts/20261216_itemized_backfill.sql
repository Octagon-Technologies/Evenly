-- Writes the payable shares of itemized bills last changed before 20261213_itemized_shares.sql went live.
-- Its triggers run only when a bill changes, so untouched bills had no server shares and the web page left
-- them out of every balance. Amounts come from private.itemized_split, the twin of BillSplit.kt, which the
-- app already shows. Reviewed 2026-12-16 with 20261213_itemized_review.sql: 19 bills, every one adding up
-- to its total, none invalid. Five payment allocations already name the share IDs this creates.
--
-- A bill that does not add up is skipped, never guessed. Safe to run again: a correct bill is left alone.
-- Rollback: soft-delete the shares whose created_at falls in this run. ACME also has one amount updated.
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
      raise exception 'itemized backfill: % did not converge', target;
    end if;
  end loop;

  -- A payment must never land on a share that still does not exist.
  select count(*) into left_over from public.settlement_allocations a
    join public.settlements st on st.id = a.settlement_id and st.deleted_at is null
    left join public.shares s on s.id = a.share_id where s.id is null;
  if left_over > 0 then raise exception 'itemized backfill: % payments still have no share', left_over; end if;
end $$;
