create or replace function public.settlement_party_guard()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
begin
  -- A void is final. An old full-row upsert must never resurrect a corrected payment,
  -- even from one of its parties or with a timestamp ahead of the server clock.
  if tg_op='UPDATE' and old.deleted_at is not null and new.deleted_at is null then
    return old;
  end if;
  if tg_op='INSERT' and new.deleted_at is null then
    perform pg_advisory_xact_lock(hashtextextended(coalesce(new.original_settlement_id,new.id), 73));
    -- A legacy client may upload a replacement before the root in the same batch.
    if new.original_settlement_id is null and exists (
        select from public.settlements s where s.original_settlement_id=new.id and s.group_id=new.group_id
          and s.deleted_at is null) then
      new.deleted_at := (extract(epoch from clock_timestamp())*1000)::bigint;
      new.updated_at := greatest(new.updated_at+1,new.deleted_at);
    end if;
  end if;
  -- Making a group from one-time bills (or undoing it) re-points a payment's people when it folds two
  -- hand-typed names; it never changes an amount, and its own checks stand in for this one.
  if v_uid is null or current_setting('evenly.regroup', true) = '1' then
    return new;
  end if;
  if tg_op = 'INSERT' then
    -- A replacement is an edit, so it carries the same rule. A brand-new payment does not.
    if new.original_settlement_id is not null and v_uid not in (new.from_user_id, new.to_user_id) then
      raise exception 'only the two people in a payment can change it' using errcode = '42501';
    end if;
    return new;
  end if;
  if (new.payment_amount_subunits is distinct from old.payment_amount_subunits
      or (old.deleted_at is null) <> (new.deleted_at is null)
      or new.payment_currency is distinct from old.payment_currency)
     and v_uid not in (old.from_user_id, old.to_user_id) then
    raise exception 'only the two people in a payment can change it' using errcode = '42501';
  end if;
  if (new.from_user_id is distinct from old.from_user_id or new.to_user_id is distinct from old.to_user_id)
     and v_uid not in (new.from_user_id, new.to_user_id) then
    raise exception 'only the two people in a payment can change it' using errcode = '42501';
  end if;
  return new;
end;
$$;
