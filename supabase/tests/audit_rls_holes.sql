-- Audit proof (docs/release/claude-audit-2026-12-01.md, findings 1 and 6). Rolls itself back.
-- Ends with "RLS HOLES: NONE" once every hole below is closed, and lists the open ones otherwise.
-- The grants inside the transaction mirror the hosted project's table grants (a fresh local stack has none).
begin;

grant select, insert, update, delete on all tables in schema public to authenticated;
grant execute on function public.is_group_member(text) to authenticated;

create temp table audit_holes (hole text);
grant insert, select on audit_holes to authenticated;

insert into public.users (id, display_name, created_at, updated_at, venmo_handle) values
  ('00000000-0000-4000-8000-0000000000a1', 'Alice', 1, 1, 'alice-venmo'),
  ('00000000-0000-4000-8000-0000000000b1', 'Bob', 1, 1, null),
  ('00000000-0000-4000-8000-0000000000c1', 'Carol', 1, 1, null);
insert into public.groups (id, name, invite_token, created_at, created_by, updated_at)
  values ('aud-g', 'Audit group', 'aud-token', 1, '00000000-0000-4000-8000-0000000000a1', 1);
insert into public.members (id, group_id, user_id, status, is_admin, joined_at, left_at, created_at, updated_at) values
  ('aud-m-alice', 'aud-g', '00000000-0000-4000-8000-0000000000a1', 'ACTIVE', true, 1, null, 1, 1),
  ('aud-m-bob', 'aud-g', '00000000-0000-4000-8000-0000000000b1', 'LEFT', false, 1, 2, 1, 2);
insert into auth.users (id, instance_id, aud, role, email)
  values ('00000000-0000-4000-8000-0000000000c0', '00000000-0000-0000-0000-000000000000', 'authenticated', 'authenticated', 'scan@audit.test');
insert into public.receipt_scan_log (user_id, outcome) values ('00000000-0000-4000-8000-0000000000c0', 'ok');

set local role authenticated;

-- 1. A removed member flips their own row back to ACTIVE.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000b1","role":"authenticated"}', true);
do $$ declare n int; begin
  update public.members set status = 'ACTIVE', left_at = null where id = 'aud-m-bob';
  get diagnostics n = row_count;
  if n > 0 then insert into audit_holes values ('removed member can reactivate'); end if;
end $$;

-- 2. An outsider who knows only the group id joins as an admin, with no invite token.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000c1","role":"authenticated"}', true);
do $$ begin
  insert into public.members (id, group_id, user_id, status, is_admin, joined_at, created_at, updated_at)
    values ('aud-m-carol', 'aud-g', '00000000-0000-4000-8000-0000000000c1', 'ACTIVE', true, 3, 3, 3);
  insert into audit_holes values ('outsider can join by group id');
exception when others then null;
end $$;

-- 3. A member rewrites a real co-member's payment handle by flagging the row a placeholder.
do $$ declare n int; begin
  update public.users set venmo_handle = 'carol-venmo', is_placeholder = true, placeholder_group_id = 'aud-g'
   where id = '00000000-0000-4000-8000-0000000000a1';
  get diagnostics n = row_count;
  if n > 0 then insert into audit_holes values ('member can rewrite a real member''s payment handle'); end if;
exception when others then null;
end $$;

-- 4. A user erases their own scan-rate history, resetting the paid OCR limit.
select set_config('request.jwt.claims', '{"sub":"00000000-0000-4000-8000-0000000000c0","role":"authenticated"}', true);
do $$ declare n int; begin
  delete from public.receipt_scan_log where user_id = '00000000-0000-4000-8000-0000000000c0';
  get diagnostics n = row_count;
  if n > 0 then insert into audit_holes values ('user can delete own scan log'); end if;
end $$;

reset role;
do $$ declare v text; begin
  select string_agg(hole, '; ') into v from audit_holes;
  raise exception 'RLS HOLES: %', coalesce(v, 'NONE');
end $$;
rollback;
