-- Revert the corresponding mobile client before disabling its atomic create RPC.
revoke execute on function public.add_mobile_group_name(text,text,text,text,bigint) from authenticated;
drop trigger if exists zz_distinguish_queued_group_name on public.users;
drop trigger if exists bump_placeholder_activity_ins on public.users;
drop trigger if exists bump_placeholder_activity_upd on public.users;
-- Names already distinguished by the migration keep their identities and expense references.
