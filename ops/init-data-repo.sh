#!/usr/bin/env bash
# Creates the data repo (D-41): a separate git repo holding the source-of-truth ledger CSV.
#
#   ops/init-data-repo.sh [DATA_DIR] [SEED_CSV]
#
# Defaults: DATA_DIR=./data, SEED_CSV=wip/export/kinder-ledger.csv (frozen seed, D-56).
# Refuses to touch an existing data repo or ledger, so it can never overwrite the source of truth (R-20).
# The API converts the seed to CSV v2 on its first start (plan §2).
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
data_dir="${1:-$root/data}"
seed="${2:-$root/wip/export/kinder-ledger.csv}"
ledger="kinder-ledger.csv"

if [[ -e "$data_dir/.git" ]]; then
  echo "refusing: $data_dir/.git already exists; the data repo is the source of truth (R-20)" >&2
  exit 1
fi
if [[ -e "$data_dir/$ledger" ]]; then
  echo "refusing: $data_dir/$ledger already exists (R-20)" >&2
  exit 1
fi
if [[ ! -f "$seed" ]]; then
  echo "seed not found: $seed" >&2
  exit 1
fi

mkdir -p "$data_dir/backups"
git -C "$data_dir" init -q -b main
cp "$seed" "$data_dir/$ledger"
# The ledger uses CRLF (RFC 4180); never let git rewrite line endings.
printf '*.csv -text\n*.sql -text\n' > "$data_dir/.gitattributes"
touch "$data_dir/backups/.gitkeep"

git -C "$data_dir" add .gitattributes "$ledger" backups/.gitkeep
git -C "$data_dir" \
  -c user.name="${GIT_AUTHOR_NAME:-$(git config user.name || echo kinder-ledger)}" \
  -c user.email="${GIT_AUTHOR_EMAIL:-$(git config user.email || echo kinder-ledger@localhost)}" \
  commit -q -m "seed from spreadsheet export (cutoff 2026-10-03)"

rows=$(($(wc -l < "$data_dir/$ledger") - 1))
echo "data repo created at $data_dir ($rows rows, commit $(git -C "$data_dir" rev-parse --short HEAD))"
