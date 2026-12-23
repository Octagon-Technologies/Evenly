-- Session 07: the web bill editor's one save, "Add what's missing", and CHANGED_SINCE on Undo
-- (design/brainstorm/dec21-07-web-bill-editing.html, "Behavior rules"). Bodies extracted from schema.sql so
-- the hosted copies stay byte-equal to it.
--  1. private.item_edit_results (new table) and private.web_line_apply: one line change without the
--     reprice, taking the line total as truth. apply_web_bill_edit now also records what each change left
--     on the line, so Undo can tell when the line moved since.
--  2. add_web_line_once (new): add_web_dish_once without the claim, for "Add what's missing".
--     add_web_dish_once is unchanged for older tabs.
--  3. undo_web_bill_edit answers {ok:false, reason:'CHANGED_SINCE'} when a later change touched the same
--     line and field (private.item_edit_changed_since); undo_web_bill_edit_checked passes that through.
--  4. web_expense_edits.request_id (new nullable column, table not synced); _web_expense_state gains
--     gratuity/other/discount; undo_web_expense_edit restores all five charges and refuses with
--     CHANGED_SINCE by one rule (private.web_expense_edit_changed_since), Zone-1 fields included.
--  5. apply_web_bill_edits_once (new, private.bill_edit_requests journal) and web_bill_changes (new read).
-- Nothing here touches the synced tables' shape: pending_item_edits keeps its columns.
--
-- Order: this file, then the web-claim function (actions bill-edit-once and add-line-once, undo by group
-- token or for a details row, the bill read's change log), then the web bundle. The current web-claim keeps
-- working on top of this file (its undo reads a CHANGED_SINCE refusal as changed:false), and the new
-- web-claim's bill read falls back to the plain line log if this file is not applied yet.
-- Before applying, compare the hosted apply_web_bill_edit, undo_web_bill_edit, undo_web_bill_edit_checked,
-- _web_expense_state and undo_web_expense_edit bodies with origin/main (strip comments: hosted bodies carry
-- none), so a create or replace cannot silently overwrite drift.
-- Proof: supabase/tests/web_bill_edit_once.sql ("WEB BILL EDIT ONCE: ALL PASSED").

-- ==== extracted from schema.sql ====

-- What a guest's line change left on the line, one row per `pending_item_edits` row, plus the save
-- (`request_id`) it came from. Undo compares the line with it (CHANGED_SINCE) and the change card reads the
-- new line total from it. Kept private and keyed by the log row's id so the synced `pending_item_edits`
-- keeps its shape: the app's full-row upsert and pull never see these columns. Rows written before
-- 2026-12-22 have none, and Undo then falls back to the log alone.
create table if not exists private.item_edit_results (
  edit_id text primary key,
  request_id uuid,
  label text,
  quantity integer,
  line_total_subunits bigint,
  deleted boolean not null default false
);
alter table private.item_edit_results enable row level security;
revoke all on private.item_edit_results from public, anon, authenticated;

-- One line change from the bill editor's save (apply_web_bill_edits_once) or "Add what's missing"
-- (add_web_line_once), WITHOUT the reprice: the caller reprices once, so a save bumps split_version once.
-- Unlike apply_web_bill_edit it takes the LINE TOTAL, the stored truth (`domain/AGENTS.md`), so a total
-- that does not divide by the quantity loses no penny. REPRICE/REQUANTITY keep the current total or
-- quantity where NULL is passed. Quantity is never clamped here: the caller refuses anything below 1.
-- REMOVE soft-deletes the line's claims and shares with exactly p_now, which undo_web_bill_edit matches.
-- A quantity below the servings already assigned is written as is; Session 06's repair takes it from there.
create or replace function private.web_line_apply(
  p_expense_id text,
  p_group_id text,
  p_kind text,
  p_item_id text,
  p_label text,
  p_quantity integer,
  p_line_total bigint,
  p_actor text,
  p_now bigint,
  p_request_id uuid
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_item public.expense_items%rowtype;
  v_item_id text := p_item_id;
  v_label text;
  v_quantity integer;
  v_total bigint;
  v_edit_id text := gen_random_uuid()::text;
begin
  if p_kind = 'ADD' then
    v_item_id := gen_random_uuid()::text;
    v_label := p_label;
    v_quantity := p_quantity;
    v_total := p_line_total;
    if v_label is null or v_quantity is null or v_quantity < 1 or v_total is null or v_total < 0 then
      raise exception 'web_line_apply: an added line needs a name, a quantity and a total';
    end if;
    insert into public.expense_items
      (id, expense_id, group_id, label, quantity, unit_price_subunits, line_total_subunits,
       sort_order, created_at, updated_at)
    values
      (v_item_id, p_expense_id, p_group_id, v_label, v_quantity,
       round(v_total::numeric / v_quantity), v_total,
       coalesce((select max(sort_order) from public.expense_items where expense_id = p_expense_id), -1) + 1,
       p_now, p_now);
  else
    select * into v_item from public.expense_items
      where id = p_item_id and expense_id = p_expense_id and deleted_at is null
      for update;
    if not found then
      raise exception 'apply_web_bill_edit: item not on this bill';
    end if;
    v_label := v_item.label;
    v_quantity := v_item.quantity;
    v_total := v_item.line_total_subunits;
    if p_kind = 'REMOVE' then
      update public.expense_items set
        deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
      where id = v_item.id;
      update public.item_claims set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
        where item_id = v_item.id and deleted_at is null;
      update public.item_shares set deleted_at = p_now, updated_at = p_now, row_version = row_version + 1
        where item_id = v_item.id and deleted_at is null;
    elsif p_kind = 'RELABEL' then
      v_label := p_label;
      update public.expense_items set label = v_label, updated_at = p_now, row_version = row_version + 1
      where id = v_item.id;
    elsif p_kind in ('REPRICE', 'REQUANTITY') then
      v_quantity := coalesce(p_quantity, v_item.quantity);
      v_total := coalesce(p_line_total, v_item.line_total_subunits);
      if v_quantity < 1 or v_total < 0 then
        raise exception 'web_line_apply: quantity must be at least 1 and the total not negative';
      end if;
      update public.expense_items set
        quantity = v_quantity,
        line_total_subunits = v_total,
        unit_price_subunits = round(v_total::numeric / v_quantity),
        updated_at = p_now, row_version = row_version + 1
      where id = v_item.id;
    else
      raise exception 'web_line_apply: unknown kind %', p_kind;
    end if;
  end if;

  insert into public.pending_item_edits
    (id, expense_id, group_id, item_id, kind,
     proposed_label, proposed_quantity, proposed_unit_price_subunits,
     previous_label, previous_quantity, previous_unit_price_subunits, previous_line_total_subunits,
     proposed_by, proposed_at, decided_at, decided_by, decision, created_at, updated_at)
  values
    (v_edit_id, p_expense_id, p_group_id, v_item_id, p_kind,
     case when p_kind in ('ADD', 'RELABEL') then v_label end,
     case when p_kind in ('ADD', 'REQUANTITY') then v_quantity end,
     case when p_kind in ('ADD', 'REPRICE', 'REQUANTITY') then round(v_total::numeric / v_quantity)::bigint end,
     v_item.label, v_item.quantity,
     case when v_item.id is null then null
          else round(v_item.line_total_subunits::numeric / greatest(v_item.quantity, 1))::bigint end,
     v_item.line_total_subunits,
     p_actor, p_now, p_now, p_actor, 'APPLIED', p_now, p_now);
  insert into private.item_edit_results (edit_id, request_id, label, quantity, line_total_subunits, deleted)
    values (v_edit_id, p_request_id, v_label, v_quantity, v_total, p_kind = 'REMOVE');
  return jsonb_build_object('edit_id', v_edit_id, 'item_id', v_item_id);
end;
$$;
revoke all on function private.web_line_apply(text, text, text, text, text, integer, bigint, text, bigint, uuid)
  from public, anon, authenticated;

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
  -- What the change left on the line, for undo_web_bill_edit's CHANGED_SINCE check.
  insert into private.item_edit_results (edit_id, label, quantity, line_total_subunits, deleted)
    select v_edit_id, i.label, i.quantity, i.line_total_subunits, i.deleted_at is not null
      from public.expense_items i where i.id = v_item_id;

  v_priced := public._reprice_web_bill(p_expense_id, p_actor, p_now);
  return jsonb_build_object(
    'ok', true, 'edit_id', v_edit_id, 'item_id', v_item_id,
    'amount_subunits', v_priced->'amount_subunits', 'split_version', v_priced->'split_version');
end;
$$;
revoke all on function public.apply_web_bill_edit(text, text, text, text, text, integer, bigint, text, bigint)
  from public, anon, authenticated;

-- "Add what's missing" (Session 07): add_web_dish_once without the claim. Same bill lock, the same
-- private.bill_add_requests journal checked before the 200-line limit, and the same ADD log row, but the
-- line lands with nobody on it; step 2 of the sheet assigns people through set_web_item_servings, if at all.
-- add_web_dish_once stays for older tabs, whose button said "Add and claim it".
-- Differences on purpose: it takes the line total (p_line_total_subunits, else price each × quantity), so a
-- total that does not divide evenly loses no penny, which is why it writes through private.web_line_apply
-- rather than apply_web_bill_edit('ADD'); it accepts an active group member as well as a bill participant,
-- because the group page edits a bill its viewer may not be on; and a request id reused with different
-- values answers REQUEST_REUSED instead of raising, so the page knows to mint a new one.
-- The journal payload is tagged 'line', so one request id can never serve both a dish and a line.
create or replace function public.add_web_line_once(
  p_expense_id text, p_group_id text, p_actor text, p_request_id uuid,
  p_label text, p_quantity integer, p_unit_price_subunits bigint, p_line_total_subunits bigint, p_now bigint
) returns jsonb language plpgsql security definer set search_path = public as $$
declare
  v_label text := nullif(left(btrim(coalesce(p_label, '')), 80), '');
  v_total bigint := coalesce(p_line_total_subunits, p_unit_price_subunits * p_quantity);
  v_payload jsonb := jsonb_build_array('line', p_label, p_quantity, p_unit_price_subunits, p_line_total_subunits);
  v_last private.bill_add_requests%rowtype;
  v_line jsonb;
  v_priced jsonb;
  v_result jsonb;
begin
  perform 1 from public.expenses where id = p_expense_id and group_id = p_group_id
    and split_mode = 'ITEMIZED' and deleted_at is null for update;
  if not found then
    return jsonb_build_object('ok', false, 'reason', 'GONE');
  end if;
  if not public._web_active_member(p_group_id, p_actor) and not exists (select 1 from public.bill_participants
      where expense_id = p_expense_id and user_id = p_actor and deleted_at is null) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  if p_request_id is null then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'A request id is required');
  end if;
  select * into v_last from private.bill_add_requests
    where expense_id = p_expense_id and actor_id = p_actor and request_id = p_request_id;
  if found then
    if v_last.payload is distinct from v_payload then
      return jsonb_build_object('ok', false, 'reason', 'REQUEST_REUSED');
    end if;
    return v_last.result;
  end if;
  if v_label is null then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Add a name');
  end if;
  if p_quantity is null or p_quantity < 1 then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Quantity must be at least 1');
  end if;
  if v_total is null or v_total < 0 or coalesce(p_unit_price_subunits, 0) < 0 then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Add what it cost');
  end if;
  if (select count(*) from public.expense_items where expense_id = p_expense_id and deleted_at is null) >= 200 then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'This bill has the most items it can hold');
  end if;
  v_line := private.web_line_apply(p_expense_id, p_group_id, 'ADD', null, v_label, p_quantity, v_total,
    p_actor, p_now, p_request_id);
  v_priced := public._reprice_web_bill(p_expense_id, p_actor, p_now);
  v_result := jsonb_build_object('ok', true, 'edit_id', v_line->>'edit_id', 'item_id', v_line->>'item_id',
    'amount_subunits', v_priced->'amount_subunits', 'split_version', v_priced->'split_version');
  insert into private.bill_add_requests(expense_id, actor_id, request_id, payload, result)
    values (p_expense_id, p_actor, p_request_id, v_payload, v_result);
  return v_result;
end;
$$;
revoke all on function public.add_web_line_once(text, text, text, uuid, text, integer, bigint, bigint, bigint)
  from public, anon, authenticated;
grant execute on function public.add_web_line_once(text, text, text, uuid, text, integer, bigint, bigint, bigint) to service_role;

-- True when a later change touched the same line and field as this log row, so undoing it would overwrite
-- that change (Session 07; the web's Changes card shows "Changed again since" by the same rule). Two tests:
--  1. the log: a later live (APPLIED) row on the same line in an overlapping field. Fields are the name
--     (RELABEL) and the money (REPRICE, REQUANTITY); ADD and REMOVE overlap everything. An undone later row
--     does not count: once it is undone, the line is back to what this row left.
--  2. the line itself, against what this row left (private.item_edit_results): catches the app's own edits,
--     which write no log row. Rows from before that table existed skip this test.
create or replace function private.item_edit_changed_since(p_edit public.pending_item_edits)
returns boolean
language sql
stable
security definer
set search_path = pg_catalog, public
as $$
  select exists (
    select 1 from public.pending_item_edits l
     where l.item_id = p_edit.item_id and l.id <> p_edit.id and l.decision = 'APPLIED'
       and l.proposed_at > p_edit.proposed_at
       and (l.kind in ('ADD', 'REMOVE') or p_edit.kind in ('ADD', 'REMOVE')
            or (l.kind = 'RELABEL') = (p_edit.kind = 'RELABEL'))
  ) or exists (
    select 1 from private.item_edit_results r join public.expense_items i on i.id = p_edit.item_id
     where r.edit_id = p_edit.id
       and case p_edit.kind
             when 'REMOVE' then i.deleted_at is distinct from coalesce(p_edit.decided_at, p_edit.proposed_at)
             when 'RELABEL' then i.deleted_at is not null or i.label is distinct from r.label
             when 'ADD' then i.deleted_at is not null or i.label is distinct from r.label
                             or i.quantity is distinct from r.quantity
                             or i.line_total_subunits is distinct from r.line_total_subunits
             else i.deleted_at is not null or i.quantity is distinct from r.quantity
                  or i.line_total_subunits is distinct from r.line_total_subunits
           end
  );
$$;
revoke all on function private.item_edit_changed_since(public.pending_item_edits) from public, anon, authenticated;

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
  -- Refused, not partly applied, when a later change touched the same line and field: restoring the old
  -- value over it is the silent revert undo_web_expense_edit refuses the same way.
  if private.item_edit_changed_since(v_edit) then
    return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE', 'changed', false, 'item_id', v_edit.item_id);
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

-- "Make it N servings again" keeps the LINE TOTAL, like the editor that lowered the quantity. Holding the
-- per-serving price instead would double a 2-serving line that was lowered to 1 and put back.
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
  v_line jsonb;
  v_priced jsonb;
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
  if p_kind = 'REQUANTITY' and p_unit_price_subunits is null then
    if p_quantity is null or p_quantity < 1 then
      raise exception 'apply_web_bill_edit_checked: REQUANTITY needs a quantity';
    end if;
    v_line := private.web_line_apply(p_expense_id, p_group_id, p_kind, p_item_id, null, p_quantity, null,
      p_actor, p_now, null);
    v_priced := public._reprice_web_bill(p_expense_id, p_actor, p_now);
    return jsonb_build_object(
      'ok', true, 'edit_id', v_line->'edit_id', 'item_id', v_line->'item_id',
      'amount_subunits', v_priced->'amount_subunits', 'split_version', v_priced->'split_version');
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
  -- Passed through as is: a CHANGED_SINCE refusal carries ok:false.
  return public.undo_web_bill_edit(p_edit_id, p_actor, p_now);
end;
$$;
revoke all on function public.undo_web_bill_edit_checked(text, text, bigint, jsonb, integer)
  from public, anon, authenticated;
grant execute on function public.undo_web_bill_edit_checked(text, text, bigint, jsonb, integer)
  to service_role;

-- The bill editor's save (apply_web_bill_edits_once) writes one row per field it changed, all sharing the
-- save's request id, so the change card can keep them together. NULL on rows written any other way.
alter table public.web_expense_edits add column if not exists request_id uuid;

-- Snapshot of the editable state of an expense: the Zone-1 title, date and category plus the Zone-2 money
-- (amount, payer, split, and the itemized tax/tip/gratuity/other/discount). Log rows written before
-- date/category/tax/tip (2026-12-13) or gratuity/other/discount (2026-12-22) were added lack those keys;
-- Undo skips a missing key.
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
    'gratuity', e.gratuity_subunits, 'other', e.other_charges_subunits, 'discount', e.discount_subunits,
    'shares', coalesce((select jsonb_agg(jsonb_build_object('id', s.id, 'user_id', s.user_id,
                 'owed', s.share_owed_subunits, 'exact', s.share_exact_subunits, 'percent', s.share_percentage) order by s.user_id)
               from public.shares s where s.expense_id = e.id and s.deleted_at is null), '[]'::jsonb))
  from public.expenses e where e.id = p_expense_id;
$$;
revoke all on function public._web_expense_state(text) from public, anon, authenticated;

-- True when undoing this web expense edit would overwrite a later change to one of the fields it changed
-- (the web's Changes card shows "Changed again since" by the same rule):
--  1. a field it changed no longer holds the edit's value (itemized: every field; even/exact/percent: the
--     Zone-1 title, date and category, the money being covered by 2);
--  2. on an even/exact/percent bill, the money moved again (split_version past split_version_after);
--  3. a later live (not undone) web edit changed one of the same fields. An undone later edit does not
--     count: undoing it put the field back to what this edit left.
create or replace function private.web_expense_edit_changed_since(p_edit public.web_expense_edits)
returns boolean
language sql
stable
security definer
set search_path = pg_catalog, public
as $$
  with e as (
    select x.split_mode, x.split_version, jsonb_build_object(
      'title', x.title, 'date', x.expense_date, 'category', x.category_id, 'payer', x.payer_user_id,
      'tax', x.tax_subunits, 'gratuity', x.gratuity_subunits, 'other', x.other_charges_subunits,
      'tip', x.tip_subunits, 'discount', x.discount_subunits) as now_state
    from public.expenses x where x.id = p_edit.expense_id
  ), fields as (
    select k from unnest(array['title', 'date', 'category', 'payer', 'tax', 'gratuity', 'other', 'tip', 'discount']) k
     where p_edit.before ? k and p_edit.after ? k and (p_edit.before -> k) is distinct from (p_edit.after -> k)
  )
  select exists (
    select 1 from e, fields f
     where (e.split_mode = 'ITEMIZED' or f.k in ('title', 'date', 'category'))
       and (e.now_state -> f.k) is distinct from (p_edit.after -> f.k)
  ) or exists (
    select 1 from e
     where e.split_mode <> 'ITEMIZED'
       and (p_edit.before - array['title', 'date', 'category']) is distinct from (p_edit.after - array['title', 'date', 'category'])
       and e.split_version <> p_edit.split_version_after
  ) or exists (
    select 1 from public.web_expense_edits l, fields f
     where l.expense_id = p_edit.expense_id and l.id <> p_edit.id and l.undone_at is null
       and l.created_at > p_edit.created_at
       and l.before ? f.k and l.after ? f.k and (l.before -> f.k) is distinct from (l.after -> f.k)
  );
$$;
revoke all on function private.web_expense_edit_changed_since(public.web_expense_edits) from public, anon, authenticated;

-- Undo a guest's expense edit, by anyone in the group. First undo wins (conditional on undone_at is
-- null). Refused with CHANGED_SINCE when a later change touched a field it changed
-- (private.web_expense_edit_changed_since): restoring an older value over a newer one is exactly the silent
-- revert the causal version exists to prevent. Since 2026-12-22 that includes a Zone-1 field changed again
-- since, which used to be skipped while the rest went back.
-- An itemized bill's shares are never restored (the app owns them); its payer and its five charges (tax,
-- gratuity, other, tip, discount) each go back when the edit changed them.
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
  v_gratuity_moved boolean;
  v_other_moved boolean;
  v_discount_moved boolean;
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
  if private.web_expense_edit_changed_since(v_edit) then
    return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
  end if;

  if v_e.split_mode = 'ITEMIZED' then
    -- Never the shares: the app re-derives them from claims, and claims made since the edit do not move
    -- split_version, so a snapshot restore would silently drop them. Each money field the edit changed
    -- still holds its value (checked above), so each goes back.
    v_payer_moved := (v_b->>'payer') is distinct from (v_a->>'payer');
    if v_payer_moved and v_b->>'payer' is null then
      return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
    end if;
    v_tax_moved := v_b ? 'tax' and (v_b->>'tax') is distinct from (v_a->>'tax');
    v_tip_moved := v_b ? 'tip' and (v_b->>'tip') is distinct from (v_a->>'tip');
    v_gratuity_moved := v_b ? 'gratuity' and (v_b->>'gratuity') is distinct from (v_a->>'gratuity');
    v_other_moved := v_b ? 'other' and (v_b->>'other') is distinct from (v_a->>'other');
    v_discount_moved := v_b ? 'discount' and (v_b->>'discount') is distinct from (v_a->>'discount');
    if v_payer_moved or v_tax_moved or v_tip_moved or v_gratuity_moved or v_other_moved or v_discount_moved then
      update public.expenses set
        payer_user_id = case when v_payer_moved then v_b->>'payer' else payer_user_id end,
        payer_outside_name = case when v_payer_moved then null else payer_outside_name end,
        tax_subunits = case when v_tax_moved then (v_b->>'tax')::bigint else tax_subunits end,
        tip_subunits = case when v_tip_moved then (v_b->>'tip')::bigint else tip_subunits end,
        gratuity_subunits = case when v_gratuity_moved then (v_b->>'gratuity')::bigint else gratuity_subunits end,
        other_charges_subunits = case when v_other_moved then (v_b->>'other')::bigint else other_charges_subunits end,
        discount_subunits = case when v_discount_moved then (v_b->>'discount')::bigint else discount_subunits end
       where id = v_e.id;
      perform public._reprice_web_bill(v_e.id, p_actor, p_now);
    end if;
  else
    v_money_changed := (v_b - array['title', 'date', 'category']) is distinct from (v_a - array['title', 'date', 'category']);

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

-- ── The web bill editor's one save (Session 07, design/brainstorm/dec21-07-web-bill-editing.html) ──────

-- Replay journal for apply_web_bill_edits_once, keyed like private.bill_add_requests. Only a save that
-- answered ok is journaled: a STALE or INVALID answer wrote nothing, so the page may resend the same id
-- with re-applied values.
create table if not exists private.bill_edit_requests (
  expense_id text not null,
  actor_id text not null,
  request_id uuid not null,
  payload jsonb not null,
  result jsonb not null,
  created_at bigint not null,
  primary key (expense_id, actor_id, request_id)
);
alter table private.bill_edit_requests enable row level security;
revoke all on private.bill_edit_requests from public, anon, authenticated;

-- A JSON whole number as bigint, NULL for anything else (a string, a fraction, out of range).
create or replace function private.jsonb_whole(p jsonb)
returns bigint language sql immutable set search_path = pg_catalog as $$
  select case when jsonb_typeof(p) = 'number' and (p::text)::numeric = trunc((p::text)::numeric)
              and abs((p::text)::numeric) < 9000000000000000 then ((p::text)::numeric)::bigint end
$$;
revoke all on function private.jsonb_whole(jsonb) from public, anon, authenticated;

-- The editable state of a bill in the editor's own field names: what a STALE answer sends back as
-- `current`, so the page can re-apply every edit whose field did not move. `actorName` is whoever made the
-- latest change to the bill, for the banner.
create or replace function private.web_bill_current(p_expense_id text)
returns jsonb
language sql
stable
security definer
set search_path = pg_catalog, public
as $$
  select jsonb_build_object(
    'details', jsonb_build_object('title', e.title, 'date', e.expense_date, 'categoryId', e.category_id,
                                  'payerId', e.payer_user_id),
    'charges', jsonb_build_object('tax', e.tax_subunits, 'gratuity', e.gratuity_subunits,
                                  'other', e.other_charges_subunits, 'tip', e.tip_subunits,
                                  'discount', e.discount_subunits),
    'lines', coalesce((
      select jsonb_agg(jsonb_build_object('itemId', i.id, 'label', i.label, 'quantity', i.quantity,
                                          'lineTotalSubunits', i.line_total_subunits) order by i.sort_order, i.id)
        from public.expense_items i where i.expense_id = e.id and i.deleted_at is null), '[]'::jsonb),
    'splitVersion', e.split_version,
    'actorName', (
      select coalesce(nullif(btrim(u.display_name), ''), 'Someone')
        from (
          select a.actor from (
            select case when p.decision = 'UNDONE' then p.decided_by else p.proposed_by end as actor,
                   greatest(p.proposed_at, coalesce(p.decided_at, 0)) as t
              from public.pending_item_edits p where p.expense_id = e.id
            union all
            select coalesce(w.undone_by, w.actor_user_id), greatest(w.created_at, coalesce(w.undone_at, 0))
              from public.web_expense_edits w where w.expense_id = e.id
            union all
            select h.actor_user_id, h.created_at
              from public.expense_history h where h.expense_id = e.id and h.type = 'EDITED'
          ) a where a.actor is not null order by a.t desc limit 1
        ) last join public.users u on u.id = last.actor))
  from public.expenses e where e.id = p_expense_id;
$$;
revoke all on function private.web_bill_current(text) from public, anon, authenticated;

-- The bill editor's Save: details, payer, charges and every line in ONE transaction, all or nothing.
--   p_details  `{ title?, date?, categoryId?, payerId? }`, each `{ value, base }`
--   p_charges  `{ tax?, gratuity?, other?, tip?, discount? }`, each `{ value, base }` in subunits
--   p_lines    `[{ op: add|edit|remove, itemId?, label?, quantity?, unitSubunits? | lineTotalSubunits?,
--                 base?: { label?, quantity?, lineTotalSubunits? } }]`
-- Only changed fields are sent, each with the value the page read as `base`. Title, date and category are
-- Zone 1 and always land. Money (payer, charges, any line) needs p_base_split_version, and staleness is PER
-- FIELD: a money field, or a line field being set, whose base no longer matches the bill makes the whole
-- save answer `{ok:false, reason:'STALE', conflicts, current}` with nothing written, so the page re-applies
-- every other edit against `current` and asks only about the fields both people changed. When every base
-- still matches, the save lands even if split_version moved underneath (someone changed another line):
-- comparing the values is the finer form of the causal check, never a silent overwrite.
-- Lines: an add has no claims; an edit stores the line total as truth (lineTotalSubunits, else price each ×
-- quantity, else the line keeps its total); a remove soft-deletes the line's claims and shares with this
-- save's timestamp (undo_web_bill_edit's exact-stamp rule). Quantity 0 is refused, never clamped. A quantity
-- below the servings already assigned is written as is and left to Session 06's repair.
-- Writes one log row per changed field (web_expense_edits) or line change (pending_item_edits: RELABEL for
-- the name, REQUANTITY or REPRICE for the money, ADD, REMOVE), all sharing p_request_id
-- (web_expense_edits.request_id, private.item_edit_results.request_id), and bumps split_version once when
-- any money moved. A replayed request id returns the first answer; the same id with other values answers
-- REQUEST_REUSED. The app hears about details/charges as one EDITED history row and one push to the payer,
-- as with apply_web_expense_edit; line changes reach it through pending_item_edits, as before.
create or replace function public.apply_web_bill_edits_once(
  p_expense_id text,
  p_group_id text,
  p_actor text,
  p_request_id uuid,
  p_base_split_version bigint,
  p_details jsonb,
  p_charges jsonb,
  p_lines jsonb,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_details jsonb := coalesce(nullif(p_details, 'null'::jsonb), '{}'::jsonb);
  v_charges jsonb := coalesce(nullif(p_charges, 'null'::jsonb), '{}'::jsonb);
  v_lines jsonb := coalesce(nullif(p_lines, 'null'::jsonb), '[]'::jsonb);
  v_payload jsonb;
  v_last private.bill_edit_requests%rowtype;
  v_e public.expenses%rowtype;
  v_item public.expense_items%rowtype;
  v_key text;
  v_f jsonb;
  v_line jsonb;
  v_op text;
  v_conflicts jsonb := '[]'::jsonb;
  v_title text;
  v_date text;
  v_category text;
  v_payer text;
  v_new bigint;
  v_cur bigint;
  v_label text;
  v_qty bigint;
  v_total bigint;
  v_unit bigint;
  v_changed boolean;
  v_money boolean;
  v_money_written boolean := false;
  v_before jsonb;
  v_after jsonb;
  v_edit_id text;
  v_r jsonb;
  v_web_ids jsonb := '[]'::jsonb;
  v_line_ids jsonb := '[]'::jsonb;
  v_added jsonb := '[]'::jsonb;
  v_priced jsonb;
  v_result jsonb;
  v_actor_name text;
  v_push_to text;
  v_old_payer text;
begin
  select * into v_e from public.expenses
    where id = p_expense_id and group_id = p_group_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  if not public._web_active_member(p_group_id, p_actor) and not exists (select 1 from public.bill_participants
      where expense_id = p_expense_id and user_id = p_actor and deleted_at is null) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  if v_e.split_mode <> 'ITEMIZED' then return jsonb_build_object('ok', false, 'reason', 'UNSUPPORTED'); end if;
  if p_request_id is null then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'A request id is required');
  end if;

  v_payload := jsonb_build_object('base', p_base_split_version, 'details', v_details, 'charges', v_charges,
                                  'lines', v_lines);
  select * into v_last from private.bill_edit_requests
    where expense_id = p_expense_id and actor_id = p_actor and request_id = p_request_id;
  if found then
    if v_last.payload is distinct from v_payload then
      return jsonb_build_object('ok', false, 'reason', 'REQUEST_REUSED');
    end if;
    return v_last.result;
  end if;

  -- ── Shape. Anything the page should never send is INVALID, before anything is read or written. ──
  if jsonb_typeof(v_details) <> 'object' or jsonb_typeof(v_charges) <> 'object' or jsonb_typeof(v_lines) <> 'array'
     or jsonb_array_length(v_lines) > 400
     or exists (select 1 from jsonb_object_keys(v_details) k where k not in ('title', 'date', 'categoryId', 'payerId'))
     or exists (select 1 from jsonb_object_keys(v_charges) k where k not in ('tax', 'gratuity', 'other', 'tip', 'discount'))
     or exists (select 1 from jsonb_each(v_details || v_charges) f
                 where jsonb_typeof(f.value) <> 'object' or not (f.value ? 'value'))
     or exists (select 1 from jsonb_array_elements(v_lines) l
                 where jsonb_typeof(l.value) <> 'object' or coalesce(l.value->>'op', '') not in ('add', 'edit', 'remove')) then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'This save is not in a form the server reads');
  end if;

  if v_details ? 'title' then
    v_title := nullif(left(btrim(coalesce(v_details->'title'->>'value', '')), 80), '');
    if v_title is null or jsonb_typeof(v_details->'title'->'value') <> 'string' then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Add a title');
    end if;
  end if;
  if v_details ? 'date' then
    v_date := btrim(coalesce(v_details->'date'->>'value', ''));
    if v_date !~ '^\d{4}-\d{2}-\d{2}$' then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Pick a valid date');
    end if;
  end if;
  if v_details ? 'categoryId' then
    if jsonb_typeof(v_details->'categoryId'->'value') not in ('string', 'null') then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Pick a category');
    end if;
    v_category := nullif(left(btrim(coalesce(v_details->'categoryId'->>'value', '')), 40), '');
  end if;
  if v_details ? 'payerId' then
    v_payer := v_details->'payerId'->>'value';
    if jsonb_typeof(v_details->'payerId'->'value') <> 'string' or not (v_details->'payerId' ? 'base') then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Pick who paid');
    end if;
    if not exists (select 1 from public.bill_participants
                    where expense_id = p_expense_id and user_id = v_payer and deleted_at is null) then
      return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
    end if;
  end if;
  if exists (select 1 from jsonb_each(v_charges) f
              where private.jsonb_whole(f.value->'value') is null or private.jsonb_whole(f.value->'base') is null) then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Charges must be amounts');
  end if;
  if exists (select 1 from jsonb_each(v_charges) f where private.jsonb_whole(f.value->'value') < 0) then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Charges cannot be negative');
  end if;

  for v_line in select value from jsonb_array_elements(v_lines) loop
    v_op := v_line->>'op';
    if (v_line ? 'label' and (jsonb_typeof(v_line->'label') <> 'string' or btrim(v_line->>'label') = ''))
       or (v_op = 'add' and not (v_line ? 'label')) then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Every item needs a name');
    end if;
    if (v_line ? 'quantity' and coalesce(private.jsonb_whole(v_line->'quantity'), 0) < 1)
       or (v_op = 'add' and not (v_line ? 'quantity')) then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Quantity must be at least 1');
    end if;
    if (v_line ? 'lineTotalSubunits' and coalesce(private.jsonb_whole(v_line->'lineTotalSubunits'), -1) < 0)
       or (v_line ? 'unitSubunits' and coalesce(private.jsonb_whole(v_line->'unitSubunits'), -1) < 0)
       or (v_op = 'add' and not (v_line ? 'lineTotalSubunits' or v_line ? 'unitSubunits')) then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Add what each item cost');
    end if;
    if v_op in ('edit', 'remove') and jsonb_typeof(v_line->'itemId') <> 'string' then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'An edited item needs its id');
    end if;
    if v_op = 'edit' and (
         not (v_line ? 'label' or v_line ? 'quantity' or v_line ? 'lineTotalSubunits' or v_line ? 'unitSubunits')
         or jsonb_typeof(v_line->'base') is distinct from 'object'
         or (v_line ? 'label' and not (v_line->'base' ? 'label'))
         or (v_line ? 'quantity' and not (v_line->'base' ? 'quantity'))
         or ((v_line ? 'lineTotalSubunits' or v_line ? 'unitSubunits') and not (v_line->'base' ? 'lineTotalSubunits'))) then
      return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'An edited item needs the values it was read with');
    end if;
  end loop;
  if (select count(*) - count(distinct l.value->>'itemId') from jsonb_array_elements(v_lines) l
       where l.value->>'op' in ('edit', 'remove')) > 0 then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'An item is listed twice');
  end if;

  v_money := v_details ? 'payerId' or v_charges <> '{}'::jsonb or jsonb_array_length(v_lines) > 0;
  if v_money and p_base_split_version is null then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'baseSplitVersion is required to change money');
  end if;

  -- ── Staleness, per field. Lines are locked here, in the order sent. ──
  if v_details ? 'payerId'
     and (v_details->'payerId'->'base') is distinct from coalesce(to_jsonb(v_e.payer_user_id), 'null'::jsonb) then
    v_conflicts := v_conflicts || to_jsonb('details.payerId'::text);
  end if;
  for v_key, v_f in select key, value from jsonb_each(v_charges) loop
    v_cur := case v_key when 'tax' then v_e.tax_subunits when 'gratuity' then v_e.gratuity_subunits
                        when 'other' then v_e.other_charges_subunits when 'tip' then v_e.tip_subunits
                        else v_e.discount_subunits end;
    if private.jsonb_whole(v_f->'base') is distinct from v_cur then
      v_conflicts := v_conflicts || to_jsonb('charges.' || v_key);
    end if;
  end loop;
  for v_line in select value from jsonb_array_elements(v_lines) where value->>'op' in ('edit', 'remove') loop
    select * into v_item from public.expense_items
      where id = v_line->>'itemId' and expense_id = p_expense_id and deleted_at is null for update;
    if not found then
      v_conflicts := v_conflicts || to_jsonb('line.' || (v_line->>'itemId'));
      continue;
    end if;
    if v_line->>'op' = 'remove' then
      if (v_line->'base' ? 'label' and v_line->'base'->>'label' is distinct from v_item.label)
         or (v_line->'base' ? 'quantity' and private.jsonb_whole(v_line->'base'->'quantity') is distinct from v_item.quantity)
         or (v_line->'base' ? 'lineTotalSubunits'
             and private.jsonb_whole(v_line->'base'->'lineTotalSubunits') is distinct from v_item.line_total_subunits) then
        v_conflicts := v_conflicts || to_jsonb('line.' || v_item.id);
      end if;
      continue;
    end if;
    if v_line ? 'label' and v_line->'base'->>'label' is distinct from v_item.label then
      v_conflicts := v_conflicts || to_jsonb('line.' || v_item.id || '.label');
    end if;
    if v_line ? 'quantity' and private.jsonb_whole(v_line->'base'->'quantity') is distinct from v_item.quantity then
      v_conflicts := v_conflicts || to_jsonb('line.' || v_item.id || '.quantity');
    end if;
    if (v_line ? 'lineTotalSubunits' or v_line ? 'unitSubunits')
       and private.jsonb_whole(v_line->'base'->'lineTotalSubunits') is distinct from v_item.line_total_subunits then
      v_conflicts := v_conflicts || to_jsonb('line.' || v_item.id || '.lineTotalSubunits');
    end if;
  end loop;
  if jsonb_array_length(v_conflicts) > 0 then
    return jsonb_build_object('ok', false, 'reason', 'STALE', 'conflicts', v_conflicts,
                              'current', private.web_bill_current(p_expense_id));
  end if;

  if (select count(*) from jsonb_array_elements(v_lines) l where l.value->>'op' = 'add') > 0
     and (select count(*) from public.expense_items where expense_id = p_expense_id and deleted_at is null)
         + (select count(*) from jsonb_array_elements(v_lines) l where l.value->>'op' = 'add')
         - (select count(*) from jsonb_array_elements(v_lines) l where l.value->>'op' = 'remove') > 200 then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'This bill has the most items it can hold');
  end if;

  -- ── Details and charges: one web_expense_edits row per field that actually changes. ──
  v_old_payer := v_e.payer_user_id;
  foreach v_key in array array['title', 'date', 'categoryId', 'payerId', 'tax', 'gratuity', 'other', 'tip', 'discount'] loop
    v_f := coalesce(v_details->v_key, v_charges->v_key);
    continue when v_f is null;
    select * into v_e from public.expenses where id = p_expense_id;
    v_new := private.jsonb_whole(v_f->'value');
    v_changed := case v_key
      when 'title' then v_title is distinct from v_e.title
      when 'date' then v_date is distinct from v_e.expense_date
      when 'categoryId' then v_category is distinct from v_e.category_id
      when 'payerId' then v_payer is distinct from v_e.payer_user_id
      when 'tax' then v_new is distinct from v_e.tax_subunits
      when 'gratuity' then v_new is distinct from v_e.gratuity_subunits
      when 'other' then v_new is distinct from v_e.other_charges_subunits
      when 'tip' then v_new is distinct from v_e.tip_subunits
      else v_new is distinct from v_e.discount_subunits end;
    continue when not v_changed;
    v_before := public._web_expense_state(p_expense_id);
    update public.expenses set
      title = case when v_key = 'title' then v_title else title end,
      title_updated_at = case when v_key = 'title' then greatest(coalesce(title_updated_at, 0) + 1, p_now) else title_updated_at end,
      expense_date = case when v_key = 'date' then v_date else expense_date end,
      date_updated_at = case when v_key = 'date' then greatest(coalesce(date_updated_at, 0) + 1, p_now) else date_updated_at end,
      category_id = case when v_key = 'categoryId' then v_category else category_id end,
      subcategory_id = case when v_key = 'categoryId' then null else subcategory_id end,
      category_updated_at = case when v_key = 'categoryId' then greatest(coalesce(category_updated_at, 0) + 1, p_now) else category_updated_at end,
      payer_user_id = case when v_key = 'payerId' then v_payer else payer_user_id end,
      payer_outside_name = case when v_key = 'payerId' then null else payer_outside_name end,
      tax_subunits = case when v_key = 'tax' then v_new else tax_subunits end,
      has_tax_row = case when v_key = 'tax' then has_tax_row or v_new <> 0 else has_tax_row end,
      gratuity_subunits = case when v_key = 'gratuity' then v_new else gratuity_subunits end,
      other_charges_subunits = case when v_key = 'other' then v_new else other_charges_subunits end,
      tip_subunits = case when v_key = 'tip' then v_new else tip_subunits end,
      discount_subunits = case when v_key = 'discount' then v_new else discount_subunits end,
      updated_at = greatest(updated_at + 1, p_now),
      row_version = row_version + 1
     where id = p_expense_id;
    v_after := public._web_expense_state(p_expense_id);
    v_edit_id := gen_random_uuid()::text;
    insert into public.web_expense_edits
      (id, expense_id, group_id, actor_user_id, before, after, split_version_after, created_at, request_id)
    values (v_edit_id, p_expense_id, p_group_id, p_actor, v_before, v_after, v_e.split_version, p_now, p_request_id);
    v_web_ids := v_web_ids || to_jsonb(v_edit_id);
    v_money_written := v_money_written or v_key not in ('title', 'date', 'categoryId');
  end loop;

  -- ── Lines, in the order sent. ──
  for v_line in select value from jsonb_array_elements(v_lines) loop
    v_op := v_line->>'op';
    if v_op = 'add' then
      v_qty := private.jsonb_whole(v_line->'quantity');
      v_total := coalesce(private.jsonb_whole(v_line->'lineTotalSubunits'), private.jsonb_whole(v_line->'unitSubunits') * v_qty);
      v_r := private.web_line_apply(p_expense_id, p_group_id, 'ADD', null, left(btrim(v_line->>'label'), 80),
        v_qty::int, v_total, p_actor, p_now, p_request_id);
      v_line_ids := v_line_ids || to_jsonb(v_r->>'edit_id');
      v_added := v_added || to_jsonb(v_r->>'item_id');
      v_money_written := true;
    elsif v_op = 'remove' then
      v_r := private.web_line_apply(p_expense_id, p_group_id, 'REMOVE', v_line->>'itemId', null, null, null,
        p_actor, p_now, p_request_id);
      v_line_ids := v_line_ids || to_jsonb(v_r->>'edit_id');
      v_money_written := true;
    else
      select * into v_item from public.expense_items where id = v_line->>'itemId';
      v_label := left(btrim(v_line->>'label'), 80);
      if v_line ? 'label' and v_label is distinct from v_item.label then
        v_r := private.web_line_apply(p_expense_id, p_group_id, 'RELABEL', v_item.id, v_label, null, null,
          p_actor, p_now, p_request_id);
        v_line_ids := v_line_ids || to_jsonb(v_r->>'edit_id');
      end if;
      v_qty := coalesce(private.jsonb_whole(v_line->'quantity'), v_item.quantity);
      v_unit := private.jsonb_whole(v_line->'unitSubunits');
      v_total := coalesce(private.jsonb_whole(v_line->'lineTotalSubunits'), v_unit * v_qty, v_item.line_total_subunits);
      if v_qty is distinct from v_item.quantity::bigint then
        v_r := private.web_line_apply(p_expense_id, p_group_id, 'REQUANTITY', v_item.id, null, v_qty::int, v_total,
          p_actor, p_now, p_request_id);
        v_line_ids := v_line_ids || to_jsonb(v_r->>'edit_id');
        v_money_written := true;
      elsif v_total is distinct from v_item.line_total_subunits then
        v_r := private.web_line_apply(p_expense_id, p_group_id, 'REPRICE', v_item.id, null, null, v_total,
          p_actor, p_now, p_request_id);
        v_line_ids := v_line_ids || to_jsonb(v_r->>'edit_id');
        v_money_written := true;
      end if;
    end if;
  end loop;

  -- One reprice, one split_version bump, for everything above.
  if v_money_written then
    v_priced := public._reprice_web_bill(p_expense_id, p_actor, p_now);
    update public.web_expense_edits set split_version_after = (v_priced->>'split_version')::bigint
     where id in (select jsonb_array_elements_text(v_web_ids));
  else
    select jsonb_build_object('amount_subunits', amount_subunits, 'split_version', split_version) into v_priced
      from public.expenses where id = p_expense_id;
  end if;

  if jsonb_array_length(v_web_ids) > 0 then
    insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
    values (gen_random_uuid()::text, p_expense_id, p_group_id, p_actor, 'EDITED', null, p_now);
    select * into v_e from public.expenses where id = p_expense_id;
    select coalesce(nullif(display_name, ''), 'Someone') into v_actor_name from public.users where id = p_actor;
    for v_push_to in select distinct x from unnest(array[v_old_payer, v_e.payer_user_id]) x
                      where x is not null and x <> p_actor loop
      perform public.push_dispatch(jsonb_build_object(
        'groupId', p_group_id,
        'title', coalesce(v_actor_name, 'Someone') || ' changed ' || coalesce(v_e.title, 'an expense'),
        'body', push_money(v_e.amount_subunits, v_e.currency) || ' now',
        'onlyUserIds', jsonb_build_array(v_push_to),
        'pref', 'newExpenses',
        'data', jsonb_build_object('route', 'group', 'groupId', p_group_id, 'expenseId', p_expense_id)));
    end loop;
  end if;

  v_result := jsonb_build_object(
    'ok', true,
    'changed', jsonb_array_length(v_web_ids) + jsonb_array_length(v_line_ids) > 0,
    'split_version', v_priced->'split_version',
    'amount_subunits', v_priced->'amount_subunits',
    'edit_ids', v_line_ids,
    'expense_edit_ids', v_web_ids,
    'added_item_ids', v_added);
  insert into private.bill_edit_requests (expense_id, actor_id, request_id, payload, result, created_at)
    values (p_expense_id, p_actor, p_request_id, v_payload, v_result, p_now);
  return v_result;
end;
$$;
revoke all on function public.apply_web_bill_edits_once(text, text, text, uuid, bigint, jsonb, jsonb, jsonb, bigint)
  from public, anon, authenticated;
grant execute on function public.apply_web_bill_edits_once(text, text, text, uuid, bigint, jsonb, jsonb, jsonb, bigint)
  to service_role;

-- The bill page's change log for its "Changes to this bill" card, in one read: the line log
-- (`pendingEdits`, the keys the page already read plus the new line total, the save's request id and
-- `changedSince`/`canUndo` by the same rule Undo enforces), the details/charges log (`webExpenseEdits`, one
-- row per field for a bill-editor save), and the app's own edits (`expenseHistory`: EDITED rows, minus the
-- ones a web edit or undo wrote alongside its log row, matched by actor and timestamp).
create or replace function public.web_bill_changes(p_expense_id text)
returns jsonb
language sql
stable
security definer
set search_path = pg_catalog, public
as $$
  select jsonb_build_object(
    'pendingEdits', coalesce((
      select jsonb_agg(jsonb_build_object(
               'id', p.id, 'item_id', p.item_id, 'kind', p.kind,
               'proposed_label', p.proposed_label, 'proposed_quantity', p.proposed_quantity,
               'proposed_unit_price_subunits', p.proposed_unit_price_subunits,
               'previous_label', p.previous_label, 'previous_quantity', p.previous_quantity,
               'previous_unit_price_subunits', p.previous_unit_price_subunits,
               'previous_line_total_subunits', p.previous_line_total_subunits,
               'proposed_line_total_subunits', case when p.kind in ('ADD', 'REPRICE', 'REQUANTITY') then r.line_total_subunits end,
               'proposed_by', p.proposed_by, 'proposed_at', p.proposed_at, 'decided_at', p.decided_at,
               'decided_by', p.decided_by, 'decision', p.decision, 'request_id', r.request_id,
               'changedSince', c.changed,
               'canUndo', p.decision = 'APPLIED' and p.item_id is not null and not c.changed)
             order by p.proposed_at, p.id)
        from public.pending_item_edits p
        left join private.item_edit_results r on r.edit_id = p.id
        cross join lateral (select coalesce(p.decision = 'APPLIED' and p.item_id is not null
                                            and private.item_edit_changed_since(p), false) as changed) c
       where p.expense_id = p_expense_id), '[]'::jsonb),
    'webExpenseEdits', coalesce((
      select jsonb_agg(jsonb_build_object(
               'id', w.id, 'expenseId', w.expense_id, 'actorUserId', w.actor_user_id,
               'before', w.before, 'after', w.after, 'createdAt', w.created_at,
               'undone', w.undone_at is not null, 'undoneByUserId', w.undone_by, 'undoneAt', w.undone_at,
               'requestId', w.request_id, 'changedSince', c.changed,
               'canUndo', w.undone_at is null and not c.changed)
             order by w.created_at, w.id)
        from public.web_expense_edits w
        cross join lateral (select coalesce(w.undone_at is null and private.web_expense_edit_changed_since(w), false) as changed) c
       where w.expense_id = p_expense_id), '[]'::jsonb),
    'expenseHistory', coalesce((
      select jsonb_agg(jsonb_build_object('id', h.id, 'actorUserId', h.actor_user_id, 'createdAt', h.created_at,
                                          'kind', h.type) order by h.created_at, h.id)
        from public.expense_history h
       where h.expense_id = p_expense_id and h.type = 'EDITED'
         and not exists (
           select 1 from public.web_expense_edits w
            where w.expense_id = h.expense_id
              and ((w.created_at = h.created_at and w.actor_user_id is not distinct from h.actor_user_id)
                or (w.undone_at = h.created_at and w.undone_by is not distinct from h.actor_user_id)))), '[]'::jsonb)
  );
$$;
revoke all on function public.web_bill_changes(text) from public, anon, authenticated;
grant execute on function public.web_bill_changes(text) to service_role;

-- ==== end of extracted bodies ====
