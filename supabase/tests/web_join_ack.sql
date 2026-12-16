-- A host-entered name keeps its provenance when the guest claims it from the invite link.
begin;
do $$
declare
  g text := 'join-ack-group';
  host text := 'join-ack-host';
  guest text := 'join-ack-guest';
  result jsonb;
begin
  insert into public.groups (id, name, invite_token, created_at, created_by, updated_at)
  values (g, 'Join check', 'join-ack-token', 100, host, 100);
  insert into public.users (id, is_placeholder, display_name, placeholder_group_id, created_by, created_at, updated_at)
  values (guest, true, 'Guest', g, host, 100, 100);
  insert into public.members (id, group_id, user_id, status, joined_at, created_at, updated_at)
  values ('join-ack-member', g, guest, 'ACTIVE', 100, 100, 100);

  result := public.claim_web_placeholder(g, guest, 'join-ack-session', 'join-ack-hash', 200);
  if (result->>'won')::boolean is not true then raise exception 'guest claim was refused: %', result; end if;
  if (select joined_by_link_at from public.members where group_id = g and user_id = guest) <> 200 then
    raise exception 'guest join acknowledgment was not saved';
  end if;
  if (select created_by from public.users where id = guest) <> host then
    raise exception 'claim changed name provenance';
  end if;
  update public.members set joined_by_link_at = null, updated_at = 300
  where group_id = g and user_id = guest;
  if (select joined_by_link_at from public.members where group_id = g and user_id = guest) <> 200 then
    raise exception 'a stale client erased the join acknowledgment';
  end if;

  result := public.claim_web_placeholder(g, guest, 'join-ack-session-2', 'join-ack-hash-2', 6200);
  if (result->>'won')::boolean is not true or
     (select joined_by_link_at from public.members where group_id = g and user_id = guest) <> 200 then
    raise exception 'returning guest changed first join acknowledgment: %', result;
  end if;

  -- An account holder in the group can be picked, and the app's member row is left alone.
  insert into public.users (id, is_placeholder, display_name, created_at, updated_at)
  values (host, false, 'Host', 100, 100), ('join-ack-stranger', false, 'Stranger', 100, 100);
  insert into public.members (id, group_id, user_id, status, joined_at, created_at, updated_at)
  values ('join-ack-host-member', g, host, 'ACTIVE', 100, 100, 100);
  result := public.claim_web_placeholder(g, host, 'join-ack-session-3', 'join-ack-hash-3', 6300);
  if (result->>'won')::boolean is not true or
     not exists (select 1 from public.web_sessions where id = 'join-ack-session-3' and user_id = host and group_id = g) then
    raise exception 'account holder was refused: %', result;
  end if;
  if not exists (select 1 from public.members where id = 'join-ack-host-member'
                  and joined_by_link_at is null and updated_at = 100) then
    raise exception 'picking an account holder changed their member row';
  end if;

  -- Someone who is not in the group, or has left it, cannot be picked.
  begin
    perform public.claim_web_placeholder(g, 'join-ack-stranger', 'join-ack-session-4', 'join-ack-hash-4', 6400);
    raise exception 'outsider was accepted';
  exception when others then
    if sqlerrm not like '%not an active member%' then raise; end if;
  end;
  update public.members set status = 'LEFT' where id = 'join-ack-host-member';
  begin
    perform public.claim_web_placeholder(g, host, 'join-ack-session-5', 'join-ack-hash-5', 20000);
    raise exception 'departed member was accepted';
  exception when others then
    if sqlerrm not like '%not an active member%' then raise; end if;
  end;
  raise exception 'WEB JOIN ACK: ALL PASSED';
end $$;
rollback;
