#!/bin/sh
# daily: nightly loop; once: one backup now; restore [file]: restore into an empty database.
case "${1:-daily}" in
  daily) exec /ops/backup.sh ;;
  once) exec /ops/backup.sh --once ;;
  restore) shift; exec /ops/restore.sh "$@" ;;
  *) exec "$@" ;;
esac
