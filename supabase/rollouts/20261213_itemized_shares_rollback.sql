-- Preserve every share and payment. This disables automatic derivation for future writes.
do $$
declare t text;
begin
  foreach t in array array['expense_items','item_claims','item_shares','bill_participants'] loop
    execute format('drop trigger if exists refresh_bill_insert on public.%I',t);
    execute format('drop trigger if exists refresh_bill_update on public.%I',t);
  end loop;
end $$;
drop trigger if exists refresh_bill_extras on public.expenses;

create or replace function public._replace_expense_shares(p_expense_id text, p_shares jsonb, p_now bigint)
returns void language plpgsql as $$
declare
  v_ids text[];
begin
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
