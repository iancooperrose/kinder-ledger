# v1.1.0 Phase 1 — Task Plan (local build)

From `kinder-ledger-1.1-plan.md` §3, §4.1 and §6 Phase 1, and decisions D-84 to D-103. The owner prerequisites P-1 to P-6 aren't done yet, so this round covers only what can be built and verified **on the Mac (arm64)**. Publishing to GHCR, the install on the server (Mac mini, D-108) and the move from the Mac are in the handoff list (§H).

## Rule 0: don't disturb the live Mac stack
The live stack runs as compose project `kinder-ledger` (containers `kinder-ledger-{db,api,ui,proxy,backup}`), using `./data` and `certs/caddy`. It **bind-mounts `./ops/Caddyfile`, `./ops/backup.sh` and `./ops/empty`** from the working tree.
- **Never** run `docker compose up/down/restart/run` in the repo root without a throwaway `COMPOSE_PROJECT_NAME` and an explicit `--env-file`.
- **Don't edit, move or delete** `ops/Caddyfile`, `ops/backup.sh`, `ops/empty`, `ops/restore.sh`, `ops/export-ca.sh` or `ops/init-data-repo.sh`. They stay frozen until the Mac is retired (H-9).
- Never touch `./data`, `certs/` or the root `.env`.

## WP1 — Jars, runtime-only API and UI images, `api init`
1. `build.gradle.kts`: `version = "1.1.0-SNAPSHOT"`.
2. `ledger-api/build.gradle.kts` and `ledger-ui/build.gradle.kts`: `tasks.bootJar { archiveFileName.set("ledger-api.jar") }` (UI: `ledger-ui.jar`), and `tasks.jar { enabled = false }`.
3. `ledger-api/Dockerfile`, rewritten as a single stage:
   - `FROM eclipse-temurin:25-jre`, `ENV TZ=America/New_York`;
   - apt install `curl`, then `groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid 10001 --create-home --shell /usr/sbin/nologin app`;
   - `COPY build/libs/ledger-api.jar /app/app.jar`, then `USER 10001:10001`, `WORKDIR /home/app`, `EXPOSE 8081`;
   - keep the current HEALTHCHECK;
   - `ENTRYPOINT ["java","-XX:MaxRAMPercentage=75","-jar","/app/app.jar"]`.

   `ledger-ui/Dockerfile` is the same, with `ledger-ui.jar`, port 8080 and its current health check.
4. `ledger-api/.dockerignore` and `ledger-ui/.dockerignore`: `*` plus `!build/libs/<jar>`. The build context is the module folder. Delete the root `.dockerignore`.
5. New `ledger-api/src/main/kotlin/kinderledger/api/ops/InitDataRepo.kt`, plain Kotlin with no Spring:
   - Usage: `init --seed <path|-> | --empty`. The data dir is `LEDGER_DATA_DIR` or `/data`. Exit codes: 0 ok, 1 refused or invalid, 2 usage.
   - Refusals (R-20), worded like `ops/init-data-repo.sh`: `<dir>/.git` exists, or `<dir>/kinder-ledger.csv` exists.
   - `--seed` reads the bytes (from stdin for `-`) and validates them with `CsvLedgerCodec.read`. It accepts V1 or V2; on `LedgerFormatException` it prints the errors and exits 1. It writes the bytes **unchanged**, CRLF kept.
   - `--empty` writes `CsvLedgerCodec.write(emptyList())`.
   - It creates `backups/.gitkeep` and `.gitattributes` (`*.csv -text\n*.sql -text\n`).
   - JGit: `Git.init().setDirectory(dir).setInitialBranch("main")`, add all three files, and commit with the `DataRepo.API_IDENT` identity. Message: `seed from <file name> (<n> rows)`, `seed from stdin (<n> rows)` or `empty ledger`.
   - It prints `data repo created at <dir> (<n> rows, commit <short>)`.
6. `LedgerApiApplication.kt` `main`: if `args.firstOrNull() == "init"`, call `exitProcess(InitDataRepo.run(args.drop(1), …))` before `runApplication`.
7. Test `ledger-api/src/test/kotlin/kinderledger/api/ops/InitDataRepoTest.kt`:
   - the seed bytes are identical after init, with one commit on `main`;
   - it refuses an existing `.git` or csv;
   - `--empty` gives a header-only V2 file;
   - a bad header gives exit 1 and leaves no `.git`;
   - no arguments gives exit 2.

**Verify WP1:**
```
./gradlew check
./gradlew :ledger-api:bootJar :ledger-ui:bootJar && ls ledger-api/build/libs ledger-ui/build/libs   # exactly one jar each
docker build -t kl-wp1-api ledger-api && docker build -t kl-wp1-ui ledger-ui
d=$(mktemp -d); docker run --rm -i -v "$d:/data" kl-wp1-api init --seed - < wip/export/kinder-ledger.csv && git -C "$d" log --oneline
docker run --rm -i -v "$d:/data" kl-wp1-api init --empty; echo "exit $? (want 1)"; docker run --rm --entrypoint id kl-wp1-api -u   # 10001
```

## WP2 — Proxy and backup images
8. New `ledger-proxy/Dockerfile`:
   - **Stage 1:** `FROM --platform=$BUILDPLATFORM caddy:<2.x>-builder AS build`, `ARG TARGETOS TARGETARCH`, then `RUN GOOS=$TARGETOS GOARCH=$TARGETARCH xcaddy build --with github.com/caddy-dns/cloudflare --output /out/caddy`.
   - **Stage 2:** `FROM caddy:<same 2.x>`, then:
     - `apk add --no-cache openssl`;
     - `addgroup -S -g 10001 app && adduser -S -D -H -u 10001 -G app app`;
     - `mkdir -p /config/caddy /data/caddy && chown -R 10001:10001 /config /data`.
   - Copy in:
     - `/out/caddy` → `/usr/bin/caddy`;
     - `Caddyfile`, `tls-local.caddy` and `tls-cloudflare.caddy` → `/etc/caddy/`;
     - `export-ca.sh` → `/usr/local/bin/export-ca`, with mode 755.
   - `ENV TLS_MODE=local`, `USER 10001:10001`, `EXPOSE 8443`; keep the base CMD.
   - Pin both stages to the same 2.x minor.
9. New `ledger-proxy/Caddyfile`:
   - Global block:
     - `admin off`, `skip_install_trust`, `https_port 8443`, `auto_https disable_redirects`;
     - `default_sni {$DEFAULT_SNI:localhost}`;
     - `import /etc/caddy/tls-{$TLS_MODE:local}.caddy`;
     - `servers :8443 { listener_wrappers { http_redirect` / `tls } }`, so plain HTTP sent to the HTTPS port is redirected.
   - Site block `{$SITE_ADDRESSES:localhost}`:
     - `encode gzip`;
     - `handle /kinder-ledger-ca.crt`: the same root/rewrite/header/file_server lines as today's `ops/Caddyfile`;
     - `handle { reverse_proxy ui:8080 }`.
   - There's no `http://` block.
   - Snippets:
     - `tls-local.caddy` = `local_certs`;
     - `tls-cloudflare.caddy` (a stub; Phase 6 tests it) = `email {$ACME_EMAIL}` and `acme_dns cloudflare {env.CLOUDFLARE_API_TOKEN}`.
   - An unknown `TLS_MODE` fails at startup, which is intended.
10. New `ledger-proxy/export-ca.sh` (`/bin/sh`):
    - Source: `/data/caddy/pki/authorities/local/root.crt`. If it's missing, exit 1 with "start the proxy first".
    - `--pem` prints only the PEM.
    - Otherwise it prints the SHA-256 fingerprint and the expiry, then per-device steps:
      - phone: `https://<DEFAULT_SNI>:${HTTPS_PORT:-8050}/kinder-ledger-ca.crt`, accept the warning once, then check the fingerprint;
      - Mac: `docker compose exec -T proxy export-ca --pem > kinder-ledger-ca.crt`.
11. `ledger-backup/backup.sh`: a **byte-identical copy** of `ops/backup.sh`.
12. `ledger-backup/restore.sh` (bash) runs **inside** the container with the PG* env and makes no docker calls.
    - **Argument:** an optional file. A bare name or relative path resolves under `/backups`. The default is the newest `/backups/kinder-ledger-????-??-??.sql`.
    - **Checks kept from `ops/restore.sh`:**
      - the backup is missing;
      - the users CSV is missing;
      - the marker is missing.
    - **D-77 refusals:**
      - Another client is connected. Test that `pg_stat_activity` has no other `client backend` row for `current_database()`; otherwise print "refusing: something is connected (the api?). Stop it first: docker compose stop ui api".
      - The database isn't empty: the public table count is above 0. Point to `docker compose down -v && docker compose up -d --wait db`.
    - **Unchanged:** the load steps, the `system_event` insert and the counts, run with `psql -X -q -v ON_ERROR_STOP=1`.
13. `ledger-backup/entrypoint.sh`:
    - `daily` → `exec /ops/backup.sh`;
    - `once` → `exec /ops/backup.sh --once`;
    - `restore` → `shift; exec /ops/restore.sh "$@"`;
    - anything else → `exec "$@"`.
14. `ledger-backup/Dockerfile`:
    - `FROM postgres:18`, plus the uid/gid 10001 user;
    - `COPY --chmod=755 backup.sh restore.sh entrypoint.sh /ops/`, then `USER 10001:10001`;
    - `ENTRYPOINT ["/ops/entrypoint.sh"]`, `CMD ["daily"]`.

**Verify WP2:**
```
docker build -t kl-wp2-proxy ledger-proxy && docker build -t kl-wp2-backup ledger-backup
docker run --rm kl-wp2-proxy caddy list-modules | grep dns.providers.cloudflare
docker run --rm -e SITE_ADDRESSES=localhost kl-wp2-proxy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
docker run --rm -e TLS_MODE=cloudflare -e SITE_ADDRESSES=kinder.example.com -e ACME_EMAIL=a@b.c -e CLOUDFLARE_API_TOKEN=x kl-wp2-proxy caddy validate --config /etc/caddy/Caddyfile --adapter caddyfile
cmp ops/backup.sh ledger-backup/backup.sh && docker run --rm --entrypoint id kl-wp2-backup -u   # 10001
```

## WP3 — Compose, `.env.example`, build helper
15. Rewrite `compose.yaml` to use images only. Keep `name: kinder-ledger`, the `x-tz` anchor and the db service: its `container_name`, healthcheck and `127.0.0.1` port.
    - **Images:** `image: ghcr.io/${GHCR_OWNER:?set GHCR_OWNER in .env}/kinder-ledger-<svc>:${KL_VERSION:-1.1.0}` for api, ui, proxy and backup. There are no `build:` keys.
    - **Memory:** `mem_limit` is db 512m, api 768m, ui 512m, proxy 128m, backup 256m.
    - **api:**
      - same environment as today;
      - volume `${DATA_DIR:-./data}:/data`;
      - key files `${DATA_REPO_SSH_KEY:-/dev/null}:/run/secrets/data_repo_key:ro`, and the same for known_hosts. `DataRepo` treats a file that's blank or not regular as "none". If Docker Desktop rejects `/dev/null`, use `${DATA_DIR:-./data}/backups/.gitkeep` instead.
    - **proxy:**
      - environment: `SITE_ADDRESSES`, `DEFAULT_SNI`, `TLS_MODE: ${TLS_MODE:-local}`, `HTTPS_PORT: ${HTTPS_PORT:-8050}`, and `ACME_EMAIL`/`CLOUDFLARE_API_TOKEN` defaulting to empty;
      - the only port is `"0.0.0.0:${HTTPS_PORT:-8050}:8443"`;
      - volume `${CADDY_DIR:-./caddy}:/data`, and no Caddyfile mount.
    - **backup:** same environment as today, with no `entrypoint:` override and no ops mount. Volume `${DATA_DIR:-./data}/backups:/backups`.
    - **Header comment:** rewrite it for the image install, and mention `compose.build.yaml`.
16. New `compose.build.yaml`, with only `build: { context: ledger-<svc> }` for each of the four services. It must use no new compose features (R-1.1-02).
17. New `ops/build-images.sh [TAG]` (default `dev`):
    - runs `./gradlew -q :ledger-api:bootJar :ledger-ui:bootJar`;
    - then `COMPOSE_PROJECT_NAME=kl-build GHCR_OWNER=${GHCR_OWNER:-local} KL_VERSION=$TAG POSTGRES_PASSWORD=unused JWT_SECRET=unused docker compose --env-file /dev/null -f compose.yaml -f compose.build.yaml build`;
    - prints the four image refs.
18. `.env.example`:
    - add `GHCR_OWNER=` (lowercase GitHub owner), `KL_VERSION=1.1.0`, `TLS_MODE=local`, and commented `ACME_EMAIL`/`CLOUDFLARE_API_TOKEN` (Phase 6);
    - set the `SITE_ADDRESSES`/`DEFAULT_SNI` examples to `<server>, <ip>, localhost`;
    - optional overrides: `HTTPS_PORT=8050`, `CADDY_DIR=./caddy`, `DATA_DIR=./data`;
    - remove `HTTP_PORT`.
19. `.gitignore`: add `caddy/` and `secrets/`.

**Verify WP3:**
```
COMPOSE_PROJECT_NAME=kl-lint GHCR_OWNER=x POSTGRES_PASSWORD=x JWT_SECRET=x docker compose --env-file /dev/null -f compose.yaml config -q
COMPOSE_PROJECT_NAME=kl-lint GHCR_OWNER=x POSTGRES_PASSWORD=x JWT_SECRET=x docker compose --env-file /dev/null -f compose.yaml config | grep -c 'build:'   # 0
ops/build-images.sh 1.1.0-local && docker image ls 'ghcr.io/local/*'   # 4 images
```

## WP4 — Smoke and E2E against the images
20. `ops/smoke.sh [--images TAG]`.
    - **Modes:**
      - With no flag, it runs `ops/build-images.sh smoke` and uses TAG=`smoke` with `GHCR_OWNER=local`.
      - With `--images TAG`, it runs `dc pull`, unless `GHCR_OWNER` is `local`.
    - **One compose path:** `dc() { docker compose --env-file "$tmp/env" -f "$root/compose.yaml" "$@"; }`. Keep `export COMPOSE_PROJECT_NAME=kinder-ledger-smoke`; it's required because `container_name` interpolates it. Remove `COMPOSE_ENV_FILES`.
    - **Env file:** add `GHCR_OWNER`, `KL_VERSION=$tag`, `TLS_MODE=local` and `HTTPS_PORT=${SMOKE_HTTPS_PORT:-18050}`. Drop `HTTP_PORT`.
    - **Step 0:**
      - `mkdir -p "$tmp/data" "$tmp/caddy"`;
      - on Linux, `chown -R 10001:10001` both (with sudo if not root);
      - `dc run --rm --no-deps -T api init --seed - < "${SMOKE_SEED:-wip/export/kinder-ledger.csv}"`.
    - **Step 1:**
      - `dc up -d --wait`, with no `--build`;
      - `id -u` is 10001 in api, ui, proxy and backup;
      - the api container's `HostConfig.Memory` is 805306368;
      - `dc exec -T proxy export-ca --pem | cmp - "$ca"`;
      - print `docker stats --no-stream` for information.
    - **Steps 5 and 6:**
      - first, `dc run --rm -T backup restore` must FAIL, because the api is connected;
      - then `dc down -v`, `dc up -d --wait db`, `dc run --rm -T backup restore`, `dc up -d --wait`;
      - `ops/restore.sh` is no longer used.
    - **Step 7:**
      - `https://$ip:$port/login` gives 200 and a `Secure` cookie;
      - `http://$ip:$port/login` redirects to `https://$ip:$port/login` (same-port redirect);
      - `curl --cacert "$ca" https://$ip:$port/kinder-ledger-ca.crt` matches `$ca`;
      - the ui, api and db ports are refused from the LAN;
      - the only published port not bound to 127.0.0.1 is `$port`.
    - Update the header comment and the `KEEP_SMOKE` message.
21. `e2e/src/test/kotlin/kinderledger/e2e/E2eStack.kt`:
    - **Images:** `E2E_IMAGES` (tag) and `GHCR_OWNER` (default `local`). If `E2E_IMAGES` isn't set, run `ops/build-images.sh e2e`.
    - **Env file:** add `GHCR_OWNER`, `KL_VERSION`, `TLS_MODE=local`, `HTTPS_PORT=28050`. Remove `HTTP_PORT`.
    - **compose():** `docker compose --env-file <file> -f compose.yaml …`, keeping `COMPOSE_PROJECT_NAME=kinder-ledger-e2e`. Drop `COMPOSE_ENV_FILES`.
    - **Init:** `compose("run","--rm","--no-deps","-T","api","init","--seed","-")`, with stdin from the seed (add a `stdin: Path?` to `run()`, using `.redirectInput`). Create the data dir and the caddy dir first.
    - **Startup:** `up -d --wait`, with no `--build`.
22. `e2e/build.gradle.kts`: forward `E2E_IMAGES` and `GHCR_OWNER` the same way as `E2E_KEEP`.

**Verify WP4** (run these one at a time, never two stacks at once):
```
ops/smoke.sh
ops/build-images.sh 1.1.0-local && ops/smoke.sh --images 1.1.0-local
./gradlew :e2e:test
E2E_IMAGES=1.1.0-local ./gradlew :e2e:test
docker ps --format '{{.Names}} {{.Ports}}' | grep '^kinder-ledger-'   # live stack unchanged
```

## WP5 — Workflows (written, not run) and docs
23. `.github/workflows/ci.yml`:
    - triggers: `push` (all branches), `pull_request`, `workflow_call`;
    - job `check` on ubuntu-latest: checkout@v4, setup-java@v4 (temurin 25), gradle/actions/setup-gradle@v4, then `./gradlew check`.
24. `.github/workflows/release.yml`, on `push: tags: ['v*']`:
    - **Job `check`:** `uses: ./.github/workflows/ci.yml`.
    - **Job `images`** (needs check; permissions `contents: read`, `packages: write`):
      - build the jars;
      - set the owner output, lowercased: `${GITHUB_REPOSITORY_OWNER,,}`;
      - set up qemu, buildx, and the GHCR login with `GITHUB_TOKEN`;
      - then for each of api/ui/proxy/backup:
        - `docker/metadata-action@v5` with tags `type=semver,pattern={{version}}`, `type=semver,pattern={{major}}.{{minor}}`, `type=sha`, and flavor `latest=auto`. This means **rc tags get only the version and sha tags**, while `1.1` and `latest` move on final releases only;
        - then `docker/build-push-action@v6` with context `ledger-<svc>`, platforms `linux/amd64,linux/arm64`, push, and the gha cache with `scope=<svc>`.
    - **Job `release`** (needs images; `contents: write`):
      - bake the owner and version defaults into `dist/compose.yaml` with sed;
      - copy `.env.example` and `README.md` into `dist/`;
      - `gh release create "$GITHUB_REF_NAME" dist/* --generate-notes`, adding `--prerelease` when the tag contains `-`.
25. Docs, to match what's built:
    - **README.md:**
      - status note;
      - the diagram and service table: `:8050` and the ghcr images, with no `:8080`;
      - Requirements: port 8050;
      - **Install with Docker Compose**, rewritten for the images:
        - download the bundle, then `.env`;
        - `mkdir data caddy && sudo chown 10001:10001 data caddy`;
        - `docker compose run --rm --no-deps -T api init --seed - < seed.csv` (or `--empty`);
        - `docker compose pull && docker compose up -d --wait`;
        - `docker compose exec proxy export-ca`.
      - config table: add `GHCR_OWNER`, `KL_VERSION` and `TLS_MODE`; `HTTPS_PORT` defaults to 8050 and `CADDY_DIR` to `./caddy`; remove `HTTP_PORT`;
      - HTTPS section: phones fetch the CA from `https://<server>:8050/kinder-ledger-ca.crt`;
      - restore: `docker compose run --rm backup restore [file]`;
      - Upgrading: `KL_VERSION` plus `pull`;
      - Troubleshooting: 8050;
      - Development: `ops/build-images.sh`, `compose.build.yaml`, `ops/smoke.sh [--images TAG]`, `E2E_IMAGES`;
      - note that the old `ops/*.sh` scripts are for the 1.0 Mac stack only.
    - **docs/install-synology.md** (done; superseded by `docs/install-macmini.md` for the server (Mac mini), D-108):
      - §3.2: add `GHCR_OWNER`;
      - §3.3: add an ACL check (`ls -le`; if it shows `+`, `sudo synoacltool -del <dir>`), marked "verify on the NAS";
      - §4.6: `exec proxy export-ca`, not `run --rm`, because `run` starts the depends_on chain;
      - add a note for a fresh install without a move.

**Verify WP5:**
```
docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest -color
for s in api ui proxy backup; do docker buildx build --platform linux/amd64,linux/arm64 ledger-$s || break; done   # needs a docker-container builder
grep -n '8080\|HTTP_PORT\|certs/caddy\|ops/restore.sh\|run --rm proxy' README.md docs/install-synology.md .env.example compose.yaml
```

## Local gate (all must pass)
```
./gradlew check
ops/smoke.sh
ops/build-images.sh 1.1.0-local && ops/smoke.sh --images 1.1.0-local
E2E_IMAGES=1.1.0-local ./gradlew :e2e:test
docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:latest
for s in api ui proxy backup; do docker buildx build --platform linux/amd64,linux/arm64 ledger-$s; done
cmp ops/backup.sh ledger-backup/backup.sh
docker ps --format '{{.Names}} {{.Ports}}' | grep '^kinder-ledger-'   # live stack untouched
```

## Design choices (to be recorded as decisions after the gate)
1. Each smoke and E2E compose call uses `--env-file` instead of `COMPOSE_ENV_FILES`, because of R-1.1-02.
2. `COMPOSE_PROJECT_NAME` is always exported, because the db `container_name` interpolates it.
3. New copies of the ops scripts live in the image folders, and the `ops/` originals stay frozen for the live Mac stack.
4. The key-file mounts default to `/dev/null`.
5. Use `exec proxy export-ca`, not `run`.
6. `restore` refuses while any other client is connected (`pg_stat_activity`).
7. Caddy runs as non-root on 8443, with `http_redirect` on the same listener. The HTTP-only port (8080) is dropped.
8. `cloudflare` TLS mode is only a stub, checked with `caddy validate`.
9. `api init` is a JGit subcommand in the API jar, and the seed comes in on stdin.
10. Jar names are fixed and the `-plain.jar` is disabled.
11. rc releases don't move `1.1`/`latest` (semver tagging). This is a deliberate change from §6.
12. Image owner names are lowercased.

## H — Owner handoff (deferred)
- **H-1 (P-1):** create the private repo, decide about `wip/` (the tests need the seed), and push. Then check that CI is green.
- **H-2:** tag `v1.1.0-rc.1`. Check that the release publishes 4 multi-arch images plus the bundle.
- **H-3 (P-3, P-4):** create the PAT and run `docker login ghcr.io` on the Mac and the server (Mac mini). Get the server ready (`docs/install-macmini.md` §2–4).
- **H-4:** run `GHCR_OWNER=<owner> ops/smoke.sh --images 1.1.0-rc.1` on the Mac.
- **H-5:** run smoke on the server (Mac mini) in a throwaway project on spare ports. It needs jq, openssl, curl, git, the seed and sudo. Check `docker stats` (R-1.1-01).
- **H-6 (P-2):** set up the data repo, the deploy key and known_hosts on the server (Mac mini).
- **H-7:** do the install on the server (Mac mini) and the move (install-macmini §5–6), then check the Phase 1 gate on the server.
- **H-8:** don't recreate the Mac stack from the new compose before the move. If you must, set `GHCR_OWNER=local`, `KL_VERSION=dev`, `HTTPS_PORT=443` and `CADDY_DIR=./certs/caddy` in `.env`, then run `ops/build-images.sh dev`.
- **H-9:** after retiring the Mac, delete the old `ops/*` scripts and update D-80 and D-83.
