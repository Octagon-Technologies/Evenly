-- Make a group from one-time bills, and Back to one-time bills (docs/features/make-group-from-bills.md):
-- who may run it, what moves, that money is unchanged, that a stale device cannot undo the move, that
-- old links still resolve, and that the undo puts every row and name back.
--
-- Run it against a project that already has the schema (SQL editor or the Supabase MCP execute_sql).
-- It writes fixtures, asserts, and then ALWAYS raises: the final exception is the report and rolls
-- every write back, so it is safe to run on the live project. "MAKE GROUP: ALL PASSED" is green;
-- any other message names the first check that failed.
do $$
declare
  andrew text := gen_random_uuid()::text;   -- the caller, an account on both bills
  tom text := gen_random_uuid()::text;      -- an account on the dinner only
  bob1 text := gen_random_uuid()::text;     -- "Bob" typed on the dinner
  bob2 text := gen_random_uuid()::text;     -- "Bob" typed on the Uber, picked as the same Bob
  sam text := gen_random_uuid()::text;      -- "Sam" typed on the Uber
  q1 text := 'test-mg-q1-' || gen_random_uuid()::text;
  q2 text := 'test-mg-q2-' || gen_random_uuid()::text;
  g text := 'test-mg-g-' || gen_random_uuid()::text;
  e1 text := gen_random_uuid()::text;
  e2 text := gen_random_uuid()::text;
  sh_tom text := gen_random_uuid()::text;
  sh_bob1 text := gen_random_uuid()::text;
  sh_bob2 text := gen_random_uuid()::text;
  sh_sam text := gen_random_uuid()::text;
  s1 text := gen_random_uuid()::text;
  sess text := gen_random_uuid()::text;
  tok text := 'tok-' || gen_random_uuid()::text;
  plan jsonb;
  r jsonb;
  v_count int;
  v_text text;
  v_sum bigint;
begin
  -- Fixtures, as the table owner. Dinner (q1): Andrew paid $90 for Andrew, Tom, Bob; Bob paid $30 back.
  -- Uber (q2): Andrew paid $40 for Andrew, Bob, Sam.
  insert into public.users (id, display_name, created_at, updated_at) values
    (andrew, 'Andrew', 1, 1), (tom, 'Tom', 1, 1);
  insert into public.users (id, display_name, is_placeholder, placeholder_group_id, created_at, updated_at) values
    (bob1, 'Bob', true, q1, 1, 1), (bob2, 'Bob', true, q2, 2, 2), (sam, 'Sam', true, q2, 2, 2);
  insert into public.groups (id, name, invite_token, created_at, created_by, updated_at, kind) values
    (q1, 'Quick split', q1, 1, andrew, 1, 'quick'), (q2, 'Quick split', q2, 2, andrew, 2, 'quick');
  insert into public.members (id, group_id, user_id, joined_at, created_at, updated_at, is_admin) values
    (gen_random_uuid()::text, q1, andrew, 1, 1, 1, true), (gen_random_uuid()::text, q1, tom, 1, 1, 1, false),
    (gen_random_uuid()::text, q1, bob1, 1, 1, 1, false),
    (gen_random_uuid()::text, q2, andrew, 2, 2, 2, true), (gen_random_uuid()::text, q2, bob2, 2, 2, 2, false),
    (gen_random_uuid()::text, q2, sam, 2, 2, 2, false);
  insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode,
      payer_user_id, created_by, created_at, updated_at) values
    (e1, q1, 'Dinner at Nopa', 9000, 'USD', '2026-11-12', 'EXACT', andrew, andrew, 1, 1),
    (e2, q2, 'Uber to the airport', 4000, 'USD', '2026-11-19', 'EXACT', andrew, andrew, 2, 2);
  insert into public.shares (id, expense_id, user_id, share_owed_subunits, created_at, updated_at) values
    (gen_random_uuid()::text, e1, andrew, 3000, 1, 1), (sh_tom, e1, tom, 3000, 1, 1), (sh_bob1, e1, bob1, 3000, 1, 1),
    (gen_random_uuid()::text, e2, andrew, 1334, 2, 2), (sh_bob2, e2, bob2, 1333, 2, 2), (sh_sam, e2, sam, 1333, 2, 2);
  insert into public.settlements (id, group_id, from_user_id, to_user_id, payment_currency,
      payment_amount_subunits, settled_at, created_by, created_at, updated_at)
    values (s1, q1, bob1, andrew, 'USD', 3000, 3, andrew, 3, 3);
  insert into public.settlement_allocations (id, settlement_id, group_id, share_id, applied_amount_subunits,
      applied_currency, created_at) values (gen_random_uuid()::text, s1, q1, sh_bob1, 3000, 'USD', 3);
  insert into public.web_bill_links (id, expense_id, group_id, token_hash, token, created_by, created_at, updated_at)
    values (gen_random_uuid()::text, e1, q1, encode(sha256(convert_to(tok, 'UTF8')), 'hex'), tok, andrew, 1, 1);
  insert into public.web_sessions (id, group_id, user_id, token_hash, created_at, last_seen_at)
    values (sess, q1, bob1, 'h-' || sess, 1, 1);
  insert into public.person_links (id, owner_user_id, user_id, person_id, kind, created_at, updated_at)
    values (gen_random_uuid()::text, andrew, bob2, bob1, 'SAME', 2, 2);
  plan := jsonb_build_array(jsonb_build_object('from_user_id', bob2, 'to_user_id', bob1));

  -- 1 · Only someone on every bill can move them. Tom is not on the Uber.
  perform set_config('request.jwt.claims', json_build_object('sub', tom, 'role', 'authenticated')::text, true);
  r := public.make_group_from_quick_splits(g, 'Bob & Tom', '🏔️', 'USD', array[q1, q2], plan, 10);
  if r->>'code' is distinct from 'NOT_MEMBER' then raise exception 'FAIL 1: a non-member moved a bill: %', r; end if;

  -- 2 · A fold the caller never linked is refused, even with equal names.
  perform set_config('request.jwt.claims', json_build_object('sub', andrew, 'role', 'authenticated')::text, true);
  r := public.make_group_from_quick_splits(g, 'Bob & Tom', '🏔️', 'USD', array[q1, q2],
         jsonb_build_array(jsonb_build_object('from_user_id', sam, 'to_user_id', bob1)), 10);
  if r->>'code' is distinct from 'BAD_PLAN' then raise exception 'FAIL 2: an unlinked fold was accepted: %', r; end if;

  -- A paid itemized bill must remain in its original ledger.
  begin
    update public.expenses set split_mode = 'ITEMIZED' where id = e1;
    r := public.make_group_from_quick_splits(g, 'Bob & Tom', '🏔️', 'USD', array[q1, q2], plan, 10);
    if r->>'code' is distinct from 'PAID_ITEMIZED' then raise exception 'paid itemized bill moved: %', r; end if;
    raise exception using errcode = 'P0101';
  exception when sqlstate 'P0101' then null;
  end;

  -- 3 · The move.
  r := public.make_group_from_quick_splits(g, 'Bob & Tom', '🏔️', 'USD', array[q1, q2], plan, 10);
  if (r->>'ok')::boolean is not true then raise exception 'FAIL 3: move refused: %', r; end if;
  select count(*) into v_count from public.expenses where id in (e1, e2) and group_id = g;
  if v_count <> 2 then raise exception 'FAIL 3a: bills did not move'; end if;
  select user_id into v_text from public.shares where id = sh_bob2;
  if v_text <> bob1 then raise exception 'FAIL 3b: the Uber Bob was not folded into the dinner Bob'; end if;
  select coalesce(sum(share_owed_subunits), 0) into v_sum from public.shares s join public.expenses e on e.id = s.expense_id
   where e.group_id = g and s.user_id = bob1;
  if v_sum <> 4333 then raise exception 'FAIL 3c: Bob now owes % in total, expected 4333', v_sum; end if;
  if (select group_id from public.settlements where id = s1) <> g
     or (select group_id from public.settlement_allocations where settlement_id = s1) <> g then
    raise exception 'FAIL 3d: the payment did not move with its bill';
  end if;
  if (select group_id from public.web_bill_links where expense_id = e1) <> g then
    raise exception 'FAIL 3e: the bill link did not move';
  end if;
  if (select group_id || user_id from public.web_sessions where id = sess) <> g || bob1 then
    raise exception 'FAIL 3f: the guest session did not move';
  end if;
  if (select count(*) from public.users where id in (bob1, bob2, sam) and placeholder_group_id = g) <> 3 then
    raise exception 'FAIL 3g: typed names still belong to the old one-time bills (the purge would delete them)';
  end if;
  if (select count(*) from public.members where group_id = g and status = 'ACTIVE') <> 4
     or (select status || placeholder_claimed_by from public.members where group_id = g and user_id = bob2) <> 'LEFT' || bob1
     or (select is_admin from public.members where group_id = g and user_id = andrew) is not true then
    raise exception 'FAIL 3h: members of the new group are wrong';
  end if;
  if (select count(*) from public.groups where id in (q1, q2) and merged_into_group_id = g and deleted_at is null) <> 2 then
    raise exception 'FAIL 3i: the one-time bills were not retired (or were deleted)';
  end if;
  if (select count(*) from public.expense_history where group_id = g and type = 'MOVED_TO_GROUP') <> 2 then
    raise exception 'FAIL 3j: no history row per moved bill';
  end if;
  if not exists (select 1 from public.group_activity where group_id = g)
     or not exists (select 1 from public.group_activity where group_id = q1) then
    raise exception 'FAIL 3k: the doorbell did not ring for the new and the old group';
  end if;

  -- An earlier offline delete still applies after a structural move.
  begin
    r := public.merge_expense(jsonb_build_object('id', e1, 'group_id', q1, 'deleted_at', 9, 'updated_at', 9),
      '[]', 1, andrew);
    if r->>'status' is distinct from 'deleted' or r->'expense'->>'deleted_at' is null then
      raise exception 'move consumed an offline delete: %', r;
    end if;
    raise exception using errcode = 'P0101';
  exception when sqlstate 'P0101' then null;
  end;

  set local role authenticated;
  perform public.save_group_suggestion_dismissal(jsonb_build_object('id', 'dismiss-' || g,
    'owner_user_id', andrew, 'people_key', 'n:sam', 'kind', 'NEVER',
    'seen_expense_ids', e1, 'created_at', 11, 'updated_at', 11, 'row_version', 1));
  perform public.save_group_suggestion_dismissal(jsonb_build_object('id', 'other-' || g,
    'owner_user_id', andrew, 'people_key', 'n:sam', 'kind', 'NOT_NOW',
    'seen_expense_ids', e2, 'created_at', 12, 'updated_at', 12, 'row_version', 1));
  reset role;
  if not exists (select 1 from public.group_suggestion_dismissals
    where id = 'dismiss-' || g and owner_user_id = andrew and kind = 'NEVER'
      and e1 = any(string_to_array(seen_expense_ids, ',')) and e2 = any(string_to_array(seen_expense_ids, ','))) then
    raise exception 'offline dismissals did not converge';
  end if;

  set local role authenticated;
  update public.groups set deleted_at = 14, updated_at = 14 where id = q1;
  reset role;
  if (select deleted_at from public.groups where id = q1) is not null then
    raise exception 'an offline group delete tombstoned a retired source';
  end if;

  -- 4 · A retry of the same move is a no-op that answers ok; the same bills cannot move twice.
  r := public.make_group_from_quick_splits(g, 'Bob & Tom', '🏔️', 'USD', array[q1, q2], plan, 11);
  if (r->>'ok')::boolean is not true then raise exception 'FAIL 4a: a retry was refused: %', r; end if;
  if (select count(*) from public.groups where id = g) <> 1 then raise exception 'FAIL 4b: a retry made a second group'; end if;
  r := public.make_group_from_quick_splits(gen_random_uuid()::text, 'Again', '🏔️', 'USD', array[q1], '[]', 11);
  if r->>'code' is distinct from 'ALREADY_MOVED' or r->>'group_id' <> g then
    raise exception 'FAIL 4c: a moved bill moved again: %', r;
  end if;

  -- 5 · A stale device cannot pull a row back: full-row upserts with the old group or the old name.
  set local role authenticated;
  update public.expenses set group_id = q1, updated_at = 12 where id = e1;
  update public.shares set user_id = bob2, updated_at = 12 where id = sh_bob2;
  update public.settlements set group_id = q1, from_user_id = bob1, updated_at = 12 where id = s1;
  -- ...and a comment written offline on the old one-time bill lands in the group.
  insert into public.comments (id, expense_id, group_id, user_id, body, created_at, updated_at)
    values ('c-' || e1, e1, q1, andrew, 'Tip included', 12, 12);
  update public.groups set merged_into_group_id = null, updated_at = 12 where id = q1;
  reset role;
  if (select merged_into_group_id from public.groups where id = q1) is distinct from g then
    raise exception 'FAIL 5e: a stale push un-retired a one-time bill';
  end if;
  if (select group_id from public.expenses where id = e1) <> g then raise exception 'FAIL 5a: a stale push moved a bill back'; end if;
  if (select user_id from public.shares where id = sh_bob2) <> bob1 then raise exception 'FAIL 5b: a stale push unfolded a name'; end if;
  if (select group_id from public.settlements where id = s1) <> g then raise exception 'FAIL 5c: a stale push moved a payment back'; end if;
  if (select group_id from public.comments where id = 'c-' || e1) <> g then raise exception 'FAIL 5d: an offline comment landed in the retired bill'; end if;

  -- 6 · The old link still opens, and now joins the group.
  select id into v_text from public.resolve_quick_split_by_bill_token(tok);
  if v_text is distinct from g then raise exception 'FAIL 6: the old link resolves to %', v_text; end if;

  -- 7 · Back to one-time bills is refused once the group is used as a group.
  begin
    insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode,
        payer_user_id, created_by, created_at, updated_at)
      values ('x-' || g, g, 'Lift pass', 100, 'USD', '2026-11-20', 'EXACT', andrew, andrew, 13, 13);
    r := public.split_group_back(g, 13);
    if r->>'code' is distinct from 'IN_USE' then raise exception 'FAIL 7a: split back after a new expense: %', r; end if;
    raise exception 'rollback-7a';
  exception when raise_exception then
    if sqlerrm <> 'rollback-7a' then raise; end if;
  end;
  begin
    insert into public.settlements (id, group_id, from_user_id, to_user_id, payment_currency,
        payment_amount_subunits, settled_at, created_by, created_at, updated_at)
      values ('p-' || g, g, tom, andrew, 'USD', 200, 13, andrew, 13, 13);
    insert into public.settlement_allocations (id, settlement_id, group_id, share_id, applied_amount_subunits,
        applied_currency, created_at) values
      (gen_random_uuid()::text, 'p-' || g, g, sh_tom, 100, 'USD', 13),
      (gen_random_uuid()::text, 'p-' || g, g, sh_sam, 100, 'USD', 13);
    r := public.split_group_back(g, 13);
    if r->>'code' is distinct from 'IN_USE' then raise exception 'FAIL 7b: split back after a two-bill payment: %', r; end if;
    raise exception 'rollback-7b';
  exception when raise_exception then
    if sqlerrm <> 'rollback-7b' then raise; end if;
  end;

  -- A real-account claim in the combined group cannot be undone into an inaccessible source bill.
  begin
    perform set_config('request.jwt.claims', json_build_object('sub', tom, 'role', 'authenticated')::text, true);
    r := public.claim_placeholder(g, sam, tom, 13);
    if (r->>'won')::boolean is not true then raise exception 'fixture could not claim a name: %', r; end if;
    perform set_config('request.jwt.claims', json_build_object('sub', andrew, 'role', 'authenticated')::text, true);
    r := public.split_group_back(g, 14);
    if r->>'code' is distinct from 'IN_USE' then raise exception 'undo detached a claimed member: %', r; end if;
    raise exception using errcode = 'P0101';
  exception when sqlstate 'P0101' then null;
  end;

  -- 8 · Back to one-time bills puts every row and name back.
  r := public.split_group_back(g, 14);
  if (r->>'ok')::boolean is not true then raise exception 'FAIL 8: split back refused: %', r; end if;
  if (select group_id from public.expenses where id = e1) <> q1 or (select group_id from public.expenses where id = e2) <> q2 then
    raise exception 'FAIL 8a: bills did not go back';
  end if;
  if (select user_id from public.shares where id = sh_bob2) <> bob2 then raise exception 'FAIL 8b: the Uber Bob was not unfolded'; end if;
  if (select group_id from public.settlements where id = s1) <> q1 then raise exception 'FAIL 8c: the payment did not go back'; end if;
  if (select group_id from public.web_bill_links where expense_id = e1) <> q1
     or (select group_id from public.web_sessions where id = sess) <> q1 then
    raise exception 'FAIL 8d: the link or the guest session did not go back';
  end if;
  if (select placeholder_group_id from public.users where id = bob2) <> q2
     or (select placeholder_group_id from public.users where id = bob1) <> q1 then
    raise exception 'FAIL 8e: typed names did not go back to their bills';
  end if;
  if (select group_id from public.comments where id = 'c-' || e1) <> q1 then raise exception 'FAIL 8f: a comment stayed behind'; end if;
  if (select count(*) from public.groups where id in (q1, q2) and merged_into_group_id is null) <> 2
     or (select split_back_at from public.groups where id = g) is null then
    raise exception 'FAIL 8g: group markers not restored';
  end if;
  select id into v_text from public.resolve_quick_split_by_bill_token(tok);
  if v_text is distinct from q1 then raise exception 'FAIL 8h: after the undo the link resolves to %', v_text; end if;
  set local role authenticated;
  update public.shares set user_id = bob1, updated_at = 15 where id = sh_bob2;
  reset role;
  if (select user_id from public.shares where id = sh_bob2) <> bob2 then raise exception 'FAIL 8i: a stale push re-folded a name after the undo'; end if;

  -- A stale device cannot create a new bill in the hidden group after undo.
  begin
    perform public.merge_expense(jsonb_build_object('id', 'stale-' || g, 'group_id', g,
      'title', 'Train', 'amount_subunits', 2500, 'currency', 'USD', 'expense_date', '2026-11-25',
      'split_mode', 'EXACT', 'payer_user_id', andrew, 'created_by', andrew, 'created_at', 16, 'updated_at', 16),
      '[]', 0, andrew);
    raise exception 'a new expense landed in a split-back group';
  exception when check_violation then
    if sqlerrm not like 'This group was split back.%' then raise; end if;
  end;

  -- 9 · Nobody signed out can run either, and anon has no EXECUTE at all.
  if has_function_privilege('anon', 'public.make_group_from_quick_splits(text, text, text, text, text[], jsonb, bigint)', 'execute')
     or has_function_privilege('anon', 'public.split_group_back(text, bigint)', 'execute') then
    raise exception 'FAIL 9: anon can execute a regroup RPC';
  end if;

  raise exception 'MAKE GROUP: ALL PASSED';
end $$;
