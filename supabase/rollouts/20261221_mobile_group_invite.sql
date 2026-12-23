-- Invite-scoped roster with no profile/contact/payment data. Unlike the legacy token resolver,
-- looking at this preview does not grant a membership or create any rows.
create or replace function public.preview_mobile_group_invite(p_token text)
returns jsonb
language sql stable security definer set search_path = ''
as $$
  with invited as (
    select g.id, g.name, g.emoji
    from public.groups g
    where g.invite_token = p_token and g.deleted_at is null
      and g.merged_into_group_id is null and g.split_back_at is null
      and (select auth.uid()) is not null
  ),
  roster as (
    select m.user_id, m.joined_at, u.display_name,
      u.is_placeholder and u.placeholder_group_id = m.group_id
        and m.placeholder_claim_completed_at is null
        and (u.created_by is null or u.created_by <> (select auth.uid())::text)
        and not exists (
          select 1 from public.placeholder_claim_answers a
          where a.group_id = m.group_id and a.placeholder_user_id = m.user_id
            and a.answered_by_user_id = (select auth.uid())::text
        ) as claimable
    from invited g join public.members m on m.group_id = g.id
    left join public.users u on u.id = m.user_id
    where m.status = 'ACTIVE'
  ),
  claimable as (
    select r.user_id, r.display_name,
      count(distinct e.id) as expense_count,
      case when count(distinct e.currency) filter (where s.id is not null and e.payer_user_id is distinct from r.user_id) = 1
        then coalesce(sum(s.share_owed_subunits) filter (where e.payer_user_id is distinct from r.user_id),0)
        else 0 end as owed_subunits,
      min(e.currency) filter (where s.id is not null and e.payer_user_id is distinct from r.user_id) as currency,
      count(distinct e.currency) filter (where s.id is not null and e.payer_user_id is distinct from r.user_id) as currency_count
    from invited g cross join roster r
    left join public.expenses e on e.group_id = g.id and e.deleted_at is null
      and (e.payer_user_id = r.user_id or exists (
        select 1 from public.shares s where s.expense_id = e.id and s.user_id = r.user_id and s.deleted_at is null
      ))
    left join public.shares s on s.expense_id = e.id and s.user_id = r.user_id and s.deleted_at is null
    where r.claimable
    group by r.user_id,r.display_name
  )
  select jsonb_build_object(
    'group_id', g.id, 'name', g.name, 'emoji', g.emoji,
    'already_member', exists(select 1 from roster r where r.user_id = (select auth.uid())::text),
    'member_names', coalesce((select jsonb_agg(coalesce(r.display_name, 'Member') order by r.joined_at,r.user_id) from roster r), '[]'::jsonb),
    'candidates', coalesce((select jsonb_agg(to_jsonb(c) order by c.expense_count desc, c.display_name, c.user_id) from claimable c), '[]'::jsonb)
  ) from invited g;
$$;
revoke all on function public.preview_mobile_group_invite(text) from public, anon;
grant execute on function public.preview_mobile_group_invite(text) to authenticated;

-- The recognition list exposes only counts and a one-currency share total. Load expense titles and
-- amounts for the explicitly selected typed identity, using the same token and eligibility checks.
create or replace function public.preview_mobile_invite_claim(p_token text, p_user_id text)
returns jsonb
language sql stable security definer set search_path = ''
as $$
  with candidate as (
    select g.id as group_id,u.id as user_id,u.display_name
    from public.groups g join public.members m on m.group_id = g.id
    join public.users u on u.id = m.user_id and u.placeholder_group_id = g.id
    where g.invite_token = p_token and g.deleted_at is null
      and g.merged_into_group_id is null and g.split_back_at is null
      and (select auth.uid()) is not null
      and m.user_id = p_user_id and m.status = 'ACTIVE' and m.placeholder_claim_completed_at is null
      and u.is_placeholder and (u.created_by is null or u.created_by <> (select auth.uid())::text)
      and not exists (
        select 1 from public.placeholder_claim_answers a
        where a.group_id = g.id and a.placeholder_user_id = u.id
          and a.answered_by_user_id = (select auth.uid())::text
      )
  )
  select jsonb_build_object(
    'display_name',c.display_name,
    'owed', coalesce((select jsonb_agg(jsonb_build_object(
      'title',e.title,'amount_subunits',s.share_owed_subunits,'currency',e.currency) order by e.expense_date,e.id)
      from public.shares s join public.expenses e on e.id = s.expense_id
      where e.group_id = c.group_id and s.user_id = c.user_id and s.deleted_at is null
        and e.deleted_at is null and e.payer_user_id is distinct from c.user_id),'[]'::jsonb),
    'paid', coalesce((select jsonb_agg(jsonb_build_object(
      'title',e.title,'amount_subunits',e.amount_subunits,'currency',e.currency) order by e.expense_date,e.id)
      from public.expenses e where e.group_id = c.group_id
        and e.payer_user_id = c.user_id and e.deleted_at is null),'[]'::jsonb)
  ) from candidate c;
$$;
revoke all on function public.preview_mobile_invite_claim(text,text) from public,anon;
grant execute on function public.preview_mobile_invite_claim(text,text) to authenticated;

-- Confirm with the *current* token and bind the actor exclusively to the JWT. The unique membership
-- key makes concurrent joins/retries return the same persisted member, including a former member's id.
-- Existing active memberships keep their roles, archive state and join history.
create or replace function public.confirm_mobile_group_invite(p_token text, p_member_id text)
returns jsonb
language plpgsql volatile security definer set search_path = ''
as $$
declare
  v_uid text := (select auth.uid())::text;
  v_group public.groups%rowtype;
  v_member public.members%rowtype;
  v_now bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint;
begin
  if v_uid is null then raise exception 'not authenticated' using errcode = '42501'; end if;
  select * into v_group from public.groups g
    where g.invite_token = p_token and g.deleted_at is null
      and g.merged_into_group_id is null and g.split_back_at is null
    for share;
  if not found then return null; end if;
  insert into public.members (id,group_id,user_id,status,is_admin,joined_at,created_at,updated_at)
    values (p_member_id,v_group.id,v_uid,'ACTIVE',false,v_now,v_now,v_now)
    on conflict (group_id,user_id) do update
      set status = 'ACTIVE', left_at = null, is_admin = false, archived_at = null,
          updated_at = greatest(public.members.updated_at+1,v_now),
          row_version = public.members.row_version+1
      where public.members.status <> 'ACTIVE';
  select * into strict v_member from public.members m
    where m.group_id = v_group.id and m.user_id = v_uid;
  return jsonb_build_object('group',to_jsonb(v_group),'member',to_jsonb(v_member));
end $$;
revoke all on function public.confirm_mobile_group_invite(text,text) from public, anon;
grant execute on function public.confirm_mobile_group_invite(text,text) to authenticated;
