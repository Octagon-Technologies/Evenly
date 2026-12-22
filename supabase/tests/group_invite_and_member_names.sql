-- Invite-scoped read, idempotent join/rejoin, shared web/mobile name protection and legacy/offline
-- name reconciliation. Run against schema.sql with hosted grants. All fixtures roll back.
begin;
set local role postgres;
insert into public.users (id,display_name,created_at,updated_at,is_placeholder,placeholder_group_id,email) values
  ('00000000-0000-4000-8000-000000000011','Bob',1,1,false,null,'bob@example.invalid'),
  ('00000000-0000-4000-8000-000000000012','Alex',1,1,false,null,'alex@example.invalid'),
  ('00000000-0000-4000-8000-000000000013','Nina',1,1,false,null,null),
  ('invite01-steve','Steve',1,1,true,'invite01-g',null),
  ('invite01-alex','Alex R.',1,1,true,'invite01-g',null);
insert into public.groups(id,name,emoji,invite_token,created_by,created_at,updated_at)
values ('invite01-g','Fall Break','✈','invite01-token','00000000-0000-4000-8000-000000000011',1,1);
insert into public.members(id,group_id,user_id,status,joined_at,created_at,updated_at) values
  ('invite01-bob','invite01-g','00000000-0000-4000-8000-000000000011','ACTIVE',1,1,1),
  ('invite01-steve-member','invite01-g','invite01-steve','ACTIVE',2,2,2),
  ('invite01-alex-member','invite01-g','invite01-alex','ACTIVE',3,3,3);
insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,payer_user_id,split_mode,created_by,created_at,updated_at)
values ('invite01-dinner','invite01-g','Dinner',1600,'KES','2026-12-21','00000000-0000-4000-8000-000000000011','EXACT','00000000-0000-4000-8000-000000000011',4,4);
insert into public.shares(id,expense_id,user_id,share_owed_subunits,created_at,updated_at)
values ('invite01-dinner-steve','invite01-dinner','invite01-steve',800,4,4),
       ('invite01-dinner-bob','invite01-dinner','00000000-0000-4000-8000-000000000011',800,4,4);
set local role authenticated;
select set_config('request.jwt.claims','{"sub":"00000000-0000-4000-8000-000000000012","role":"authenticated"}',true);
do $$
declare v jsonb; joined jsonb; detail jsonb;
begin
  assert (select count(*) from public.members where group_id='invite01-g') = 0, 'RLS allowed the pre-join group';
  v := public.preview_mobile_group_invite('invite01-token');
  assert v->>'name'='Fall Break';
  assert jsonb_array_length(v->'member_names')=3;
  assert jsonb_array_length(v->'candidates')=2;
  assert v->'candidates'->0->>'display_name'='Steve';
  assert (v->'candidates'->0->>'owed_subunits')::bigint=800;
  assert v->'candidates'->0->>'currency'='KES';
  assert v::text not like '%Dinner%', 'expense titles leaked before a name was selected';
  detail := public.preview_mobile_invite_claim('invite01-token','invite01-steve');
  assert detail->'owed'->0->>'title'='Dinner';
  assert (detail->'owed'->0->>'amount_subunits')::bigint=800;
  assert detail->'owed'->0->>'currency'='KES';
  assert public.preview_mobile_invite_claim('invite01-token','00000000-0000-4000-8000-000000000011') is null;
  assert public.preview_mobile_invite_claim('bad-token','invite01-steve') is null;
  assert not (v->>'already_member')::boolean;
  assert (v::text not like '%@example.invalid%'), 'profile PII in preview';
  assert public.preview_mobile_group_invite('bad-token') is null;
  assert public.confirm_mobile_group_invite('bad-token','invite01-bad-member') is null;
  assert (select count(*) from public.members where group_id='invite01-g')=0, 'preview/invalid join wrote membership';
  joined := public.confirm_mobile_group_invite('invite01-token','invite01-joiner');
  assert joined->'member'->>'id'='invite01-joiner';
  assert joined->'member'->>'status'='ACTIVE';
  assert (select count(*) from public.members where group_id='invite01-g' and status='ACTIVE')=4, 'old members remain unauthorized';
  assert public.confirm_mobile_group_invite('invite01-token','invite01-other-device')->'member'->>'id'='invite01-joiner';
  assert (public.preview_mobile_group_invite('invite01-token')->>'already_member')::boolean;
  begin
    perform public.claim_placeholder('invite01-g','00000000-0000-4000-8000-000000000011','00000000-0000-4000-8000-000000000012',5);
    raise exception 'a real member was claimable';
  exception when insufficient_privilege then null;
  end;
  v := public.add_mobile_group_name('invite01-g',' sTeVe ','invite01-duplicate','invite01-duplicate-member',10);
  assert not (v->>'created')::boolean;
  assert v->'user'->>'id'='invite01-steve';
  v := public.add_mobile_group_name('invite01-g','Steve J.','invite01-distinct','invite01-distinct-member',10);
  assert (v->>'created')::boolean;
  assert v->'user'->>'id'='invite01-distinct';
  assert (public.add_mobile_group_name('invite01-g','Steve J.','invite01-distinct','invite01-distinct-member',10)->>'created')::boolean;
end $$;
reset role;
update public.members set status='LEFT',left_at=2 where id='invite01-joiner';
set local role authenticated;
do $$
declare v jsonb;
begin
  v := public.confirm_mobile_group_invite('invite01-token','invite01-rejoin');
  assert v->'member'->>'id'='invite01-joiner';
  assert v->'member'->>'status'='ACTIVE';
end $$;
reset role;
-- Existing web entry point observes the name the mobile RPC created.
do $$
begin
  assert not (public.add_web_group_name('invite01-g','Steve J.','invite01-web','invite01-web-m','00000000-0000-4000-8000-000000000011',20)->>'created')::boolean;
end $$;
-- Old/mobile offline push uses the established member-first order, retaining the locally referenced ID.
set local role authenticated;
insert into public.members(id,group_id,user_id,status,joined_at,created_at,updated_at)
values('invite01-offline-m','invite01-g','invite01-offline','ACTIVE',20,20,20);
insert into public.users(id,display_name,is_placeholder,placeholder_group_id,created_at,updated_at)
values('invite01-offline','STEVE',true,'invite01-g',20,20);
insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,payer_user_id,split_mode,created_by,created_at,updated_at)
values ('invite01-offline-taxi','invite01-g','Taxi',200,'KES','2026-12-21','00000000-0000-4000-8000-000000000012','EXACT','00000000-0000-4000-8000-000000000012',21,21);
insert into public.shares(id,expense_id,user_id,share_owed_subunits,created_at,updated_at)
values ('invite01-offline-taxi-steve','invite01-offline-taxi','invite01-offline',100,21,21);
do $$
begin
  assert (select display_name from public.users where id='invite01-offline') = 'STEVE (review 2)';
  assert (select user_id from public.members where id='invite01-offline-m') = 'invite01-offline';
  assert (select user_id from public.shares where id='invite01-dinner-steve') = 'invite01-steve';
  assert (select user_id from public.shares where id='invite01-offline-taxi-steve') = 'invite01-offline';
  assert (select updated_at from public.users where id='invite01-offline') > 20;
  assert (select display_name from public.users where id='invite01-steve') = 'Steve';
end $$;
reset role;
-- Outsider with no current membership cannot use the creation RPC.
set local role authenticated;
select set_config('request.jwt.claims','{"sub":"00000000-0000-4000-8000-000000000013","role":"authenticated"}',true);
do $$
begin
  perform public.add_mobile_group_name('invite01-g','Oops','invite01-denied','invite01-denied-m',20);
  raise exception 'outsider create unexpectedly succeeded';
exception when insufficient_privilege then null;
end $$;
-- Joined Alex wins the claim; another account can still join but cannot claim the same identity.
select set_config('request.jwt.claims','{"sub":"00000000-0000-4000-8000-000000000012","role":"authenticated"}',true);
do $$
begin
  assert (public.claim_placeholder('invite01-g','invite01-steve','00000000-0000-4000-8000-000000000012',22)->>'won')::boolean;
end $$;
select set_config('request.jwt.claims','{"sub":"00000000-0000-4000-8000-000000000013","role":"authenticated"}',true);
do $$
begin
  perform public.confirm_mobile_group_invite('invite01-token','invite01-nina-member');
  assert not (public.claim_placeholder('invite01-g','invite01-steve','00000000-0000-4000-8000-000000000013',23)->>'won')::boolean;
  assert jsonb_array_length(public.preview_mobile_group_invite('invite01-token')->'candidates')=3;
end $$;
reset role;
select 'GROUP INVITE AND MEMBER NAMES: ALL PASSED' as result;
rollback;
