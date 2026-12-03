-- ── Cross-group name claims: identity_offers (docs/features/unified-balances-and-cross-group-claims.md) ──
-- When a member links typed-in names to a real account on their People tab, the account holder is offered
-- each of those names ("Are these you?") and decides which are them. person_links is private to its owner,
-- so the offer needs a row both the linker and the account holder can read. Offers are created here, on the
-- server, the moment a link or a claim lands (§4.3), never by a client.
--   placeholder_user_id: the typed-in name being offered (a placeholder of group_id)
--   target_user_id     : the real account it is offered to
--   linker_user_id     : who linked it; must be an ACTIVE member of group_id
--   status             : PENDING, ACCEPTED, NOT_ME (permanent "not me"), VOID (no longer valid)
-- Deliberately NOT in _regroup_tables(): an offer on a one-time bill that later moves into a group just
-- turns VOID at accept time, and folding two names onto one would collide on the unique index below and
-- abort the whole move. A fresh link in the new group makes a fresh offer.
create table if not exists public.identity_offers (
  id text primary key,
  group_id text not null,
  placeholder_user_id text not null,
  target_user_id text not null,
  linker_user_id text not null,
  status text not null default 'PENDING' check (status in ('PENDING', 'ACCEPTED', 'NOT_ME', 'VOID')),
  created_at bigint not null,
  updated_at bigint not null,
  row_version bigint not null default 1,
  deleted_at bigint
);
-- Many linkers, one offer: the earliest linker keeps the row.
create unique index if not exists identity_offers_pair_uidx
  on public.identity_offers (placeholder_user_id, target_user_id) where deleted_at is null;
create index if not exists identity_offers_target_idx on public.identity_offers (target_user_id);
create index if not exists identity_offers_linker_idx on public.identity_offers (linker_user_id);
alter table public.identity_offers enable row level security;
drop policy if exists identity_offers_parties_read on public.identity_offers;
create policy identity_offers_parties_read on public.identity_offers
  for select to authenticated
  using (target_user_id = (select auth.uid())::text or linker_user_id = (select auth.uid())::text);
-- Read-only for clients: every write goes through the definer functions below.
revoke insert, update, delete, truncate on public.identity_offers from anon, authenticated;
-- ⚠️ Not in `supabase_realtime` and no doorbell trigger: the target is not a member of the group, so a
-- group doorbell would never reach them. The 60s pull tick carries it, like person_links.

-- The one real account [p_owner]'s SAME links resolve [p_node] to, or null when they resolve to none or
-- to two (two accounts are two people). A claimed placeholder counts as the account that claimed it, so
-- "claim New York, get offered DC and NJ" works through links that still name the New York placeholder.
create or replace function public._identity_cluster_account(p_owner text, p_node text)
returns text
language plpgsql
stable
security definer
set search_path = public
as $$
declare
  v_accounts text[];
begin
  with recursive reach(id) as (
    select p_node
    union
    select case when l.user_id = r.id then l.person_id else l.user_id end
      from reach r
      join public.person_links l
        on l.owner_user_id = p_owner and l.kind = 'SAME' and l.deleted_at is null
       and (l.user_id = r.id or l.person_id = r.id)
  )
  select array_agg(distinct acct) into v_accounts
    from (
      select case
               when u.is_placeholder = false then u.id
               else (select m.placeholder_claimed_by from public.members m
                      where m.user_id = r.id and m.placeholder_claimed_by is not null limit 1)
             end as acct
        from reach r
        join public.users u on u.id = r.id
    ) x
   where acct is not null;
  if coalesce(array_length(v_accounts, 1), 0) <> 1 then
    return null;
  end if;
  return v_accounts[1];
end;
$$;
revoke all on function public._identity_cluster_account(text, text) from public, anon, authenticated;

-- Whether [p_owner] may offer typed name [p_placeholder] (in [p_group]) to [p_target] right now: the
-- owner is an ACTIVE member of that group (D6), their links resolve the name to the target, and they have
-- not said the two are different people.
create or replace function public._identity_link_holds(p_owner text, p_placeholder text, p_group text, p_target text)
returns boolean
language plpgsql
stable
security definer
set search_path = public
as $$
begin
  if not exists (select 1 from public.members m
                  where m.group_id = p_group and m.user_id = p_owner and m.status = 'ACTIVE') then
    return false;
  end if;
  if exists (select 1 from public.person_links l
              where l.owner_user_id = p_owner and l.kind = 'NOT_SAME' and l.deleted_at is null
                and ((l.user_id = p_placeholder and l.person_id = p_target)
                  or (l.user_id = p_target and l.person_id = p_placeholder))) then
    return false;
  end if;
  return public._identity_cluster_account(p_owner, p_placeholder) is not distinct from p_target;
end;
$$;
revoke all on function public._identity_link_holds(text, text, text, text) from public, anon, authenticated;

-- The typed name's group when it can still be claimed: a live placeholder member, unclaimed, in a group
-- that has not been deleted or retired. Null otherwise.
create or replace function public._identity_offerable_group(p_placeholder text)
returns text
language sql
stable
security definer
set search_path = public
as $$
  select u.placeholder_group_id
    from public.users u
    join public.members m on m.group_id = u.placeholder_group_id and m.user_id = u.id
    join public.groups g on g.id = u.placeholder_group_id
   where u.id = p_placeholder and u.is_placeholder
     and m.status = 'ACTIVE' and m.placeholder_claim_completed_at is null
     and g.deleted_at is null and g.merged_into_group_id is null and g.split_back_at is null
   limit 1;
$$;
revoke all on function public._identity_offerable_group(text) from public, anon, authenticated;

-- Creates an offer for every typed name in [p_owner]'s link clusters that now resolves to one real account
-- (§4.3 steps 1 and 3). A name already claimed is not offerable, which is what makes a re-link of a name the
-- account holder already confirmed resolve silently (D10). NOT_ME rows stay, so a refused name is never
-- offered again (the unique index makes the insert a no-op); a VOID one may be offered afresh.
create or replace function public._refresh_identity_offers(p_owner text)
returns void
language plpgsql
volatile
security definer
set search_path = public
as $$
declare
  v_node text;
  v_group text;
  v_target text;
  v_now bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint;
begin
  for v_node in
    select distinct n from (
      select l.user_id as n from public.person_links l
       where l.owner_user_id = p_owner and l.kind = 'SAME' and l.deleted_at is null
      union
      select l.person_id from public.person_links l
       where l.owner_user_id = p_owner and l.kind = 'SAME' and l.deleted_at is null
    ) s
  loop
    v_group := public._identity_offerable_group(v_node);
    continue when v_group is null;
    v_target := public._identity_cluster_account(p_owner, v_node);
    continue when v_target is null;
    continue when not public._identity_link_holds(p_owner, v_node, v_group, v_target);
    insert into public.identity_offers (id, group_id, placeholder_user_id, target_user_id, linker_user_id,
                                        status, created_at, updated_at)
    values (gen_random_uuid()::text, v_group, v_node, v_target, p_owner, 'PENDING', v_now, v_now)
    on conflict (placeholder_user_id, target_user_id) where deleted_at is null
    do update set status = 'PENDING', linker_user_id = excluded.linker_user_id, group_id = excluded.group_id,
                  updated_at = greatest(public.identity_offers.updated_at + 1, excluded.updated_at),
                  row_version = public.identity_offers.row_version + 1
          where public.identity_offers.status = 'VOID';
  end loop;
end;
$$;
revoke all on function public._refresh_identity_offers(text) from public, anon, authenticated;

-- On link (§4.3 step 1): any change to an owner's links may complete a cluster.
create or replace function public.identity_offers_on_link()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
  perform public._refresh_identity_offers(new.owner_user_id);
  return null;
end;
$$;
revoke all on function public.identity_offers_on_link() from public, anon, authenticated;
drop trigger if exists identity_offers_on_link on public.person_links;
create trigger identity_offers_on_link after insert or update on public.person_links
  for each row execute function public.identity_offers_on_link();

-- On claim (§4.3 step 2): a name just became an account, so every owner whose links touch it may now have
-- a cluster that resolves. Offers for the claimed name itself settle: the claimer's is ACCEPTED, anyone
-- else's VOID (first claim wins, as in claim_placeholder).
create or replace function public.identity_offers_on_claim()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  v_owner text;
  v_now bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint;
begin
  if new.placeholder_claimed_by is null or old.placeholder_claimed_by is not distinct from new.placeholder_claimed_by then
    return null;
  end if;
  update public.identity_offers
     set status = case when target_user_id = new.placeholder_claimed_by then 'ACCEPTED' else 'VOID' end,
         updated_at = greatest(updated_at + 1, v_now), row_version = row_version + 1
   where placeholder_user_id = new.user_id and status = 'PENDING' and deleted_at is null;
  for v_owner in
    select distinct l.owner_user_id from public.person_links l
     where l.kind = 'SAME' and l.deleted_at is null and (l.user_id = new.user_id or l.person_id = new.user_id)
  loop
    perform public._refresh_identity_offers(v_owner);
  end loop;
  return null;
end;
$$;
revoke all on function public.identity_offers_on_claim() from public, anon, authenticated;
drop trigger if exists identity_offers_on_claim on public.members;
create trigger identity_offers_on_claim after update of placeholder_claimed_by on public.members
  for each row execute function public.identity_offers_on_claim();

-- A linker who can still vouch for [p_offer]: the recorded linker if their link still holds, else any
-- other current member of the group whose links make the same claim (O4). Null when nobody can.
create or replace function public._identity_offer_voucher(p_offer public.identity_offers)
returns text
language plpgsql
stable
security definer
set search_path = public
as $$
declare
  v_owner text;
begin
  if public._identity_link_holds(p_offer.linker_user_id, p_offer.placeholder_user_id, p_offer.group_id, p_offer.target_user_id) then
    return p_offer.linker_user_id;
  end if;
  for v_owner in
    select distinct l.owner_user_id from public.person_links l
     where l.kind = 'SAME' and l.deleted_at is null
       and (l.user_id = p_offer.placeholder_user_id or l.person_id = p_offer.placeholder_user_id)
       and l.owner_user_id <> p_offer.linker_user_id
  loop
    if public._identity_link_holds(v_owner, p_offer.placeholder_user_id, p_offer.group_id, p_offer.target_user_id) then
      return v_owner;
    end if;
  end loop;
  return null;
end;
$$;
revoke all on function public._identity_offer_voucher(public.identity_offers) from public, anon, authenticated;

-- The "Are these you?" card's rows for the caller, computed at read time (owner call: a stored snapshot
-- goes stale as expenses land). Only the offered name's own totals, never other members' names or expense
-- titles (§5.3): the caller is not a member of the group yet.
create or replace function public.identity_offer_cards()
returns jsonb
language plpgsql
stable
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_offer public.identity_offers;
  v_voucher text;
  v_out jsonb := '[]'::jsonb;
  v_owes jsonb;
  v_owed jsonb;
  v_count int;
begin
  if v_uid is null then
    raise exception 'identity_offer_cards: not signed in';
  end if;
  for v_offer in
    select * from public.identity_offers o
     where o.target_user_id = v_uid and o.status = 'PENDING' and o.deleted_at is null
     order by o.created_at
  loop
    continue when public._identity_offerable_group(v_offer.placeholder_user_id) is distinct from v_offer.group_id;
    v_voucher := public._identity_offer_voucher(v_offer);
    continue when v_voucher is null;
    -- What the name owes: its shares on bills someone else paid. What it is owed: others' shares on bills it paid.
    select coalesce(jsonb_object_agg(cur, amt), '{}'::jsonb) into v_owes from (
      select e.currency as cur, sum(public._share_remaining(s.id)) as amt
        from public.shares s join public.expenses e on e.id = s.expense_id
       where e.group_id = v_offer.group_id and e.deleted_at is null and s.deleted_at is null
         and s.user_id = v_offer.placeholder_user_id and e.payer_user_id is distinct from v_offer.placeholder_user_id
       group by e.currency having sum(public._share_remaining(s.id)) > 0) x;
    select coalesce(jsonb_object_agg(cur, amt), '{}'::jsonb) into v_owed from (
      select e.currency as cur, sum(public._share_remaining(s.id)) as amt
        from public.shares s join public.expenses e on e.id = s.expense_id
       where e.group_id = v_offer.group_id and e.deleted_at is null and s.deleted_at is null
         and e.payer_user_id = v_offer.placeholder_user_id and s.user_id <> v_offer.placeholder_user_id
       group by e.currency having sum(public._share_remaining(s.id)) > 0) y;
    select count(distinct e.id) into v_count
      from public.expenses e
      left join public.shares s on s.expense_id = e.id and s.deleted_at is null
     where e.group_id = v_offer.group_id and e.deleted_at is null
       and (e.payer_user_id = v_offer.placeholder_user_id or s.user_id = v_offer.placeholder_user_id);
    v_out := v_out || jsonb_build_array(jsonb_build_object(
      'offer_id', v_offer.id,
      'group_id', v_offer.group_id,
      'group_name', (select g.name from public.groups g where g.id = v_offer.group_id),
      'group_emoji', (select g.emoji from public.groups g where g.id = v_offer.group_id),
      'one_time', (select g.kind = 'quick' from public.groups g where g.id = v_offer.group_id),
      'typed_name', (select u.display_name from public.users u where u.id = v_offer.placeholder_user_id),
      'placeholder_user_id', v_offer.placeholder_user_id,
      'linker_name', (select u.display_name from public.users u where u.id = v_voucher),
      'already_member', exists (select 1 from public.members m where m.group_id = v_offer.group_id
                                  and m.user_id = v_uid and m.status = 'ACTIVE'),
      'expense_count', v_count,
      'owes', v_owes,
      'owed', v_owed));
  end loop;
  return v_out;
end;
$$;
revoke all on function public.identity_offer_cards() from public, anon;
grant execute on function public.identity_offer_cards() to authenticated;

-- "Yes" (D9): joins the caller to the group if needed and claims the name for them with the same
-- first-claim-wins stamp as claim_placeholder. Money moves client-side afterwards (pull, merge, push), in
-- the same order as the join-with-claim path. Returns status won / lost / void.
create or replace function public.accept_identity_offer(p_offer_id text, p_now bigint)
returns jsonb
language plpgsql
volatile
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_offer public.identity_offers;
  v_voucher text;
  v_now bigint := least(p_now, (extract(epoch from clock_timestamp()) * 1000)::bigint + 60000);
  v_updated int;
  v_winner text;
begin
  select * into v_offer from public.identity_offers where id = p_offer_id and deleted_at is null for update;
  if not found or v_uid is null or v_offer.target_user_id <> v_uid then
    raise exception 'accept_identity_offer: not your offer';
  end if;
  if v_offer.status = 'ACCEPTED' then
    return jsonb_build_object('status', 'won', 'group_id', v_offer.group_id, 'placeholder_user_id', v_offer.placeholder_user_id);
  end if;
  if v_offer.status <> 'PENDING' then
    return jsonb_build_object('status', 'void', 'group_id', v_offer.group_id);
  end if;
  -- Someone else claimed the name first.
  select m.placeholder_claimed_by into v_winner from public.members m
   where m.group_id = v_offer.group_id and m.user_id = v_offer.placeholder_user_id;
  if v_winner is not null and v_winner <> v_uid then
    update public.identity_offers set status = 'VOID', updated_at = greatest(updated_at + 1, v_now), row_version = row_version + 1
     where id = v_offer.id;
    return jsonb_build_object('status', 'lost', 'group_id', v_offer.group_id, 'winner_user_id', v_winner,
                              'winner_name', (select u.display_name from public.users u where u.id = v_winner));
  end if;
  v_voucher := public._identity_offer_voucher(v_offer);
  if v_voucher is null or public._identity_offerable_group(v_offer.placeholder_user_id) is distinct from v_offer.group_id then
    update public.identity_offers set status = 'VOID', updated_at = greatest(updated_at + 1, v_now), row_version = row_version + 1
     where id = v_offer.id;
    return jsonb_build_object('status', 'void', 'group_id', v_offer.group_id);
  end if;

  insert into public.members (id, group_id, user_id, status, is_admin, joined_at, created_at, updated_at)
  values (gen_random_uuid()::text, v_offer.group_id, v_uid, 'ACTIVE', false, v_now, v_now, v_now)
  on conflict (group_id, user_id) do update
    set status = 'ACTIVE', left_at = null, updated_at = greatest(public.members.updated_at + 1, v_now),
        row_version = public.members.row_version + 1
    where public.members.status <> 'ACTIVE';

  -- The same stamp claim_placeholder writes; its trigger settles this and every other offer for the name.
  update public.members set
      placeholder_claim_completed_at = v_now,
      placeholder_claimed_by = v_uid,
      status = 'LEFT',
      left_at = v_now,
      is_admin = false,
      updated_at = greatest(updated_at, v_now),
      row_version = row_version + 1
    where group_id = v_offer.group_id
      and user_id = v_offer.placeholder_user_id
      and placeholder_claim_completed_at is null;
  get diagnostics v_updated = row_count;
  if v_updated = 0 then
    select m.placeholder_claimed_by into v_winner from public.members m
     where m.group_id = v_offer.group_id and m.user_id = v_offer.placeholder_user_id;
    return jsonb_build_object('status', case when v_winner = v_uid then 'won' else 'lost' end,
                              'group_id', v_offer.group_id, 'winner_user_id', v_winner,
                              'winner_name', (select u.display_name from public.users u where u.id = v_winner));
  end if;
  update public.identity_offers set linker_user_id = v_voucher, updated_at = greatest(updated_at + 1, v_now),
         row_version = row_version + 1
   where id = v_offer.id and linker_user_id <> v_voucher;
  return jsonb_build_object('status', 'won', 'group_id', v_offer.group_id, 'placeholder_user_id', v_offer.placeholder_user_id);
end;
$$;
revoke all on function public.accept_identity_offer(text, bigint) from public, anon;
grant execute on function public.accept_identity_offer(text, bigint) to authenticated;

-- "Not me" (D9): permanent. The linker's device sees NOT_ME on its next pull and records a NOT_SAME link.
create or replace function public.decline_identity_offer(p_offer_id text, p_now bigint)
returns void
language plpgsql
volatile
security definer
set search_path = public
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_now bigint := least(p_now, (extract(epoch from clock_timestamp()) * 1000)::bigint + 60000);
begin
  update public.identity_offers
     set status = 'NOT_ME', updated_at = greatest(updated_at + 1, v_now), row_version = row_version + 1
   where id = p_offer_id and target_user_id = v_uid and status = 'PENDING' and deleted_at is null;
end;
$$;
revoke all on function public.decline_identity_offer(text, bigint) from public, anon;
grant execute on function public.decline_identity_offer(text, bigint) to authenticated;
