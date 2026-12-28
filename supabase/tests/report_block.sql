-- Report and block (docs/features/report-and-block.md): blocks are private to their owner, cannot be hard
-- deleted or aimed at yourself, and a report's author and content come from the ledger, only for a member.
--
-- Same contract as payment_proofs.sql: it always raises, so every write rolls back.
-- "REPORT BLOCK: ALL PASSED" is green; any other message names the first failed check.
do $$
declare
  g text := 'test-rb-' || gen_random_uuid()::text;
  andrew text := gen_random_uuid()::text;
  bob text := gen_random_uuid()::text;
  outsider text := gen_random_uuid()::text;
  e1 text := gen_random_uuid()::text;
  r1 text := gen_random_uuid()::text;
  now_ms bigint := 1800000000000;
  res jsonb;
  n int;
begin
  insert into public.groups (id, name, invite_token, created_at, created_by, updated_at)
  values (g, 'Lisbon', 'inv-' || g, now_ms, andrew, now_ms);
  insert into public.users (id, is_placeholder, display_name, created_by, created_at, updated_at) values
    (andrew, false, 'Andrew', andrew, now_ms, now_ms), (bob, false, 'Bob', bob, now_ms, now_ms),
    (outsider, false, 'Zed', outsider, now_ms, now_ms);
  insert into public.members (id, group_id, user_id, joined_at, created_at, updated_at) values
    (gen_random_uuid()::text, g, andrew, now_ms, now_ms, now_ms), (gen_random_uuid()::text, g, bob, now_ms, now_ms, now_ms);
  insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, payer_user_id, split_mode,
    created_by, created_at, updated_at)
  values (e1, g, 'Rude name', 1000, 'USD', '2026-12-27', bob, 'EVEN', bob, now_ms, now_ms);
  insert into public.receipts (id, expense_id, group_id, uploaded_by, storage_path, url, mime_type, size_bytes, created_at, updated_at)
  values (r1, e1, g, bob, g || '/' || e1 || '/' || r1 || '.jpg', 'https://x/r.jpg', 'image/jpeg', 10, now_ms, now_ms);

  res := public.resolve_report_subject(andrew, 'bill', e1, g);
  if res->>'reported_user_id' is distinct from bob or res#>>'{snapshot,title}' is distinct from 'Rude name' then
    raise exception 'FAIL bill report: %', res; end if;
  res := public.resolve_report_subject(andrew, 'photo', r1, g);
  if res->>'reported_user_id' is distinct from bob or res->>'group_id' is distinct from g then
    raise exception 'FAIL photo report: %', res; end if;
  res := public.resolve_report_subject(andrew, 'person', bob, g);
  if res#>>'{snapshot,display_name}' is distinct from 'Bob' then raise exception 'FAIL person report: %', res; end if;
  if public.resolve_report_subject(outsider, 'bill', e1, g) is not null then
    raise exception 'FAIL an outsider read a bill through a report'; end if;
  if public.resolve_report_subject(andrew, 'person', outsider, g) is not null then
    raise exception 'FAIL a non-member was resolved'; end if;

  insert into public.feedback_tickets (user_id, type, category, message, source, report_kind, report_subject_id)
  values (andrew, 'report', 'scam', '', 'app_ios', 'bill', e1);
  begin
    insert into public.feedback_tickets (user_id, type, category, message, source) values (andrew, 'report', 'scam', '', 'app_ios');
    raise exception 'FAIL a report with no subject was stored';
  exception when check_violation then null; end;

  -- Client writes, as Andrew.
  perform set_config('request.jwt.claims', json_build_object('sub', andrew, 'role', 'authenticated')::text, true);
  perform set_config('request.jwt.claim.sub', andrew, true);
  set local role authenticated;
  insert into public.user_blocks (id, owner_user_id, blocked_user_id, created_at, updated_at)
  values (andrew || '__' || bob, andrew, bob, now_ms, now_ms);
  begin
    insert into public.user_blocks (id, owner_user_id, blocked_user_id, created_at, updated_at)
    values (bob || '__' || andrew, bob, andrew, now_ms, now_ms);
    raise exception 'FAIL blocked on someone else''s behalf';
  exception when insufficient_privilege then null; end;
  begin
    insert into public.user_blocks (id, owner_user_id, blocked_user_id, created_at, updated_at)
    values (andrew || '__' || andrew, andrew, andrew, now_ms, now_ms);
    raise exception 'FAIL blocked themself';
  exception when check_violation then null; end;
  begin
    delete from public.user_blocks where owner_user_id = andrew;
    raise exception 'FAIL a client hard-deleted a block';
  exception when insufficient_privilege then null; end;
  begin
    perform public.resolve_report_subject(andrew, 'bill', e1, g);
    raise exception 'FAIL a client called the report lookup';
  exception when insufficient_privilege then null; end;

  perform set_config('request.jwt.claims', json_build_object('sub', bob, 'role', 'authenticated')::text, true);
  perform set_config('request.jwt.claim.sub', bob, true);
  select count(*) into n from public.user_blocks;
  if n <> 0 then raise exception 'FAIL Bob can see who blocked them'; end if;
  reset role;
  raise exception 'REPORT BLOCK: ALL PASSED';
end $$;
