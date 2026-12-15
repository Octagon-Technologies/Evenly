-- One consistent export, including departed members and voided payment history.
-- Only export_group can call this, with the caller ID from a verified session.
create or replace function public.export_group_snapshot(p_group_id text,p_user_id text)
returns jsonb language sql stable set search_path=pg_catalog,public as $$
  with bills as (
    select id,title,category_id,amount_subunits,currency,payer_user_id,expense_date from public.expenses
      where group_id=p_group_id and deleted_at is null
  )
  select jsonb_build_object(
    'group',jsonb_build_object('name',g.name,'base_currency',g.base_currency),
    'members',coalesce((select jsonb_agg(jsonb_build_object('user_id',m.user_id,'display_name',u.display_name)
        order by m.joined_at,m.id) from public.members m left join public.users u on u.id=m.user_id
        where m.group_id=g.id),'[]'::jsonb),
    'expenses',coalesce((select jsonb_agg(to_jsonb(b) order by b.expense_date,b.id) from bills b),'[]'::jsonb),
    'shares',coalesce((select jsonb_agg(jsonb_build_object('expense_id',s.expense_id,'user_id',s.user_id,
        'share_owed_subunits',s.share_owed_subunits)) from public.shares s join bills b on b.id=s.expense_id
        where s.deleted_at is null),'[]'::jsonb),
    'settlements',coalesce((select jsonb_agg(jsonb_build_object('from_user_id',st.from_user_id,
        'to_user_id',st.to_user_id,'payment_amount_subunits',st.payment_amount_subunits,
        'payment_currency',st.payment_currency,'settled_at',st.settled_at,'deleted_at',st.deleted_at)
        order by st.settled_at,st.id) from public.settlements st where st.group_id=g.id),'[]'::jsonb)
  ) from public.groups g where g.id=p_group_id and exists (
    select from public.members m where m.group_id=g.id and m.user_id=p_user_id and m.status='ACTIVE')
$$;
revoke all on function public.export_group_snapshot(text,text) from public, anon, authenticated;
grant execute on function public.export_group_snapshot(text,text) to service_role;
