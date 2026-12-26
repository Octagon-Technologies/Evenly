#!/bin/sh
# Two-session races for the overnight-review guards. Needs a THROWAWAY database that already has the
# schema; loads setup.sql (committed rows) and fails on the first wrong outcome.
#   PSQL="psql -h <socket> -p <port> -U postgres -d <throwaway db>" sh supabase/tests/races/races.sh
# Every race holds session A open for two seconds and starts session B while it is open.
set -eu
: "${PSQL:?set PSQL to a psql command for a throwaway database}"
DIR=$(cd "$(dirname "$0")" && pwd)
q() { $PSQL -X -v ON_ERROR_STOP=1 -qAt "$@"; }
A=aaaaaaaa-0000-0000-0000-000000000001; J=aaaaaaaa-0000-0000-0000-000000000003; AL=aaaaaaaa-0000-0000-0000-000000000005
CL="select set_config('request.jwt.claims', '{\"sub\":\"$A\",\"role\":\"authenticated\"}', false)"
T=$(mktemp -d)
fail() { echo "RACES FAILED: $*"; exit 1; }
q -f "$DIR/setup.sql" >/dev/null

# 1. A lost response retried while the first call is still open returns the same payment.
RID=11111111-1111-1111-1111-111111111111
PAY="select public.record_web_group_payment_once('w','$AL','$J','USD',300,null,200,null,'$AL','$RID')->>'settlement_id'"
q -c "begin" -c "$PAY" -c "select pg_sleep(2)" -c "commit" > "$T/a" 2>&1 &
sleep 0.7; q -c "$PAY" > "$T/b" 2>&1; wait
[ "$(grep -v '^$' "$T/a" | head -1)" = "$(cat "$T/b")" ] || fail "retry returned a different payment"
[ "$(q -c "select count(*) from public.settlements where group_id='w'")" = 1 ] || fail "retry recorded twice"

# 2. A double tap with two request ids cannot pass the ceiling twice (200 left, 150 each).
TAP="select public.record_web_group_payment_once('w','$AL','$J','USD',150,null,300,null,'$AL',gen_random_uuid())->>'reason'"
q -c "begin" -c "$TAP" -c "select pg_sleep(2)" -c "commit" > /dev/null 2>&1 &
sleep 0.7; [ "$(q -c "$TAP")" = "ABOVE_CEILING" ] || fail "double tap exceeded the ceiling"; wait

# 3. A payer change waiting behind a payment refuses to move that credit.
q -c "begin" -c "select public.record_web_group_payment_once('w','$AL','$J','USD',50,null,400,'we1','$AL',gen_random_uuid())" \
  -c "select pg_sleep(2)" -c "commit" > /dev/null 2>&1 &
sleep 0.7
[ "$(q -c "select public.apply_web_expense_edit('we1','w','$AL',(select split_version from public.expenses where id='we1'),null,null,'$AL',null,null,401)->>'reason'")" = "PAYMENTS" ] \
  || fail "payer changed under an in-flight payment"; wait

# 4. Undo waiting behind a new bill refuses instead of stranding it.
NEW="select public.merge_expense(jsonb_build_object('id','race1','group_id','g','title','Taxi','amount_subunits',2500,'currency','USD','expense_date','2026-11-25','split_mode','EXACT','payer_user_id','$A','created_by','$A','created_at',20,'updated_at',20),'[]',0,'$A')"
q -c "$CL" -c "begin" -c "$NEW" -c "select pg_sleep(2)" -c "commit" > /dev/null 2>&1 &
sleep 0.7; [ "$(q -c "$CL" -c "select public.split_group_back('g',21)->>'code'" | tail -1)" = "IN_USE" ] || fail "undo stranded a new bill"; wait

# 5. A new bill waiting behind an undo is refused with an explicit message.
q -c "$CL" -c "begin" -c "select public.split_group_back('g2',23)->>'ok'" -c "select pg_sleep(2)" -c "commit" > "$T/u" 2>&1 &
sleep 0.7
if q -c "$CL" -c "$(echo "$NEW" | sed "s/race1/race2/; s/'group_id','g'/'group_id','g2'/; s/,20,'updated_at',20/,24,'updated_at',24/")" > "$T/w" 2>&1; then fail "a new bill landed in a split-back group"; fi
wait
grep -q "This group was split back" "$T/w" || fail "unexpected refusal: $(cat "$T/w")"
grep -q true "$T/u" || fail "undo did not complete: $(cat "$T/u")"
echo "RACES: ALL PASSED"
