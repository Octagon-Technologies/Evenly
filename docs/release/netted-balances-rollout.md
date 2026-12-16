# Netted balances: production rollout

Worked out 2026-12-15 against the hosted project `wfpfgbipjmkysalfmyub` (read only) and rehearsed on a local
Postgres 16 copy. The hosted project runs Postgres 17.

**Order: SQL, then server functions, then merge to `main`, then mobile.** A push to `main` deploys the website,
so merging early puts the new website in front of the old function, which ignores `net` and records one side
of a payment only.

## What production has today

Its functions and triggers equal the schema from before these rollouts plus `20261213_web_itemized_edit.sql`.
**That file is already live: do not run it again, and never run its rollback here.** None of the others are.

## 1. Check the starting point

Run from the repo root on this branch, with `EVENLY_DB_URL` set to the project's database connection string.
Keep the string out of files and shell history.

```bash
psql "$EVENLY_DB_URL" -X -f supabase/rollouts/20261215_status.sql
```

Expect `web_itemized_edit` = `applied` and every other row = `missing`. Anything else means production has
changed since this was written: stop and compare again.

## 2. Apply the twelve fixes, all or nothing

```bash
psql "$EVENLY_DB_URL" -X -v ON_ERROR_STOP=1 -1 \
  -c "set local lock_timeout = '5s'" \
  -f supabase/rollouts/20261213_money_scale.sql \
  -f supabase/rollouts/20261213_bill_add_once.sql \
  -f supabase/rollouts/20261213_itemized_shares.sql \
  -f supabase/rollouts/20261213_bill_payment_read.sql \
  -f supabase/rollouts/20261213_bill_conflicts.sql \
  -f supabase/rollouts/20261213_payment_void.sql \
  -f supabase/rollouts/20261213_paid_split.sql \
  -f supabase/rollouts/20261213_allocate_payment.sql \
  -f supabase/rollouts/20261213_full_ledger.sql \
  -f supabase/rollouts/20261213_export_group_snapshot.sql \
  -f supabase/rollouts/20261213_checked_edit.sql \
  -f supabase/rollouts/20261213_sync_batch.sql
```

A lock timeout or any error leaves nothing applied; run it again. In the dashboard SQL editor, run the files
one at a time in the same order.

These pairs replace the same function, so the later file must win:

| First | Then | Both define |
| --- | --- | --- |
| `bill_conflicts` | `paid_split` | `merge_expense` |
| `bill_conflicts` | `sync_batch` | `save_bill` |
| `payment_void` | `payment_links` | `settlement_party_guard` |
| `bill_payment_read` | `payment_links` | `web_bill_payments` |
| `full_ledger` | `payment_links` | `web_group_snapshot` |

## 3. Add the payment link

It has its own transaction, so it runs separately.

```bash
psql "$EVENLY_DB_URL" -X -v ON_ERROR_STOP=1 -f supabase/rollouts/20261215_payment_links.sql
```

Run the step 1 check again. Every row must say `applied`.

## 4. Review itemized bills

```bash
psql "$EVENLY_DB_URL" -X -f supabase/rollouts/20261213_itemized_review.sql
```

Read only. It lists itemized bills whose stored shares disagree with their lines. Nothing changes until someone
edits such a bill, which then recalculates it. Check each listed bill against its receipt; the file's header
says how to correct one.

## 5. Deploy the server functions

```bash
supabase functions deploy web-claim --project-ref wfpfgbipjmkysalfmyub
```

```bash
supabase functions deploy export_group --project-ref wfpfgbipjmkysalfmyub
```

`web-claim` is required. `export_group` is the matching half of `export_group_snapshot`; the old one keeps
working until then. `push-notify` also has an undeployed change (notifications stop showing names and
amounts). It is independent of netted balances, so deploy it or not on its own merits.

## 6. Merge to `main`

This deploys the website. On a group link, open a person where both sides owe and check that one amount shows.

## 7. Mobile

Only now record a payment from a build of this branch. Check that it shows as one entry and that the other
person's copy shows the same.

## Undo

Take back the website and `web-claim` first, then run:

```bash
psql "$EVENLY_DB_URL" -X -v ON_ERROR_STOP=1 -f supabase/rollouts/20261215_payment_links_rollback.sql
```

The twelve fixes can stay. To remove them too:

```bash
psql "$EVENLY_DB_URL" -X -v ON_ERROR_STOP=1 -1 \
  -f supabase/rollouts/20261213_sync_batch_rollback.sql \
  -f supabase/rollouts/20261213_checked_edit_rollback.sql \
  -f supabase/rollouts/20261213_export_group_snapshot_rollback.sql \
  -f supabase/rollouts/20261213_full_ledger_rollback.sql \
  -f supabase/rollouts/20261213_allocate_payment_rollback.sql \
  -f supabase/rollouts/20261213_paid_split_rollback.sql \
  -f supabase/rollouts/20261213_payment_void_rollback.sql \
  -f supabase/rollouts/20261213_bill_conflicts_rollback.sql \
  -f supabase/rollouts/20261213_bill_payment_read_rollback.sql \
  -f supabase/rollouts/20261213_itemized_shares_rollback.sql \
  -f supabase/rollouts/20261213_bill_add_once_rollback.sql \
  -f supabase/rollouts/20261213_money_scale_rollback.sql
```

`settlements.link_id` stays on purpose, along with some unused functions and the empty-by-default
`private.bill_add_requests`. Dropping the column would lose which rows are one payment and break sync for any
build that sends it. Netted payments already recorded keep the right balances but show as separate rows in
older builds.
