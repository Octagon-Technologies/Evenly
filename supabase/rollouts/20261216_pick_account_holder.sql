-- Lets a web visitor pick any active member, account holders included (WEB_CLAIM_SPEC.md §4.4).
-- Apply BEFORE deploying the web-claim function that lists them. Body is extracted from schema.sql.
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
  v_is_placeholder boolean;
begin
  select u.is_placeholder into v_is_placeholder
    from public.users u
    join public.members m on m.user_id = u.id and m.group_id = p_group_id and m.status = 'ACTIVE'
    where u.id = p_placeholder_user_id and (not u.is_placeholder or u.placeholder_group_id = p_group_id);
  if v_is_placeholder is null then
    raise exception 'claim_web_placeholder: not an active member of this group';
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
  update public.members
     set joined_by_link_at = coalesce(joined_by_link_at, p_now),
         updated_at = greatest(updated_at, p_now), row_version = row_version + 1
   where v_is_placeholder and group_id = p_group_id and user_id = p_placeholder_user_id and status = 'ACTIVE';

  return jsonb_build_object('won', true, 'winner_is_me', true, 'winner_session_id', p_session_id);
end;
$$;
revoke all on function public.claim_web_placeholder(text, text, text, text, bigint) from public, anon, authenticated;
