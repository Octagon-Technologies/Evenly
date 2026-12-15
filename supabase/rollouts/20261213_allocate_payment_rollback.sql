-- Revert clients first. Preserve existing settlement history.
revoke execute on function public.save_payment(jsonb,jsonb) from authenticated;
drop trigger if exists check_mobile_allocation on public.settlement_allocations;
