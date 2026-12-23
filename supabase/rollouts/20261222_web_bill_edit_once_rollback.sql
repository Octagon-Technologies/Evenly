-- Rollback of 20261222_web_bill_edit_once.sql: the base bodies of apply_web_bill_edit,
-- apply_web_bill_edit_checked, undo_web_bill_edit, undo_web_bill_edit_checked, _web_expense_state and undo_web_expense_edit, then the new functions dropped.
-- Roll the web-claim function back first: the restored database has no apply_web_bill_edits_once,
-- add_web_line_once or web_bill_changes, so the newer function's Save and Add would fail (its bill read
-- falls back on its own).
-- Kept on purpose: private.item_edit_results, private.bill_edit_requests and web_expense_edits.request_id
-- (additive, private or unsynced; the restored functions ignore them), and every row the new functions
-- wrote. Lines added, edited or removed through them stay as they are and keep their pending_item_edits
-- rows, which the restored undo_web_bill_edit can still undo.

-- ==== extracted from the base commit's schema.sql (d35e5cb) ====

-- A guest's menu edit, APPLIED (spec §2.7, §3.6). The proposal row and the change to `expense_items`
-- land in ONE transaction, and the row lands already stamped APPLIED — there is no waiting state and no
-- second step. `pending_item_edits` keeps its name because renaming a synced table costs more than it
-- explains; what it now holds is the permanent, attributed, undoable log of who changed what.
--
-- item_id is ALWAYS written back, including for an ADD, where it is the id of the line this call just
-- created. Without it Undo has nothing to target and an added line becomes unremovable from the app.
--
-- previous_* are captured HERE, from the row as it is at this instant, rather than trusted from the
-- client: they are what Undo restores, so a stale or hostile client value would restore the wrong price.
--
-- The web editor collects a PER-UNIT price; the bill stores the line total as truth (`domain/AGENTS.md`),
-- so every branch multiplies back out. unit_price_subunits is kept populated with the rounded per-unit
-- for backward compatibility and is never read as truth.
create or replace function public.apply_web_bill_edit(
  p_expense_id text,
  p_group_id text,
  p_kind text,
  p_item_id text,
  p_label text,
  p_quantity integer,
  p_unit_price_subunits bigint,
  p_actor text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_item public.expense_items%rowtype;
  v_item_id text := p_item_id;
  v_quantity integer;
  v_per_unit bigint;
  v_line_total bigint;
  v_edit_id text;
  v_priced jsonb;
begin
  if p_kind not in ('ADD', 'RELABEL', 'REPRICE', 'REQUANTITY', 'REMOVE') then
    raise exception 'apply_web_bill_edit: unknown kind %', p_kind;
  end if;

  if p_kind = 'ADD' then
    v_quantity := greatest(coalesce(p_quantity, 1), 1);
    v_line_total := coalesce(p_unit_price_subunits, 0) * v_quantity;
    v_item_id := gen_random_uuid()::text;
    insert into public.expense_items
      (id, expense_id, group_id, label, quantity, unit_price_subunits, line_total_subunits,
       sort_order, created_at, updated_at)
    values
      (v_item_id, p_expense_id, p_group_id,
       coalesce(nullif(btrim(coalesce(p_label, '')), ''), 'Item'), v_quantity,
       round(v_line_total::numeric / v_quantity), v_line_total,
       -- Lands at the end of the receipt: it was not printed on it.
       coalesce((select max(sort_order) from public.expense_items where expense_id = p_expense_id), -1) + 1,
       p_now, p_now);
  else
    select * into v_item from public.expense_items
      where id = p_item_id and expense_id = p_expense_id and deleted_at is null
      for update;
    if not found then
      raise exception 'apply_web_bill_edit: item not on this bill';
    end if;

    if p_kind = 'REMOVE' then
      update public.expense_items set
        deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
      where id = v_item.id;
      -- Claims on a line that no longer exists must go with it, or they keep counting toward people's
      -- tabs (spec E16). Stamped with EXACTLY p_now, which is what makes an Undo able to revive these
      -- and only these — see undo_web_bill_edit.
      update public.item_claims set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
        where item_id = v_item.id and deleted_at is null;
      update public.item_shares set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
        where item_id = v_item.id and deleted_at is null;
    elsif p_kind = 'RELABEL' then
      update public.expense_items set
        label = coalesce(nullif(btrim(coalesce(p_label, '')), ''), v_item.label),
        updated_at = p_now, row_version = row_version + 1
      where id = v_item.id;
    elsif p_kind = 'REPRICE' then
      if p_unit_price_subunits is null then
        raise exception 'apply_web_bill_edit: REPRICE needs a price';
      end if;
      v_quantity := v_item.quantity;
      v_line_total := p_unit_price_subunits * v_quantity;
      update public.expense_items set
        line_total_subunits = v_line_total,
        unit_price_subunits = round(v_line_total::numeric / greatest(v_quantity, 1)),
        updated_at = p_now, row_version = row_version + 1
      where id = v_item.id;
    elsif p_kind = 'REQUANTITY' then
      if p_quantity is null then
        raise exception 'apply_web_bill_edit: REQUANTITY needs a quantity';
      end if;
      v_quantity := greatest(p_quantity, 1);
      -- Per-unit is held constant, because that is what "change the quantity" means on a receipt: three
      -- bowls cost three times one bowl.
      v_per_unit := coalesce(
        p_unit_price_subunits,
        round(v_item.line_total_subunits::numeric / greatest(v_item.quantity, 1)));
      v_line_total := v_per_unit * v_quantity;
      update public.expense_items set
        quantity = v_quantity,
        line_total_subunits = v_line_total,
        unit_price_subunits = round(v_line_total::numeric / greatest(v_quantity, 1)),
        updated_at = p_now, row_version = row_version + 1
      where id = v_item.id;
    end if;
  end if;

  v_edit_id := gen_random_uuid()::text;
  insert into public.pending_item_edits
    (id, expense_id, group_id, item_id, kind,
     proposed_label, proposed_quantity, proposed_unit_price_subunits,
     previous_label, previous_quantity, previous_unit_price_subunits, previous_line_total_subunits,
     proposed_by, proposed_at, decided_at, decided_by, decision, created_at, updated_at)
  values
    (v_edit_id, p_expense_id, p_group_id, v_item_id, p_kind,
     p_label, p_quantity, p_unit_price_subunits,
     v_item.label, v_item.quantity,
     case when v_item.id is null then null
          else round(v_item.line_total_subunits::numeric / greatest(v_item.quantity, 1))::bigint end,
     v_item.line_total_subunits,
     p_actor, p_now, p_now, p_actor, 'APPLIED', p_now, p_now);

  v_priced := public._reprice_web_bill(p_expense_id, p_actor, p_now);
  return jsonb_build_object(
    'ok', true, 'edit_id', v_edit_id, 'item_id', v_item_id,
    'amount_subunits', v_priced->'amount_subunits', 'split_version', v_priced->'split_version');
end;
$$;
revoke all on function public.apply_web_bill_edit(text, text, text, text, text, integer, bigint, text, bigint)
  from public, anon, authenticated;

-- Undo. **Anyone on the bill may call it** (spec §2.7) — there is deliberately no rights hierarchy and
-- no arbitration. An undo is itself an attributed entry in the log, so the worst case is A edits,
-- B undoes, A edits again, with every step visible and a name against it. The log is the tiebreak.
--
-- First-undo-wins is a CONDITIONAL update, the same shape as claim_placeholder: the row is locked, and
-- anything that is not currently APPLIED returns ok with changed=false rather than raising. Two taps on
-- a slow card must not un-remove a line twice.
--
-- The REMOVE branch is the subtle one. Reviving the line is easy; reviving its claims is not, because a
-- claim killed by the removal is indistinguishable from a claim its owner dropped in the same minute.
-- The revival is therefore scoped to the removal's EXACT deleted_at stamp, which is the applied-at time
-- recorded on the log row. Widen that to a range and an undo resurrects claims people deliberately let go.
create or replace function public.undo_web_bill_edit(
  p_edit_id text,
  p_actor text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_edit public.pending_item_edits%rowtype;
  v_applied_at bigint;
  v_quantity integer;
  v_line_total bigint;
  v_priced jsonb;
begin
  select * into v_edit from public.pending_item_edits where id = p_edit_id for update;
  if not found then
    raise exception 'undo_web_bill_edit: no such change';
  end if;
  if v_edit.decision is distinct from 'APPLIED' then
    return jsonb_build_object('ok', true, 'changed', false, 'item_id', v_edit.item_id);
  end if;
  if v_edit.item_id is null then
    -- Only reachable for a row written before item_id was backfilled on ADD. Nothing to target, and
    -- pretending otherwise would leave the log claiming an undo that never happened.
    raise exception 'undo_web_bill_edit: this change has no line to restore';
  end if;

  v_applied_at := coalesce(v_edit.decided_at, v_edit.proposed_at);

  if v_edit.kind = 'ADD' then
    update public.expense_items set
      deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
    where id = v_edit.item_id and deleted_at is null;
    -- Anyone who claimed the added line goes with it (spec E22): the line is not on the bill any more,
    -- so a claim against it would keep billing for something that does not exist.
    update public.item_claims set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
      where item_id = v_edit.item_id and deleted_at is null;
    update public.item_shares set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
      where item_id = v_edit.item_id and deleted_at is null;

  elsif v_edit.kind = 'REMOVE' then
    update public.expense_items set
      deleted_at = null, updated_at = p_now, row_version = row_version + 1
    where id = v_edit.item_id;
    -- EXACT stamp, not a window. See the header.
    update public.item_claims set deleted_at = null, updated_at = p_now, row_version = row_version + 1
      where item_id = v_edit.item_id and deleted_at = v_applied_at;
    update public.item_shares set deleted_at = null, updated_at = p_now, row_version = row_version + 1
      where item_id = v_edit.item_id and deleted_at = v_applied_at;

  elsif v_edit.kind = 'RELABEL' then
    update public.expense_items set
      label = coalesce(v_edit.previous_label, label),
      updated_at = p_now, row_version = row_version + 1
    where id = v_edit.item_id;

  else -- REPRICE | REQUANTITY: restore the quantity and the LINE TOTAL exactly as they were.
    select coalesce(v_edit.previous_quantity, quantity) into v_quantity
      from public.expense_items where id = v_edit.item_id;
    v_quantity := greatest(coalesce(v_quantity, 1), 1);
    -- The stored line total, not per-unit × quantity: rebuilding from the rounded per-unit is where a
    -- $10.00 line over 3 units comes back as $9.99. Falls back to the product only for a log row written
    -- before previous_line_total_subunits existed.
    v_line_total := coalesce(
      v_edit.previous_line_total_subunits,
      coalesce(v_edit.previous_unit_price_subunits, 0) * v_quantity);
    update public.expense_items set
      quantity = v_quantity,
      line_total_subunits = v_line_total,
      unit_price_subunits = round(v_line_total::numeric / v_quantity),
      updated_at = p_now, row_version = row_version + 1
    where id = v_edit.item_id;
  end if;

  update public.pending_item_edits set
    decision = 'UNDONE', decided_at = p_now, decided_by = p_actor,
    updated_at = p_now, row_version = row_version + 1
  where id = p_edit_id;

  v_priced := public._reprice_web_bill(v_edit.expense_id, p_actor, p_now);
  return jsonb_build_object(
    'ok', true, 'changed', true, 'item_id', v_edit.item_id,
    'amount_subunits', v_priced->'amount_subunits', 'split_version', v_priced->'split_version');
end;
$$;
revoke all on function public.undo_web_bill_edit(text, text, bigint) from public, anon, authenticated;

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

-- Snapshot of the editable state of an expense: the Zone-1 title, date and category plus the Zone-2 money
-- (amount, payer, split, and the itemized tax/tip). Log rows written before date/category/tax/tip were
-- added lack those keys; Undo skips a missing key.
create or replace function public._web_expense_state(p_expense_id text)
returns jsonb
language sql
stable
security definer
set search_path = public
as $$
  select jsonb_build_object(
    'title', e.title, 'amount', e.amount_subunits, 'payer', e.payer_user_id, 'split_mode', e.split_mode,
    'date', e.expense_date, 'category', e.category_id, 'tax', e.tax_subunits, 'tip', e.tip_subunits,
    'shares', coalesce((select jsonb_agg(jsonb_build_object('id', s.id, 'user_id', s.user_id,
                 'owed', s.share_owed_subunits, 'exact', s.share_exact_subunits, 'percent', s.share_percentage) order by s.user_id)
               from public.shares s where s.expense_id = e.id and s.deleted_at is null), '[]'::jsonb))
  from public.expenses e where e.id = p_expense_id;
$$;
revoke all on function public._web_expense_state(text) from public, anon, authenticated;

-- Undo a guest's expense edit, by anyone in the group. First undo wins (conditional on undone_at is
-- null). Refused with CHANGED_SINCE when the money moved again after this edit: restoring an older split
-- over a newer one is exactly the silent revert the causal version exists to prevent.
-- An itemized bill is the exception: its shares are never restored (the app owns them), and each of payer,
-- tax and tip goes back only if it still holds the edit's value, else CHANGED_SINCE.
create or replace function public.undo_web_expense_edit(
  p_edit_id text,
  p_group_id text,
  p_actor text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_edit public.web_expense_edits%rowtype;
  v_e public.expenses%rowtype;
  v_b jsonb;
  v_a jsonb;
  v_money_changed boolean;
  v_payer_moved boolean;
  v_tax_moved boolean;
  v_tip_moved boolean;
begin
  if not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  select * into v_edit from public.web_expense_edits where id = p_edit_id and group_id = p_group_id for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  if v_edit.undone_at is not null then return jsonb_build_object('ok', true, 'changed', false); end if;
  select * into v_e from public.expenses where id = v_edit.expense_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  v_b := v_edit.before;
  v_a := v_edit.after;

  if v_e.split_mode = 'ITEMIZED' then
    -- Never the shares: the app re-derives them from claims, and claims made since the edit do not move
    -- split_version, so a snapshot restore would silently drop them. Each money field is restored only if
    -- it still holds what the edit wrote; if one moved since, the whole undo is refused.
    v_payer_moved := (v_b->>'payer') is distinct from (v_a->>'payer');
    v_tax_moved := v_b ? 'tax' and (v_b->>'tax') is distinct from (v_a->>'tax');
    v_tip_moved := v_b ? 'tip' and (v_b->>'tip') is distinct from (v_a->>'tip');
    if (v_payer_moved and (v_b->>'payer' is null or v_e.payer_user_id is distinct from v_a->>'payer'))
       or (v_tax_moved and v_e.tax_subunits <> (v_a->>'tax')::bigint)
       or (v_tip_moved and v_e.tip_subunits <> (v_a->>'tip')::bigint) then
      return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
    end if;
    if v_payer_moved or v_tax_moved or v_tip_moved then
      update public.expenses set
        payer_user_id = case when v_payer_moved then v_b->>'payer' else payer_user_id end,
        payer_outside_name = case when v_payer_moved then null else payer_outside_name end,
        tax_subunits = case when v_tax_moved then (v_b->>'tax')::bigint else tax_subunits end,
        tip_subunits = case when v_tip_moved then (v_b->>'tip')::bigint else tip_subunits end
       where id = v_e.id;
      perform public._reprice_web_bill(v_e.id, p_actor, p_now);
    end if;
  else
    v_money_changed := (v_b - array['title', 'date', 'category']) is distinct from (v_a - array['title', 'date', 'category']);
    if v_money_changed and v_e.split_version <> v_edit.split_version_after then
      return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
    end if;

    if v_money_changed and (v_b->>'payer') is distinct from v_e.payer_user_id and exists (
      select 1 from public.shares s
        join public.settlement_allocations a on a.share_id = s.id
        join public.settlements st on st.id = a.settlement_id
      where s.expense_id = v_e.id and st.deleted_at is null
    ) then
      return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
    end if;
    if v_money_changed then
      perform public._web_write_shares(v_e.id, v_b->'shares', p_now);
      update public.expenses set
        amount_subunits = (v_b->>'amount')::bigint,
        payer_user_id = v_b->>'payer',
        split_mode = v_b->>'split_mode',
        split_version = split_version + 1,
        split_updated_by = p_actor,
        updated_at = greatest(updated_at + 1, p_now),
        row_version = row_version + 1
       where id = v_e.id;
    end if;
  end if;

  -- Zone 1: each field goes back only if nobody has changed it again since.
  if (v_b->>'title') is distinct from (v_a->>'title') and v_e.title = v_a->>'title' then
    update public.expenses set title = v_b->>'title',
      title_updated_at = greatest(coalesce(title_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = v_e.id;
  end if;
  if v_b ? 'date' and (v_b->>'date') is distinct from (v_a->>'date') and v_e.expense_date = v_a->>'date' then
    update public.expenses set expense_date = v_b->>'date',
      date_updated_at = greatest(coalesce(date_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = v_e.id;
  end if;
  if v_b ? 'category' and (v_b->>'category') is distinct from (v_a->>'category')
     and v_e.category_id is not distinct from v_a->>'category' then
    update public.expenses set category_id = v_b->>'category', subcategory_id = null,
      category_updated_at = greatest(coalesce(category_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = v_e.id;
  end if;

  update public.web_expense_edits set undone_at = p_now, undone_by = p_actor where id = p_edit_id;
  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  values (gen_random_uuid()::text, v_e.id, p_group_id, p_actor, 'EDITED', null, p_now);
  return jsonb_build_object('ok', true, 'changed', true);
end;
$$;
revoke all on function public.undo_web_expense_edit(text, text, text, bigint) from public, anon, authenticated;

-- ==== end of extracted bodies ====

drop function if exists public.web_bill_changes(text);
drop function if exists public.apply_web_bill_edits_once(text, text, text, uuid, bigint, jsonb, jsonb, jsonb, bigint);
drop function if exists private.web_bill_current(text);
drop function if exists private.jsonb_whole(jsonb);
drop function if exists private.web_expense_edit_changed_since(public.web_expense_edits);
drop function if exists private.item_edit_changed_since(public.pending_item_edits);
drop function if exists public.add_web_line_once(text, text, text, uuid, text, integer, bigint, bigint, bigint);
drop function if exists private.web_line_apply(text, text, text, text, text, integer, bigint, text, bigint, uuid);
