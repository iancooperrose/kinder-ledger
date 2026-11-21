#!/usr/bin/env bash
# Builds the four images locally, tagged ghcr.io/$GHCR_OWNER/kinder-ledger-<svc>:TAG (default owner: local).
#
#   ops/build-images.sh [TAG]     # TAG defaults to "dev"
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
tag="${1:-dev}"
owner="${GHCR_OWNER:-local}"
cd "$root"

./gradlew -q :ledger-api:bootJar :ledger-ui:bootJar
# A throwaway project name and no .env: this can never touch a running stack.
COMPOSE_PROJECT_NAME=kl-build GHCR_OWNER="$owner" KL_VERSION="$tag" POSTGRES_PASSWORD=unused JWT_SECRET=unused \
  docker compose --env-file /dev/null -f compose.yaml -f compose.build.yaml build
for s in api ui proxy backup; do echo "ghcr.io/$owner/kinder-ledger-$s:$tag"; done
