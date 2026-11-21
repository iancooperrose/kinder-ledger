#!/usr/bin/env bash
# Restores a nightly backup into a fresh, empty database (plan Phase 9, D-58, D-77).
# Runs INSIDE the backup container with the PG* env set; no docker calls.
#
#   docker compose down -v                       # or: a new machine, a lost volume
#   docker compose up -d --wait db               # the database only: the API must not start first
#   docker compose run --rm backup restore [FILE]  # default: the newest /backups/kinder-ledger-YYYY-MM-DD.sql
#   docker compose up -d --wait
#
# FILE may be a bare name or a relative path (both resolved under /backups) or an absolute path.
#
# Brings back withholding, the edit history, settings and system events. Ledger rows aren't in the
# backup: the API reloads them from kinder-ledger.csv when it starts. Users come back with no
# password and must_change_password = true; ian's password is set from ADMIN_INITIAL_PASSWORD at the
# next API start, and ian then issues temporary passwords to everyone else.
#
# Why "empty" and "nothing connected": an API started on an empty database would run catch-up without
# the withholding overrides that are still in the backup, and post full allowances for withheld weeks.
set -euo pipefail

dir=/backups
marker='-- kinder-ledger: post-data'

if [[ $# -ge 1 && -n "$1" ]]; then
  sql="$1"
  [[ "$sql" = /* ]] || sql="$dir/$sql"
else
  sql="$(ls "$dir"/kinder-ledger-????-??-??.sql 2>/dev/null | sort | tail -1 || true)"
fi
if [[ -z "$sql" || ! -f "$sql" ]]; then
  echo "no backup found in $dir${1:+ (looked for $sql)}" >&2
  exit 1
fi
users="${sql%.sql}-users.csv"
if [[ ! -f "$users" ]]; then
  echo "users file missing: $users" >&2
  exit 1
fi
if ! grep -qxF -- "$marker" "$sql"; then
  echo "not a kinder-ledger backup (no post-data marker): $sql" >&2
  exit 1
fi

psql() { command psql -X -q -v ON_ERROR_STOP=1 "$@"; }

others="$(psql -tA -c "select count(*) from pg_stat_activity where datname = current_database() and backend_type = 'client backend' and pid <> pg_backend_pid()")"
if [[ "$others" != "0" ]]; then
  echo "refusing: something is connected (the api?). Stop it first: docker compose stop ui api" >&2
  exit 1
fi
tables="$(psql -tA -c "select count(*) from pg_tables where schemaname = 'public'")"
if [[ "$tables" != "0" ]]; then
  echo "refusing: the database isn't empty ($tables tables). Restore only into a fresh volume:" >&2
  echo "  docker compose down -v && docker compose up -d --wait db" >&2
  exit 1
fi

echo "restoring $(basename "$sql") and $(basename "$users")"
# 1. Schema and data (everything but ledger rows and users).
awk -v m="$marker" '$0 == m { exit } { print }' "$sql" | psql
# 2. Users, before the foreign keys that reference them. Nobody has a password (D-58).
{
  echo "copy app_user (username, role, owner_id, enabled) from stdin with (format csv, header true);"
  cat "$users"
  echo '\.'
  echo "update app_user set password_hash = null, must_change_password = true, token_version = token_version + 1;"
} | psql
# 3. Indexes, keys and constraints.
awk -v m="$marker" 'found { print } $0 == m { found = 1 }' "$sql" | psql

psql -tA -c "insert into system_event (kind, outcome, message) values ('backup', 'ok', 'restored from $(basename "$sql")')" >/dev/null
psql -tA -F ' ' -c "select 'users', count(*) from app_user
                    union all select 'overrides', count(*) from allowance_override
                    union all select 'audit events', count(*) from audit_event" | sed 's/^/  /'
echo "done. Start the stack (docker compose up -d --wait); ian signs in with ADMIN_INITIAL_PASSWORD."
