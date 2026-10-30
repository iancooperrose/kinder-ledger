#!/usr/bin/env bash
# Backup container entrypoint (plan Phase 9, D-58). Runs in the postgres:18 image, with PG* env set.
#
#   backup.sh          dump every day at $BACKUP_AT (container time zone), forever
#   backup.sh --once   dump now and exit (ops/smoke.sh)
#
# Writes to $BACKUP_DIR (the data repo's backups/; the API commits it at 02:30):
#   kinder-ledger-YYYY-MM-DD.sql        everything except ledger rows (rebuilt from the CSV) and users
#   kinder-ledger-YYYY-MM-DD-users.csv  username, role, owner_id, enabled: no password hashes, ever
# The .sql is pre-data + data, a "post-data" marker line, then post-data (indexes, keys), so
# ops/restore.sh can load the users before the foreign keys that point at them.
# Dumps older than $BACKUP_KEEP_DAYS days (by the date in the name) are deleted.
set -euo pipefail

out="${BACKUP_DIR:-/backups}"
at="${BACKUP_AT:-02:15}"
keep="${BACKUP_KEEP_DAYS:-30}"
marker='-- kinder-ledger: post-data'

event() { # outcome message: shown on the admin status page
  # psql only substitutes :'variables' in script input, not in -c.
  psql -X -q -v ON_ERROR_STOP=1 -v outcome="$1" -v message="$2" >/dev/null \
    <<< "insert into system_event (kind, outcome, message) values ('backup', :'outcome', :'message');" || true
}

dump() {
  local day sql users
  day="$(date +%F)"
  sql="$out/kinder-ledger-$day.sql"
  users="$out/kinder-ledger-$day-users.csv"
  tmp="$(mktemp "$out/.dump.XXXXXX")"
  trap 'rm -f "$tmp" "$tmp.users"' EXIT # no half-written dump left behind if a step fails
  {
    pg_dump --no-owner --no-privileges --section=pre-data
    pg_dump --no-owner --no-privileges --section=data \
      --exclude-table-data=ledger_transaction --exclude-table-data=app_user
    echo "$marker"
    pg_dump --no-owner --no-privileges --section=post-data
  } > "$tmp"
  psql -X -q -v ON_ERROR_STOP=1 \
    -c "\\copy (select username, role, owner_id, enabled from app_user order by username) to stdout with csv header" > "$tmp.users"
  # Belt and braces for D-58: a bcrypt hash must never reach a backup.
  if grep -qE '\$2[aby]\$' "$tmp" "$tmp.users"; then
    rm -f "$tmp" "$tmp.users"
    echo "backup refused: a password hash was found in the dump" >&2
    event failed "backup refused: a password hash was found in the dump"
    return 1
  fi
  mv "$tmp" "$sql"
  mv "$tmp.users" "$users"
  prune
  echo "backup written: $sql ($(wc -c < "$sql") bytes), $users"
  event ok "dumped $(basename "$sql") and $(basename "$users")"
}

prune() {
  local cutoff f day
  cutoff="$(date -d "-$keep days" +%F)"
  for f in "$out"/kinder-ledger-*; do
    [[ -e "$f" ]] || continue
    day="$(basename "$f" | grep -oE '[0-9]{4}-[0-9]{2}-[0-9]{2}' | head -1 || true)"
    if [[ -n "$day" && "$day" < "$cutoff" ]]; then
      rm -f "$f"
      echo "pruned $f"
    fi
  done
}

mkdir -p "$out"
if [[ "${1:-}" == "--once" ]]; then
  dump
  exit
fi

echo "backup: daily at $at ($(date +%Z)), keeping $keep days, into $out"
while true; do
  now="$(date +%s)"
  next="$(date -d "today $at" +%s)"
  (( next > now )) || next="$(date -d "tomorrow $at" +%s)"
  sleep $(( next - now ))
  # A separate process, so `set -e` applies inside the dump (it's ignored in an `if`).
  if ! "$0" --once; then
    echo "backup failed" >&2
    event failed "backup failed; see docker compose logs backup"
  fi
done
