-- Combining two people in one group (docs/features/combine-people.md): bills they are both on are split
-- again, payments follow, nothing is half done, and a device that has not pulled cannot undo it.
--
-- Same contract as extra_money.sql: it writes fixtures, asserts, and then ALWAYS raises, so every write
-- rolls back. "COMBINE MEMBERS: ALL PASSED" is green; any other message names the first failed check.
do $$
declare
  g text := 'test-cm-' || gen_random_uuid()::text;
  g2 text := 'test-cm2-' || gen_random_uuid()::text;
  ann text := gen_random_uuid()::text;   -- account, the one who taps Combine
  joe text := gen_random_uuid()::text;   -- account
  out text := gen_random_uuid()::text;   -- account, not in the group
  maya text := gen_random_uuid()::text;  -- typed in, kept
  dup text := gen_random_uuid()::text;   -- typed in, the duplicate
  bob text := gen_random_uuid()::text;   -- typed in
  eve text := 'e-even-' || g; ex text := 'e-exact-' || g; solo text := 'e-solo-' || g; it text := 'e-item-' || g; paid text := 'e-paid-' || g;
  r jsonb; n bigint; m bigint; v text; v_refused boolean; pairs jsonb;
  pj text := gen_random_uuid()::text; pb text := gen_random_uuid()::text;
begin
  insert into public.users (id, display_name, is_placeholder, placeholder_group_id, created_at, updated_at) values
    (ann, 'Ann', false, null, 1, 1), (joe, 'Joe', false, null, 1, 1), (out, 'Out', false, null, 1, 1),
    (maya, 'Maya', true, g, 1, 1), (dup, 'Maya R.', true, g, 1, 1), (bob, 'Bob', true, g, 1, 1);
  insert into public.groups (id, name, invite_token, created_at, created_by, updated_at) values (g, 'Flat', g, 1, joe, 1), (g2, 'Trip', g2, 1, joe, 1);
  insert into public.members (id, group_id, user_id, joined_at, created_at, updated_at)
    select gen_random_uuid()::text, g, x, 1, 1, 1 from unnest(array[ann, joe, maya, dup, bob]) x;
  insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode, payer_user_id, created_by, created_at, updated_at) values
    (eve, g, 'Dinner', 12000, 'USD', '2026-12-01', 'EVEN', joe, joe, 1, 1),
    (ex, g, 'Tickets', 10000, 'USD', '2026-12-02', 'EXACT', joe, joe, 1, 1),
    (solo, g, 'Taxi', 3000, 'USD', '2026-12-03', 'EVEN', joe, joe, 1, 1),
    (paid, g, 'Snacks', 2000, 'USD', '2026-12-05', 'EVEN', dup, joe, 1, 1);
  insert into public.shares (id, expense_id, user_id, share_owed_subunits, share_exact_subunits, created_at, updated_at)
    select eve || x, eve, x, 3000, null, 1, 1 from unnest(array[joe, maya, dup, bob]) x
    union all select ex || joe, ex, joe, 5000, 5000, 1, 1 union all select ex || maya, ex, maya, 2000, 2000, 1, 1 union all select ex || dup, ex, dup, 3000, 3000, 1, 1
    union all select solo || x, solo, x, 1500, null, 1, 1 from unnest(array[joe, dup]) x
    union all select paid || x, paid, x, 1000, null, 1, 1 from unnest(array[dup, ann]) x;
  -- An itemized bill: a $20 dish for each Maya, a $30 one shared by both and Joe, an even tip of $9.
  insert into public.expenses (id, group_id, title, amount_subunits, tip_subunits, tip_split_mode, currency, expense_date, split_mode, payer_user_id, created_by, created_at, updated_at)
    values (it, g, 'Lunch', 7900, 900, 'EVEN', 'USD', '2026-12-04', 'ITEMIZED', joe, joe, 1, 1);
  insert into public.expense_items (id, expense_id, group_id, label, quantity, unit_price_subunits, line_total_subunits, sort_order, created_at, updated_at) values
    (it || 'a', it, g, 'Ramen', 2, 2000, 4000, 0, 1, 1), (it || 'b', it, g, 'Wings', 1, 3000, 3000, 1, 1, 1);
  insert into public.bill_participants (id, expense_id, group_id, user_id, created_at, updated_at) select it || x, it, g, x, 1, 1 from unnest(array[joe, maya, dup]) x;
  insert into public.item_claims (id, item_id, expense_id, group_id, user_id, quantity, created_at, updated_at) select it || 'a' || x, it || 'a', it, g, x, 1, 1, 1 from unnest(array[maya, dup]) x;
  insert into public.item_shares (id, item_id, expense_id, group_id, user_id, portion_id, quantity, added_by, created_at, updated_at)
    select it || 'b' || x, it || 'b', it, g, x, 'p1', 1, joe, 1, 1 from unnest(array[joe, maya, dup]) x;
  select sum(share_owed_subunits), count(*) into n, m from public.shares where expense_id = it and deleted_at is null;
  if (n, m) is distinct from (7900::bigint, 3::bigint) then raise exception 'FAIL 0: fixture, lunch % over % people', n, m; end if;

  -- Each Maya paid Joe her $30 dinner share, and one paid the other $5.
  insert into public.settlements (id, group_id, from_user_id, to_user_id, payment_currency, payment_amount_subunits, settled_at, created_by, created_at, updated_at) values
    (pj, g, maya, joe, 'USD', 3000, 5, joe, 5, 5), (pb, g, dup, joe, 'USD', 3000, 6, joe, 6, 6), ('self-' || g, g, dup, maya, 'USD', 500, 7, joe, 7, 7);
  insert into public.settlement_allocations (id, settlement_id, group_id, share_id, applied_amount_subunits, applied_currency, created_at) values
    (gen_random_uuid()::text, pj, g, eve || maya, 3000, 'USD', 5), (gen_random_uuid()::text, pb, g, eve || dup, 3000, 'USD', 6);
  pairs := jsonb_build_array(jsonb_build_object('group_id', g, 'from_user_id', dup, 'to_user_id', maya));

  -- 1 · Only a member, never an account retired into someone, and a bad pair leaves the good one undone.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', out, 'role', 'authenticated')::text, true);
  set local role authenticated;
  v_refused := false;
  begin perform public.combine_members(pairs, 10); exception when insufficient_privilege then v_refused := true; end;
  if not v_refused then raise exception 'FAIL 1a: an outsider combined two people'; end if;
  perform set_config('request.jwt.claims', jsonb_build_object('sub', ann, 'role', 'authenticated')::text, true);
  r := public.combine_members(pairs || jsonb_build_array(jsonb_build_object('group_id', g, 'from_user_id', joe, 'to_user_id', maya)), 10);
  if r->>'code' is distinct from 'CHANGED' then raise exception 'FAIL 1b: combined an account away: %', r; end if;
  r := public.combine_members(jsonb_build_array(jsonb_build_object('group_id', g, 'from_user_id', dup, 'to_user_id', out)), 10);
  if r->>'code' is distinct from 'CHANGED' then raise exception 'FAIL 1c: combined into someone outside the group: %', r; end if;
  reset role;
  if exists (select 1 from public.members where user_id = dup and status <> 'ACTIVE') or current_setting('evenly.regroup', true) = '1' then
    raise exception 'FAIL 1d: a refused combine left something behind'; end if;

  -- 2 · Ann, on neither side of any of those payments, combines them. Twice, as after a lost answer.
  set local role authenticated;
  r := public.combine_members(pairs, 10);
  if not (r->>'ok')::boolean then raise exception 'FAIL 2a: %', r; end if;
  r := public.combine_members(pairs, 11);
  if not (r->>'ok')::boolean or (r->>'combined')::int <> 0 then raise exception 'FAIL 2b: retry did it again: %', r; end if;
  reset role;

  -- 3 · The even bill is split three ways, not four. Typed amounts add up.
  if exists (select 1 from public.shares where expense_id = eve and deleted_at is null and share_owed_subunits <> 4000)
     or (select count(*) from public.shares where expense_id = eve and deleted_at is null) <> 3 then raise exception 'FAIL 3a: dinner was not split again'; end if;
  if (select (share_owed_subunits, share_exact_subunits) from public.shares where expense_id = ex and user_id = maya and deleted_at is null) is distinct from (5000::bigint, 5000::bigint) then
    raise exception 'FAIL 3b: typed amounts did not add up'; end if;
  if (select share_owed_subunits from public.shares where id = solo || dup and user_id = maya) is distinct from 1500::bigint then raise exception 'FAIL 3c: a bill with one of them changed'; end if;

  -- 4 · The itemized bill: both ramens and half the wings, and the tip between two people.
  if (select jsonb_object_agg(user_id, share_owed_subunits) from public.shares where expense_id = it and deleted_at is null)
     is distinct from jsonb_build_object(joe, 1950, maya, 5950) then
    raise exception 'FAIL 4: lunch is %', (select jsonb_object_agg(user_id, share_owed_subunits) from public.shares where expense_id = it and deleted_at is null); end if;

  -- 5 · $60 paid against a $40 dinner: the other $20 pays the next bill. The $5 to herself is void.
  if (select covered from public._group_ledger(g) where share_id = ex || maya) is distinct from 2000::bigint then
    raise exception 'FAIL 5a: the money paid for the old split went missing: %', (select jsonb_agg(l) from public._group_ledger(g) l); end if;
  if (select deleted_at from public.settlements where id = 'self-' || g) is null then raise exception 'FAIL 5b: a payment to herself is still live'; end if;
  if exists (select 1 from public.settlements where group_id = g and deleted_at is null and dup in (from_user_id, to_user_id)) then raise exception 'FAIL 5c: a payment kept the old name'; end if;
  if (select payer_user_id from public.expenses where id = paid) is distinct from maya then raise exception 'FAIL 5d: the payer kept the old name'; end if;

  -- 6 · Every live row moved, the split versions moved with them, and it is on record.
  if exists (select 1 from public.shares s join public.expenses e on e.id = s.expense_id where e.group_id = g and s.deleted_at is null and s.user_id = dup)
     or exists (select 1 from public.item_claims where group_id = g and user_id = dup and deleted_at is null)
     or exists (select 1 from public.item_shares where group_id = g and user_id = dup and deleted_at is null)
     or exists (select 1 from public.bill_participants where group_id = g and user_id = dup and deleted_at is null) then raise exception 'FAIL 6a: a row kept the old name'; end if;
  if exists (select 1 from public.expenses where group_id = g and (split_version <> 2 or split_updated_by is distinct from ann)) then raise exception 'FAIL 6b: a split moved without its version'; end if;
  select count(*), min(detail) into n, v from public.expense_history where group_id = g and type = 'PEOPLE_COMBINED' and actor_user_id = ann;
  if n <> 3 or v is distinct from E'Maya R.\nMaya' then raise exception 'FAIL 6c: % history rows, %', n, v; end if;
  if (select (status, placeholder_claimed_by) from public.members where group_id = g and user_id = dup) is distinct from ('LEFT'::text, maya) then raise exception 'FAIL 6d: the old name is still a member'; end if;

  -- 7 · A phone that has not pulled re-sends its old rows. The old name does not come back.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', joe, 'role', 'authenticated')::text, true);
  set local role authenticated;
  update public.settlements set from_user_id = dup, updated_at = 99 where id = pb;
  update public.shares set user_id = dup, updated_at = 99 where id = solo || dup;
  reset role;
  if (select from_user_id from public.settlements where id = pb) <> maya or (select user_id from public.shares where id = solo || dup) <> maya then raise exception 'FAIL 7: a stale push brought the old name back'; end if;

  -- 8 · Then Maya turns out to be Ann: an account can be the one kept, on a bill they are both on.
  perform set_config('request.jwt.claims', jsonb_build_object('sub', ann, 'role', 'authenticated')::text, true);
  insert into public.web_sessions (id, group_id, user_id, token_hash, created_at, last_seen_at) values ('ws-' || g, g, maya, 'h-' || g, 1, 1);
  set local role authenticated;
  r := public.combine_members(jsonb_build_array(jsonb_build_object('group_id', g, 'from_user_id', maya, 'to_user_id', ann)), 20);
  reset role;
  if not (r->>'ok')::boolean then raise exception 'FAIL 8a: %', r; end if;
  if (select jsonb_object_agg(user_id, share_owed_subunits) from public.shares where expense_id = paid and deleted_at is null) is distinct from jsonb_build_object(ann, 2000) then raise exception 'FAIL 8b: snacks is not all Ann''s'; end if;
  if (select user_id from public.web_sessions where id = 'ws-' || g) <> maya then raise exception 'FAIL 8c: a guest''s browser became an account'; end if;

  -- 9 · The linker's private links follow a name through both steps to the account.
  insert into public.person_links (id, owner_user_id, user_id, person_id, kind, created_at, updated_at) values ('pl-' || g, joe, bob, dup, 'SAME', 1, 1);
  if public._identity_cluster_account(joe, bob) is distinct from ann then raise exception 'FAIL 9: the link lost its account'; end if;

  -- 10 · A name removed from the group earlier can still be combined with its replacement, never the reverse.
  update public.members set status = 'LEFT', left_at = 30 where group_id = g and user_id = bob;
  set local role authenticated;
  r := public.combine_members(jsonb_build_array(jsonb_build_object('group_id', g, 'from_user_id', bob, 'to_user_id', ann)), 40);
  reset role;
  if not (r->>'ok')::boolean or exists (select 1 from public.shares s join public.expenses e on e.id = s.expense_id
       where e.group_id = g and s.deleted_at is null and s.user_id = bob) then raise exception 'FAIL 10: %', r; end if;
  -- One person left on the dinner besides Joe, so it is in two.
  if (select jsonb_object_agg(user_id, share_owed_subunits) from public.shares where expense_id = eve and deleted_at is null) is distinct from jsonb_build_object(joe, 6000, ann, 6000) then
    raise exception 'FAIL 10b: dinner was not split again'; end if;

  raise exception 'COMBINE MEMBERS: ALL PASSED';
end $$;
