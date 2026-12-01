# Kinder Ledger — Implementation Plan for 1.1.0

**Status: confirmed by the owner on 2026-11-21; host changed 2026-11-21 (D-108).** It comes from the owner interview on 2026-11-01 (decisions D-84 to D-97); the proposals marked **(proposed)** were confirmed in the 2026-11-21 review (D-99 to D-103). The hosting change (D-108 to D-110) replaces the Synology NAS with an Intel Mac mini running Ubuntu Server. Open: the Mac mini's model, RAM, hostname and IP, the SMTP provider and Slack channel (§10).

1.1.0 moves Kinder Ledger from the Mac to an **Intel Mac mini running Ubuntu Server LTS** with Docker Engine and the compose plugin (D-108), running prebuilt images. It also adds the v1.1.0 features from `kinder-ledger-version-notes.md`. It is built in phases like M1: each phase ends with automated tests and a **gate**, and phases are committed as `v1.1-P<n>: <summary>`. Because the order is "deploy first" (D-97), each phase after Phase 1 also ships as a pre-release (`v1.1.0-rc.<n>`) that the server upgrades to. So the upgrade path gets tested every phase, not just once at the end.

Inputs:
- Scope: `kinder-ledger-version-notes.md` (v1.1.0)
- Decisions: `kinder-ledger-decisions.md` (D-01 to D-110); M1 plan: `kinder-ledger-plan.md`
- Risks: `kinder-ledger-risks.md`, plus §9 below
- Starting point: commit `18fcfb9` (v1.0.0-M1 code with HTTPS, D-83), running on the Mac `loch`
- Runbook: `docs/install-macmini.md` (D-108; replaces `docs/install-synology.md`, kept for reference)

## 1. Scope

The table maps each v1.1.0 item in the version notes to where it's built.

| Version-notes item | Where | Notes |
|--------------------|-------|-------|
| Run on a Docker server; database and app installed and configured by compose (owner request) | Phase 1 | Mac mini with Ubuntu Server and Docker Compose, GHCR images, `compose.yaml` + `.env` only (D-108, D-85) |
| Run on port 8050 | Phase 1 | HTTPS on 8050 (D-86) |
| Make TLS/HTTPS public | Phase 1 (local CA), Phase 6 (real certificate) | "Public" = publicly trusted certificate, LAN only (D-86) |
| Admin can create single-use passwords for users and kids; they must change it at the next login | Phase 2 | Today's temporary passwords become single-use and expiring (D-91) |
| Kids are read-only and see only their own information | Phase 2 | Already true (D-30, D-32); re-proved for the new roles |
| michelle, matt, aimee, micah, nora, kristin and laurel can add expense lines to the kids' Spending | Phase 2 | New `CONTRIBUTOR` role, add only (D-89, D-90); micah and nora are new users |
| Export ledger from admin, web interface | Phase 3 | Exists since M1 (`/export`); 1.1.0 adds one-click "everything" and the CLI |
| Import ledger from admin, web interface: add, or truncate and add | Phase 3 | CSV v2 only; truncate = whole ledger (D-95) |
| On the Dashboard, put the full name under the kid's name | Phase 3 | |
| Email a spending balance report on demand | Phase 4 | SMTP, to the requester, per-user preference set by the admin (D-92, D-93) |
| Slack a spending balance report on demand | Phase 4 | One family channel, incoming webhook (D-93) |
| CLI for all web options and roles | Phase 5 | Native `kl` binary (D-94) |

**Out of scope for 1.1.0:**
- The TUI and the v1.2.0+ items.
- Remote (internet) access: Cloudflare Tunnel plus Access comes after 1.1.0 (D-109, §4.7).
- Kubernetes: reconsidered with v2.0.0 (D-110).
- Editable children: the three children are fixed in code (`Owner` enum and Flyway `V1`); see §9, R-1.1-12.
- Edit or void by contributors (D-89).
- Importing the old spreadsheet format (D-95).

## 2. Prerequisites (Phase 0, before Phase 1)

| # | Task | Owner |
|---|------|-------|
| P-1 | Create a **private GitHub repo** for the code and push the history. Decide whether `wip/`, which holds the family's spreadsheet and the frozen seed, goes in too (**proposed**: yes, since the repo is private and the seed is needed for tests; GHCR images never contain it). | Ian |
| P-2 | Create a second **private GitHub repo for the data repo** (e.g. `kinder-ledger-data`), plus a **deploy key** with write access (D-88). | Ian |
| P-3 | Create a GitHub **fine-grained token with `read:packages`**, so the server can pull from GHCR. | Ian |
| P-4 | **Mac mini readiness** (D-108, `docs/install-macmini.md` §2–3): model, year and RAM known (**at least 4 GB**; the stack needs about 1.5 GB); on a 2018 (T2) model, external boot allowed and the t2linux.org path followed; Ubuntu Server LTS on the whole disk (LVM) with OpenSSH; wired Ethernet; SSH key only; sleep disabled; auto power-on after a power cut; Avahi; Docker Engine 24+ and compose v2.20+ from Docker's apt repo; ufw; a **DHCP reservation** for a fixed LAN IP; time zone America/New_York. | Ian |
| P-5 | **Buy a domain** and move its DNS to Cloudflare. Create a **Cloudflare API token** scoped to that zone, `Zone.DNS:Edit` (D-86). Needed by Phase 6, and later by internet access (D-109). | Ian |
| P-6 | SMTP account for reports (e.g. Gmail with an app password, or the provider's SMTP), and a Slack **incoming webhook** for the family channel. Needed by Phase 4 only. | Ian |

## 3. Target architecture

```
 family devices (home LAN)                Mac mini, Ubuntu Server LTS (Docker Engine + compose, project "kinder-ledger")
 ──────────────────────────               ─────────────────────────────────────────────────────────────────
  browser ──HTTPS :8050──▶  proxy (Caddy) ──▶ ui :8080 ──HTTP + Bearer──▶ api :8081 ──▶ db (postgres:18)
  kl CLI  ──HTTPS :8050/api/v1 ─────────────────────────────────────────▶ api :8081
                                   │                                         │ JGit commit / push (SSH)
                     certs: local CA (P1) or                                 ▼
                     Let's Encrypt via Cloudflare DNS (P6)   /opt/kinder-ledger/data ──▶ GitHub (private data repo)
                                                                             ▲
                                                             backup (pg_dump 02:15, restore)

 later, not 1.1.0 (D-109, §4.7):  internet ──▶ Cloudflare Access + Tunnel ◀──outbound── cloudflared ──▶ proxy :8443
```

| Concern | 1.1.0 choice | Decision |
|---------|--------------|----------|
| Host | Intel Mac mini, Ubuntu Server LTS, Docker Engine + compose plugin from Docker's apt repo (linux/amd64); the Mac stays the development machine (arm64). No Kubernetes in 1.1.x | D-108, D-110 |
| Delivery | Images on GHCR, built by GitHub Actions on `v*` tags. The server has only `compose.yaml` + `.env` | D-85 |
| Images | `kinder-ledger-api`, `kinder-ledger-ui`, `kinder-ledger-proxy` (Caddy with the Cloudflare DNS module and the Caddyfile built in), `kinder-ledger-backup` (postgres:18 with `backup.sh` and `restore.sh` built in). All are multi-arch (amd64 and arm64), so the Mac runs the same images. **(proposed)** | — |
| Ops without source | `ops/*.sh` work moves into the images: `docker compose run --rm api init …` creates the data repo; `docker compose run --rm backup restore` restores; `docker compose exec proxy export-ca` exports the root certificate (D-105). The repo scripts remain for development. **(proposed)** | — |
| Ports | **8050 HTTPS** is the only port on the LAN. Plain HTTP sent to 8050 is redirected by Caddy's `http_redirect` listener wrapper; no plain-HTTP port (D-104). ufw allows 22 and 8050 from the LAN only | D-86, D-104 |
| TLS | `TLS_MODE=local` (Caddy local CA, D-83) until the domain exists, then `TLS_MODE=cloudflare` (Let's Encrypt via DNS-01, no inbound ports) | D-86 |
| CLI access | The proxy also routes **`/api/v1/*`** on 8050 to the API (only that prefix; actuator and `/v3/api-docs` aren't routed). This changes D-54 ("API on localhost only"), so login gets throttling (§4.5). **(proposed)** | D-94 |
| Data | `/opt/kinder-ledger/data` (git repo, pushed to GitHub) and `…/caddy` (certificates). Database in a named volume | D-41, D-87, D-88 |
| Internet access | None in 1.1.0. Later: `cloudflared` plus Cloudflare Access (§4.7) | D-86, D-109 |
| Resources | JVM `-XX:MaxRAMPercentage=75`; compose `mem_limit` of api 768m, ui 512m, db 512m **(proposed)** | R-1.1-01 |

### Repository changes (end of 1.1.0)

```
.github/workflows/ci.yml          # push/PR: ./gradlew check
.github/workflows/release.yml     # v* tag: check, jars, multi-arch images → GHCR, kl binaries, GitHub release
compose.yaml                      # images only (ghcr.io/<owner>/kinder-ledger-*:${KL_VERSION})
compose.build.yaml                # override: build images from source (Mac, smoke, e2e)
ledger-proxy/Dockerfile           # xcaddy build with caddy-dns/cloudflare + Caddyfile
ledger-backup/Dockerfile          # postgres:18 + backup.sh + restore.sh
ledger-cli/                       # new module: kl (Kotlin, Clikt, GraalVM native-image)
docs/install-macmini.md           # this server (D-96, D-108)
docs/install-synology.md          # superseded by install-macmini.md, kept for reference
README.md                         # generic install and operations (D-96)
```

## 4. Feature design

### 4.1 Deployment on the server (Phase 1)
- **compose.yaml is images-only.**
  - `image: ghcr.io/<owner>/kinder-ledger-api:${KL_VERSION:-1.1.0}` and the same for the others. No `build:` keys; those move to `compose.build.yaml`, used with `-f compose.yaml -f compose.build.yaml` on the Mac and in smoke/E2E.
  - Bind mounts are `${DATA_DIR}` and `${CADDY_DIR}`, defaults `./data` and `./caddy`, relative to the project folder `/opt/kinder-ledger`.
- **Release bundle:** each GitHub release attaches `compose.yaml`, `.env.example` and the README. Installing means downloading two files and editing `.env`.
- **Data repo creation inside the API image:**
  - `kinder-ledger-api init --seed <file>` or `init --empty` replaces `ops/init-data-repo.sh` on servers. It applies the same refusals (R-20).
  - It runs as uid 10001, so the bind-mount owner is right from the start.
  - The README covers `chown -R 10001:10001` for folders copied in by hand (the Mac move).
- **Host setup** (`docs/install-macmini.md` §2–3): Ubuntu Server LTS on the whole disk (LVM), wired Ethernet, SSH key only, sleep targets masked, auto power-on after a power cut (R-1.1-14), Avahi for `<server>.local`, Docker Engine and the compose plugin from Docker's apt repo, and ufw. Docker-published ports bypass ufw; that's acceptable because only 8050 is published beyond localhost.
- **Ownership:** the images run as **uid 10001**; the runbook runs `sudo chown 10001:10001 data caddy`, and `chown -R` after copying data in. Plain ext4, no ACLs (R-1.1-03 retired).
- **Port 8050:** `HTTPS_PORT=8050`, and `SITE_ADDRESSES` lists the server's name and IP (e.g. `kinder-mini.local, 192.168.x.y`). `DEFAULT_SNI` is the IP (D-83).
- **Root certificate download:** with no plain-HTTP port (D-104), the HTTPS site serves `/kinder-ledger-ca.crt` while `TLS_MODE=local`. A phone accepts the warning once to fetch it, and the fingerprint is checked against `proxy export-ca`. **(proposed)**
- **Move from the Mac** (D-87), detailed in `docs/install-macmini.md` §6:
  1. Stop the Mac's `api` first, so no more postings.
  2. Run `backup.sh --once`, then commit the backups.
  3. Copy `data/` (the whole git repo, `rsync` or `scp`) to the server.
  4. On the server, start `db` only; run `restore`; then `up`.
  5. ian signs in with `ADMIN_INITIAL_PASSWORD` and issues new single-use passwords (D-58).
  6. Verify:
     - the data repo HEAD is the same on both machines;
     - the six balances match;
     - users, overrides and audit counts match.
  7. **Remove the Mac stack** (`docker compose down`, without `-v` until the server has run for a week).
- **Off-site data:** `DATA_REPO_REMOTE=git@github.com:<owner>/kinder-ledger-data.git` plus the deploy key and GitHub's `known_hosts`, so host-key checking is strict (D-79, D-88).

### 4.2 Users, roles and single-use passwords (Phase 2)
- **Roles**: `ADMIN` (ian), **`CONTRIBUTOR`** (the seven adults: READ_ALL plus adding Spending expenses), `READ_ALL` (kept for future view-only adults; nobody holds it after the migration), and `READ_OWN` (connor, kate, coop). **(proposed: a new role rather than widening READ_ALL)**
- **Flyway `V3`**:
  - inserts `micah` and `nora` (CONTRIBUTOR, no password);
  - moves michelle, matt, aimee, kristin and laurel to CONTRIBUTOR;
  - adds `app_user.email`, `email_enabled`, `slack_enabled` (Phase 4 uses them; added now so Phase 2 has one migration);
  - adds `password_single_use`, `password_issued_at`.
- **Single-use passwords** (D-91):
  - `POST /users/{u}/password` stores a hash flagged single-use.
  - The **first successful sign-in clears the hash**. The token it returns has `pwd_change=true`, so the only way on is to set a new password in that session.
  - Losing the session means ian issues another.
  - Unused single-use passwords **expire after 7 days (proposed)**.
  - Covers adults and kids alike; ian's own `ADMIN_INITIAL_PASSWORD` behaves the same.
- **Expenses** (D-89, D-90):
  - `POST /api/v1/expenses {owner, date, description, amount}` is allowed for CONTRIBUTOR and ADMIN. It posts a Spending **withdrawal** (amount positive, sign from kind as D-71; no future dates).
  - The negative-balance confirm flow is the same as D-51.
  - The audit and data-repo commit carry the contributor's username.
  - No edit or void for CONTRIBUTOR: `PATCH` and `void` stay admin-only.
- **UI**: an "Add expense" page for contributors (child, date, description, amount), linked from the dashboard and the ledger. The admin users page shows roles, single-use status and expiry.
- **Kids** keep their scope (D-32). The access matrix grows to 11 users × every endpoint, including the new ones.

### 4.3 Import, export and the dashboard (Phase 3)
- **Export** stays at `/export` (D-72), plus an **"Export everything"** button: unfiltered with void rows, which is byte-identical to the source of truth.
- **Import** (admin, D-95):
  - `POST /api/v1/imports` (multipart CSV v2) returns a **preview** without writing anything:
    - rows parsed;
    - new, identical and conflicting ids;
    - per-account balance before and after;
    - validation errors with line numbers;
    - negative-balance warnings.
  - `POST /api/v1/imports/{previewId}/apply {mode, confirm}` applies it, with **`mode=add`** or **`mode=replace`**.
  - `add` appends rows whose id isn't in the ledger. Rows with a known id must be identical, otherwise the import is refused. The rows are inserted in file order and all balances are recomputed (§2 of the M1 plan).
  - `replace` swaps the whole ledger for the file's rows, with balances recomputed.
  - `confirm` must be the typed word **`ADD`** or **`REPLACE`**.
  - Both go through the writer (§4.2 of the M1 plan): one data-repo commit, `import <mode> <n> rows by ian`, plus one `audit_event` (`import`) with counts and file SHA-256.
  - A `replace` is undone with `git revert` and an API restart; the README says how.
  - **Limits (proposed):** 10 MB per file; previews expire after 15 minutes. Catch-up afterwards treats imported allowance and interest rows like any others (D-64, D-68).
- **Dashboard:** each card shows the nickname with the **full name on the line below** (version notes).

### 4.4 Reports and notification preferences (Phase 4)
- **Report** (D-92): Spending balances only, as of today, for the children the requester can see; negatives are marked.
  - Email is plain text and HTML.
  - Slack uses Block Kit: "Spending balances (as of …): Connor $194.46 · Kate $116.42 · Coop −$3.10".
- **Channels** (D-93):
  - **SMTP**: `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_FROM`, `SMTP_STARTTLS` in `.env`.
  - **Slack**: `SLACK_WEBHOOK_URL` in `.env`.
  - A channel without settings is "not configured" and hidden everywhere.
- **Preferences** (D-93):
  - The admin users page sets each user's email address, `email_enabled` and `slack_enabled`. Both are off by default.
  - Users see their settings on `/password` (renamed "Account") but can't change them.
- **Sending**: `POST /api/v1/reports/spending` sends to every channel that is both configured and enabled for the requester.
  - Email goes to their own address. Slack goes to the family channel, so a kid with Slack enabled posts only their own balance.
  - The response lists per-channel `sent` or `failed`.
  - The UI shows a **"Send me my report"** button on the dashboard only when at least one channel is available to that user.
- **Safety**:
  - 1 report per user per minute (429 otherwise).
  - Every send is a `system_event` (`report`), with failures shown on the status page.
  - SMTP and Slack secrets never appear in logs or in `/system/status`.

### 4.5 CLI `kl` (Phase 5)
- **New module `ledger-cli`**: Kotlin with Clikt, Java `HttpClient`, and `kotlinx.serialization`, so no reflection is needed for the GraalVM native image.
- **Binaries**: `kl-macos-arm64` and `kl-linux-amd64`, built in `release.yml` on matching GitHub runners and attached to the release with SHA-256 sums.
- **Sign-in**:
  - `kl login --server https://kinder.<domain>:8050` stores the server URL in `~/.config/kinder-ledger/config.toml` and the token in `token` (mode 0600; 8 h, D-36).
  - A single-use password forces `kl password` (D-91).
  - `--ca-cert <file>` covers the local-CA period.
- **Commands** cover every web action and the server enforces roles:

  | Area | Commands |
  |------|----------|
  | Session | `login`, `logout`, `whoami`, `password` |
  | Reading | `balances`, `ledger [--child --account --from --to --kind --q --void]`, `txn show <id>`, `txn history <id>`, `withholding [child]` |
  | Contributors | `expense add` |
  | Admin entries | `deposit`, `withdraw`, `txn edit`, `txn void`, `audit` (adjustment), `interest post [--replace]` |
  | Admin settings | `withholding set`, `settings market-rate`, `users [list\|temp-password\|enable\|disable\|prefs]`, `status`, `catch-up [--dry-run]` |
  | Data | `export [filters] -o file`, `import <file> --add\|--replace` (preview, then a typed confirmation) |
  | Reports | `report send` |

- **Output and exit codes**: tables by default, `--json` for scripts. Exit codes: 0 ok, 2 validation, 3 needs confirmation (negative balance; pass `--yes-below-zero`), 4 not allowed or not found, 5 server unreachable.
- **API exposure** (changes D-54, **proposed**):
  - The proxy routes `/api/v1/*` on 8050.
  - Logins are throttled: 5 failures per username or IP in 15 minutes returns 429 for 15 minutes (R-1.1-08).
  - CORS stays off.

### 4.6 Real certificate (Phase 6)
- The `kinder-ledger-proxy` image already contains `caddy-dns/cloudflare`.
- Set `TLS_MODE=cloudflare`, `SITE_ADDRESSES=kinder.<domain>`, `ACME_EMAIL` and `CLOUDFLARE_API_TOKEN`. Caddy then gets a Let's Encrypt certificate by DNS-01 and renews it. No port forwarding is needed.
- **Name resolution:** `kinder.<domain>` must resolve to the server's LAN IP for family devices. Use a Cloudflare DNS A record with the private IP. Some routers block private IPs in public DNS ("DNS rebinding protection"); in that case add a local DNS override on the router. The runbook covers both.
- Afterwards devices no longer need the local root certificate. The README explains how to remove it (optional).

### 4.7 Later: internet access (D-109) — not a 1.1.0 phase
- **Not in 1.1.0**, which stays LAN-only (D-86). It comes after `v1.1.0` and needs the domain (P-5). Draft steps: `docs/install-macmini.md` §9.
- **Tunnel:** a `cloudflared` container, in a compose override file (`compose.tunnel.yaml`) next to the bundle's `compose.yaml`, connects **out** to Cloudflare. There's no port forwarding and no new port on the LAN. Its public hostname routes to `https://proxy:8443` on the compose network, so internet traffic passes the same Caddy proxy and app sign-in as the LAN.
- **Access:** a Cloudflare Access self-hosted application on that hostname, with an allow policy listing the 11 users' email addresses and one-time PIN login (free tier). It sits in front of the app's own sign-in and doesn't replace it.
- **Names and certificates:** the tunnel hostname (e.g. `kl.<domain>`) is separate from the LAN name `kinder.<domain>`, which keeps its private-IP A record (§4.6). It's added to `SITE_ADDRESSES`. After Phase 6, cloudflared verifies the origin certificate by name (`originServerName`). Under the local CA it needs `noTLSVerify`, acceptable only because that hop stays inside the compose network. So this is best done after Phase 6.
- **Open for then:** `kl` behind Access (a service token, or LAN-only); login throttling by IP (D-100) sees cloudflared's address unless the proxy trusts `Cf-Connecting-IP`; the Access session length.
- **Fallback:** if home hosting proves unreliable (R-1.1-15), the same bundle moves to a small VPS by backup and restore (README, "Moving to another server"), and the tunnel moves with it.
- **No Kubernetes** in 1.1.x (D-110).

## 5. API additions (`/api/v1`)

| Method & path | Roles | Phase |
|---------------|-------|-------|
| `POST /expenses` | CONTRIBUTOR, ADMIN | 2 |
| `PATCH /users/{u}` gains `role` (admin only, not for ian) and the notification preferences | ADMIN | 2, 4 |
| `POST /imports` (preview) · `POST /imports/{id}/apply` · `DELETE /imports/{id}` | ADMIN | 3 |
| `POST /reports/spending` | any, with an enabled channel | 4 |
| `GET /me` gains `email`, `emailEnabled`, `slackEnabled`, `channels` (configured) | any | 4 |

The OpenAPI snapshot changes deliberately in Phases 2 to 4 (D-73). The UI stub contract test (D-75) keeps the UI in line.

## 6. Phases

As in M1, don't start a phase until the previous gate passes. From Phase 2 on, each gate includes **upgrading the server to that phase's `v1.1.0-rc.<n>`** and checking it there.

### Phase 1 — Images, CI, port 8050, server install and the move from the Mac
**Deliverables**
- Dockerfiles split into runtime-only images that copy the jar built by CI, so multi-arch builds avoid running Gradle under emulation. There are four images: api, ui, proxy and backup.
- `compose.yaml` (images) and `compose.build.yaml` (local builds). `KL_VERSION`, `HTTPS_PORT` (default 8050), `TLS_MODE`. Memory limits.
- In-image ops commands: `api init`, `backup restore`, `proxy export-ca`.
- `.github/workflows/ci.yml` and `release.yml`. GHCR tags `1.1.0-rc.1`, `1.1`, `latest`, plus SHA-tagged images.
- `README.md` updated for the image-based install, and `docs/install-macmini.md` written for the Mac mini (D-108; replaces `docs/install-synology.md`).
- Move the live data from the Mac to the server (§4.1).

**Tests**
- CI green on GitHub, including the Testcontainers API tests.
- `ops/smoke.sh --images <tag>` (new flag): the existing 7 steps against the **pulled GHCR images**, run on the Mac (arm64) and **on the server in a throwaway project on spare ports** (amd64).
  - Step 7 checks that 8050 is the only open port.
  - Step 1 includes `api init --seed`.
- E2E (8 scenarios) against the images.

**Gate**
- The release workflow publishes `v1.1.0-rc.1`, and smoke passes on the Mac and the server.
- After the move, `https://<server>:8050` serves the family with the local CA, and:
  - the data repo HEAD matches the Mac's;
  - balances and the user, override and audit counts match;
  - the first nightly backup has been committed and **pushed to the GitHub data repo**;
  - the Mac stack is stopped.

### Phase 2 — Users, roles, single-use passwords, expenses
**Deliverables:** `V3` migration, CONTRIBUTOR role, single-use and expiring passwords, `POST /expenses`, the "Add expense" page, and the admin users page (role, single-use status).

**Tests**
- Access matrix: 11 users × every endpoint.
- Single-use behaviour:
  - a second sign-in with the same password fails;
  - an expired password fails;
  - a lost session needs a new password.
- Expenses:
  - the contributor's name appears in the audit and the commit;
  - below $0 needs confirmation;
  - a contributor can't edit or void.
- E2E scenario 9: micah's first sign-in, then an expense for Coop, then ian sees it with micah's name.

**Gate:** `./gradlew check`, E2E green, `v1.1.0-rc.2` on the server, and micah and nora signed in on their own devices.

### Phase 3 — Import, export everything, dashboard name
**Deliverables:** the import preview and apply (add and replace), the "Export everything" button, and the dashboard full name.

**Tests**
- Round trip: export everything, replace-import it, and the CSV is byte-identical with balances unchanged.
- Add-import of 5 new rows lands in the right positions with balances recomputed.
- Conflicting ids are refused; a wrong typed confirmation is refused; the preview writes nothing.
- `git revert` of a replace, followed by a restart, restores the earlier ledger.
- E2E scenario 10: export, then import add.

**Gate:** `./gradlew check`, E2E green, `v1.1.0-rc.3` on the server.

### Phase 4 — Reports and notification preferences
**Deliverables:** SMTP and Slack settings, per-user preferences on the admin users page, `POST /reports/spending`, the dashboard button, status-page events.

**Tests**
- GreenMail (SMTP) and WireMock (Slack):
  - the content is scoped per role (a kid gets only their own);
  - nothing is sent when a channel is disabled or not configured;
  - a failure is reported per channel;
  - 429 on a second send within a minute.
- No secrets appear in logs or status.
- E2E scenario 11: ian enables email for kate, and kate sends her report.

**Gate:** `./gradlew check`, E2E green, `v1.1.0-rc.4` on the server, and one real email plus one real Slack post received.

### Phase 5 — CLI `kl`
**Deliverables:** the `ledger-cli` module, native builds in `release.yml`, login throttling, and the proxy route for `/api/v1/*`.

**Tests**
- CLI integration tests against the real API (Testcontainers), one per command.
- A role check per command for admin, contributor and kid.
- Exit codes.
- The native binary runs `kl login` / `balances` / `expense add` against the smoke stack.
- Throttling returns 429.

**Gate:** the binaries are published on `v1.1.0-rc.5`, and `kl` works from the Mac against the server.

### Phase 6 — Real certificate (needs P-5)
**Deliverables:** `TLS_MODE=cloudflare` in the proxy image and the DNS steps in the runbook.

**Tests:** smoke with `TLS_MODE=cloudflare` against a staging Let's Encrypt endpoint (a test subdomain), and a certificate chain check without `--cacert`.

**Gate:**
- `https://kinder.<domain>:8050` is trusted on every family device without a local root.
- `kl` works without `--ca-cert`.

### Phase 7 — Acceptance and release → tag `v1.1.0`
**Deliverables:** final docs; the full E2E suite with scenarios 1–11; a `README` upgrade section exercised on the server (rc → 1.1.0); a rollback rehearsal (pin the previous tag and restore the backup).

**Gate:**
- `./gradlew check`, `ops/smoke.sh --images v1.1.0` and `./gradlew :e2e:test` are green.
- The server runs `v1.1.0`.
- A restore drill has been done on the server (rec 29).
- Tag `v1.1.0` and publish the GitHub release with the bundle and binaries.

## 7. Configuration added in 1.1.0 (`.env`)

| Variable | Phase | Purpose |
|----------|-------|---------|
| `KL_VERSION` | 1 | Image tag to run (e.g. `1.1.0`) |
| `HTTPS_PORT` | 1 | Default `8050` |
| `TLS_MODE` | 1 / 6 | `local` (default) or `cloudflare` |
| `CADDY_DIR` | 1 | Certificates folder (default `./caddy`) |
| `ACME_EMAIL`, `CLOUDFLARE_API_TOKEN` | 6 | Real certificate |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_FROM`, `SMTP_STARTTLS` | 4 | Email reports |
| `SLACK_WEBHOOK_URL` | 4 | Slack reports |
| `SINGLE_USE_PASSWORD_DAYS` | 2 | Expiry of admin-issued passwords (default 7) |

## 8. Definition of done (1.1.0)
- All gates pass in order; the server (Mac mini) runs `v1.1.0` and the old Mac stack is retired.
- Every v1.0.0 requirement and v1.1.0 version-notes item is covered by at least one named test, listed in a traceability table in `ledger-api/src/test/README.md`. M1's definition of done asked for this table but it was never written, so 1.1.0 creates it (Phase 7).
- `README.md` and `docs/install-macmini.md` match what was released. A fresh install from the release bundle alone (no source) has been done once, in a throwaway project on the server.
- The risks in §9 are mitigated or explicitly accepted.

## 9. Risks (new in 1.1.0)

| ID | Risk | Mitigation |
|----|------|------------|
| R-1.1-01 | Server RAM: two JVMs, PostgreSQL and Caddy on a 4 GB Mac mini | Memory limits and `MaxRAMPercentage`; check RAM at P-4; `docker stats` in the smoke run on the server |
| R-1.1-02 | ~~Container Manager's Docker and compose versions lag behind Docker Desktop~~ **Retired by D-108**: Docker's own apt repo is current | Portable compose (D-107) stays; smoke still runs on the server |
| R-1.1-03 | ~~Synology ACLs and bind-mount ownership block uid 10001~~ **Retired by D-108**: plain ext4, no ACLs | `chown 10001:10001` still in the runbook; `api init` creates folders with the right owner |
| R-1.1-04 | Double posting if the Mac and server stacks both run during the move | The move order in §4.1 (stop the Mac api first); the runbook checklist; the status page shows the host name |
| R-1.1-05 | The router blocks private IPs in public DNS, so `kinder.<domain>` doesn't resolve | Local DNS override on the router, documented |
| R-1.1-06 | The GHCR pull token expires and the server can't upgrade | Fine-grained token with a long expiry; calendar reminder; documented re-login |
| R-1.1-07 | `replace` import wipes the ledger by mistake | Preview, typed `REPLACE`, data-repo commit, documented `git revert` |
| R-1.1-08 | The API exposed on the LAN for the CLI invites password guessing | Login throttling; only `/api/v1/*` routed; HTTPS only |
| R-1.1-09 | A kid's Slack-enabled report lands in a shared channel | Report content is scoped to the requester; Slack is off by default and set by the admin (D-93) |
| R-1.1-10 | Email deliverability (Gmail app passwords, spam folders) | Documented SMTP setup; per-channel failure reporting |
| R-1.1-11 | A GraalVM native-image gap (reflection, TLS) breaks the CLI | `kotlinx.serialization`, no reflection; native binaries tested in CI |
| R-1.1-12 | The app is family-specific (children and users fixed in code), so a "generic" README overpromises | The README says so plainly; configurable children are listed for a later version |
| R-1.1-13 | Intel Mac mini Linux quirks: a 2018 model's T2 chip needs a T2-patched kernel (t2linux project); Wi-Fi drivers or firmware may be missing; fans may not be controlled (noise, heat) | Identify the model at P-4; follow t2linux.org on a T2 model; wired Ethernet only; check temperatures and fan speed under load during the server smoke run |
| R-1.1-14 | The Mac mini stays off after a power cut, so the site and the backups stop until someone presses the button | The power-on-after-power-loss register write in a systemd unit (runbook §3, verified for the model by pulling the plug); catch-up posts missed allowance at start; optionally a small UPS |
| R-1.1-15 | A single home box and a home ISP: a disk or board failure, or an ISP outage (which matters once internet access exists, D-109) | Data repo pushed to GitHub on every change and nightly backup (D-88); any Docker host can be rebuilt from the bundle plus restore; VPS fallback (D-109); LAN use survives an ISP outage, and failed pushes retry hourly |

## 10. Open questions for the owner
1. GitHub owner/org name and repo names (used in image names and the README).
2. The Mac mini: model and year, RAM, whether it has a T2 chip, its hostname (e.g. `kinder-mini`, so `kinder-mini.local`) and the IP to reserve (P-4).
3. *(Answered in D-99 to D-103.)* Whether to confirm the **(proposed)** items above:
   - the CONTRIBUTOR role;
   - the 7-day expiry for single-use passwords;
   - routing `/api/v1` through the proxy for the CLI;
   - four images with the ops commands built in;
   - the import limits.
4. Which SMTP provider to use, and which Slack channel (P-6, Phase 4).
