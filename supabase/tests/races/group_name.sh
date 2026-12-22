#!/bin/sh
# Run against a disposable database with schema.sql applied. Two writers race once in each direction.
set -eu
: "${PSQL:?set PSQL to a psql command for a throwaway database}"
q() { $PSQL -X -v ON_ERROR_STOP=1 -qAt "$@"; }
ACTOR=aaaaaaaa-0000-4000-8000-012100000001
DIR=${RACE_ARTIFACTS:?set RACE_ARTIFACTS to a local test-artifact directory}
mkdir -p "$DIR"
q -c "insert into public.users(id,display_name,created_at,updated_at) values ('$ACTOR','Bob',1,1)" \
  -c "insert into public.groups(id,name,invite_token,created_by,created_at,updated_at) values('race-invite-01','Race','race-invite-token','$ACTOR',1,1)" \
  -c "insert into public.members(id,group_id,user_id,status,joined_at,created_at,updated_at) values('race-invite-owner','race-invite-01','$ACTOR','ACTIVE',1,1,1)"
JWT="select set_config('request.jwt.claims', '{\"sub\":\"$ACTOR\",\"role\":\"authenticated\"}', false)"
WEB="select public.add_web_group_name('race-invite-01','Steve','race-web','race-web-member','$ACTOR',10)->>'created'"
MOBILE="select public.add_mobile_group_name('race-invite-01',' steve ','race-app','race-app-member',10)->>'created'"
# Start web first; mobile must wait on the shared lock and see the web identity.
q -c "begin" -c "$WEB" -c "select pg_sleep(1)" -c "commit" > "$DIR/web-first" &
pid=$!
sleep 0.2
q -c "$JWT" -c "set role authenticated" -c "$MOBILE" > "$DIR/mobile-second"
wait "$pid"
[ "$(head -1 "$DIR/web-first")" = true ]
[ "$(tail -1 "$DIR/mobile-second")" = false ]
# Start mobile first for a different name; the returning web write must detect that identity.
MOBILE="select public.add_mobile_group_name('race-invite-01','Alex','race-app2','race-app-member2',10)->>'created'"
WEB="select public.add_web_group_name('race-invite-01',' ALEX ','race-web2','race-web-member2','$ACTOR',10)->>'created'"
q -c "$JWT" -c "set role authenticated" -c "begin" -c "$MOBILE" -c "select pg_sleep(1)" -c "commit" > "$DIR/mobile-first" &
pid=$!
sleep 0.2
q -c "$WEB" > "$DIR/web-second"
wait "$pid"
[ "$(sed -n '2p' "$DIR/mobile-first")" = true ]
[ "$(cat "$DIR/web-second")" = false ]
[ "$(q -c "select count(*) from public.members where group_id='race-invite-01' and status='ACTIVE'")" = 3 ]
# Two independently authenticated joiners claim the same pre-existing typed name.
GUEST=aaaaaaaa-0000-4000-8000-012100000002
q -c "insert into public.users(id,display_name,created_at,updated_at) values ('$GUEST','Nina',1,1)"
JWT_GUEST="select set_config('request.jwt.claims', '{\"sub\":\"$GUEST\",\"role\":\"authenticated\"}', false)"
q -c "$JWT_GUEST" -c "set role authenticated" -c "select public.confirm_mobile_group_invite('race-invite-token','race-guest-member')" >/dev/null
CLAIM_A="select public.claim_placeholder('race-invite-01','race-web','$ACTOR',30)->>'won'"
CLAIM_B="select public.claim_placeholder('race-invite-01','race-web','$GUEST',31)->>'won'"
q -c "$JWT" -c "set role authenticated" -c "begin" -c "$CLAIM_A" -c "select pg_sleep(1)" -c "commit" > "$DIR/claim-first" &
pid=$!
sleep 0.2
q -c "$JWT_GUEST" -c "set role authenticated" -c "$CLAIM_B" > "$DIR/claim-second"
wait "$pid"
[ "$(sed -n '2p' "$DIR/claim-first")" = true ]
[ "$(tail -1 "$DIR/claim-second")" = false ]
[ "$(q -c "select placeholder_claimed_by from public.members where id='race-web-member'")" = "$ACTOR" ]
echo "GROUP NAME AND CLAIM RACES: ALL PASSED"
