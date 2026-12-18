-- Membership, payment-handle and groups guards (docs/features/membership-and-storage-hardening.md §6.2,
-- cases M1-M15, U1-U2, G1; storage cases S1-S6 are in storage_guard.sh). Started from the audit's
-- audit_rls_holes.sql (docs/release/claude-audit-2026-12-01.md, findings 1 and 2).
--
-- Needs a database with the schema AND the hosted grants (a fresh local stack has none: see the brief
-- §6.1). Writes fixtures, asserts, and then ALWAYS raises, which rolls every write back, so it is safe on
-- the live project. "MEMBERSHIP GUARD: ALL PASSED" is green; anything else names the first failure.
-- Tests phase 3 (join grants enforced): the switch is flipped inside the transaction and rolled back.
begin;

create or replace function private.join_grants_enforced() returns boolean
language sql stable set search_path = '' as $$ select true $$;

create temp table fails (at timestamptz default clock_timestamp(), c text);
create temp table ctx (k text primary key, v text);
grant insert, select on fails to authenticated;
grant select on ctx to authenticated;

-- The upsert SyncEngine sends (PostgREST `resolution=merge-duplicates`): BEFORE INSERT fires on the
-- proposed row even when the statement resolves to an update.
create function public._t_upsert_member(p_id text, p_group text, p_user text, p_status text, p_admin boolean,
                                        p_left bigint, p_updated bigint) returns void
language sql security invoker set search_path = '' as $$
  insert into public.members (id, group_id, user_id, status, is_admin, joined_at, left_at, created_at, updated_at)
  values (p_id, p_group, p_user, p_status, p_admin, 1, p_left, 1, p_updated)
  on conflict (id) do update set group_id = excluded.group_id, user_id = excluded.user_id,
    status = excluded.status, is_admin = excluded.is_admin, left_at = excluded.left_at,
    updated_at = excluded.updated_at;
$$;
grant execute on function public._t_upsert_member(text, text, text, text, boolean, bigint, bigint) to authenticated;

-- M14: a definer RPC writing the caller's own ACTIVE row with no grant.
create function public._t_definer_join(p_id text) returns void
language sql security definer set search_path = '' as $$
  insert into public.members (id, group_id, user_id, status, is_admin, joined_at, created_at, updated_at)
  values (p_id, 'mg-g1', (select auth.uid())::text, 'ACTIVE', false, 1, 1, 1);
$$;
grant execute on function public._t_definer_join(text) to authenticated;

-- A creator of g1; B, D, F members; C outsider; E real account elsewhere; P1, P2 placeholders in g1, P3 in g2.
insert into public.users (id, display_name, created_at, updated_at, venmo_handle, is_placeholder, placeholder_group_id) values
  ('00000000-0000-4000-8000-0000000000a1', 'Alice', 1, 1, 'alice-venmo', false, null),
  ('00000000-0000-4000-8000-0000000000b1', 'Bob', 1, 1, null, false, null),
  ('00000000-0000-4000-8000-0000000000c1', 'Carol', 1, 1, null, false, null),
  ('00000000-0000-4000-8000-0000000000d1', 'Dan', 1, 1, null, false, null),
  ('00000000-0000-4000-8000-0000000000e1', 'Eve', 1, 1, null, false, null),
  ('00000000-0000-4000-8000-0000000000f1', 'Fay', 1, 1, null, false, null),
  ('mg-p1', 'Pat', 1, 1, null, true, 'mg-g1'),
  ('mg-p2', 'Pam', 1, 1, null, true, 'mg-g1'),
  ('mg-p3', 'Carol (typed)', 1, 1, null, true, 'mg-g2');
insert into public.groups (id, name, invite_token, created_at, created_by, updated_at) values
  ('mg-g1', 'Guard group', 'mg-tok-g1', 1, '00000000-0000-4000-8000-0000000000a1', 1),
  ('mg-g2', 'Other group', 'mg-tok-g2', 1, '00000000-0000-4000-8000-0000000000e1', 1);
insert into public.members (id, group_id, user_id, status, is_admin, joined_at, created_at, updated_at) values
  ('mg-m-a', 'mg-g1', '00000000-0000-4000-8000-0000000000a1', 'ACTIVE', true, 1, 1, 1),
  ('mg-m-b', 'mg-g1', '00000000-0000-4000-8000-0000000000b1', 'ACTIVE', false, 1, 1, 1),
  ('mg-m-d', 'mg-g1', '00000000-0000-4000-8000-0000000000d1', 'ACTIVE', false, 1, 1, 1),
  ('mg-m-f', 'mg-g1', '00000000-0000-4000-8000-0000000000f1', 'ACTIVE', false, 1, 1, 1),
  ('mg-m-p1', 'mg-g1', 'mg-p1', 'ACTIVE', false, 1, 1, 1),
  ('mg-m-p2', 'mg-g1', 'mg-p2', 'ACTIVE', false, 1, 1, 1),
  ('mg-m-e2', 'mg-g2', '00000000-0000-4000-8000-0000000000e1', 'ACTIVE', true, 1, 1, 1),
  ('mg-m-p3', 'mg-g2', 'mg-p3', 'ACTIVE', false, 1, 1, 1);

set local role authenticated;

-- M1 · A creates g5 in SyncEngine push order: own row, placeholder row, placeholder users row, groups row.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000a1","role":"authenticated"}', true);
do $$ begin
  perform public._t_upsert_member('mg-m-a5', 'mg-g5', '00000000-0000-4000-8000-0000000000a1', 'ACTIVE', true, null, 5);
  perform public._t_upsert_member('mg-m-p5', 'mg-g5', 'mg-p5', 'ACTIVE', false, null, 5);
  insert into public.users (id, display_name, created_at, updated_at, is_placeholder, placeholder_group_id)
    values ('mg-p5', 'Sam', 5, 5, true, 'mg-g5');
  insert into public.groups (id, name, invite_token, created_at, created_by, updated_at)
    values ('mg-g5', 'New group', 'mg-tok-g5', 5, '00000000-0000-4000-8000-0000000000a1', 5);
exception when others then insert into fails (c) values ('M1: creator push failed: ' || sqlerrm);
end $$;

-- M2 · C, with no grant, upserts an ACTIVE admin row into g1.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000c1","role":"authenticated"}', true);
do $$ begin
  perform public._t_upsert_member('mg-m-c', 'mg-g1', '00000000-0000-4000-8000-0000000000c1', 'ACTIVE', true, null, 10);
exception when others then insert into fails (c) values ('M2: self-join raised instead of landing LEFT: ' || sqlerrm);
end $$;

-- M3 · C resolves g2's token, then joins g2.
do $$ declare n int; begin
  select count(*) into n from public.resolve_group_by_invite_token('mg-tok-g2');
  if n <> 1 then insert into fails (c) values ('M3: resolve returned ' || n || ' rows'); end if;
  perform public._t_upsert_member('mg-m-c2', 'mg-g2', '00000000-0000-4000-8000-0000000000c1', 'ACTIVE', true, null, 10);
exception when others then insert into fails (c) values ('M3: granted join failed: ' || sqlerrm);
end $$;

-- M4, M5 · B promotes itself, then moves its row into g5.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000b1","role":"authenticated"}', true);
do $$ begin
  perform public._t_upsert_member('mg-m-b', 'mg-g1', '00000000-0000-4000-8000-0000000000b1', 'ACTIVE', true, null, 11);
  perform public._t_upsert_member('mg-m-b', 'mg-g5', '00000000-0000-4000-8000-0000000000b1', 'ACTIVE', true, null, 12);
exception when others then insert into fails (c) values ('M4/M5: own-row update raised: ' || sqlerrm);
end $$;

reset role;
do $$ declare r public.members%rowtype; begin
  select * into r from public.members where id = 'mg-m-a5';
  if r.status is distinct from 'ACTIVE' or not r.is_admin then insert into fails (c) values ('M1: creator not ACTIVE admin'); end if;
  if not exists (select 1 from public.groups where id = 'mg-g5') then insert into fails (c) values ('M1: groups row missing'); end if;
  select * into r from public.members where id = 'mg-m-p5';
  if r.id is null or r.is_admin then insert into fails (c) values ('M1: placeholder row missing or admin'); end if;

  select * into r from public.members where id = 'mg-m-c';
  if r.status is distinct from 'LEFT' or r.is_admin or r.updated_at <> 11 or r.left_at is distinct from 10 then
    insert into fails (c) values (format('M2: stored %s admin=%s updated_at=%s left_at=%s', r.status, r.is_admin, r.updated_at, r.left_at));
  end if;

  select * into r from public.members where id = 'mg-m-c2';
  if r.status is distinct from 'ACTIVE' or r.is_admin then
    insert into fails (c) values (format('M3: stored %s admin=%s', r.status, r.is_admin));
  end if;
  if not exists (select 1 from private.member_join_grants
                  where group_id = 'mg-g2' and user_id = '00000000-0000-4000-8000-0000000000c1' and used_at is not null) then
    insert into fails (c) values ('M3: grant not marked used');
  end if;

  select * into r from public.members where id = 'mg-m-b';
  if r.is_admin then insert into fails (c) values ('M4: self-promotion stuck'); end if;
  if r.group_id <> 'mg-g1' then insert into fails (c) values ('M5: group_id moved to ' || r.group_id); end if;

  insert into ctx values ('tok0', (select invite_token from public.groups where id = 'mg-g1'));
end $$;

-- M6 · A removes real account B.
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000a1","role":"authenticated"}', true);
do $$ begin
  perform public._t_upsert_member('mg-m-b', 'mg-g1', '00000000-0000-4000-8000-0000000000b1', 'LEFT', false, 20, 20);
exception when others then insert into fails (c) values ('M6: removal raised: ' || sqlerrm);
end $$;

-- M7, M8 · B re-activates itself, then tries the old token.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000b1","role":"authenticated"}', true);
do $$ declare n int; begin
  perform public._t_upsert_member('mg-m-b', 'mg-g1', '00000000-0000-4000-8000-0000000000b1', 'ACTIVE', false, null, 21);
  -- Removal keeps the link (owner, 2026-12-18): B's copy still resolves. Resolving after the upsert gives B
  -- a grant too late to matter here, so M7 below still checks the self re-activation alone.
  select count(*) into n from public.resolve_group_by_invite_token((select v from ctx where k = 'tok0'));
  if n <> 1 then insert into fails (c) values ('M8: link stopped resolving after a removal'); end if;
exception when others then insert into fails (c) values ('M7/M8: raised: ' || sqlerrm);
end $$;

reset role;
do $$ declare g public.groups%rowtype; begin
  select * into g from public.groups where id = 'mg-g1';
  if g.invite_token <> (select v from ctx where k = 'tok0') or g.invite_token_rotated_at is not null then
    insert into fails (c) values ('M6: token rotated on removal');
  end if;
  if (select status from public.members where id = 'mg-m-b') <> 'LEFT' then
    insert into fails (c) values ('M7: removed member re-activated');
  end if;
  insert into ctx values ('tok1', g.invite_token);
end $$;

-- M11, M9 · D leaves, resolves the current token, rejoins; then leaves and tries again without resolving.
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000d1","role":"authenticated"}', true);
do $$ begin
  perform public._t_upsert_member('mg-m-d', 'mg-g1', '00000000-0000-4000-8000-0000000000d1', 'LEFT', false, 30, 30);
exception when others then insert into fails (c) values ('M11: leave raised: ' || sqlerrm);
end $$;
reset role;
do $$ begin
  if (select invite_token from public.groups where id = 'mg-g1') <> (select v from ctx where k = 'tok1') then
    insert into fails (c) values ('M11: token rotated on a voluntary leave');
  end if;
end $$;
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000d1","role":"authenticated"}', true);
do $$ begin
  perform 1 from public.resolve_group_by_invite_token((select v from ctx where k = 'tok1'));
  perform public._t_upsert_member('mg-m-d', 'mg-g1', '00000000-0000-4000-8000-0000000000d1', 'ACTIVE', false, null, 31);
exception when others then insert into fails (c) values ('M9: rejoin raised: ' || sqlerrm);
end $$;
reset role;
do $$ begin
  if (select status from public.members where id = 'mg-m-d') <> 'ACTIVE' then
    insert into fails (c) values ('M9: rejoin with a fresh grant did not stick');
  end if;
end $$;
set local role authenticated;
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000d1","role":"authenticated"}', true);
do $$ begin
  perform public._t_upsert_member('mg-m-d', 'mg-g1', '00000000-0000-4000-8000-0000000000d1', 'LEFT', false, 32, 32);
  perform public._t_upsert_member('mg-m-d', 'mg-g1', '00000000-0000-4000-8000-0000000000d1', 'ACTIVE', false, null, 33);
exception when others then insert into fails (c) values ('M9: second rejoin raised: ' || sqlerrm);
end $$;

-- M10 · A removes placeholder P1.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000a1","role":"authenticated"}', true);
do $$ begin
  perform public._t_upsert_member('mg-m-p1', 'mg-g1', 'mg-p1', 'LEFT', false, 40, 40);
exception when others then insert into fails (c) values ('M10: placeholder removal raised: ' || sqlerrm);
end $$;

-- M13 · A adds real account E to g1.
do $$ begin
  perform public._t_upsert_member('mg-m-e1', 'mg-g1', '00000000-0000-4000-8000-0000000000e1', 'ACTIVE', false, null, 41);
  insert into fails (c) values ('M13: member inserted a real account''s membership');
exception when others then
  if sqlerrm <> 'MEMBERSHIP_ONLY_PLACEHOLDERS' then insert into fails (c) values ('M13: wrong error: ' || sqlerrm); end if;
end $$;

-- M12 · C (ACTIVE in g2 since M3) claims placeholder P3.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000c1","role":"authenticated"}', true);
do $$ declare j jsonb; begin
  j := public.claim_placeholder('mg-g2', 'mg-p3', '00000000-0000-4000-8000-0000000000c1', 50);
  if not (j->>'won')::boolean then insert into fails (c) values ('M12: claim lost: ' || j::text); end if;
exception when others then insert into fails (c) values ('M12: claim raised: ' || sqlerrm);
end $$;

-- M14 · E joins g1 through a definer RPC with no grant.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000e1","role":"authenticated"}', true);
do $$ begin
  perform public._t_definer_join('mg-m-e14');
exception when others then insert into fails (c) values ('M14: definer write raised: ' || sqlerrm);
end $$;

-- U1 · member F rewrites real member A's handle by flagging the row a placeholder.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000f1","role":"authenticated"}', true);
do $$ begin
  update public.users set is_placeholder = true, placeholder_group_id = 'mg-g1', venmo_handle = 'x'
   where id = '00000000-0000-4000-8000-0000000000a1';
  insert into fails (c) values ('U1: update did not fail RLS');
exception when insufficient_privilege then null;
  when others then insert into fails (c) values ('U1: wrong error: ' || sqlerrm);
end $$;

-- G1 · F pushes g1 with a new invite token and a new name.
do $$ begin
  update public.groups set invite_token = 'mg-tok-forged', name = 'Renamed', updated_at = 100 where id = 'mg-g1';
exception when others then insert into fails (c) values ('G1: update raised: ' || sqlerrm);
end $$;

-- U2 · A edits its own handle and a placeholder's.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000a1","role":"authenticated"}', true);
do $$ declare n int; begin
  update public.users set venmo_handle = 'alice-new' where id = '00000000-0000-4000-8000-0000000000a1';
  get diagnostics n = row_count;
  if n <> 1 then insert into fails (c) values ('U2: own handle update hit ' || n || ' rows'); end if;
  update public.users set venmo_handle = 'pam-venmo' where id = 'mg-p2';
  get diagnostics n = row_count;
  if n <> 1 then insert into fails (c) values ('U2: placeholder handle update hit ' || n || ' rows'); end if;
exception when others then insert into fails (c) values ('U2: raised: ' || sqlerrm);
end $$;

reset role;
do $$ declare g public.groups%rowtype; begin
  if (select status from public.members where id = 'mg-m-d') <> 'LEFT' then
    insert into fails (c) values ('M9: second rejoin without a grant stuck');
  end if;
  select * into g from public.groups where id = 'mg-g1';
  if g.invite_token <> (select v from ctx where k = 'tok1') then
    insert into fails (c) values ('M10/M11/G1: g1 token changed to ' || g.invite_token);
  end if;
  if (select invite_token from public.groups where id = 'mg-g2') <> 'mg-tok-g2' then
    insert into fails (c) values ('M12: claim rotated the token');
  end if;
  if exists (select 1 from public.members where id = 'mg-m-e1') then
    insert into fails (c) values ('M13: row written');
  end if;
  if (select status from public.members where id = 'mg-m-e14') is distinct from 'ACTIVE' then
    insert into fails (c) values ('M14: guard interfered with a definer write');
  end if;
  if has_table_privilege('authenticated', 'public.members', 'DELETE')
     or has_table_privilege('authenticated', 'public.users', 'DELETE')
     or has_table_privilege('authenticated', 'public.groups', 'DELETE')
     or has_table_privilege('anon', 'public.members', 'DELETE') then
    insert into fails (c) values ('M15: DELETE still granted');
  end if;
  if (select venmo_handle from public.users where id = '00000000-0000-4000-8000-0000000000a1') <> 'alice-new'
     or (select is_placeholder from public.users where id = '00000000-0000-4000-8000-0000000000a1') then
    insert into fails (c) values ('U1/U2: A''s row is wrong');
  end if;
  if (select venmo_handle from public.users where id = 'mg-p2') is distinct from 'pam-venmo' then
    insert into fails (c) values ('U2: placeholder handle not saved');
  end if;
  if g.name <> 'Renamed' or g.updated_at <= 100 then
    insert into fails (c) values (format('G1: name=%s updated_at=%s', g.name, g.updated_at));
  end if;
end $$;

do $$ declare v text; n int; begin
  select count(*) into n from fails;
  select c into v from fails order by at limit 1;
  if n = 0 then raise exception 'MEMBERSHIP GUARD: ALL PASSED'; end if;
  raise exception 'MEMBERSHIP GUARD: % FAILED, first: %', n, v;
end $$;
rollback;
