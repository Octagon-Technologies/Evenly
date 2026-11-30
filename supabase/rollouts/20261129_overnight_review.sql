-- Overnight review integrity fixes (branch fix/overnight-review). Applied by MCP apply_migration in two
-- parts. Every statement is additive or create-or-replace and safe to re-run. No row is deleted.
-- Part 2 (welcome_email_on_signup) runs only after the project's welcome_email_function_url Vault
-- secret exists, because the new trigger skips the call when it is missing.
-- Rollback: 20261129_overnight_review_rollback.sql restores main's function bodies. The new column,
-- trigger guard and request table stay; they hold data written after rollout.

-- Part 1 -------------------------------------------------------------------------------------------
alter table public.members add column if not exists joined_by_link_at bigint;
create or replace function public.preserve_member_join_ack() returns trigger
language plpgsql set search_path = '' as $$
begin
  new.joined_by_link_at := coalesce(old.joined_by_link_at, new.joined_by_link_at);
  return new;
end $$;
revoke all on function public.preserve_member_join_ack() from public, anon, authenticated;
create or replace trigger preserve_member_join_ack before update on public.members
  for each row execute function public.preserve_member_join_ack();

create table if not exists public.web_group_payment_requests (
  group_id text not null,
  actor_id text not null,
  request_id uuid not null,
  payload jsonb not null,
  result jsonb not null,
  primary key (group_id, actor_id, request_id)
);
alter table public.web_group_payment_requests enable row level security;
revoke all on public.web_group_payment_requests from public, anon, authenticated;

create or replace function public.merge_expense(
  p_expense jsonb,
  p_shares jsonb,
  p_base_split_version bigint,
  p_actor text
) returns jsonb
language plpgsql
as $$
declare
  -- Sanitise the client's clocks ONCE, before anything reads them (#19). Everything below uses
  -- v_exp, never p_expense, so the create path gets the same clamp as the merge path.
  v_exp jsonb := public._clamp_expense_payload(p_expense);
  v_id text := v_exp->>'id';
  v_group_id text := v_exp->>'group_id';
  v_now bigint := coalesce((v_exp->>'updated_at')::bigint, 0);
  v_cur public.expenses%rowtype;
  v_client_split_ver bigint := coalesce((v_exp->>'split_version')::bigint, 1);
  v_client_changed boolean;
  v_server_advanced boolean;
  v_status text;
  v_title text; v_title_at bigint;
  v_notes text; v_notes_at bigint;
  v_cat text; v_subcat text; v_cat_at bigint;
  v_date text; v_date_at bigint;
  v_same boolean;                        -- #6: is a "superseded" edit actually identical to canonical?
  v_current_shares jsonb;
  v_incoming_shares jsonb;
begin
  select * into v_cur from public.expenses where id = v_id for update;

  if not found then
    insert into public.expenses select * from jsonb_populate_record(public._expense_defaults(), v_exp);
    update public.expenses set split_updated_by = p_actor where id = v_id;
    perform public._replace_expense_shares(v_id, p_shares, v_now);
    return jsonb_build_object(
      'status', 'created',
      'split_version', coalesce((v_exp->>'split_version')::bigint, 1),
      'expense', (select to_jsonb(e) from public.expenses e where e.id = v_id),
      'shares',  (select coalesce(jsonb_agg(to_jsonb(s)), '[]'::jsonb) from public.shares s where s.expense_id = v_id));
  end if;

  if (v_exp->>'deleted_at') is not null then
    if v_now >= v_cur.updated_at or (
      v_cur.deleted_at is null and exists (
        select 1 from public.group_merge_bills b where b.expense_id = v_id
          and v_group_id in (b.old_group_id, b.new_group_id)
          and v_cur.updated_at = coalesce(b.undone_at, b.merged_at)
          and v_now < v_cur.updated_at
      )
    ) then
      -- Older W11 moves used the move time as the expense update time. Do not consume a queued delete
      -- solely because it predates that structural stamp.
      update public.expenses
         set deleted_at = (v_exp->>'deleted_at')::bigint, status = 'DELETED',
             updated_at = greatest(v_now, v_cur.updated_at), row_version = v_cur.row_version + 1
       where id = v_id;
    end if;
    return jsonb_build_object(
      'status', case when (select deleted_at from public.expenses where id = v_id) is null
                     then 'superseded' else 'deleted' end,
      'split_version', v_cur.split_version,
      'expense', (select to_jsonb(e) from public.expenses e where e.id = v_id),
      'shares',  (select coalesce(jsonb_agg(to_jsonb(s)), '[]'::jsonb) from public.shares s where s.expense_id = v_id and s.deleted_at is null));
  end if;

  if coalesce((v_exp->>'title_updated_at')::bigint, 0) > coalesce(v_cur.title_updated_at, 0) then
    v_title := v_exp->>'title'; v_title_at := coalesce((v_exp->>'title_updated_at')::bigint, 0);
  else v_title := v_cur.title; v_title_at := v_cur.title_updated_at; end if;

  if coalesce((v_exp->>'notes_updated_at')::bigint, 0) > coalesce(v_cur.notes_updated_at, 0) then
    v_notes := v_exp->>'notes'; v_notes_at := coalesce((v_exp->>'notes_updated_at')::bigint, 0);
  else v_notes := v_cur.notes; v_notes_at := v_cur.notes_updated_at; end if;

  if coalesce((v_exp->>'category_updated_at')::bigint, 0) > coalesce(v_cur.category_updated_at, 0) then
    v_cat := v_exp->>'category_id'; v_subcat := v_exp->>'subcategory_id'; v_cat_at := coalesce((v_exp->>'category_updated_at')::bigint, 0);
  else v_cat := v_cur.category_id; v_subcat := v_cur.subcategory_id; v_cat_at := v_cur.category_updated_at; end if;

  if coalesce((v_exp->>'date_updated_at')::bigint, 0) > coalesce(v_cur.date_updated_at, 0) then
    v_date := v_exp->>'expense_date'; v_date_at := coalesce((v_exp->>'date_updated_at')::bigint, 0);
  else v_date := v_cur.expense_date; v_date_at := v_cur.date_updated_at; end if;

  v_client_changed := v_client_split_ver > p_base_split_version;
  v_server_advanced := v_cur.split_version > p_base_split_version;

  if v_client_changed and not v_server_advanced then
    v_status := 'merged';
    update public.expenses set
      amount_subunits    = (v_exp->>'amount_subunits')::bigint,
      currency           = v_exp->>'currency',
      split_mode         = v_exp->>'split_mode',
      payer_user_id      = v_exp->>'payer_user_id',
      payer_outside_name = v_exp->>'payer_outside_name',
      has_tax_row        = coalesce((v_exp->>'has_tax_row')::boolean, false),
      tax_subunits       = coalesce((v_exp->>'tax_subunits')::bigint, 0),
      tip_subunits       = coalesce((v_exp->>'tip_subunits')::bigint, 0),
      tip_split_mode     = coalesce(v_exp->>'tip_split_mode', 'PROPORTIONAL'),
      gratuity_subunits  = coalesce((v_exp->>'gratuity_subunits')::bigint, 0),
      discount_subunits  = coalesce((v_exp->>'discount_subunits')::bigint, 0),
      other_charges_subunits = coalesce((v_exp->>'other_charges_subunits')::bigint, 0),
      split_version      = v_cur.split_version + 1,
      split_updated_by   = p_actor
    where id = v_id;
    perform public._replace_expense_shares(v_id, p_shares, v_now);
  elsif v_client_changed and v_server_advanced then
    -- Causally stale split edit. But before logging it, check whether the incoming split is materially
    -- IDENTICAL to canonical (#6): if so this is a SELF-supersede — a stale re-push after a lost response,
    -- or two overlapping push loops sending the same edit. Logging it would spam the append-only audit AND
    -- raise a false "your change was superseded" notice to the author whose edit actually won. Treat an
    -- identical payload as a merged no-op (adopt canonical, no audit), mirroring commit_expense's v_same.
    select coalesce(jsonb_object_agg(user_id, share_owed_subunits), '{}'::jsonb)
      into v_current_shares from public.shares where expense_id = v_id and deleted_at is null;
    select coalesce(jsonb_object_agg(s->>'user_id', (s->>'share_owed_subunits')::bigint), '{}'::jsonb)
      into v_incoming_shares from jsonb_array_elements(p_shares) s where s->>'deleted_at' is null;
    v_same := v_cur.amount_subunits    is not distinct from (v_exp->>'amount_subunits')::bigint
      and v_cur.currency           is not distinct from v_exp->>'currency'
      and v_cur.split_mode         is not distinct from v_exp->>'split_mode'
      and v_cur.payer_user_id      is not distinct from v_exp->>'payer_user_id'
      and v_cur.payer_outside_name is not distinct from v_exp->>'payer_outside_name'
      and v_cur.tax_subunits       is not distinct from coalesce((v_exp->>'tax_subunits')::bigint, 0)
      and v_cur.tip_subunits       is not distinct from coalesce((v_exp->>'tip_subunits')::bigint, 0)
      and v_cur.tip_split_mode     is not distinct from coalesce(v_exp->>'tip_split_mode', 'PROPORTIONAL')
      and v_cur.gratuity_subunits  is not distinct from coalesce((v_exp->>'gratuity_subunits')::bigint, 0)
      and v_cur.discount_subunits  is not distinct from coalesce((v_exp->>'discount_subunits')::bigint, 0)
      and v_cur.other_charges_subunits is not distinct from coalesce((v_exp->>'other_charges_subunits')::bigint, 0)
      and v_current_shares = v_incoming_shares;
    if v_same then
      v_status := 'merged'; -- canonical already equals the incoming split; adopt it, log nothing
    else
      v_status := 'superseded';
      insert into public.superseded_split_edits(
        id, group_id, expense_id, base_split_version, server_split_version, superseded_by,
        rejected_expense, rejected_shares, created_at)
      values (
        v_id || ':' || p_base_split_version::text || ':' || p_actor,
        v_group_id, v_id, p_base_split_version, v_cur.split_version, p_actor,
        v_exp::text, p_shares::text, v_now)
      on conflict (id) do nothing;
    end if;
  else
    v_status := 'merged';
  end if;

  update public.expenses set
    title = v_title, title_updated_at = v_title_at,
    notes = v_notes, notes_updated_at = v_notes_at,
    category_id = v_cat, subcategory_id = v_subcat, category_updated_at = v_cat_at,
    expense_date = v_date, date_updated_at = v_date_at,
    updated_at = greatest(v_cur.updated_at, v_now),
    row_version = v_cur.row_version + 1
  where id = v_id;

  return jsonb_build_object(
    'status', v_status,
    'split_version', (select split_version from public.expenses where id = v_id),
    'expense', (select to_jsonb(e) from public.expenses e where e.id = v_id),
    'shares',  (select coalesce(jsonb_agg(to_jsonb(s)), '[]'::jsonb) from public.shares s where s.expense_id = v_id and s.deleted_at is null));
end;
$$;

create or replace function public.claim_web_placeholder(
  p_group_id text,
  p_placeholder_user_id text,
  p_session_id text,
  p_session_token_hash text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_lock_key bigint := hashtextextended(p_group_id || ':' || p_placeholder_user_id, 0);
  v_existing_session text;
begin
  if not exists (
    select 1 from public.users
    where id = p_placeholder_user_id and is_placeholder = true and placeholder_group_id = p_group_id
  ) then
    raise exception 'claim_web_placeholder: not an unclaimed placeholder in this group';
  end if;
  if exists (
    select 1 from public.members m
    where m.group_id = p_group_id and m.user_id = p_placeholder_user_id
      and m.placeholder_claim_completed_at is not null
  ) then
    raise exception 'claim_web_placeholder: already claimed by an account holder — not offered on web';
  end if;

  perform pg_advisory_xact_lock(v_lock_key);

  select ws.id into v_existing_session
    from public.web_sessions ws
    where ws.group_id = p_group_id and ws.user_id = p_placeholder_user_id and ws.revoked_at is null
      and ws.id <> p_session_id
      and ws.created_at >= p_now - 5000
    order by ws.created_at asc
    limit 1;

  if v_existing_session is not null then
    return jsonb_build_object('won', false, 'winner_is_me', false, 'winner_session_id', v_existing_session);
  end if;

  insert into public.web_sessions (id, group_id, user_id, token_hash, created_at, last_seen_at)
  values (p_session_id, p_group_id, p_placeholder_user_id, p_session_token_hash, p_now, p_now);

  -- A host-entered name has now been opened by that person. Keep created_by unchanged: it records
  -- who added the name, while this separate stamp acknowledges that someone followed the link.
  update public.members
     set joined_by_link_at = coalesce(joined_by_link_at, p_now),
         updated_at = greatest(updated_at, p_now), row_version = row_version + 1
   where group_id = p_group_id and user_id = p_placeholder_user_id and status = 'ACTIVE';

  return jsonb_build_object('won', true, 'winner_is_me', true, 'winner_session_id', p_session_id);
end;
$$;
revoke all on function public.claim_web_placeholder(text, text, text, text, bigint) from public, anon, authenticated;

create or replace function public.purge_deleted_groups()
returns void
language plpgsql
security definer
set search_path = public
as $$
declare
  target_id text;
  purged int := 0;
  now_ms bigint;
  grace_period_ms constant bigint := 30::bigint * 24 * 60 * 60 * 1000;
begin
  now_ms := (extract(epoch from now()) * 1000)::bigint;

  for target_id in
    select id from public.groups
    where deleted_at is not null
      and deleted_at < now_ms - grace_period_ms
      and merged_into_group_id is null
      and not exists (
        select 1 from public.group_merge_bills b
        where b.old_group_id = groups.id and b.undone_at is null
      )
  loop
    -- Per-group nested block, matching purge_deleted_accounts(): one unpurgeable group must not
    -- abort the whole nightly batch and leave every later group un-purged forever.
    begin
      -- `shares` is the only table with no `group_id`; it reaches the group through its expense, so
      -- it must go BEFORE the expenses that identify it.
      delete from public.shares
        where expense_id in (select id from public.expenses where group_id = target_id);

      delete from public.item_claims            where group_id = target_id;
      delete from public.item_shares            where group_id = target_id;
      delete from public.expense_items          where group_id = target_id;
      delete from public.bill_participants      where group_id = target_id;
      delete from public.pending_item_edits     where group_id = target_id;
      delete from public.settlement_allocations where group_id = target_id;
      delete from public.settlements            where group_id = target_id;
      delete from public.comments               where group_id = target_id;
      delete from public.expense_blocked_users  where group_id = target_id;
      delete from public.receipts               where group_id = target_id;
      delete from public.payment_proofs         where group_id = target_id;
      delete from public.expense_history        where group_id = target_id;
      delete from public.conflicts              where group_id = target_id;
      delete from public.expense_edit_conflicts where group_id = target_id;
      delete from public.superseded_split_edits where group_id = target_id;
      delete from public.expenses               where group_id = target_id;
      delete from public.categories             where group_id = target_id;
      delete from public.placeholder_claim_answers where group_id = target_id;

      -- The web-claim trio. The write log keys on token_hash only, so it has to be resolved through
      -- the links before those are removed.
      delete from public.web_claim_write_log
        where token_hash in (select token_hash from public.web_bill_links where group_id = target_id);
      delete from public.web_bill_links         where group_id = target_id;
      delete from public.web_sessions           where group_id = target_id;

      -- Placeholders are group-private by construction (`is_placeholder` + `placeholder_group_id`),
      -- so they die with the group. Real accounts are never touched here.
      delete from public.users
        where is_placeholder and placeholder_group_id = target_id;

      -- Receipt bytes. Prefix-scoped to this one group (`ReceiptUploadManager` writes
      -- `<group_id>/<expense_id>/<receipt_id>.<ext>`), never bucket-wide.
      delete from storage.objects
        where bucket_id = 'receipts' and name like target_id || '/%';
      -- Bills that moved in with "make a group" keep their photos under their old one-time group's
      -- prefix, so those prefixes go with this group. Each is still prefix-scoped, never bucket-wide.
      delete from storage.objects o
        using public.group_merge_bills b
        where b.new_group_id = target_id and b.undone_at is null
          and o.bucket_id = 'receipts' and o.name like b.old_group_id || '/' || b.expense_id || '/%';
      delete from public.group_merge_bills where new_group_id = target_id;
      delete from public.group_merges      where new_group_id = target_id;

      delete from public.group_activity         where group_id = target_id;
      delete from public.members                where group_id = target_id;
      delete from public.groups                 where id = target_id;

      purged := purged + 1;
    exception when others then
      raise warning 'purge_deleted_groups: failed for group %: %', target_id, sqlerrm;
    end;
  end loop;

  if purged > 0 then
    raise notice 'purge_deleted_groups: purged % group(s)', purged;
  end if;
end;
$$;

create or replace function public.record_web_group_payment(
  p_group_id text,
  p_from text,
  p_to text,
  p_currency text,
  p_amount bigint,
  p_payment_app text,
  p_now bigint,
  p_expense_id text default null,
  p_actor text default null
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_total bigint := 0;
  v_left bigint;
  v_id text := gen_random_uuid()::text;
  r record;
  v_apply bigint;
  v_actor text := coalesce(p_actor, p_from);
begin
  if p_from = p_to or not public._web_active_member(p_group_id, p_from) or not public._web_active_member(p_group_id, p_to) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_OWED', 'ceiling', 0);
  end if;
  -- One payment between this pair at a time, so two taps cannot both pass the ceiling check.
  perform pg_advisory_xact_lock(hashtextextended('web-pay:' || p_group_id || ':' || p_from || ':' || p_to, 0));

  -- Serialize an allocation with an edit that changes who is entitled to receive it.
  perform 1 from public.expenses e
    where e.group_id = p_group_id and e.deleted_at is null and e.payer_user_id = p_to
      and e.currency = p_currency and (p_expense_id is null or e.id = p_expense_id)
    order by e.id for update;

  create temp table if not exists _web_pay_out (share_id text, expense_id text, remaining bigint, ord bigint) on commit drop;
  truncate _web_pay_out;
  insert into _web_pay_out
  select s.id, e.id, public._share_remaining(s.id),
         row_number() over (order by e.expense_date, e.id, s.id)
    from public.shares s join public.expenses e on e.id = s.expense_id
   where e.group_id = p_group_id and e.deleted_at is null and s.deleted_at is null
     and e.payer_user_id = p_to and s.user_id = p_from and e.currency = p_currency
     and (p_expense_id is null or e.id = p_expense_id);
  delete from _web_pay_out where remaining <= 0;
  select coalesce(sum(remaining), 0) into v_total from _web_pay_out;

  if p_amount is null or p_amount <= 0 or p_amount > v_total then
    return jsonb_build_object('ok', false, 'reason', 'ABOVE_CEILING', 'ceiling', v_total);
  end if;

  insert into public.settlements (id, group_id, from_user_id, to_user_id, payment_currency,
    payment_amount_subunits, payment_app, deep_link_attempted, settled_at, created_by, created_at, updated_at)
  values (v_id, p_group_id, p_from, p_to, p_currency, p_amount, p_payment_app, false, p_now, v_actor, p_now, p_now);

  v_left := p_amount;
  for r in select * from _web_pay_out order by ord loop
    exit when v_left <= 0;
    v_apply := least(v_left, r.remaining);
    insert into public.settlement_allocations (id, settlement_id, group_id, share_id, applied_amount_subunits,
      applied_currency, created_at)
    values (gen_random_uuid()::text, v_id, p_group_id, r.share_id, v_apply, p_currency, p_now);
    insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
    values (gen_random_uuid()::text, r.expense_id, p_group_id, v_actor, 'SETTLED', 'amt:' || v_apply, p_now);
    v_left := v_left - v_apply;
  end loop;
  return jsonb_build_object('ok', true, 'settlement_id', v_id);
end;
$$;
revoke all on function public.record_web_group_payment(text, text, text, text, bigint, text, bigint, text, text) from public, anon, authenticated;

create or replace function public.record_web_group_payment_once(
  p_group_id text, p_from text, p_to text, p_currency text, p_amount bigint,
  p_payment_app text, p_now bigint, p_expense_id text, p_actor text, p_request_id uuid
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_payload jsonb := jsonb_build_array(p_from, p_to, p_currency, p_amount, p_payment_app, p_expense_id);
  v_result jsonb;
  v_previous_payload jsonb;
begin
  if p_request_id is null or p_actor is null or (p_actor <> p_from and p_actor <> p_to)
     or not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_OWED', 'ceiling', 0);
  end if;

  perform pg_advisory_xact_lock(hashtextextended(
    'web-payment-request:' || p_group_id || ':' || p_actor || ':' || p_request_id::text, 0));
  select payload, result into v_previous_payload, v_result
    from public.web_group_payment_requests
    where group_id = p_group_id and actor_id = p_actor and request_id = p_request_id;
  if found then
    if v_previous_payload is distinct from v_payload then
      return jsonb_build_object('ok', false, 'reason', 'INVALID',
        'detail', 'This payment attempt already recorded a different amount or recipient');
    end if;
    return v_result;
  end if;

  v_result := public.record_web_group_payment(
    p_group_id, p_from, p_to, p_currency, p_amount, p_payment_app, p_now, p_expense_id, p_actor);
  if (v_result->>'ok')::boolean then
    insert into public.web_group_payment_requests (group_id, actor_id, request_id, payload, result)
    values (p_group_id, p_actor, p_request_id, v_payload, v_result);
  end if;
  return v_result;
end;
$$;
revoke all on function public.record_web_group_payment_once(text, text, text, text, bigint, text, bigint, text, text, uuid)
  from public, anon, authenticated;
grant execute on function public.record_web_group_payment_once(text, text, text, text, bigint, text, bigint, text, text, uuid)
  to service_role;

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
  p_now bigint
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
  v_money boolean := p_amount is not null or p_payer is not null or p_people is not null;
  v_desired jsonb;
  v_edit_id text := gen_random_uuid()::text;
  v_actor_name text;
  v_payer text;
begin
  if not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  select * into v_e from public.expenses where id = p_expense_id and group_id = p_group_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  if v_e.split_mode not in ('EVEN', 'EXACT') or (p_split_mode is not null and p_split_mode not in ('EVEN', 'EXACT')) then
    return jsonb_build_object('ok', false, 'reason', 'UNSUPPORTED');
  end if;
  if v_money and p_base_split_version is distinct from v_e.split_version then
    return jsonb_build_object('ok', false, 'reason', 'STALE', 'split_version', v_e.split_version);
  end if;
  if v_money and p_payer is not null and not public._web_active_member(p_group_id, p_payer) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;

  -- Existing allocations are for the original recipient. Changing the payer cannot move that credit.
  if p_payer is not null and p_payer is distinct from v_e.payer_user_id and exists (
    select 1 from public.shares s
      join public.settlement_allocations a on a.share_id = s.id
      join public.settlements st on st.id = a.settlement_id
    where s.expense_id = p_expense_id and st.deleted_at is null
  ) then
    return jsonb_build_object('ok', false, 'reason', 'INVALID',
      'detail', 'Remove or resolve recorded payments before changing who paid');
  end if;

  v_before := public._web_expense_state(p_expense_id);

  if v_title is not null and v_title <> v_e.title then
    update public.expenses set title = v_title, title_updated_at = greatest(coalesce(title_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = p_expense_id;
  end if;

  if v_money then
    select coalesce(jsonb_agg(jsonb_build_object('user_id', d.user_id, 'owed', d.owed, 'exact', d.exact)), '[]'::jsonb)
      into v_desired
      from public._web_desired_shares(p_group_id, coalesce(p_amount, v_e.amount_subunits),
             coalesce(p_split_mode, v_e.split_mode),
             coalesce(p_people, (select jsonb_agg(jsonb_build_object('user_id', s.user_id, 'exact', s.share_owed_subunits))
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
      'pref', 'newExpenses',
      'data', jsonb_build_object('route', 'group', 'groupId', p_group_id, 'expenseId', p_expense_id)));
  end loop;
  return jsonb_build_object('ok', true, 'changed', true, 'edit_id', v_edit_id);
end;
$$;
revoke all on function public.apply_web_expense_edit(text, text, text, bigint, text, bigint, text, text, jsonb, bigint) from public, anon, authenticated;

create or replace function public.write_web_expense_with_people(p_write jsonb, p_create boolean)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_group text := p_write->>'p_group_id';
  v_actor text := p_write->>'p_actor';
  v_expense text := p_write->>'p_expense_id';
  v_now bigint := (p_write->>'p_now')::bigint;
  v_people jsonb := case when jsonb_typeof(p_write->'p_people') = 'array' then '[]'::jsonb end;
  v_person jsonb;
  v_name jsonb;
  v_result jsonb;
  v_count integer;
begin
  if not public._web_active_member(v_group, v_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  perform pg_advisory_xact_lock(hashtextextended('web-expense-write:' || v_group, 0));
  if p_create and exists (select 1 from public.expenses where id = v_expense) then
    if exists (select 1 from public.expenses where id = v_expense and group_id = v_group and created_by = v_actor) then
      return jsonb_build_object('ok', true, 'expense_id', v_expense);
    end if;
    return jsonb_build_object('ok', false, 'reason', 'INVALID', 'detail', 'That expense request is already in use');
  end if;
  select count(*) into v_count from public.users where placeholder_group_id = v_group and is_placeholder;
  begin
    for v_person in select value from jsonb_array_elements(case
        when v_people is null then '[]'::jsonb else p_write->'p_people' end)
    loop
      if v_person ? 'new_name' then
        if v_count >= 40 then
          raise exception 'web expense: too many names in this group';
        end if;
        v_name := public.add_web_group_name(v_group, v_person->>'new_name', gen_random_uuid()::text,
          gen_random_uuid()::text, v_actor, v_now);
        if not (v_name->>'created')::boolean then
          v_result := jsonb_build_object('ok', false, 'reason', 'NAME_TAKEN', 'detail', v_name->>'name');
          raise exception using errcode = 'P0102';
        end if;
        v_count := v_count + 1;
        v_person := (v_person - 'new_name') || jsonb_build_object('user_id', v_name->>'user_id');
      end if;
      v_people := v_people || jsonb_build_array(v_person);
    end loop;
    if p_create then
      v_result := public.create_web_expense(v_group, v_actor, v_expense, p_write->>'p_title',
        (p_write->>'p_amount')::bigint, p_write->>'p_currency', p_write->>'p_date', p_write->>'p_payer',
        p_write->>'p_split_mode', v_people, p_write->'p_items', p_write->>'p_category_id', v_now,
        nullif(p_write->'p_extras', 'null'));
    else
      v_result := public.apply_web_expense_edit(v_expense, v_group, v_actor,
        (p_write->>'p_base_split_version')::bigint, p_write->>'p_title', (p_write->>'p_amount')::bigint,
        p_write->>'p_payer', p_write->>'p_split_mode', v_people, v_now);
    end if;
    if (v_result->>'ok')::boolean is not true then raise exception using errcode = 'P0102'; end if;
  exception when sqlstate 'P0102' then
    return v_result;
  end;
  return v_result;
end;
$$;
revoke all on function public.write_web_expense_with_people(jsonb, boolean) from public, anon, authenticated;
grant execute on function public.write_web_expense_with_people(jsonb, boolean) to service_role;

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
  v_money_changed boolean;
begin
  if not public._web_active_member(p_group_id, p_actor) then
    return jsonb_build_object('ok', false, 'reason', 'NOT_A_MEMBER');
  end if;
  select * into v_edit from public.web_expense_edits where id = p_edit_id and group_id = p_group_id for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;
  if v_edit.undone_at is not null then return jsonb_build_object('ok', true, 'changed', false); end if;
  select * into v_e from public.expenses where id = v_edit.expense_id and deleted_at is null for update;
  if not found then return jsonb_build_object('ok', false, 'reason', 'GONE'); end if;

  v_money_changed := (v_edit.before - 'title') is distinct from (v_edit.after - 'title');
  if v_money_changed and v_e.split_version <> v_edit.split_version_after then
    return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
  end if;

  if v_money_changed and (v_edit.before->>'payer') is distinct from v_e.payer_user_id and exists (
    select 1 from public.shares s
      join public.settlement_allocations a on a.share_id = s.id
      join public.settlements st on st.id = a.settlement_id
    where s.expense_id = v_e.id and st.deleted_at is null
  ) then
    return jsonb_build_object('ok', false, 'reason', 'CHANGED_SINCE');
  end if;

  if (v_edit.before->>'title') is distinct from (v_edit.after->>'title') and v_e.title = v_edit.after->>'title' then
    update public.expenses set title = v_edit.before->>'title',
      title_updated_at = greatest(coalesce(title_updated_at, 0) + 1, p_now),
      updated_at = greatest(updated_at + 1, p_now), row_version = row_version + 1
     where id = v_e.id;
  end if;
  if v_money_changed then
    perform public._web_write_shares(v_e.id, v_edit.before->'shares', p_now);
    update public.expenses set
      amount_subunits = (v_edit.before->>'amount')::bigint,
      payer_user_id = v_edit.before->>'payer',
      split_mode = v_edit.before->>'split_mode',
      split_version = split_version + 1,
      split_updated_by = p_actor,
      updated_at = greatest(updated_at + 1, p_now),
      row_version = row_version + 1
     where id = v_e.id;
  end if;
  update public.web_expense_edits set undone_at = p_now, undone_by = p_actor where id = p_edit_id;
  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  values (gen_random_uuid()::text, v_e.id, p_group_id, p_actor, 'EDITED', null, p_now);
  return jsonb_build_object('ok', true, 'changed', true);
end;
$$;
revoke all on function public.undo_web_expense_edit(text, text, text, bigint) from public, anon, authenticated;

create or replace function public.save_group_suggestion_dismissal(p_row jsonb)
returns void
language plpgsql
set search_path = public
as $$
begin
  insert into public.group_suggestion_dismissals as current
    select * from jsonb_populate_record(null::public.group_suggestion_dismissals, p_row)
  on conflict (owner_user_id, people_key) do update
    set kind = case when current.kind = 'NEVER' or excluded.kind = 'NEVER' then 'NEVER' else 'NOT_NOW' end,
        seen_expense_ids = (select coalesce(string_agg(distinct id, ',' order by id), '')
          from unnest(string_to_array(current.seen_expense_ids || ',' || excluded.seen_expense_ids, ',')) id
          where id <> ''),
        updated_at = greatest(current.updated_at, excluded.updated_at),
        row_version = greatest(current.row_version, excluded.row_version);
end;
$$;
revoke all on function public.save_group_suggestion_dismissal(jsonb) from public, anon;
grant execute on function public.save_group_suggestion_dismissal(jsonb) to authenticated;

create or replace function public.regroup_guard()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  v_new jsonb;
  v_old jsonb;
  v_col text;
  v_target text;
  v_changed boolean := false;
  v_has_group boolean := tg_table_name <> 'shares';
begin
  if current_setting('evenly.regroup', true) = '1' then
    return new;
  end if;
  v_new := to_jsonb(new);
  if tg_op = 'UPDATE' then v_old := to_jsonb(old); end if;
  if v_has_group then
    -- Serialize structural changes against ledger writes, even on a group's first move.
    perform 1 from public.groups where id in (v_new->>'group_id', v_old->>'group_id') order by id for key share;
    if tg_op = 'INSERT' and exists (
      select 1 from public.groups where id = v_new->>'group_id' and split_back_at is not null
    ) then
      -- Existing rows can still be retried by id. A new group-level row has no safe destination.
      execute format('select exists (select 1 from public.%I where id = $1)', tg_table_name)
        into v_changed using v_new->>'id';
      if not v_changed then
        raise exception 'This group was split back. Refresh before saving new work.' using errcode = '23514';
      end if;
      v_changed := false;
    end if;
  end if;
  -- Some moves have no placeholder identities, so look for moved bills.
  if not exists (select 1 from public.group_merge_bills limit 1) then return new; end if;
  if tg_op = 'UPDATE' then
    if v_has_group and v_new->>'group_id' is distinct from v_old->>'group_id' then
      v_new := jsonb_set(v_new, '{group_id}', v_old->'group_id');
      v_changed := true;
    end if;
    foreach v_col in array tg_argv loop
      if v_new->>v_col is distinct from v_old->>v_col and exists (
        select 1 from public.group_merges gm
        where (gm.old_user_id = v_new->>v_col and gm.new_user_id = v_old->>v_col)
           or (gm.new_user_id = v_new->>v_col and gm.old_user_id = v_old->>v_col)
      ) then
        v_new := jsonb_set(v_new, array[v_col], v_old->v_col);
        v_changed := true;
      end if;
    end loop;
  elsif v_has_group then
    -- A row created offline in a group that has since moved goes where its bill went.
    select g.merged_into_group_id into v_target
      from public.groups g where g.id = v_new->>'group_id' and g.merged_into_group_id is not null;
    if v_target is not null then
      perform 1 from public.groups where id = v_target for key share;
      foreach v_col in array tg_argv loop
        v_new := jsonb_set(v_new, array[v_col], coalesce(to_jsonb((
          select gm.new_user_id from public.group_merges gm
          where gm.old_group_id = v_new->>'group_id' and gm.old_user_id = v_new->>v_col
            and gm.undone_at is null limit 1)), v_new->v_col));
      end loop;
      v_new := jsonb_set(v_new, '{group_id}', to_jsonb(v_target));
      v_changed := true;
    end if;
  end if;
  if v_changed then
    new := jsonb_populate_record(new, v_new);
  end if;
  return new;
end;
$$;
revoke all on function public.regroup_guard() from public, anon, authenticated;

create or replace function public.regroup_groups_guard()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
  if current_setting('evenly.regroup', true) = '1' then
    return new;
  end if;
  if tg_op = 'UPDATE' then
    new.merged_into_group_id := old.merged_into_group_id;
    if old.merged_into_group_id is not null then
      new.deleted_at := old.deleted_at;
    end if;
    new.split_back_at := old.split_back_at;
  else
    new.merged_into_group_id := null;
    new.split_back_at := null;
  end if;
  return new;
end;
$$;
revoke all on function public.regroup_groups_guard() from public, anon, authenticated;

create or replace function public.make_group_from_quick_splits(
  p_group_id text,
  p_name text,
  p_emoji text,
  p_base_currency text,
  p_source_group_ids text[],
  p_identity_plan jsonb,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_now bigint := public._clamp_client_ts(p_now);
  v_sources text[];
  v_src record;
  v_fold record;
  v_tbl record;
  v_sets text;
  v_where text;
  v_name text := btrim(coalesce(p_name, ''));
  -- Every placeholder of every source (v_old, with its group in v_grp) and who it becomes (v_new).
  v_old text[];
  v_new text[];
  v_grp text[];
  v_i int;
  v_j int;
begin
  if v_uid is null then
    raise exception 'make_group_from_quick_splits: sign in first' using errcode = '42501';
  end if;
  select array_agg(distinct s order by s) into v_sources from unnest(p_source_group_ids) s;
  if v_sources is null or cardinality(v_sources) > 50 then
    return jsonb_build_object('ok', false, 'code', 'BAD_SOURCES');
  end if;
  if v_name = '' or length(v_name) > 80 then
    return jsonb_build_object('ok', false, 'code', 'BAD_NAME');
  end if;

  -- Retry of a move that already landed: same answer, nothing done twice.
  if exists (select 1 from public.groups where id = p_group_id) then
    if exists (select 1 from public.groups g where g.id = p_group_id and g.created_by = v_uid)
       and exists (select 1 from public.group_merge_bills b where b.new_group_id = p_group_id) then
      return jsonb_build_object('ok', true, 'group_id', p_group_id);
    end if;
    return jsonb_build_object('ok', false, 'code', 'ID_TAKEN');
  end if;

  -- Ordered locks: two people moving overlapping bills serialize here instead of deadlocking, and the
  -- second sees ALREADY_MOVED. Every check below runs inside this lock (supabase/AGENTS.md).
  perform 1 from public.groups where id = any(v_sources) order by id for update;
  if (select count(*) from public.groups where id = any(v_sources)) <> cardinality(v_sources) then
    return jsonb_build_object('ok', false, 'code', 'NOT_FOUND');
  end if;
  for v_src in select g.* from public.groups g where g.id = any(v_sources) loop
    if v_src.merged_into_group_id is not null then
      return jsonb_build_object('ok', false, 'code', 'ALREADY_MOVED', 'group_id', v_src.merged_into_group_id);
    end if;
    if v_src.kind <> 'quick' or v_src.deleted_at is not null then
      return jsonb_build_object('ok', false, 'code', 'NOT_ONE_TIME', 'source', v_src.id);
    end if;
    if not exists (select 1 from public.members m
                   where m.group_id = v_src.id and m.user_id = v_uid and m.status = 'ACTIVE') then
      return jsonb_build_object('ok', false, 'code', 'NOT_MEMBER', 'source', v_src.id);
    end if;
  end loop;

  select coalesce(array_agg(u.id order by u.id), '{}'), coalesce(array_agg(u.placeholder_group_id order by u.id), '{}')
    into v_old, v_grp
    from public.users u
   where u.is_placeholder and u.placeholder_group_id = any(v_sources);
  v_new := v_old;

  for v_fold in
    select f->>'from_user_id' as f_id, f->>'to_user_id' as t_id
      from jsonb_array_elements(coalesce(p_identity_plan, '[]'::jsonb)) f
  loop
    v_i := array_position(v_old, v_fold.f_id);
    v_j := array_position(v_old, v_fold.t_id);
    -- Both hand-typed and on these bills, from different bills, the target not itself folded, and
    -- joined by the caller's own SAME links (never by name alone), with no NOT_SAME between them.
    if v_i is null or v_j is null or v_grp[v_i] = v_grp[v_j]
       or exists (select 1 from jsonb_array_elements(p_identity_plan) x where x->>'from_user_id' = v_fold.t_id)
       or exists (select 1 from public.person_links l
                  where l.owner_user_id = v_uid and l.kind = 'NOT_SAME' and l.deleted_at is null
                    and ((l.user_id = v_fold.f_id and l.person_id = v_fold.t_id)
                      or (l.user_id = v_fold.t_id and l.person_id = v_fold.f_id)))
       or not exists (
         with recursive reach(id) as (
           select v_fold.f_id
           union
           select case when l.user_id = r.id then l.person_id else l.user_id end
             from reach r
             join public.person_links l
               on l.owner_user_id = v_uid and l.kind = 'SAME' and l.deleted_at is null
              and (l.user_id = r.id or l.person_id = r.id)
         )
         select 1 from reach where id = v_fold.t_id)
    then
      return jsonb_build_object('ok', false, 'code', 'BAD_PLAN', 'from_user_id', v_fold.f_id);
    end if;
    v_new[v_i] := v_fold.t_id;
  end loop;
  -- Two names from one bill landing on one person would collide on a share.
  if exists (select 1 from unnest(v_grp, v_new) m(g, n) group by g, n having count(*) > 1) then
    return jsonb_build_object('ok', false, 'code', 'FOLD_COLLISION');
  end if;

  -- Native itemized allocations can reference a locally derived share ID missing from server shares.
  -- A move with any such payment must keep the original group until share identity can be preserved.
  if exists (
    select 1 from public.expenses e
    join public.settlement_allocations a on a.group_id = e.group_id
    left join public.shares sh on sh.id = a.share_id
    where e.group_id = any(v_sources) and e.split_mode = 'ITEMIZED'
      and (sh.expense_id = e.id or a.share_id like e.id || '\_\_%' escape '\')
  ) then
    return jsonb_build_object('ok', false, 'code', 'PAID_ITEMIZED');
  end if;

  perform set_config('evenly.regroup', '1', true);

  insert into public.groups (id, name, emoji, base_currency, admin_user_id, invite_token, created_at,
                             created_by, updated_at, kind)
  values (p_group_id, v_name, coalesce(nullif(p_emoji, ''), '💸'), coalesce(nullif(p_base_currency, ''), 'USD'),
          v_uid, gen_random_uuid()::text, v_now, v_uid, v_now, 'group');

  insert into public.group_merges (new_group_id, old_group_id, old_user_id, new_user_id, merged_at)
  select p_group_id, g, o, n, v_now from unnest(v_grp, v_old, v_new) m(g, o, n);
  insert into public.group_merge_bills (new_group_id, expense_id, old_group_id, merged_at)
  select p_group_id, e.id, e.group_id, v_now from public.expenses e where e.group_id = any(v_sources);

  -- Members: one row per person. Accounts keep their status; a surviving name keeps its own; a
  -- folded-away name is LEFT and claimed by its survivor, the shape every reader already knows from a
  -- claim, so historical rows still resolve a name.
  insert into public.members (id, group_id, user_id, status, is_admin, joined_at, left_at,
                              placeholder_claim_completed_at, placeholder_claimed_by,
                              created_at, updated_at)
  select distinct on (m.user_id)
         gen_random_uuid()::text, p_group_id, m.user_id,
         case when fm.n is distinct from fm.o and fm.o is not null then 'LEFT' else m.status end,
         m.user_id = v_uid,
         v_now,
         case when fm.n is distinct from fm.o and fm.o is not null then v_now else m.left_at end,
         case when fm.n is distinct from fm.o and fm.o is not null then v_now else m.placeholder_claim_completed_at end,
         case when fm.n is distinct from fm.o and fm.o is not null then fm.n else m.placeholder_claimed_by end,
         v_now, v_now
    from public.members m
    left join unnest(v_old, v_new) fm(o, n) on fm.o = m.user_id
   where m.group_id = any(v_sources)
   order by m.user_id, (m.status = 'ACTIVE') desc
  on conflict (group_id, user_id) do nothing;

  update public.users
     set placeholder_group_id = p_group_id, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
   where id = any(v_old);

  -- Every bill-side row moves. Expenses keep the content timestamp; an equal stamp is sufficient
  -- for a clean client to adopt the new row version. Other rows keep their existing timestamp rule.
  for v_tbl in select * from public._regroup_tables() loop
    v_sets := public._regroup_set_clause(v_tbl.tbl, v_tbl.user_cols, p_group_id, v_now);
    v_where := case when v_tbl.tbl = 'shares'
      then 't.expense_id in (select id from public.expenses where group_id = $3)'
      else 't.group_id = any($4)' end;
    execute format('update public.%I t set %s where %s', v_tbl.tbl, v_sets, v_where)
      using v_old, v_new, p_group_id, v_sources;
  end loop;

  -- Copies, not moves, so each source keeps its own for an undo: "not me" answers and the custom
  -- categories the moved bills use.
  insert into public.placeholder_claim_answers (id, group_id, placeholder_user_id, answered_by_user_id,
                                                answered_at, created_at, updated_at)
  select gen_random_uuid()::text, p_group_id, coalesce(fm.n, a.placeholder_user_id),
         a.answered_by_user_id, a.answered_at, v_now, v_now
    from public.placeholder_claim_answers a
    left join unnest(v_old, v_new) fm(o, n) on fm.o = a.placeholder_user_id
   where a.group_id = any(v_sources)
  on conflict do nothing;
  insert into public.categories (id, group_id, key, label, icon, color, sort_order, is_default, created_at, updated_at)
  select gen_random_uuid()::text, p_group_id, c.key, c.label, c.icon, c.color, c.sort_order, false, v_now, v_now
    from public.categories c
   where c.group_id = any(v_sources) and c.deleted_at is null and not c.is_default
     and c.key in (select category_id from public.expenses where group_id = p_group_id)
  on conflict do nothing;

  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  select gen_random_uuid()::text, e.id, p_group_id, v_uid, 'MOVED_TO_GROUP', v_name, v_now
    from public.expenses e join public.group_merge_bills b on b.expense_id = e.id and b.new_group_id = p_group_id;
  -- Deleted bills get one too: the app reads these rows to know which bills a group was made from.

  update public.groups
     set merged_into_group_id = p_group_id, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
   where id = any(v_sources);

  perform set_config('evenly.regroup', '', true);
  return jsonb_build_object('ok', true, 'group_id', p_group_id);
end;
$$;
revoke all on function public.make_group_from_quick_splits(text, text, text, text, text[], jsonb, bigint) from public, anon;
grant execute on function public.make_group_from_quick_splits(text, text, text, text, text[], jsonb, bigint) to authenticated;

create or replace function public._regroup_set_clause(p_tbl text, p_user_cols text[], p_group text, p_now bigint)
returns text
language plpgsql
stable
set search_path = public
as $$
declare
  v_sets text[] := '{}';
  c text;
begin
  if p_tbl <> 'shares' then
    v_sets := v_sets || 'group_id = $3'::text;
  end if;
  foreach c in array p_user_cols loop
    v_sets := v_sets || format('%1$I = coalesce((select m.n from unnest($1, $2) m(o, n) where m.o = t.%1$I), t.%1$I)', c);
  end loop;
  if p_tbl <> 'expenses' and exists (select 1 from information_schema.columns
             where table_schema = 'public' and table_name = p_tbl and column_name = 'updated_at') then
    v_sets := v_sets || format('updated_at = greatest(t.updated_at, %s)', p_now);
  end if;
  if exists (select 1 from information_schema.columns
             where table_schema = 'public' and table_name = p_tbl and column_name = 'row_version') then
    v_sets := v_sets || 'row_version = t.row_version + 1'::text;
  end if;
  return array_to_string(v_sets, ', ');
end;
$$;
revoke all on function public._regroup_set_clause(text, text[], text, bigint) from public, anon, authenticated;

create or replace function public.split_group_back(p_group_id text, p_now bigint)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_now bigint := public._clamp_client_ts(p_now);
  v_sources text[];
  v_src text;
  v_tbl record;
  v_where text;
  v_from text[];   -- the group's ids ...
  v_to text[];     -- ... and the ids they were on this bill
  v_bills text[];
  v_pays text[];
  v_homes text[];  -- names whose own bill this was (guest sessions follow them)
begin
  if v_uid is null then
    raise exception 'split_group_back: sign in first' using errcode = '42501';
  end if;
  if not exists (select 1 from public.members m
                 where m.group_id = p_group_id and m.user_id = v_uid and m.status = 'ACTIVE') then
    return jsonb_build_object('ok', false, 'code', 'NOT_MEMBER');
  end if;
  select array_agg(distinct old_group_id order by old_group_id) into v_sources
    from public.group_merge_bills where new_group_id = p_group_id and undone_at is null;
  if v_sources is null then
    if exists (select 1 from public.groups where id = p_group_id and split_back_at is not null) then
      return jsonb_build_object('ok', true, 'group_id', p_group_id);
    end if;
    return jsonb_build_object('ok', false, 'code', 'NOT_MADE_FROM_BILLS');
  end if;
  perform 1 from public.groups where id = any(v_sources || p_group_id) order by id for update;

  -- Used as a group: an expense that did not come from the bills (deleted ones count), or a payment
  -- (voided ones count) that covered two of them. Either way the option has gone for good.
  if exists (select 1 from public.expenses e
             where e.group_id = p_group_id
               and not exists (select 1 from public.group_merge_bills b
                               where b.new_group_id = p_group_id and b.expense_id = e.id))
     or exists (select 1 from public.settlement_allocations a
                  join public.shares s on s.id = a.share_id
                 where a.group_id = p_group_id
                 group by a.settlement_id having count(distinct s.expense_id) > 1) then
    return jsonb_build_object('ok', false, 'code', 'IN_USE');
  end if;

  -- A later real-account claim has its only active membership here. Also refuse unknown allocation
  -- targets: undo cannot safely decide which source bill, payment history or screenshot owns them.
  if exists (
    select 1 from public.members m
    join public.users u on u.id = m.placeholder_claimed_by and not u.is_placeholder
    join public.group_merges gm on gm.new_group_id = m.group_id and gm.new_user_id = m.user_id
    where m.group_id = p_group_id and gm.undone_at is null
      and m.placeholder_claim_completed_at is not null
      and m.placeholder_claim_completed_at >= gm.merged_at
  ) or exists (
    select 1 from public.group_merge_bills b
    join public.expenses e on e.id = b.expense_id and e.deleted_at is null
    cross join lateral (
      select e.payer_user_id as user_id
      union select sh.user_id from public.shares sh where sh.expense_id = e.id and sh.deleted_at is null
      union select bp.user_id from public.bill_participants bp where bp.expense_id = e.id and bp.deleted_at is null
    ) person
    left join public.group_merges gm on gm.new_group_id = b.new_group_id and gm.old_group_id = b.old_group_id
      and gm.new_user_id = person.user_id and gm.undone_at is null
    where b.new_group_id = p_group_id and b.undone_at is null and person.user_id is not null
      and not exists (
        select 1 from public.members m where m.group_id = b.old_group_id
          and m.user_id = coalesce(gm.old_user_id, person.user_id)
      )
  ) or exists (
    select 1 from public.settlement_allocations a left join public.shares s on s.id = a.share_id
    where a.group_id = p_group_id and s.id is null
  ) then
    return jsonb_build_object('ok', false, 'code', 'IN_USE');
  end if;

  perform set_config('evenly.regroup', '1', true);

  foreach v_src in array v_sources loop
    select coalesce(array_agg(new_user_id), '{}'), coalesce(array_agg(old_user_id), '{}')
      into v_from, v_to
      from public.group_merges
     where new_group_id = p_group_id and old_group_id = v_src and undone_at is null;
    select coalesce(array_agg(old_user_id), '{}') into v_homes
      from public.group_merges
     where new_group_id = p_group_id and old_group_id = v_src and undone_at is null and old_user_id = new_user_id;
    select coalesce(array_agg(expense_id), '{}') into v_bills
      from public.group_merge_bills where new_group_id = p_group_id and old_group_id = v_src and undone_at is null;
    -- Payments go with the single bill they cover.
    select coalesce(array_agg(distinct a.settlement_id), '{}') into v_pays
      from public.settlement_allocations a join public.shares s on s.id = a.share_id
     where a.group_id = p_group_id and s.expense_id = any(v_bills);

    for v_tbl in select * from public._regroup_tables() loop
      v_where := case v_tbl.tbl
        when 'expenses' then 't.id = any($5)'
        when 'shares' then 't.expense_id = any($5)'
        when 'settlements' then 't.id = any($6)'
        when 'settlement_allocations' then 't.group_id = $4 and t.settlement_id = any($6)'
        when 'payment_proofs' then
          't.group_id = $4 and (t.settlement_id = any($6) or t.settlement_id in '
          '(select original_settlement_id from public.settlements where id = any($6)))'
        when 'web_sessions' then 't.group_id = $4 and t.user_id = any($7)'
        else 't.group_id = $4 and t.expense_id = any($5)' end;
      execute format('update public.%I t set %s where %s', v_tbl.tbl,
                     public._regroup_set_clause(v_tbl.tbl, v_tbl.user_cols, v_src, v_now), v_where)
        using v_from, v_to, v_src, p_group_id, v_bills, v_pays, v_homes;
    end loop;

    update public.users
       set placeholder_group_id = v_src, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
     where id = any(v_to);
  end loop;

  insert into public.expense_history (id, expense_id, group_id, actor_user_id, type, detail, created_at)
  select gen_random_uuid()::text, b.expense_id, b.old_group_id, v_uid, 'MOVED_BACK', null, v_now
    from public.group_merge_bills b join public.expenses e on e.id = b.expense_id
   where b.new_group_id = p_group_id and b.undone_at is null and e.deleted_at is null;

  update public.group_merges set undone_at = v_now where new_group_id = p_group_id and undone_at is null;
  update public.group_merge_bills set undone_at = v_now where new_group_id = p_group_id and undone_at is null;
  update public.groups
     set merged_into_group_id = null, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
   where id = any(v_sources);
  update public.groups
     set split_back_at = v_now, updated_at = greatest(updated_at, v_now), row_version = row_version + 1
   where id = p_group_id;

  perform set_config('evenly.regroup', '', true);
  return jsonb_build_object('ok', true, 'group_id', p_group_id);
end;
$$;
revoke all on function public.split_group_back(text, bigint) from public, anon;
grant execute on function public.split_group_back(text, bigint) to authenticated;
