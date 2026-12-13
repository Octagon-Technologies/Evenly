-- One snapshot for the ceiling and its evidence. No share returns SQL NULL.
create or replace function public.web_bill_payments(p_expense_id text,p_user_id text)
returns jsonb language sql stable set search_path = pg_catalog, public as $$
  select jsonb_build_object(
    'owedSubunits', s.share_owed_subunits,
    'remainingSubunits', greatest(s.share_owed_subunits-coalesce(sum(a.applied_amount_subunits)
      filter (where st.id is not null),0),0),
    'payments', coalesce(jsonb_agg(jsonb_build_object(
      'id', st.id, 'amountSubunits', st.payment_amount_subunits,
      'hereSubunits', a.applied_amount_subunits, 'app', st.payment_app, 'settledAt', st.settled_at
    ) order by st.settled_at desc, st.id) filter (where st.from_user_id=p_user_id),'[]'::jsonb)
  )
  from public.shares s
  left join public.settlement_allocations a on a.share_id=s.id
  left join public.settlements st on st.id=a.settlement_id and st.deleted_at is null
  where s.expense_id=p_expense_id and s.user_id=p_user_id and s.deleted_at is null
  group by s.id
$$;
revoke all on function public.web_bill_payments(text,text) from public, anon, authenticated;
grant execute on function public.web_bill_payments(text,text) to service_role;
