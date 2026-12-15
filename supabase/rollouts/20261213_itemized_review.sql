-- Read only. Review each discrepancy against the source receipt, participant identities
-- and active payment allocations. Never infer that a missing line is worth zero.
-- After review, an operator can call private.refresh_itemized_shares for an approved ID
-- in a transaction, then verify share IDs and balances before committing.
with review as (
  select e.id, c.calc, (c.calc->>'subtotal')::numeric + e.tax_subunits + e.gratuity_subunits
      + e.other_charges_subunits + e.tip_subunits - e.discount_subunits <> e.amount_subunits as mismatch,
      coalesce((select jsonb_object_agg(s.user_id,s.share_owed_subunits)
        from public.shares s where s.expense_id=e.id and s.deleted_at is null),'{}'::jsonb) as stored
    from public.expenses e cross join lateral (select private.itemized_split(e.id) as calc) c
    where e.deleted_at is null and e.split_mode='ITEMIZED'
)
select * from review where mismatch or (calc->>'invalid')::boolean or stored <> calc->'owed';
