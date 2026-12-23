-- Only live, typed names can be newly claimed. Preserve idempotent first-claim-wins for already claimed names.
create or replace function public.claim_placeholder(
  p_group_id text,
  p_placeholder_user_id text,
  p_claimer_user_id text,
  p_now bigint
) returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  v_uid text := auth.uid()::text;
  v_row public.members%rowtype;
  v_updated int;
  v_winner text;
  v_moved_group text;
  v_moved_user text;
begin
  if v_uid is null or v_uid is distinct from p_claimer_user_id then
    raise exception 'claim_placeholder: caller may only claim as themselves';
  end if;
  -- A claim queued before its one-time bill moved into a group lands on the name it became there.
  select gm.new_group_id, gm.new_user_id into v_moved_group, v_moved_user
    from public.group_merges gm
    join public.groups g on g.id = gm.old_group_id and g.merged_into_group_id = gm.new_group_id
   where gm.old_group_id = p_group_id and gm.old_user_id = p_placeholder_user_id and gm.undone_at is null
   limit 1;
  if v_moved_group is not null then
    p_group_id := v_moved_group;
    p_placeholder_user_id := v_moved_user;
  end if;
  -- security definer bypasses RLS, so this membership check is what stops a claim into a group you are
  -- not in (which would rewrite money for people you have no relationship with).
  if not exists (
    select 1 from public.members m
    where m.group_id = p_group_id and m.user_id = p_claimer_user_id and m.status = 'ACTIVE'
  ) then
    raise exception 'claim_placeholder: not an active member of this group';
  end if;

  select * into v_row from public.members
   where group_id = p_group_id and user_id = p_placeholder_user_id;

  -- No server row for this name yet (created offline, not pushed). Nothing to contest: the claim wins
  -- and the client's own member push carries the stamp up.
  if not found then
    return jsonb_build_object('won', true, 'winner_user_id', p_claimer_user_id, 'winner_name', null);
  end if;

  -- A stale invite selection can refer to a removed name; a forged id could refer to
  -- a real account. Only an actual placeholder of this group may acquire a claim stamp.
  if not exists (
    select 1 from public.users u where u.id = p_placeholder_user_id
      and u.is_placeholder and u.placeholder_group_id = p_group_id
  ) then
    raise exception 'claim_placeholder: target is not a typed name' using errcode = '42501';
  end if;

  update public.members set
      placeholder_claim_completed_at = p_now,
      placeholder_claimed_by = p_claimer_user_id,
      status = 'LEFT',
      left_at = p_now,
      is_admin = false,
      updated_at = greatest(updated_at, p_now),
      row_version = row_version + 1
    where group_id = p_group_id
      and user_id = p_placeholder_user_id
      and status = 'ACTIVE'
      and placeholder_claim_completed_at is null;
  get diagnostics v_updated = row_count;

  select m.placeholder_claimed_by into v_winner from public.members m
   where m.group_id = p_group_id and m.user_id = p_placeholder_user_id;

  return jsonb_build_object(
    -- Idempotent: a retry after a lost response sees its own id as the winner and still wins. A claim
    -- stamped before this function existed has a null winner and is reported as a loss with no name.
    'won', v_updated > 0 or v_winner is not distinct from p_claimer_user_id,
    'winner_user_id', v_winner,
    'winner_name', (select u.display_name from public.users u where u.id = v_winner));
end;
$$;
revoke all on function public.claim_placeholder(text, text, text, bigint) from public, anon;
grant execute on function public.claim_placeholder(text, text, text, bigint) to authenticated;
