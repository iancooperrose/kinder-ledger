#!/usr/bin/env bash
# Full-stack smoke test (plan Phase 9 gate). Exits 0 only if every step passes.
#
#   ops/smoke.sh                   # builds the images locally (ops/build-images.sh smoke) and tests them
#   ops/smoke.sh --images TAG      # tests existing images ghcr.io/$GHCR_OWNER/kinder-ledger-*:TAG
#                                  # (pulled first, unless GHCR_OWNER is "local" or unset)
#   KEEP_SMOKE=1 keeps the throwaway stack and temp dir for a look afterwards.
#
# Runs a separate compose project, "kinder-ledger-smoke", with its own ports, env file and a temp data
# repo made from the frozen seed. It never reads .env and never touches ./data or the real database,
# so step 6's `down -v` only deletes the smoke volume.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"

tmp="$(mktemp -d "${TMPDIR:-/tmp}/kl-smoke.XXXXXX")"
tmp="$(cd "$tmp" && pwd -P)"
# Required: the db container_name in compose.yaml interpolates it.
export COMPOSE_PROJECT_NAME=kinder-ledger-smoke
DATA_DIR="$tmp/data"
dc() { docker compose --env-file "$tmp/env" -f "$root/compose.yaml" "$@"; }

images=""
case "${1:-}" in
  "") ;;
  --images) images="${2:?usage: ops/smoke.sh [--images TAG]}" ;;
  *) echo "usage: ops/smoke.sh [--images TAG]" >&2; exit 2 ;;
esac
GHCR_OWNER="${GHCR_OWNER:-local}"
if [[ -z "$images" ]]; then
  GHCR_OWNER=local ops/build-images.sh smoke
  GHCR_OWNER=local
  tag=smoke
else
  tag="$images"
fi
ui_port="${SMOKE_UI_PORT:-18080}"
api_port="${SMOKE_API_PORT:-18081}"
db_port="${SMOKE_DB_PORT:-15434}"
port="${SMOKE_HTTPS_PORT:-18050}"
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
GHCR_OWNER=$GHCR_OWNER
KL_VERSION=$tag
TLS_MODE=local
HTTPS_PORT=$port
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
    echo "kept: project $COMPOSE_PROJECT_NAME, $tmp (docker compose down -v with COMPOSE_PROJECT_NAME=$COMPOSE_PROJECT_NAME and --env-file $tmp/env to clean up)"
  else
    dc down -v --remove-orphans >/dev/null 2>&1 || true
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

step "0. throwaway data repo from the frozen seed (api init)"
mkdir -p "$tmp/data" "$tmp/caddy"
if [[ "$(uname -s)" == Linux ]]; then # the images run as uid 10001
  if [[ "$(id -u)" == 0 ]]; then chown -R 10001:10001 "$tmp/data" "$tmp/caddy"; else sudo chown -R 10001:10001 "$tmp/data" "$tmp/caddy"; fi
fi
if [[ -n "$images" && "$GHCR_OWNER" != local ]]; then dc pull; fi
dc run --rm --no-deps -T api init --seed - < "${SMOKE_SEED:-$root/wip/export/kinder-ledger.csv}"

step "1. docker compose up -d --wait: every service healthy, non-root, memory-limited"
dc up -d --wait
dc ps --format '  {{.Service}}: {{.Status}}'
for svc in api ui proxy backup; do
  [[ "$(dc exec -T "$svc" id -u | tr -d '\r')" == 10001 ]] || fail "$svc doesn't run as uid 10001"
done
ok "api, ui, proxy and backup run as uid 10001"
[[ "$(docker inspect -f '{{.HostConfig.Memory}}' "$(dc ps -q api)")" == 805306368 ]] || fail "api memory limit isn't 768m"
ok "api memory limit is 768m"
docker stats --no-stream --format '  {{.Name}}: {{.MemUsage}}' $(dc ps -q)
[[ "$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$ui_port/login")" == 200 ]] || fail "UI /login"
ok "UI /login on localhost (200)"
ca="$tmp/caddy/caddy/pki/authorities/local/root.crt"
[[ "$(curl -s -o /dev/null -w '%{http_code}' --cacert "$ca" "https://localhost:$port/login")" == 200 ]] || fail "https://localhost /login"
ok "https://localhost:$port/login, certificate checked against the local CA (200)"
dc exec -T proxy export-ca --pem | cmp -s - "$ca" || fail "export-ca --pem differs from the root certificate"
ok "export-ca --pem prints the root certificate"

step "2. ian signs in, changes the initial password, sets a temporary password for connor"
token="$(login ian "$admin_initial")"
[[ "$(req POST /auth/password "$token" "{\"currentPassword\":\"$admin_initial\",\"newPassword\":\"$admin_pass\"}")" == 200 ]] || fail "change ian's password"
ian="$(body .token)"
ok "ian's password changed"
expect 204 "temporary password for connor" POST /users/connor/password "$ian" '{"temporaryPassword":"connor-temp-1"}'
login connor connor-temp-1 >/dev/null && ok "connor signs in with the temporary password"
expect 401 "connor's single-use password works once" POST /auth/login "" '{"username":"connor","password":"connor-temp-1"}'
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
dc restart api >/dev/null
dc up -d --wait api >/dev/null
expect 200 "the deposit, after the restart" GET "/transactions/$deposit_id" "$ian"

step "5. backup.sh once: a dump without password hashes"
dc exec -T backup /ops/backup.sh --once
dump="$(ls "$DATA_DIR"/backups/kinder-ledger-????-??-??.sql | sort | tail -1)"
[[ -s "$dump" && -s "${dump%.sql}-users.csv" ]] || fail "dump files missing"
ok "$(basename "$dump") and $(basename "${dump%.sql}-users.csv")"
if grep -lE '\$2[aby]\$' "$DATA_DIR"/backups/*; then fail "a password hash is in the backups"; fi
ok "no \$2a\$/\$2b\$/\$2y\$ in the backups"

step "6. down -v, restore into a fresh volume, up"
if dc run --rm -T backup restore; then fail "restore ran while the api was connected; it must refuse"; fi
ok "restore refuses while the api is connected"
dc down -v
dc up -d --wait db
dc run --rm -T backup restore
dc up -d --wait
expect 401 "connor can't sign in (no password after a restore)" POST /auth/login "" '{"username":"connor","password":"connor-temp-1"}'
token="$(login ian "$admin_initial")"
ok "ian signs in with ADMIN_INITIAL_PASSWORD"
[[ "$(req POST /auth/password "$token" "{\"currentPassword\":\"$admin_initial\",\"newPassword\":\"$admin_pass\"}")" == 200 ]] || fail "change ian's password"
ian="$(body .token)"
req GET /users "$ian" >/dev/null
[[ "$(body 'length')" == 11 ]] || fail "expected 11 users"
[[ "$(body '[.[] | select(.hasPassword and .username != "ian")] | length')" == 0 ]] || fail "a restored user has a password"
ok "11 users back; only ian has a password"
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
headers="$(curl -s -D - -o /dev/null --max-time 5 --cacert "$ca" "https://$ip:$port/login")"
[[ "$(head -1 <<< "$headers")" == *" 200"* ]] || fail "https://$ip:$port/login: $(head -1 <<< "$headers")"
ok "https://$ip:$port/login, certificate valid for $ip (200)"
grep -qi '^set-cookie: JSESSIONID=.*; Secure' <<< "$headers" || fail "session cookie over HTTPS isn't Secure"
ok "session cookie is Secure over HTTPS"
location="$(curl -s -o /dev/null -w '%{redirect_url}' --max-time 5 "http://$ip:$port/login")"
[[ "$location" == "https://$ip:$port/login" ]] || fail "http://$ip:$port/login redirects to '$location'"
ok "http://$ip:$port/login redirects to $location (same port)"
curl -s --max-time 5 --cacert "$ca" "https://$ip:$port/kinder-ledger-ca.crt" | cmp -s - "$ca" || fail "root certificate download"
ok "https://$ip:$port/kinder-ledger-ca.crt serves the root certificate"
for p in "$ui_port" "$api_port" "$db_port"; do
  rc=0; curl -s -o /dev/null --max-time 5 "http://$ip:$p/" || rc=$?
  [[ "$rc" == 7 ]] || fail "$ip:$p answers from the LAN (curl exit $rc); it must be localhost only"
  ok "$ip:$p refused"
done
exposed="$(docker ps --filter "label=com.docker.compose.project=$COMPOSE_PROJECT_NAME" --format '{{.Ports}}' | tr ',' '\n' \
  | grep -- '->' | grep -v '127.0.0.1:' | sed -E 's/^ *[^:]*:([0-9]+)->.*/\1/' | sort -u | tr '\n' ' ')"
[[ "$exposed" == "$port " ]] || fail "published beyond localhost: '$exposed' (want only $port)"
ok "the only port not bound to 127.0.0.1 is $port"
