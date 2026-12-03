#!/bin/sh
# Receipt-storage policies through the real Storage HTTP API (docs/features/membership-and-storage-hardening.md
# §6.2, cases S1-S6). Needs a THROWAWAY stack that already has the schema; seeds rows with random ids and
# leaves them. Fails on the first wrong outcome. Storage reports an RLS refusal as HTTP 400, not 403.
#   PSQL="psql postgresql://postgres:postgres@127.0.0.1:<db port>/postgres" \
#   STORAGE_URL=http://127.0.0.1:<api port>/storage/v1 ANON_KEY=<local anon key> \
#   sh supabase/tests/storage_guard.sh
# JWT_SECRET defaults to the local stack's secret.
set -eu
: "${PSQL:?set PSQL to a psql command for a throwaway database}"
: "${STORAGE_URL:?set STORAGE_URL, e.g. http://127.0.0.1:54421/storage/v1}"
: "${ANON_KEY:?set ANON_KEY to the local anon key, which the API gateway wants}"
JWT_SECRET=${JWT_SECRET:-super-secret-jwt-token-with-at-least-32-characters-long}
q() { $PSQL -X -v ON_ERROR_STOP=1 -qAt "$@"; }
T=$(mktemp -d)
fail() { echo "STORAGE GUARD FAILED: $*"; exit 1; }

uuid() { python3 -c 'import uuid; print(uuid.uuid4())'; }
token() {
  python3 - "$1" "$JWT_SECRET" <<'PY'
import base64, hashlib, hmac, json, sys, time
b = lambda d: base64.urlsafe_b64encode(json.dumps(d, separators=(',', ':')).encode()).rstrip(b'=').decode()
h = b({"alg": "HS256", "typ": "JWT"})
p = b({"sub": sys.argv[1], "role": "authenticated", "aud": "authenticated", "exp": int(time.time()) + 3600})
s = base64.urlsafe_b64encode(hmac.new(sys.argv[2].encode(), f"{h}.{p}".encode(), hashlib.sha256).digest()).rstrip(b'=').decode()
print(f"{h}.{p}.{s}")
PY
}
# call <token> <method> <path> [extra curl args...] -> prints the HTTP status, body in $T/body
call() {
  tok=$1; m=$2; path=$3; shift 3
  curl -s -o "$T/body" -w '%{http_code}' -X "$m" "$STORAGE_URL$path" \
    -H "apikey: $ANON_KEY" -H "Authorization: Bearer $tok" "$@"
}
obj_put() { call "$1" POST "/object/receipts/$2" -H 'Content-Type: image/jpeg' -H "x-upsert: ${3:-false}" --data-binary "jpeg-$4"; }
obj_count() { q -c "select count(*) from storage.objects where bucket_id = 'receipts' and name = '$1'"; }

RUN=$(uuid | cut -c1-8)
G=sg-$RUN; Q=sq-$RUN
A=$(uuid); E=$(uuid); N=$(uuid); QU=$(uuid)
q <<SQL
insert into public.users (id, display_name, created_at, updated_at) values
  ('$A', 'A', 1, 1), ('$E', 'E', 1, 1), ('$N', 'N', 1, 1), ('$QU', 'Q', 1, 1);
insert into public.groups (id, name, invite_token, created_at, created_by, updated_at) values
  ('$G', 'Storage group', 'tok-$G', 1, '$A', 1), ('$Q', 'One-time split', 'tok-$Q', 1, '$QU', 1);
insert into public.members (id, group_id, user_id, status, is_admin, joined_at, created_at, updated_at) values
  ('m-a-$RUN', '$G', '$A', 'ACTIVE', true, 1, 1, 1), ('m-e-$RUN', '$G', '$E', 'ACTIVE', false, 1, 1, 1),
  ('m-q-$RUN', '$Q', '$QU', 'ACTIVE', true, 1, 1, 1);
SQL
TA=$(token "$A"); TE=$(token "$E"); TN=$(token "$N"); TQ=$(token "$QU")
KEY=$G/e/r.jpg

[ "$(obj_put "$TA" "$KEY" false a1)" = 200 ] || fail "setup: member A could not upload ($(cat "$T/body"))"

# S1 · a signed-in account in no group lists the root and sees nothing.
c=$(call "$TN" POST /object/list/receipts -H 'Content-Type: application/json' -d '{"prefix":"","limit":100}')
[ "$c" = 200 ] && [ "$(cat "$T/body")" = "[]" ] || fail "S1: non-member list returned $c $(cat "$T/body")"

# S2 · a non-member cannot upload, overwrite or delete under the group's folder.
c=$(obj_put "$TN" "$G/e/n.jpg" false n1); [ "$c" = 400 ] || fail "S2: non-member upload returned $c"
[ "$(obj_count "$G/e/n.jpg")" = 0 ] || fail "S2: non-member upload landed"
c=$(obj_put "$TN" "$KEY" true n2); [ "$c" = 400 ] || fail "S2: non-member overwrite returned $c"
c=$(call "$TN" DELETE "/object/receipts/$KEY")
[ "$(obj_count "$KEY")" = 1 ] || fail "S2: non-member delete removed the object ($c)"

# S3 · the uploader retries with x-upsert (the iOS background session does this).
c=$(obj_put "$TA" "$KEY" true a2); [ "$c" = 200 ] || fail "S3: uploader re-upload returned $c $(cat "$T/body")"

# S4 · another member cannot overwrite it.
c=$(obj_put "$TE" "$KEY" true e1); [ "$c" = 400 ] || fail "S4: co-member overwrite returned $c"
[ "$(q -c "select owner_id from storage.objects where bucket_id = 'receipts' and name = '$KEY'")" = "$A" ] \
  || fail "S4: owner changed"

# S5 · another member can delete it (removing a receipt deletes the object).
c=$(call "$TE" DELETE "/object/receipts/$KEY"); [ "$c" = 200 ] || fail "S5: co-member delete returned $c"
[ "$(obj_count "$KEY")" = 0 ] || fail "S5: object still there after co-member delete"

# S6 · after a one-time split moves into the group, the group's members reach its old folder.
QKEY=$Q/e/r.jpg
[ "$(obj_put "$TQ" "$QKEY" false q1)" = 200 ] || fail "S6 setup: one-time split member could not upload"
# The bucket is public, so a GET never consults the policies (Codex #1); listing goes through select.
qlist() { call "$TA" POST /object/list/receipts -H 'Content-Type: application/json' -d "{\"prefix\":\"$Q/e/\",\"limit\":10}"; }
c=$(qlist); [ "$c" = 200 ] && [ "$(cat "$T/body")" = "[]" ] || fail "S6: listed the old folder before the merge ($c)"
q -c "insert into public.group_merges (id, old_group_id, new_group_id, old_user_id, new_user_id, merged_at)
      values ('gm-$RUN', '$Q', '$G', '$QU', '$QU', 1)"
c=$(qlist); [ "$c" = 200 ] && grep -q '"name":"r.jpg"' "$T/body" || fail "S6: cannot list the old folder after the merge ($c $(cat "$T/body"))"
c=$(call "$TA" GET "/object/authenticated/receipts/$QKEY"); [ "$c" = 200 ] || fail "S6: read after the merge returned $c"
c=$(call "$TA" DELETE "/object/receipts/$QKEY"); [ "$c" = 200 ] && [ "$(obj_count "$QKEY")" = 0 ] \
  || fail "S6: delete after the merge returned $c"

rm -rf "$T"
echo "STORAGE GUARD: ALL PASSED"
