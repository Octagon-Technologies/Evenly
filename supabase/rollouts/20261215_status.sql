-- Read only. Which 20261213 and 20261215 rollouts are live, one telling fact per file.
-- Used by docs/release/netted-balances-rollout.md.
select rollout, case when live then 'applied' else 'missing' end as status from (values
  (1, 'web_itemized_edit', exists(select from pg_proc where proname='apply_web_expense_edit' and pronargs=11)),
  (2, 'money_scale', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='push_money' and prosrc like '%p_subunits \% 100%')),
  (3, 'bill_add_once', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='add_web_dish_once' and has_function_privilege('service_role',oid,'execute'))),
  (4, 'itemized_shares', exists(select from pg_trigger where tgname='refresh_bill_extras' and not tgisinternal)),
  (5, 'bill_payment_read', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='web_bill_payments' and has_function_privilege('service_role',oid,'execute'))),
  (6, 'bill_conflicts', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='save_bill' and prosrc like '%v_advanced%')),
  (7, 'payment_void', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='settlement_party_guard' and prosrc like '%hashtextextended%')),
  (8, 'paid_split', exists(select from pg_trigger where tgname='guard_paid_split' and not tgisinternal)),
  (9, 'allocate_payment', exists(select from pg_trigger where tgname='check_mobile_allocation' and not tgisinternal)),
  (10, 'full_ledger', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='web_group_snapshot' and prosrc not like '%limit 500%')),
  (11, 'export_group_snapshot', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='export_group_snapshot' and has_function_privilege('service_role',oid,'execute'))),
  (12, 'checked_edit', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='edit_web_expense_checked' and has_function_privilege('service_role',oid,'execute'))),
  (13, 'sync_batch', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='leave_group' and has_function_privilege('authenticated',oid,'execute'))),
  (14, 'payment_links', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='record_web_net_payment_once' and has_function_privilege('service_role',oid,'execute'))),
  (15, 'extra_money', exists(select from pg_proc where pronamespace='public'::regnamespace and proname='_group_ledger'))
) t(step, rollout, live) order by step;
