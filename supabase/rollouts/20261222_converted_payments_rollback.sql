-- Rollback of 20261222_converted_payments.sql. Refuses converted allocations again.
-- Do not run while converted payments exist: re-sending one would then fail (check with
--   select count(*) from public.settlement_allocations sa join public.settlements st on st.id=sa.settlement_id
--    where sa.applied_currency<>st.payment_currency;).
-- The two helpers stay: nothing else calls them, and dropping them is not needed to restore behaviour.
begin;

create or replace function private.check_mobile_allocation()
returns trigger language plpgsql set search_path=pg_catalog,public as $$
declare
  st public.settlements%rowtype;
  b public.expenses%rowtype;
  sh public.shares%rowtype;
  actor text := auth.uid()::text;
  applied numeric;
begin
  if current_user <> 'authenticated' then return null; end if;
  if tg_op='UPDATE' and (new.group_id,new.share_id,new.settlement_id,new.applied_currency,new.applied_amount_subunits)
    is not distinct from (old.group_id,old.share_id,old.settlement_id,old.applied_currency,old.applied_amount_subunits)
    then return null; end if;
  select * into st from public.settlements where id=new.settlement_id and group_id=new.group_id for update;
  if not found or actor is null or actor not in (st.from_user_id,st.to_user_id) then
    raise exception 'Only the parties can allocate this payment' using errcode='42501';
  end if;
  if tg_op='UPDATE' and (new.settlement_id,new.applied_currency,new.applied_amount_subunits)
    is distinct from (old.settlement_id,old.applied_currency,old.applied_amount_subunits) then
    raise exception 'Void and replace the payment to change amounts' using errcode='23514';
  end if;
  if new.applied_amount_subunits<=0 or new.applied_currency<>st.payment_currency
    or (select sum(applied_amount_subunits) from public.settlement_allocations where settlement_id=st.id)
      > st.payment_amount_subunits-st.extra_subunits then
    raise exception 'Invalid payment allocation' using errcode='23514';
  end if;
  -- Preserve voided history, including a payment created and corrected offline.
  if st.deleted_at is not null then return null; end if;
  select * into b from public.expenses where group_id=st.group_id and deleted_at is null
    and id=(select expense_id from public.shares where id=new.share_id) for update;
  select * into sh from public.shares where expense_id=b.id and id=new.share_id and deleted_at is null for update;
  if not found or b.currency<>new.applied_currency or sh.user_id<>st.from_user_id
     or st.from_user_id=st.to_user_id or b.payer_user_id is distinct from st.to_user_id then
    raise exception 'Payment does not match share' using errcode='23514';
  end if;
  select sum(a.applied_amount_subunits) into applied from public.settlement_allocations a
    join public.settlements s on s.id=a.settlement_id and s.deleted_at is null where a.share_id=sh.id;
  if applied>sh.share_owed_subunits then
    raise exception 'Payment exceeds remaining share' using errcode='23514';
  end if;
  return null;
end $$;
revoke all on function private.check_mobile_allocation() from public, anon, authenticated;
drop trigger if exists check_mobile_allocation on public.settlement_allocations;
create trigger check_mobile_allocation after insert or update on public.settlement_allocations
  for each row execute function private.check_mobile_allocation();

create or replace function public.save_payment(p_payment jsonb, p_allocations jsonb)
returns void language plpgsql set search_path=pg_catalog,public as $$
declare
  h public.settlements%rowtype;
  saved public.settlements%rowtype;
  a public.settlement_allocations%rowtype;
begin
  h := jsonb_populate_record(null::public.settlements,
    '{"row_version":1,"deep_link_attempted":false}'::jsonb || p_payment);
  if auth.uid() is null or auth.uid()::text not in (h.from_user_id,h.to_user_id) then
    raise exception 'Only payment parties may submit' using errcode='42501';
  end if;
  -- A build from before extra money sends no such key. It must be able to re-send a payment that has some.
  if h.extra_subunits is null then
    select st.extra_subunits into h.extra_subunits from public.settlements st where st.id=h.id;
    h.extra_subunits := coalesce(h.extra_subunits,0);
  end if;
  if h.payment_amount_subunits<=0 or h.extra_subunits<0 or jsonb_typeof(p_allocations) is distinct from 'array'
    or (select coalesce(sum((r->>'applied_amount_subunits')::bigint),0) from jsonb_array_elements(p_allocations) r)
      is distinct from h.payment_amount_subunits-h.extra_subunits then
    raise exception 'Incomplete allocation set' using errcode='23514';
  end if;
  insert into public.settlements as st select h.*
    on conflict (id) do update set
      deleted_at=coalesce(st.deleted_at,excluded.deleted_at),updated_at=greatest(st.updated_at,excluded.updated_at),
      row_version=greatest(st.row_version,excluded.row_version)
    where (st.group_id,st.from_user_id,st.to_user_id,st.payment_amount_subunits,st.payment_currency,st.original_settlement_id,st.extra_subunits)
      is not distinct from (excluded.group_id,excluded.from_user_id,excluded.to_user_id,excluded.payment_amount_subunits,
        excluded.payment_currency,excluded.original_settlement_id,excluded.extra_subunits)
    returning * into saved;
  if not found then raise exception 'Conflicting payment identity' using errcode='23514'; end if;
  for a in select * from jsonb_populate_recordset(null::public.settlement_allocations,p_allocations)
    order by share_id loop
    if a.settlement_id is distinct from h.id or a.group_id is distinct from h.group_id then
      raise exception 'Allocation belongs to another payment' using errcode='23514';
    end if;
    a.row_version := coalesce(a.row_version,1);
    insert into public.settlement_allocations as sa select a.*
      on conflict (id) do update set row_version=sa.row_version
      where (sa.settlement_id,sa.group_id,sa.share_id,sa.applied_amount_subunits,sa.applied_currency)
        is not distinct from (excluded.settlement_id,excluded.group_id,excluded.share_id,
          excluded.applied_amount_subunits,excluded.applied_currency);
    if not found then raise exception 'Conflicting allocation identity' using errcode='23514'; end if;
  end loop;
end $$;
revoke all on function public.save_payment(jsonb,jsonb) from public,anon;
grant execute on function public.save_payment(jsonb,jsonb) to authenticated;

commit;
