# Kinder Ledger

A small, self-hosted ledger for children's allowance, savings interest and spending. It replaces a family spreadsheet, and runs as a set of Docker containers on a home server, installed and configured by one `compose.yaml` and one `.env` file.

- **Allowance** every Sunday: half the child's age in dollars under 13, their full age from 13, into Spending and Savings each. An admin can withhold half or all of a week's Spending allowance, with a reason; Savings always gets the full amount.
- **Savings interest** on the last Sunday of each month, from a tiered monthly rate.
- **Ledger**: deposits, withdrawals, edits, voids and audits (reconciliations), each with an edit history.
- **Roles**:
  - an **admin** who can do everything;
  - **family members** who can see every child;
  - **children** who see only their own accounts.
- **Source of truth**: a CSV file in its own git repository. Every change is a git commit, optionally pushed off-site. The database is a working copy, rebuilt from the CSV at every start.
- **HTTPS** on the home network, with **nightly backups** that never contain password hashes.

> **Status.** This README describes **v1.1.0 Phase 1** (in progress, see [the 1.1.0 plan](context/kinder-ledger-1.1-plan.md)): prebuilt images on GHCR, HTTPS on port 8050, and the `init`, `restore` and `export-ca` commands that run inside the images. The images are published when a `v*` release tag is pushed; until the first release, build them yourself (see [Development](#development)). Later 1.1.0 work (expense entry by family members, import, email/Slack reports, a real certificate) isn't built yet, and the sections marked **(1.1.0)** describe that planned behaviour. The old `ops/*.sh` scripts are for the 1.0 Mac stack only. For this family's server (an Intel Mac mini running Ubuntu Server, D-108), see [docs/install-macmini.md](docs/install-macmini.md).

> **Built for one family.** The three children (Connor, Kate and Coop) and the users (ian, aimee, matt, michelle, kristin, laurel, connor, kate, coop) are fixed in the code (`ledger-domain` `Owner`, and Flyway `V1__init.sql`). Another family can run it after changing those two places. Making children and users configurable is a later version.

---

## Contents
1. [How it fits together](#how-it-fits-together)
2. [Requirements](#requirements)
3. [Install with Docker Compose](#install-with-docker-compose)
4. [Install on the Mac mini (Ubuntu Server)](#install-on-the-mac-mini-ubuntu-server)
5. [Configuration reference (`.env`)](#configuration-reference-env)
6. [First sign-in and users](#first-sign-in-and-users)
7. [HTTPS and certificates](#https-and-certificates)
8. [Day-to-day operations](#day-to-day-operations)
9. [Backups, restore and moving to another server](#backups-restore-and-moving-to-another-server)
10. [Upgrading](#upgrading)
11. [Troubleshooting](#troubleshooting)
12. [Development](#development)
13. [Project documents](#project-documents)

---

## How it fits together

```
 devices on the home network          Docker host (compose project "kinder-ledger")
 ───────────────────────────          ──────────────────────────────────────────────────────────────
  browser ──HTTPS :8050──▶ proxy  ──▶  ui  ──HTTP + token──▶  api  ──▶  db (PostgreSQL 18)
          (HTTP on :8050 redirects) Caddy   Spring Boot          Spring Boot        working copy
                                  local CA  HTMX pages           JSON API, jobs
                                                                  │ git commit / push
                                                                  ▼
                                                        ./data  (git repo: kinder-ledger.csv, backups/)
                                                                  ▲
                                                        backup  (pg_dump nightly 02:15)
```

| Service | Image | Listens on | Role |
|---------|-------|------------|------|
| `proxy` | `ghcr.io/<owner>/kinder-ledger-proxy` (Caddy) | **LAN** `:8050` (HTTPS; plain HTTP sent to it is redirected to HTTPS; also serves the root certificate) | The only service the network can reach |
| `ui` | `ghcr.io/<owner>/kinder-ledger-ui` | `127.0.0.1:8082` | Web pages (HTMX + JTE); keeps each user's API token in its server-side session |
| `api` | `ghcr.io/<owner>/kinder-ledger-api` | `127.0.0.1:8081` | JSON API, allowance and interest jobs, the CSV and its git repo; `api init` creates the data repo |
| `db` | `postgres:18` | `127.0.0.1:5434` | Working copy of the ledger, plus users, withholding, edit history and settings |
| `backup` | `ghcr.io/<owner>/kinder-ledger-backup` (`postgres:18` + backup and restore scripts) | — | Nightly dump into `data/backups/`, which the API commits at 02:30; `backup restore` loads one |

`<owner>` is the lowercase GitHub owner that publishes the images (`GHCR_OWNER` in `.env`). All four images are multi-arch (amd64 and arm64) and run as uid 10001.

What lives where:

| Data | Location | Survives `down -v`? |
|------|----------|---------------------|
| The ledger (source of truth) | `./data/kinder-ledger.csv`, a git repo | Yes |
| Nightly backups (no password hashes) | `./data/backups/`, committed to the same repo | Yes |
| Users, withholding, edit history, settings | PostgreSQL volume `kinder-ledger_pgdata` | **No**: restore from a backup |
| HTTPS certificates and the local CA | `./caddy` (`CADDY_DIR`) | Yes |

## Requirements

- **Docker Engine 24+ with the Compose plugin v2.20+** (Docker Desktop on macOS/Windows, or Docker Engine on Linux, e.g. Ubuntu Server with Docker's apt repository).
- **x86_64 (amd64) or ARM64.**
- **2 GB of free RAM** (two JVMs, PostgreSQL and Caddy use about 1.5 GB) and **2 GB of disk** for the images, plus a few MB a year for data.
- Read access to the images on GHCR. If the package is private, a GitHub token with `read:packages` and `docker login ghcr.io`.
- No source, git or bash is needed on the server. To build the images yourself you need a JDK 25 and Docker (see [Development](#development)).
- Port **8050** free on the host (configurable with `HTTPS_PORT`), plus 8081, 8082 and 5434 on localhost.

## Install with Docker Compose

These steps work on any Docker host (a Linux server such as the Mac mini running Ubuntu, a Mac, or a NAS with SSH). They run the prebuilt images, so the server needs no source code.

### 1. Get the install bundle

Download `compose.yaml` and `.env.example` from the GitHub release (the repository's Releases page) for the version you want, into a new folder:

```bash
mkdir kinder-ledger && cd kinder-ledger
# save compose.yaml and .env.example here (browser download, or: gh release download v1.1.0 --repo <owner>/kinder-ledger)
```

The bundle's `compose.yaml` already names the release's owner and version as defaults. To build the images yourself instead, see [Development](#development).

### 2. Create `.env`

```bash
cp .env.example .env
chmod 600 .env
```

Edit `.env` and set at least these (full list in the [configuration reference](#configuration-reference-env)):

| Setting | How |
|---------|-----|
| `GHCR_OWNER` | The lowercase GitHub owner of the images, e.g. `ian-example` |
| `POSTGRES_PASSWORD` | Any strong value: `openssl rand -hex 24` |
| `JWT_SECRET` | 32+ random bytes: `openssl rand -base64 48` |
| `ADMIN_INITIAL_PASSWORD` | ian's first password, 8–72 characters. It's single-use: it works for one sign-in, and ian must then choose his own. Blank it after go-live |
| `SITE_ADDRESSES` | Every name or IP that devices will type, comma-separated, e.g. `myserver.local, 192.168.1.20, localhost` |
| `DEFAULT_SNI` | The IP from `SITE_ADDRESSES`, so browsing by IP gets the right certificate |
| `TZ` | Your time zone (allowance runs on Sundays at 00:05 local time) |

Give the server a **fixed IP** (a DHCP reservation on your router) if you list an IP.

### 3. Create the data repository

The containers run as **uid 10001**, so create the two folders they write to and hand them over. Then create the data repo from a CSV export: `api init` makes `./data` a git repo with that file as its first commit. It refuses to touch an existing data repo.

```bash
mkdir data caddy && sudo chown 10001:10001 data caddy
docker compose run --rm --no-deps -T api init --seed - < seed.csv     # your CSV export
# or, to start with an empty ledger:
docker compose run --rm --no-deps -T api init --empty
```

The seed can be a spreadsheet-format (v1) or CSV v2 file, and it's written unchanged. On its first start the API converts a v1 file to CSV v2 and commits that.

### 4. Start

```bash
docker compose pull && docker compose up -d --wait
docker compose ps
```

`--wait` returns once every service is healthy. The API is healthy only after the ledger has loaded and been validated. If the CSV is invalid, it stays unhealthy and the log names the line; see [Troubleshooting](#troubleshooting).

> **Moving from a spreadsheet?** To compare the first allowance and interest postings with the spreadsheet before they post, start the first time with:
>
> `LEDGER_CATCHUP_ON_START=false docker compose up -d --wait`
>
> Then run **Admin › Status › Dry run**. The hourly catch-up (at :17) still posts, so do the comparison promptly.

### 5. Trust the certificate on each device

```bash
docker compose exec proxy export-ca
```

This prints the root certificate's **SHA-256 fingerprint** and expiry, and gives install steps per device. Phones can download the file from `https://<server>:8050/kinder-ledger-ca.crt` (accept the warning once, then check the fingerprint). On a Mac, save it with `docker compose exec -T proxy export-ca --pem > kinder-ledger-ca.crt`. Use `exec`, not `run --rm`: `run` would start the services the proxy depends on. See [HTTPS and certificates](#https-and-certificates).

### 6. Open it

Go to **`https://<a name from SITE_ADDRESSES>:8050`**. Then continue with [First sign-in and users](#first-sign-in-and-users).

## Install on the Mac mini (Ubuntu Server)

The step-by-step runbook for this family's server, an Intel Mac mini running Ubuntu Server LTS with Docker Engine and the compose plugin (D-108), including moving an existing install over, is in **[docs/install-macmini.md](docs/install-macmini.md)**. In short:

1. Install Ubuntu Server LTS (on a 2018 T2 model, via t2linux.org) with OpenSSH, wired Ethernet and a DHCP reservation.
2. Install Docker Engine and the compose plugin from Docker's apt repository; enable ufw for 22 and 8050 from the LAN.
3. In `/opt/kinder-ledger`, put `compose.yaml` and `.env` (with `GHCR_OWNER` set), then `mkdir data caddy && sudo chown 10001:10001 data caddy`.
4. `docker compose pull && docker compose up -d --wait`.

The older Synology runbook, [docs/install-synology.md](docs/install-synology.md), is kept for reference only.

## Configuration reference (`.env`)

Compose reads `.env` from the project folder. Never commit it.

| Variable | Default | Meaning |
|----------|---------|---------|
| `POSTGRES_DB` / `POSTGRES_USER` | `kinder_ledger` | Database name and user |
| `POSTGRES_PASSWORD` | — (**required**) | Database password |
| `GHCR_OWNER` | — (**required**) | Lowercase GitHub owner of the images, e.g. `ian-example` (a bundle from a release has it baked in as the default) |
| `KL_VERSION` | the release's version | Which image version to run. Change it, then `pull`, to upgrade |
| `POSTGRES_PORT` | `5434` | Localhost port for the database (maintenance only) |
| `TZ` | `America/New_York` | Time zone for allowance Sundays, month-end interest and the 02:15 backup |
| `JWT_SECRET` | — (**required**) | Signs sign-in tokens; at least 32 bytes. Changing it signs everyone out |
| `ADMIN_INITIAL_PASSWORD` | — | ian's single-use password, applied while ian has no password (first start, or after a restore) or his unused one has expired. **Blank it after go-live** |
| `SINGLE_USE_PASSWORD_DAYS` | `7` | How many days a single-use password stays valid (1–365) |
| `LEDGER_CATCHUP_ON_START` | `true` | Post due allowance and interest at startup; `false` only for a first, held start |
| `TLS_MODE` | `local` | `local` = Caddy's own certificate authority. (`cloudflare` is a stub until the real-certificate phase.) An unknown value stops the proxy at startup |
| `SITE_ADDRESSES` | `localhost` | Names and IPs to issue HTTPS certificates for, comma-separated |
| `DEFAULT_SNI` | `localhost` | The IP from `SITE_ADDRESSES` (for devices browsing by IP) |
| `HTTPS_PORT` | `8050` | The one port the network reaches. Plain HTTP sent to it is redirected to HTTPS |
| `UI_PORT` / `API_PORT` | `8082` / `8081` | Localhost ports for the UI and API (maintenance only) |
| `DATA_DIR` | `./data` | The data repository (source of truth and backups) |
| `CADDY_DIR` | `./caddy` | Certificates and the local CA. Keep it: deleting it means every device must trust a new root |
| `DATA_REPO_REMOTE` | — | Push the data repo here after every change, e.g. `git@github.com:you/kinder-ledger-data.git` (empty = don't push) |
| `DATA_REPO_SSH_KEY` | — | Host path of the deploy key for that remote (mounted read-only) |
| `DATA_REPO_KNOWN_HOSTS` | — | Host path of a `known_hosts` for the remote; without one the host key is trusted on first use |
| `LEDGER_FIXED_CLOCK` | — | **Tests only.** Fixes "today"; leave unset |

Coming in 1.1.0: `ACME_EMAIL`, `CLOUDFLARE_API_TOKEN`, `SMTP_*` and `SLACK_WEBHOOK_URL` (see the [1.1.0 plan §7](context/kinder-ledger-1.1-plan.md)).

## First sign-in and users

1. Sign in as **`ian`** with `ADMIN_INITIAL_PASSWORD`. You're sent to **Change password** before anything else, and there's no current-password field: the first password is used up by that sign-in.
2. Check the dashboard balances against your records.
3. **Blank `ADMIN_INITIAL_PASSWORD`** in `.env` after go-live (then `docker compose up -d`). While it's set, it is applied again whenever ian has no password or his unused one has expired.
4. **Admin › Users**: issue a **single-use password** for each person and give it to them.
   - It works for **one sign-in**. That sign-in takes them straight to **Change password**, where they choose their own; they don't need to type the single-use one again.
   - It **expires** after `SINGLE_USE_PASSWORD_DAYS` (7 by default). The Users page shows "single-use until …", "expired", or "used (waiting for a new password)".
   - If someone signs in but leaves without choosing a password, or the password expires, issue a new one. The old session stops working.

| Role | Users | Can |
|------|-------|-----|
| Admin | ian | Everything: entries, edits, voids, audits, withholding, interest, settings, users, export, status |
| Contributor | micah, nora, and (from the 1.1.0 upgrade) aimee, matt, michelle, kristin, laurel | See every child's balances, ledger, history and withholding, and **Add expense** (a Spending withdrawal). They can't edit or void, not even their own |
| Read all | none by default | The same view as a contributor, without Add expense |
| Read own | connor, kate, coop | See only their own child. Anything else answers "not found" |

- ian can move an adult between **Contributor** and **Read all** on **Admin › Users**. ian's own role and the children's roles can't change. A role change **signs that user out**; they sign in again.
- Passwords are 8–72 characters. Disabling a user, or issuing a new password for them, signs them out everywhere at once.

## HTTPS and certificates

- The `proxy` service (Caddy) issues certificates for every entry in `SITE_ADDRESSES` from **its own local certificate authority**.
- Each device must **trust the root certificate once**, or browsers show a warning:
  - **Mac:** save the file with `docker compose exec -T proxy export-ca --pem > kinder-ledger-ca.crt`, double-click it, then set Keychain Access › the certificate › Trust › **Always Trust**.
  - **iPhone/iPad:** in Safari, open `https://<server>:8050/kinder-ledger-ca.crt` (accept the warning once), allow the profile, then go to Settings › Profile Downloaded › Install. Then turn it on under Settings › General › About › **Certificate Trust Settings**.
  - **Android:** download the same URL, then Settings › Security › Encryption & credentials › Install a certificate › CA certificate.
  - **Windows:** open the file › Install Certificate › Local Machine › Trusted Root Certification Authorities.
  - Compare the fingerprint `docker compose exec proxy export-ca` prints. The download is served before you trust the certificate, so on an untrusted network someone could swap it.
- The root is valid for 10 years and lives in `CADDY_DIR`. Back that folder up; if it's lost, every device has to trust a new root.
- If the server's IP changes, update `SITE_ADDRESSES` and `DEFAULT_SNI`, then run `docker compose up -d proxy`. Devices don't need to trust anything new: the root stays the same.
- **(1.1.0)** `TLS_MODE=cloudflare` gets a publicly trusted certificate (Let's Encrypt, DNS challenge) for a domain you own, so devices need nothing installed.

## Day-to-day operations

```bash
docker compose ps                     # health of every service
docker compose logs -f api            # API log (jobs, commits, pushes)
docker compose stop / start           # stop or start everything, keeping all data
docker compose down                   # remove the containers; data stays (never add -v casually)
git -C data log --oneline | head      # recent ledger changes and their authors
```

- **Admin › Status** shows:
  - the ledger state (rows, SHA-256);
  - the last data-repo commit;
  - the last job, the market rate;
  - recent problems: failed pushes, backups, catch-up warnings, a missing market rate.
- **Jobs** (in the server's `TZ`):
  - allowance on Sundays at 00:05;
  - catch-up hourly at :17 and at startup (posts anything missed while the server was off);
  - month-end interest after the last Sunday's allowance;
  - backup at 02:15 and backup commit at 02:30;
  - a retry of failed pushes hourly at :43.
- **Hand edits** to `data/kinder-ledger.csv` are allowed. The API notices them at the next write or restart, re-validates, and reloads. An invalid file stops the API from becoming ready; the database is left untouched until the file is fixed.

## Backups, restore and moving to another server

**What's backed up:**
- Every night at 02:15, `backup` writes into `data/backups/`:
  - `kinder-ledger-YYYY-MM-DD.sql`: everything except ledger rows, which come from the CSV, and users;
  - `kinder-ledger-YYYY-MM-DD-users.csv`: usernames, roles and enabled flags, **never password hashes**.
- Dumps older than 30 days are deleted.
- At 02:30 the API commits them to the data repo and pushes if `DATA_REPO_REMOTE` is set.
- Run one now: `docker compose exec backup /ops/backup.sh --once`.

**Off-site copy:** set `DATA_REPO_REMOTE` to a **private** git repository, with a deploy key in `DATA_REPO_SSH_KEY`. Then every ledger change and every nightly backup leaves the server within seconds. Also keep a copy of `CADDY_DIR` and `.env`, for example in a password manager.

**Restore** (a lost database volume, or a new server):

```bash
docker compose down -v                 # only if the database is damaged or you're starting over
docker compose up -d --wait db         # the database ONLY: the API must not start first
docker compose run --rm backup restore    # newest backup; or: ... restore kinder-ledger-2026-10-28.sql (resolved under data/backups)
docker compose up -d --wait
```

- `restore` refuses to run if anything else is connected to the database (the API, say) or the database isn't empty. If the API started on an empty database, it would post allowance before the withholding came back.
- After a restore:
  - nobody has a password;
  - ian signs in with `ADMIN_INITIAL_PASSWORD` and issues single-use passwords to everyone else;
  - the ledger reloads from the CSV.

**Moving to another server:**
1. On the old server, run `docker compose stop api`, so nothing more posts.
2. Run a backup now (`docker compose exec backup /ops/backup.sh --once`) and commit it by hand: `git -C data add backups && git -C data commit -m "final backups"`. The API only commits backups at 02:30.
3. Then run `docker compose down`.
4. Copy the whole `data/` folder (including `.git`), `CADDY_DIR`, `.env` and `compose.yaml` to the new server.
5. There, run `docker compose pull`, `up -d --wait db`, then `docker compose run --rm backup restore`, then `up -d --wait`.
6. Check that the data repo HEAD, the balances and the users match.
7. **Never run both servers at once**: both would post the same allowance.

## Upgrading

```bash
docker compose exec backup /ops/backup.sh --once   # safety copy first
# set KL_VERSION=<new version> in .env, or use the compose.yaml from the new release
docker compose pull
docker compose up -d --wait                        # replaces containers; data and volumes stay
docker compose ps
```

- Database changes (Flyway migrations) apply automatically when the API starts.
- To go back, set the previous `KL_VERSION`, then `pull` and `up -d --wait`. If a migration ran, also restore that backup into a fresh database (see above).

## Troubleshooting

| Symptom | Likely cause and fix |
|---------|----------------------|
| `api` never becomes healthy | Check `docker compose logs api`. **Ledger invalid**: the log and `curl -s localhost:8081/actuator/health/readiness` name the CSV line and rule; fix the CSV (or `git -C data revert` the bad commit) and restart. **No data repo**: run `docker compose run --rm --no-deps -T api init --seed - < seed.csv`. **Database**: check `POSTGRES_*` and `docker compose logs db` |
| Browser warns about the certificate | The device hasn't trusted the root yet, or you used a name or IP that's not in `SITE_ADDRESSES` |
| `https://<IP>` fails to connect, but the name works | `DEFAULT_SNI` isn't set to that IP |
| "Bind for 0.0.0.0:8050 failed: port is already allocated" | Something else uses the port. Set a different `HTTPS_PORT` |
| `pull access denied` or `unauthorized` | `GHCR_OWNER` is wrong (it must be lowercase), or the package is private and you haven't run `docker login ghcr.io` with a `read:packages` token |
| A pushed change didn't reach the remote | Admin › Status › Problems shows the push error. Check the deploy key, `known_hosts`, and that the remote isn't ahead; failed pushes retry hourly |
| Allowance posted while you were comparing with the spreadsheet | The hourly catch-up ran. Compare the posted rows instead; correct with edit or void |
| `Permission denied` on `/data` | The containers run as **uid 10001**: `sudo chown -R 10001:10001 data caddy` |
| Tests fail with "Could not connect to Ryuk" | A Docker networking hiccup in Testcontainers, not a code problem; run the tests again |

## Development

- **Toolchain:** JDK 25 (`sdk env` reads `.sdkmanrc`), Docker, and nothing else; Gradle comes from the wrapper.
- **Modules:**
  - `ledger-domain`: pure Kotlin rules, CSV codec, balances;
  - `ledger-api`: Spring Boot API, Flyway, JGit, jobs;
  - `ledger-ui`: Spring Boot, JTE and HTMX;
  - `e2e`: Playwright.

```bash
./gradlew check                    # unit and integration tests (Testcontainers needs Docker): domain, API, UI
ops/build-images.sh [TAG]          # builds the jars, then the four images as ghcr.io/local/kinder-ledger-<svc>:TAG (default dev)
ops/smoke.sh                       # builds images tagged "smoke", then runs the full stack in a throwaway compose project
ops/smoke.sh --images TAG          # the same checks against existing images, e.g. a release (GHCR_OWNER=<owner>; pulls them)
./gradlew :e2e:test                # browser acceptance tests on their own throwaway stack (fixed clock); builds images tagged "e2e"
E2E_IMAGES=TAG ./gradlew :e2e:test # the same, against existing images (GHCR_OWNER defaults to local)
```

To run a stack from locally built images, set `GHCR_OWNER=local` and `KL_VERSION=<TAG>` in `.env` and add the build file: `docker compose -f compose.yaml -f compose.build.yaml up -d --wait` (`compose.build.yaml` only adds `build:` keys for the four images). CI (`.github/workflows/ci.yml`) runs `./gradlew check`; pushing a `v*` tag runs `release.yml`, which checks, publishes the four images and creates the release with the install bundle. A tag with a `-` (such as `v1.1.0-rc.1`) is a pre-release and gets only its version and commit tags, so `1.1` and `latest` move only on final releases.

The `ops/*.sh` scripts (`init-data-repo.sh`, `restore.sh`, `export-ca.sh`, `backup.sh`) belong to the 1.0 Mac stack only; the images carry their own copies.

`smoke.sh` and the E2E suite use their own project names, ports, env files and temp data repos, so they're safe to run next to a live stack. Run the UI on its own against a local API with `./gradlew :ledger-ui:bootRun` (it uses `LEDGER_API_BASE_URL`).

## Project documents

| Document | What's in it |
|----------|--------------|
| [context/kinder-ledger-version-notes.md](context/kinder-ledger-version-notes.md) | What each version contains |
| [context/kinder-ledger-requirements.md](context/kinder-ledger-requirements.md) | The rules: allowance, interest, accounts, access |
| [context/kinder-ledger-plan.md](context/kinder-ledger-plan.md) | The v1.0.0 (M1) implementation plan and go-live runbook |
| [context/kinder-ledger-1.1-plan.md](context/kinder-ledger-1.1-plan.md) | The v1.1.0 implementation plan |
| [context/kinder-ledger-decisions.md](context/kinder-ledger-decisions.md) | Every decision (D-xx), with who made it |
| [context/kinder-ledger-risks.md](context/kinder-ledger-risks.md) | Risks (R-xx) and their status |
| [docs/install-macmini.md](docs/install-macmini.md) | Installing on the Mac mini (Ubuntu Server), moving an existing install there, and later internet access |
| [docs/install-synology.md](docs/install-synology.md) | Superseded Synology NAS runbook (reference only) |
