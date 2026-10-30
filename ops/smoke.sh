#!/usr/bin/env bash
# Full-stack smoke test (plan Phase 9 gate). Exits 0 only if every step passes.
#
#   ops/smoke.sh               # KEEP_SMOKE=1 keeps the throwaway stack and temp dir for a look afterwards
#
# Runs a separate compose project, "kinder-ledger-smoke", with its own ports, env file and a temp data
# repo made from the frozen seed. It never reads .env and never touches ./data or the real database,
# so step 6's `down -v` only deletes the smoke volume.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

tmp="$(mktemp -d "${TMPDIR:-/tmp}/kl-smoke.XXXXXX")"
tmp="$(cd "$tmp" && pwd -P)"
export COMPOSE_PROJECT_NAME=kinder-ledger-smoke
export COMPOSE_ENV_FILES="$tmp/env"
export DATA_DIR="$tmp/data"
ui_port="${SMOKE_UI_PORT:-18080}"
api_port="${SMOKE_API_PORT:-18081}"
db_port="${SMOKE_DB_PORT:-15434}"
https_port="${SMOKE_HTTPS_PORT:-18443}"
http_port="${SMOKE_HTTP_PORT:-18088}"
# The LAN address: the proxy gets a certificate for it, and step 7 checks what the LAN can reach.
ip="$(ipconfig getifaddr en0 2>/dev/null || ipconfig getifaddr en1 2>/dev/null || hostname -I 2>/dev/null | awk '{print $1}' || true)"
[[ -n "$ip" ]] || { echo "no LAN address found; smoke step 7 needs one" >&2; exit 1; }
admin_initial="smoke-admin-initial"
admin_pass="smoke-admin-changed"
api="http://127.0.0.1:$api_port/api/v1"

cat > "$tmp/env" <<EOF
POSTGRES_DB=kinder_ledger
POSTGRES_USER=kinder_ledger
POSTGRES_PASSWORD=$(openssl rand -hex 16)
POSTGRES_PORT=$db_port
API_PORT=$api_port
UI_PORT=$ui_port
HTTPS_PORT=$https_port
HTTP_PORT=$http_port
SITE_ADDRESSES=localhost, $ip
DEFAULT_SNI=$ip
DATA_DIR=$DATA_DIR
CADDY_DIR=$tmp/caddy
JWT_SECRET=$(openssl rand -base64 48 | tr -d '\n')
ADMIN_INITIAL_PASSWORD=$admin_initial
LEDGER_CATCHUP_ON_START=true
TZ=America/New_York
EOF

cleanup() {
  local rc=$?
  if [[ "${KEEP_SMOKE:-}" == 1 ]]; then
    echo "kept: project $COMPOSE_PROJECT_NAME, $tmp (docker compose down -v with COMPOSE_PROJECT_NAME/COMPOSE_ENV_FILES set to clean up)"
  else
    docker compose down -v --remove-orphans >/dev/null 2>&1 || true
    rm -rf "$tmp"
  fi
  if (( rc == 0 )); then echo "SMOKE PASSED"; else echo "SMOKE FAILED (exit $rc)"; fi
}
trap cleanup EXIT

step() { printf '\n== %s\n' "$*"; }
ok() { printf '  ok   %s\n' "$*"; }
fail() { printf '  FAIL %s\n' "$*" >&2; [[ -f "$tmp/body" ]] && sed 's/^/       /' "$tmp/body" >&2; exit 1; }

# req METHOD PATH [TOKEN] [JSON] -> prints the status; the body is in $tmp/body.
req() {
  local args=(-sS -o "$tmp/body" -w '%{http_code}' -X "$1" -H 'Content-Type: application/json')
  [[ -n "${3:-}" ]] && args+=(-H "Authorization: Bearer $3")
  [[ -n "${4:-}" ]] && args+=(-d "$4")
  curl "${args[@]}" "$api$2"
}
body() { jq -r "$1" "$tmp/body"; }
expect() { # STATUS what: METHOD PATH [TOKEN] [JSON]
  local want="$1" what="$2"; shift 2
  local got; got="$(req "$@")"
  [[ "$got" == "$want" ]] || fail "$what: expected HTTP $want, got $got"
  ok "$what ($got)"
}
login() { # USER PASSWORD -> token
  [[ "$(req POST /auth/login "" "{\"username\":\"$1\",\"password\":\"$2\"}")" == 200 ]] || fail "login $1"
  body .token
}

step "0. throwaway data repo from the frozen seed"
ops/init-data-repo.sh "$DATA_DIR"

step "1. docker compose up -d --build: every service healthy"
docker compose up -d --build --wait
docker compose ps --format '  {{.Service}}: {{.Status}}'
[[ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$ui_port/login")" == 200 ]] || fail "UI /login"
ok "UI /login on localhost (200)"
ca="$tmp/caddy/caddy/pki/authorities/local/root.crt"
[[ "$(curl -s -o /dev/null -w '%{http_code}' --cacert "$ca" "https://localhost:$https_port/login")" == 200 ]] || fail "https://localhost /login"
ok "https://localhost:$https_port/login, certificate checked against the local CA (200)"

step "2. ian signs in, changes the initial password, sets a temporary password for connor"
token="$(login ian "$admin_initial")"
[[ "$(req POST /auth/password "$token" "{\"currentPassword\":\"$admin_initial\",\"newPassword\":\"$admin_pass\"}")" == 200 ]] || fail "change ian's password"
ian="$(body .token)"
ok "ian's password changed"
expect 204 "temporary password for connor" POST /users/connor/password "$ian" '{"temporaryPassword":"connor-temp-1"}'
login connor connor-temp-1 >/dev/null && ok "connor signs in with the temporary password"
# A withholding override, so step 6 can show overrides survive a restore.
req GET "/children/kathleen-bouchard/schedule?past=1&next=3" "$ian" >/dev/null
sunday="$(body '[.[] | select(.canWithhold and (.posted | not))][0].sunday')"
[[ "$sunday" != null ]] || fail "no upcoming Sunday to withhold"
expect 200 "withhold half for Kate on $sunday" PUT "/children/kathleen-bouchard/overrides/$sunday" "$ian" '{"mode":"half","reason":"smoke test"}'

step "3. a deposit shows up in the CSV and the data-repo log"
req GET /balances "$ian" >/dev/null
today="$(body .asOf)"
expect 201 "deposit \$20 to Elizabeth Spending" POST /transactions "$ian" \
  "{\"owner\":\"elizabeth-rose\",\"type\":\"spending\",\"date\":\"$today\",\"description\":\"Smoke deposit\",\"amount\":\"20.00\",\"kind\":\"deposit\"}"
deposit_id="$(body '.transactions[0].id')"
grep -q "^$deposit_id,.*,Smoke deposit," "$DATA_DIR/kinder-ledger.csv" || fail "deposit not in the CSV"
ok "in kinder-ledger.csv"
# Read the log into a variable: `git log | grep -q` fails under pipefail when grep stops early.
log="$(git -C "$DATA_DIR" log --format='%h %s')"
commit_line="$(grep -m1 " create $deposit_id by ian: Smoke deposit 20.00" <<< "$log" || true)"
[[ -n "$commit_line" ]] || fail "deposit not in the data-repo log"
ok "in the data-repo log: $commit_line"
req GET /balances "$ian" >/dev/null
balances_before="$(body '[.accounts[] | "\(.owner) \(.type) \(.balance)"] | join(", ")')"

step "4. docker compose restart api: the deposit is still there (reloaded from the CSV)"
docker compose restart api >/dev/null
docker compose up -d --wait api >/dev/null
expect 200 "the deposit, after the restart" GET "/transactions/$deposit_id" "$ian"

step "5. backup.sh once: a dump without password hashes"
docker compose exec -T backup /ops/backup.sh --once
dump="$(ls "$DATA_DIR"/backups/kinder-ledger-????-??-??.sql | sort | tail -1)"
[[ -s "$dump" && -s "${dump%.sql}-users.csv" ]] || fail "dump files missing"
ok "$(basename "$dump") and $(basename "${dump%.sql}-users.csv")"
if grep -lE '\$2[aby]\$' "$DATA_DIR"/backups/*; then fail "a password hash is in the backups"; fi
ok "no \$2a\$/\$2b\$/\$2y\$ in the backups"

step "6. down -v, restore into a fresh volume, up"
docker compose down -v
docker compose up -d --wait db
ops/restore.sh
docker compose up -d --wait
expect 401 "connor can't sign in (no password after a restore)" POST /auth/login "" '{"username":"connor","password":"connor-temp-1"}'
token="$(login ian "$admin_initial")"
ok "ian signs in with ADMIN_INITIAL_PASSWORD"
[[ "$(req POST /auth/password "$token" "{\"currentPassword\":\"$admin_initial\",\"newPassword\":\"$admin_pass\"}")" == 200 ]] || fail "change ian's password"
ian="$(body .token)"
req GET /users "$ian" >/dev/null
[[ "$(body 'length')" == 9 ]] || fail "expected 9 users"
[[ "$(body '[.[] | select(.hasPassword and .username != "ian")] | length')" == 0 ]] || fail "a restored user has a password"
ok "9 users back; only ian has a password"
req GET "/children/kathleen-bouchard/overrides?from=$sunday&to=$sunday" "$ian" >/dev/null
[[ "$(body '.[0].reason')" == "smoke test" ]] || fail "override not restored"
ok "withholding override for $sunday restored"
req GET "/audit-events?action=create" "$ian" >/dev/null
[[ "$(body "[.[] | select(.txnId == \"$deposit_id\")] | length")" == 1 ]] || fail "audit trail not restored"
ok "edit history restored (create $deposit_id)"
req GET /balances "$ian" >/dev/null
[[ "$(body '[.accounts[] | "\(.owner) \(.type) \(.balance)"] | join(", ")')" == "$balances_before" ]] || fail "balances changed: $balances_before"
ok "ledger intact from the CSV: $balances_before"
expect 204 "new temporary password for connor" POST /users/connor/password "$ian" '{"temporaryPassword":"connor-temp-2"}'
login connor connor-temp-2 >/dev/null && ok "connor signs in again"

step "7. only HTTPS is reachable from the LAN (D-83)"
headers="$(curl -s -D - -o /dev/null --max-time 5 --cacert "$ca" "https://$ip:$https_port/login")"
[[ "$(head -1 <<< "$headers")" == *" 200"* ]] || fail "https://$ip:$https_port/login: $(head -1 <<< "$headers")"
ok "https://$ip:$https_port/login, certificate valid for $ip (200)"
grep -qi '^set-cookie: JSESSIONID=.*; Secure' <<< "$headers" || fail "session cookie over HTTPS isn't Secure"
ok "session cookie is Secure over HTTPS"
location="$(curl -s -o /dev/null -w '%{redirect_url}' --max-time 5 "http://$ip:$http_port/login")"
[[ "$location" == "https://$ip/login" ]] || fail "http://$ip:$http_port/login redirects to '$location'"
ok "http://$ip:$http_port/login redirects to $location"
curl -s --max-time 5 "http://$ip:$http_port/kinder-ledger-ca.crt" | cmp -s - "$ca" || fail "root certificate download"
ok "http://$ip:$http_port/kinder-ledger-ca.crt serves the root certificate"
for port in "$ui_port" "$api_port" "$db_port"; do
  rc=0; curl -s -o /dev/null --max-time 5 "http://$ip:$port/" || rc=$?
  [[ "$rc" == 7 ]] || fail "$ip:$port answers from the LAN (curl exit $rc); it must be localhost only"
  ok "$ip:$port refused"
done
