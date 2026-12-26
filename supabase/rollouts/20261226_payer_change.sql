-- Changing who paid on a bill with payments: the payments the editor agreed to remove go in the same
-- transaction as the change (docs/features/payer-change-payments.md). Bodies extracted from schema.sql.
--  1. merge_expense reads `void_payment_ids` from the expense payload. Older apps never send it, so their
--     payer change on a bill with payments is superseded, as it already was for even splits. Itemized bills
--     now follow the same rule.
--  2. settlement_party_guard lets that one void through for an editor who is not in the payment.
--  3. The web editors answer PAYMENTS with the list until the page sends the ids back.
--  4. Undo of a payer change is refused once today's payer has been paid.
--
-- Order: this file, then the web-claim function, then the web bundle, then the mobile build. A mobile build
-- that arrives first is safe: its payer change is superseded and the app puts the payments back.
-- Before applying, compare the hosted bodies with origin/main (supabase/AGENTS.md).
-- Rollback: 20261226_payer_change_rollback.sql.
begin;

create or replace function private.paid_split_change(b public.expenses, currency_code text, payer text, mode text)
returns boolean language sql stable set search_path=pg_catalog,public as $$
  select (b.currency is distinct from currency_code or (
    b.payer_user_id is distinct from payer
    and not exists (select from public.members m where m.group_id=b.group_id
      and m.user_id=b.payer_user_id and m.placeholder_claimed_by=payer
      and m.placeholder_claim_completed_at is not null)))
    and exists (
      select from public.shares s join public.settlement_allocations a on a.share_id=s.id
        join public.settlements st on st.id=a.settlement_id
        where s.expense_id=b.id and st.deleted_at is null)
$$;
revoke all on function private.paid_split_change(public.expenses,text,text,text) from public,anon;
grant execute on function private.paid_split_change(public.expenses,text,text,text) to authenticated,service_role;

create or replace function private.bill_payment_ids(p_expense_id text)
returns setof text language sql stable security definer set search_path=pg_catalog,public as $$
  with direct as (
    select distinct st.id, st.link_id from public.shares s
      join public.settlement_allocations a on a.share_id=s.id
      join public.settlements st on st.id=a.settlement_id
      where s.expense_id=p_expense_id and st.deleted_at is null)
  select id from direct
  union
  select l.id from public.settlements l where l.deleted_at is null
    and l.link_id in (select d.link_id from direct d where d.link_id is not null)
$$;
revoke all on function private.bill_payment_ids(text) from public,anon,authenticated;

create or replace function private.remove_payments_for_payer_change(p_expense_id text, p_ids jsonb, p_now bigint)
returns text[] language plpgsql security definer set search_path=pg_catalog,public as $$
declare
  v_ids text[];
  v_now bigint := greatest(p_now, (extract(epoch from clock_timestamp())*1000)::bigint);
begin
  if auth.uid() is not null and not public.can_access_expense(p_expense_id) then
    raise exception 'not a member of this group' using errcode='42501';
  end if;
  perform 1 from public.settlements where id in (select private.bill_payment_ids(p_expense_id)) order by id for update;
  select coalesce(array_agg(i),'{}') into v_ids from private.bill_payment_ids(p_expense_id) i;
  if exists (select from public.shares s join public.settlement_allocations a on a.share_id=s.id
      join public.settlements st on st.id=a.settlement_id
      where s.expense_id=p_expense_id and st.deleted_at is null
        and not coalesce(p_ids ? st.id, false)) then
    return null;
  end if;
  perform set_config('evenly.payer_change','1',true);
  update public.settlements set deleted_at=v_now, updated_at=greatest(updated_at+1,v_now), row_version=row_version+1
    where id=any(v_ids) and deleted_at is null;
  perform set_config('evenly.payer_change','',true);
  return v_ids;
end $$;
revoke all on function private.remove_payments_for_payer_change(text,jsonb,bigint) from public,anon;
grant execute on function private.remove_payments_for_payer_change(text,jsonb,bigint) to authenticated,service_role;

create or replace function private.web_payer_change(p_expense_id text, p_ids jsonb, p_actor text, p_now bigint)
returns jsonb language plpgsql security definer set search_path=pg_catalog,public as $$
declare
  v_ids text[] := private.remove_payments_for_payer_change(p_expense_id, p_ids, p_now);
begin
  if v_ids is null then
    return jsonb_build_object('ok',false,'reason','PAYMENTS','payments',(
      with live as (
        select st.*, coalesce(st.link_id,st.id) as pay_key,
               exists (select from public.settlement_allocations a join public.shares s on s.id=a.share_id
                        where a.settlement_id=st.id and s.expense_id=p_expense_id) as here
          from public.settlements st where st.id in (select private.bill_payment_ids(p_expense_id))),
      lead as (select distinct on (pay_key) * from live where here order by pay_key, id),
      net as (
        select l.pay_key, jsonb_agg(l.id order by l.id) as ids,
               sum(case when l.from_user_id=h.from_user_id then l.payment_amount_subunits else -l.payment_amount_subunits end)::bigint as total
          from live l join lead h using (pay_key) group by l.pay_key)
      select jsonb_agg(jsonb_build_object('ids',n.ids,
          'fromUserId',case when n.total<0 then h.to_user_id else h.from_user_id end,
          'toUserId',case when n.total<0 then h.from_user_id else h.to_user_id end,
          'amountSubunits',abs(n.total),'currency',h.payment_currency,'app',h.payment_app,'settledAt',h.settled_at,
          'alsoFor',(select coalesce(jsonb_agg(distinct e.title),'[]'::jsonb) from public.settlement_allocations a
              join public.shares s on s.id=a.share_id join public.expenses e on e.id=s.expense_id
              where n.ids ? a.settlement_id and e.id<>p_expense_id and e.deleted_at is null))
        order by h.settled_at,h.id)
      from net n join lead h using (pay_key)));
  end if;
  insert into public.expense_history(id,expense_id,group_id,actor_user_id,type,detail,created_at)
    select gen_random_uuid()::text,b.expense_id,st.group_id,p_actor,'SETTLEMENT_REMOVED',
           'removed:'||st.payment_amount_subunits||':'||st.from_user_id,p_now
      from public.settlements st cross join lateral (
        select distinct s.expense_id from public.settlement_allocations a join public.shares s on s.id=a.share_id
          where a.settlement_id=st.id) b
      where st.id=any(v_ids);
  return null;
end $$;
revoke all on function private.web_payer_change(text,jsonb,text,bigint) from public,anon,authenticated;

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
  ) or exists (
    select 1 from public.expenses x
     where x.id = p_edit.expense_id and (p_edit.before ->> 'payer') is distinct from (p_edit.after ->> 'payer')
       and private.paid_split_change(x, x.currency, p_edit.before ->> 'payer', x.split_mode)
  );
$$;
revoke all on function private.web_expense_edit_changed_since(public.web_expense_edits) from public, anon, authenticated;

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
  -- Which rows make up one payment is fixed when they are written; no later upsert can regroup them.
  if tg_op='UPDATE' then
    new.link_id := old.link_id;
    -- An old build's full-row upsert does not know this column, and an edit writes a new row.
    new.extra_subunits := old.extra_subunits;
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
  -- Changing who paid removes the payments made to the old payer, whoever makes the change. Only
  -- private.remove_payments_for_payer_change sets this, and only a void passes: no amount or person moves.
  if tg_op = 'UPDATE' and current_setting('evenly.payer_change', true) = '1'
     and old.deleted_at is null and new.deleted_at is not null
     and new.payment_amount_subunits is not distinct from old.payment_amount_subunits
     and new.payment_currency is not distinct from old.payment_currency
     and new.from_user_id is not distinct from old.from_user_id
     and new.to_user_id is not distinct from old.to_user_id then
    return new;
  end if;
  if tg_op = 'INSERT' then
    -- A replacement is an edit, so it carries the same rule. A brand-new payment does not.
    if new.original_settlement_id is not null and v_uid not in (new.from_user_id, new.to_user_id) then
      raise exception 'only the two people in a payment can change it' using errcode = '42501';
    end if;
    -- Extra counts straight away and has no share behind it to check it against.
    if new.extra_subunits > 0 and v_uid not in (new.from_user_id, new.to_user_id) then
      raise exception 'only the two people in a payment can pay ahead' using errcode = '42501';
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
revoke all on function public.settlement_party_guard() from public, anon, authenticated;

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
  -- `void_payment_ids` rides in the expense payload: the payments the editor agreed to remove so the payer or
  -- currency can change. A payment the list does not cover (it arrived after the form opened) supersedes the
  -- edit and removes nothing.
  if v_client_changed and not v_server_advanced and
    private.paid_split_change(v_cur,v_exp->>'currency',v_exp->>'payer_user_id',v_exp->>'split_mode') then
    v_server_advanced := private.remove_payments_for_payer_change(v_id, v_exp->'void_payment_ids', v_now) is null;
  end if;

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
      -- This audit is insert-only. Naming the arbiter requires SELECT under RLS.
      on conflict do nothing;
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
    -- The listed payments still counting. The device removed its copies with the edit and puts these back.
    'kept_payments', (select coalesce(jsonb_agg(to_jsonb(st)), '[]'::jsonb) from public.settlements st
       where st.deleted_at is null and coalesce(v_exp->'void_payment_ids' ? st.id, false)
         and st.group_id = v_cur.group_id),
    'split_version', (select split_version from public.expenses where id = v_id),
    'expense', (select to_jsonb(e) from public.expenses e where e.id = v_id),
    'shares',  (select coalesce(jsonb_agg(to_jsonb(s)), '[]'::jsonb) from public.shares s where s.expense_id = v_id and s.deleted_at is null));
end;
$$;

create or replace function public.set_web_bill_payer(
  p_expense_id text,
  p_user_id text,
  p_base_split_version bigint,
  p_actor text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_e public.expenses%rowtype;
  v_name text;
begin
  select * into v_e from public.expenses where id = p_expense_id for update;
  if not found or v_e.deleted_at is not null then
    raise exception 'set_web_bill_payer: bill not found';
  end if;

  if not exists (
    select 1 from public.bill_participants
    where expense_id = p_expense_id and user_id = p_user_id and deleted_at is null
  ) then
    raise exception 'set_web_bill_payer: not a participant of this bill';
  end if;

  -- Older pages call this and cannot list payments, so a bill with payments keeps its payer and says who it is.
  if v_e.split_version > p_base_split_version
     or private.paid_split_change(v_e, v_e.currency, p_user_id, v_e.split_mode) then
    select display_name into v_name from public.users where id = v_e.payer_user_id;
    return jsonb_build_object(
      'ok', false, 'stale', true,
      'payer_user_id', v_e.payer_user_id, 'payer_name', v_name,
      'split_version', v_e.split_version);
  end if;

  update public.expenses set
    payer_user_id      = p_user_id,
    payer_outside_name = null,
    split_version      = v_e.split_version + 1,
    split_updated_by   = p_actor,
    updated_at         = greatest(v_e.updated_at, p_now),
    row_version        = v_e.row_version + 1
  where id = p_expense_id;

  select display_name into v_name from public.users where id = p_user_id;
  return jsonb_build_object(
    'ok', true, 'stale', false,
    'payer_user_id', p_user_id, 'payer_name', v_name,
    'split_version', v_e.split_version + 1);
end;
$$;
revoke all on function public.set_web_bill_payer(text, text, bigint, text, bigint)
  from public, anon, authenticated;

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
      'pref', 'newExpenses',
      'data', jsonb_build_object('route', 'group', 'groupId', p_group_id, 'expenseId', p_expense_id)));
  end loop;
  return jsonb_build_object('ok', true, 'changed', true, 'edit_id', v_edit_id);
end;
$$;
revoke all on function public.apply_web_expense_edit(text, text, text, bigint, text, bigint, text, text, jsonb, bigint, jsonb) from public, anon, authenticated;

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

commit;
