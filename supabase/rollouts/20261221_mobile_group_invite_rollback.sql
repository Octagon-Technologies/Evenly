-- Roll back the new app contract only after reverting the corresponding client.
revoke execute on function public.preview_mobile_group_invite(text) from authenticated;
revoke execute on function public.confirm_mobile_group_invite(text,text) from authenticated;
revoke execute on function public.preview_mobile_invite_claim(text,text) from authenticated;
