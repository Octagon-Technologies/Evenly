-- Report and block (docs/features/report-and-block.md). Bodies extracted from schema.sql.
--  1. user_blocks: one account's private block list.
--  2. feedback_tickets takes reports, and resolve_report_subject finds who added the reported thing.
--  3. Every push names the person it is about, so push-notify can drop recipients who blocked them.
--
-- Order: this file, then the push-notify and feedback functions, then the mobile build. A mobile build that
-- arrives first breaks sync for user_blocks and has its reports refused.
-- Additive and safe to run twice. Before running, compare the hosted function bodies with schema.sql.
begin;

-- Blocked people (docs/features/report-and-block.md): one account's private choice to stop seeing the
-- photos and bill names another account adds. Owner-scoped like person_links, so nobody can learn they
-- were blocked. It changes display and notifications only: balances never read it.
-- The id is fixed by the pair, so two offline devices blocking the same person write one row.
create table if not exists public.user_blocks (
  id text primary key,
  owner_user_id text not null,
  blocked_user_id text not null,
  created_at bigint not null,
  updated_at bigint not null,
  row_version bigint not null default 1,
  deleted_at bigint,
  constraint user_blocks_id_chk check (id = owner_user_id || '__' || blocked_user_id),
  constraint user_blocks_not_self_chk check (owner_user_id <> blocked_user_id)
);
create index if not exists user_blocks_owner_idx on public.user_blocks (owner_user_id);
create index if not exists user_blocks_blocked_idx on public.user_blocks (blocked_user_id) where deleted_at is null;
alter table public.user_blocks enable row level security;
drop policy if exists user_blocks_owner_rw on public.user_blocks;
create policy user_blocks_owner_rw on public.user_blocks
  for all to authenticated
  using (owner_user_id = (select auth.uid())::text)
  with check (owner_user_id = (select auth.uid())::text);
revoke all on public.user_blocks from anon;
revoke delete, truncate on public.user_blocks from authenticated;
-- ⚠️ Deliberately NOT in the `supabase_realtime` publication, and no doorbell trigger (no group_id).

alter table public.feedback_tickets drop constraint if exists feedback_tickets_type_chk;
alter table public.feedback_tickets add constraint feedback_tickets_type_chk
  check (type in ('problem', 'suggestion', 'question', 'report'));

alter table public.feedback_tickets drop constraint if exists feedback_tickets_category_chk;
alter table public.feedback_tickets add constraint feedback_tickets_category_chk
  check (category in ('payments', 'account', 'missing_expense', 'splitting', 'design', 'other',
                      'harassment', 'sexual_violent', 'scam', 'spam'));

-- A report of someone's content (docs/features/report-and-block.md) is a ticket with type 'report'.
-- `report_snapshot` keeps what the content said when it was reported, so an edit cannot hide it.
alter table public.feedback_tickets add column if not exists report_kind text;
alter table public.feedback_tickets add column if not exists report_subject_id text;
alter table public.feedback_tickets add column if not exists report_group_id text;
alter table public.feedback_tickets add column if not exists reported_user_id text;
alter table public.feedback_tickets add column if not exists report_snapshot jsonb;
alter table public.feedback_tickets drop constraint if exists feedback_tickets_report_chk;
alter table public.feedback_tickets add constraint feedback_tickets_report_chk
  check ((type = 'report' and report_kind in ('bill', 'photo', 'person') and report_subject_id is not null)
      or (type <> 'report' and report_kind is null));

-- Who added the reported thing, and what it said. Read from the ledger, never from the app's request, so a
-- report cannot name the wrong person. Null when the reporter was never in that group: the function answers
-- the same for a missing row, so it cannot be used to probe other groups' content.
create or replace function public.resolve_report_subject(p_reporter text, p_kind text, p_subject_id text, p_group_id text)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
  v jsonb;
  v_group text;
begin
  if p_kind = 'bill' then
    select e.group_id, jsonb_build_object('group_id', e.group_id, 'reported_user_id', e.created_by,
             'snapshot', jsonb_build_object('title', e.title, 'notes', e.notes, 'amount_subunits', e.amount_subunits,
                                            'currency', e.currency))
      into v_group, v from public.expenses e where e.id = p_subject_id;
  elsif p_kind = 'photo' then
    select x.group_id, jsonb_build_object('group_id', x.group_id, 'reported_user_id', x.uploaded_by,
             'snapshot', jsonb_build_object('storage_path', x.storage_path, 'mime_type', x.mime_type))
      into v_group, v from (
        select r.group_id, r.uploaded_by, r.storage_path, r.mime_type from public.receipts r where r.id = p_subject_id
        union all
        select p.group_id, p.uploaded_by, p.storage_path, p.mime_type from public.payment_proofs p where p.id = p_subject_id
      ) x limit 1;
  elsif p_kind = 'person' then
    select m.group_id, jsonb_build_object('group_id', m.group_id, 'reported_user_id', u.id,
             'snapshot', jsonb_build_object('display_name', u.display_name, 'avatar_url', u.avatar_url))
      into v_group, v from public.members m join public.users u on u.id = m.user_id
     where m.user_id = p_subject_id and m.group_id = p_group_id limit 1;
  end if;
  if v is null or not exists (select 1 from public.members m where m.group_id = v_group and m.user_id = p_reporter) then
    return null;
  end if;
  return v;
end $$;
revoke all on function public.resolve_report_subject(text, text, text, text) from public, anon, authenticated;
grant execute on function public.resolve_report_subject(text, text, text, text) to service_role;

create or replace function public.notify_expense_inserted()
returns trigger language plpgsql security definer set search_path = public as $$
declare
  v_actor text;
  v_group text;
begin
  -- Tombstones, auto-refunds and rows arriving already deleted are not news.
  if new.deleted_at is not null or new.status <> 'ACTIVE' or coalesce(new.is_auto_refund, false) then
    return new;
  end if;
  select name into v_group from groups where id = new.group_id and deleted_at is null;
  if v_group is null then
    return new;
  end if;
  select nullif(display_name, '') into v_actor from users where id = new.created_by;
  perform push_dispatch(jsonb_build_object(
    'groupId',       new.group_id,
    'title',         coalesce(v_actor, 'Someone') || ' added ' || coalesce(nullif(new.title, ''), 'an expense'),
    'body',          push_money(new.amount_subunits, new.currency) || ' in ' || v_group,
    'excludeUserId', new.created_by,
    'actorUserId',   new.created_by,
    'pref',          'newExpenses',
    'data',          jsonb_build_object('route', 'group', 'groupId', new.group_id, 'expenseId', new.id)
  ));
  return new;
exception when others then
  raise warning 'notify_expense_inserted: %', sqlerrm;
  return new;
end $$;

create or replace function public.notify_settlement_inserted()
returns trigger language plpgsql security definer set search_path = public as $$
declare
  v_from  text;
  v_to    text;
  v_group text;
  v_amt   text;
begin
  if new.deleted_at is not null or new.original_settlement_id is not null then
    return new;
  end if;
  if new.link_id is not null then
    -- Rows of one payment can arrive in separate requests; only one may see itself as the first.
    perform pg_advisory_xact_lock(hashtextextended('payment-link:' || new.link_id, 0));
    if exists (select 1 from settlements s where s.link_id = new.link_id and s.id <> new.id) then
      return new;
    end if;
  end if;
  select name into v_group from groups where id = new.group_id and deleted_at is null;
  if v_group is null then
    return new;
  end if;
  select coalesce(nullif(display_name, ''), 'Someone') into v_from from users where id = new.from_user_id;
  select coalesce(nullif(display_name, ''), 'Someone') into v_to   from users where id = new.to_user_id;
  v_amt := push_money(new.payment_amount_subunits, new.payment_currency);

  if new.link_id is not null then
    perform push_dispatch(jsonb_build_object(
      'groupId',     new.group_id,
      'title',       (case when new.created_by = new.to_user_id then v_to else v_from end) || ' recorded a payment with you',
      'body',        'In ' || v_group,
      'onlyUserIds', (select jsonb_agg(u) from unnest(array[new.from_user_id, new.to_user_id]) u
                       where u is distinct from new.created_by),
      'actorUserId', new.created_by,
      'pref',        'payments',
      'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', new.id)
    ));
    return new;
  end if;
  if new.to_user_id is distinct from new.created_by then
    perform push_dispatch(jsonb_build_object(
      'groupId',     new.group_id,
      'title',       coalesce(v_from, 'Someone') || ' paid you ' || v_amt,
      'body',        'In ' || v_group,
      'onlyUserIds', jsonb_build_array(new.to_user_id),
      'actorUserId', new.created_by,
      'pref',        'payments',
      'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', new.id)
    ));
  end if;
  if new.from_user_id is distinct from new.created_by then
    perform push_dispatch(jsonb_build_object(
      'groupId',     new.group_id,
      'title',       coalesce(v_to, 'Someone') || ' recorded your ' || v_amt || ' payment',
      'body',        'In ' || v_group,
      'onlyUserIds', jsonb_build_array(new.from_user_id),
      'actorUserId', new.created_by,
      'pref',        'payments',
      'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', new.id)
    ));
  end if;
  return new;
exception when others then
  raise warning 'notify_settlement_inserted: %', sqlerrm;
  return new;
end $$;

create or replace function public.notify_payment_proof_inserted()
returns trigger language plpgsql security definer set search_path = public as $$
declare
  v_st      record;
  v_group   text;
  v_by      text;
  v_other   text;
  v_title   text;
begin
  if new.deleted_at is not null then
    return new;
  end if;
  if exists (select 1 from payment_proofs p where p.settlement_id = new.settlement_id and p.id <> new.id) then
    return new;
  end if;
  select * into v_st from settlements s
   where (s.id = new.settlement_id or s.original_settlement_id = new.settlement_id) and s.deleted_at is null
   order by s.created_at desc limit 1;
  if v_st.id is null then
    return new;
  end if;
  select name into v_group from groups where id = new.group_id and deleted_at is null;
  if v_group is null then
    return new;
  end if;
  select coalesce(nullif(display_name, ''), 'Someone') into v_by from users where id = new.uploaded_by;
  if new.uploaded_by = v_st.from_user_id then
    v_other := v_st.to_user_id;
    v_title := v_by || ' added a screenshot of the ' || push_money(v_st.payment_amount_subunits, v_st.payment_currency)
               || ' they paid you';
  elsif new.uploaded_by = v_st.to_user_id then
    v_other := v_st.from_user_id;
    v_title := v_by || ' added a screenshot of your ' || push_money(v_st.payment_amount_subunits, v_st.payment_currency)
               || ' payment';
  else
    return new;
  end if;
  if v_st.link_id is not null then
    v_title := v_by || ' added a screenshot of a payment with you';
  end if;
  perform push_dispatch(jsonb_build_object(
    'groupId',     new.group_id,
    'title',       v_title,
    'body',        'In ' || v_group,
    'onlyUserIds', jsonb_build_array(v_other),
    'actorUserId', new.uploaded_by,
    'pref',        'payments',
    'data',        jsonb_build_object('route', 'group', 'groupId', new.group_id, 'settlementId', v_st.id)
  ));
  return new;
exception when others then
  raise warning 'notify_payment_proof_inserted: %', sqlerrm;
  return new;
end $$;

create or replace function public.apply_web_expense_edit(
  p_expense_id text,
  p_group_id text,
  p_actor text,
  p_base_split_version bigint,
  p_title text,
  p_amount bigint,
  p_payer text,
  p_split_mode text,
  p_people jsonb,
  p_now bigint,
  p_more jsonb default null
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_e public.expenses%rowtype;
  v_before jsonb;
  v_after jsonb;
  v_title text := nullif(left(btrim(coalesce(p_title, '')), 80), '');
  v_date text := nullif(btrim(coalesce(p_more->>'date', '')), '');
  v_category text := nullif(left(btrim(coalesce(p_more->>'category', '')), 40), '');
  v_tax bigint;
  v_tip bigint;
  v_itemized boolean;
  v_money boolean := p_amount is not null or p_payer is not null or p_people is not null;
  v_desired jsonb;
  v_edit_id text := gen_random_uuid()::text;
  v_actor_name text;
  v_payer text;
  v_refusal jsonb;
begin
  if not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  begin
    v_tax := (p_more->>'tax')::bigint;
    v_tip := (p_more->>'tip')::bigint;
  exception when others then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Tax and tip must be amounts');
  end;
  select * into v_e from public.expenses where id = p_expense_id and group_id = p_group_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  v_itemized := v_e.split_mode = 'ITEMIZED';

  if v_itemized then
    if p_amount is not null or p_split_mode is not null or p_people is not null then
      return jsonb_build_object('ok', false, 'reason', 'UNSUPPORTED');
    end if;
  elsif v_e.split_mode not in ('EVEN', 'EXACT', 'PERCENT') or (p_split_mode is not null and p_split_mode not in ('EVEN', 'EXACT', 'PERCENT'))
        or v_tax is not null or v_tip is not null then
    return jsonb_build_object('ok', false, 'reason', 'UNSUPPORTED');
  end if;
  if v_date is not null and v_date !~ '^\d{4}-\d{2}-\d{2}$' then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Pick a valid date');
  end if;
  if coalesce(v_tax, 0) < 0 or coalesce(v_tip, 0) < 0 then
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'Tax and tip cannot be negative');
  end if;
  if (v_money or v_tax is not null or v_tip is not null) and p_base_split_version is distinct from v_e.split_version then
    return jsonb_build_object('ok', false, 'reason', 'STALE', 'split_version', v_e.split_version);
  end if;
  if p_payer is not null and (
    (v_itemized and not exists (select 1 from public.bill_participants
                                 where expense_id = p_expense_id and user_id = p_payer and deleted_at is null))
    or (not v_itemized and not public._web_active_member(p_group_id, p_payer))
  ) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;

  -- Existing allocations are for the original recipient. Changing the payer cannot move that credit.
  if p_payer is not null and private.paid_split_change(v_e, v_e.currency, p_payer, v_e.split_mode) then
    v_refusal := private.web_payer_change(p_expense_id, p_more->'void_payment_ids', p_actor, p_now);
    if v_refusal is not null then return v_refusal; end if;
  end if;

  v_before := public._web_expense_state(p_expense_id);

  if v_title is not null and v_title <> v_e.title then
    update public.expenses set title = v_title, title_updated_at = greatest(coalesce(title_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = p_expense_id;
  end if;
  if v_date is not null and v_date <> v_e.expense_date then
    update public.expenses set expense_date = v_date, date_updated_at = greatest(coalesce(date_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = p_expense_id;
  end if;
  if v_category is not null and v_category is distinct from v_e.category_id then
    update public.expenses set category_id = v_category, subcategory_id = null,
      category_updated_at = greatest(coalesce(category_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = p_expense_id;
  end if;

  if v_itemized then
    if (p_payer is not null and p_payer is distinct from v_e.payer_user_id)
       or (v_tax is not null and v_tax <> v_e.tax_subunits)
       or (v_tip is not null and v_tip <> v_e.tip_subunits) then
      update public.expenses set
        payer_user_id = coalesce(p_payer, payer_user_id),
        payer_outside_name = case when p_payer is not null then null else payer_outside_name end,
        tax_subunits = coalesce(v_tax, tax_subunits),
        has_tax_row = has_tax_row or coalesce(v_tax, 0) <> 0,
        tip_subunits = coalesce(v_tip, tip_subunits)
       where id = p_expense_id;
      -- Recomputes the total from the lines plus extras and advances split_version.
      perform public._reprice_web_bill(p_expense_id, p_actor, p_now);
    end if;
  elsif v_money then
    select coalesce(jsonb_agg(jsonb_build_object('user_id', d.user_id, 'owed', d.owed, 'exact', d.exact, 'percent', d.percent)), '[]'::jsonb)
      into v_desired
      from public._web_desired_shares(p_group_id, coalesce(p_amount, v_e.amount_subunits),
             coalesce(p_split_mode, v_e.split_mode),
             coalesce(p_people, (select jsonb_agg(jsonb_build_object('user_id', s.user_id, 'exact', s.share_owed_subunits,
                                                                     'percent', s.share_percentage))
                                   from public.shares s where s.expense_id = p_expense_id and s.deleted_at is null))) d;
    perform public._web_write_shares(p_expense_id, v_desired, p_now);
    update public.expenses set
      amount_subunits = coalesce(p_amount, amount_subunits),
      payer_user_id = coalesce(p_payer, payer_user_id),
      split_mode = coalesce(p_split_mode, split_mode),
      split_version = split_version + 1,
      split_updated_by = p_actor,
      updated_at = greatest(updated_at + 1, p_now),
      row_version = row_version + 1
     where id = p_expense_id;
  end if;

  v_after := public._web_expense_state(p_expense_id);
  if v_after = v_before then
    return jsonb_build_object('ok', true, 'changed', false);
  end if;

  insert into public.web_expense_edits (id, expense_id, group_id, actor_user_id, before, after, split_version_after, created_at)
  values (v_edit_id, p_expense_id, p_group_id, p_actor, v_before, v_after,
          (select split_version from public.expenses where id = p_expense_id), p_now);
  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  values (gen_random_uuid()::text, p_expense_id, p_group_id, p_actor, 'EDITED', null, p_now);

  -- The payer hears about it (both of them, when the edit moved who paid). push_dispatch swallows its own
  -- failures, so a push outage can never refuse an edit.
  select coalesce(nullif(display_name, ''), 'Someone') into v_actor_name from public.users where id = p_actor;
  for v_payer in select distinct x from unnest(array[v_e.payer_user_id, (v_after->>'payer')]) x
                  where x is not null and x <> p_actor loop
    perform public.push_dispatch(jsonb_build_object(
      'groupId', p_group_id,
      'title', v_actor_name || ' changed ' || coalesce(v_after->>'title', 'an expense'),
      'body', push_money((v_after->>'amount')::bigint, v_e.currency) || ' now',
      'onlyUserIds', jsonb_build_array(v_payer),
      'actorUserId', p_actor,
      'pref', 'newExpenses',
      'data', jsonb_build_object('route', 'group', 'groupId', p_group_id, 'expenseId', p_expense_id)));
  end loop;
  return jsonb_build_object('ok', true, 'changed', true, 'edit_id', v_edit_id);
end;
$$;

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
  v_refusal jsonb;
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

  -- Last refusal before anything is written: payments to the old payer need the editor's agreement.
  if v_details ? 'payerId' and private.paid_split_change(v_e, v_e.currency, v_payer, v_e.split_mode) then
    v_refusal := private.web_payer_change(p_expense_id, v_details->'payerId'->'voidPaymentIds', p_actor, p_now);
    if v_refusal is not null then return v_refusal; end if;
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
        'actorUserId', p_actor,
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

commit;
