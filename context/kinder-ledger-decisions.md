# Kinder Ledger — Decisions

Decisions made while converting `wip/kinder-ledger-source.xlsx` into per-child CSVs, plus the product decisions that came out of the same interview (2026-10-03). Each entry notes who made it: **Owner** (answered in interview) or **Analyst** (made during analysis and flagged here for review).

The export is implemented in `wip/export_ledger.py`; code comments reference these IDs.

## CSV export

| ID | Decision | Made by |
|----|----------|---------|
| D-01 | History runs **through 2026-10-03** (export date). Scheduled allowance/interest rows dated after that are not exported. Rows between the last workbook save (2026-07-28) and 2026-10-03 *are* included. | Owner |
| D-02 | Source is the three per-child ledger sheets (`Connor Ledger`, `Kathleen Ledger`, `Elizabeth Ledger`). The `Worksheet-*` and `*-Summary-*` sheets are ignored. | Analyst (confirmed by owner 2026-10-03) |
| D-03 | Kathleen's 2014-11 → 2021-01 history (cached as `#VALUE!`) is **rebuilt** by fixing three cells: row 12 (description typed in the date cell → treated as the same-day interest row), row 58 (stray "Expense (Toy)"/9.97 typed over date and rate → treated as a normal allowance row; the $9.97 is dropped), and row 405 (1930-05-31 → 2020-05-31). The rebuilt spending balance matches the 2021-02-07 audit exactly. | Owner |
| D-04 | **Audit rows are the true balance** (the 2024-05-26 audits follow a large data loss). In the CSV the audit row's amount is the computed difference (new balance − prior balance), so amounts always add up to the balance. Audits that changed nothing are dropped. | Owner |
| D-05 | `amount` is **signed**: positive = deposit, negative = withdrawal. `balance` = previous balance + amount. | Owner |
| D-06 | Rows whose net amount for an account is 0.00 are **dropped**. This removes blank spacer rows, $0 spending allowances before age 6, and empty entries (e.g. Elizabeth 2026-07-25 "Expense (CVS)"). | Owner |
| D-07 | A spreadsheet row that touches several accounts appears **once per account with that account's net amount**. E.g. a Gift→Spending transfer is −2.11 in Gift and +2.11 in Spending; a row with +10 / −91 in Spending becomes −81.00. | Owner |
| D-08 | Obvious **year typos are corrected on the date only**; amounts stay as recorded. Back-dated entries (≤ 9 days out of order) keep their typed date. CSV rows keep the spreadsheet's row order, so balances match the sheet. Corrections: Connor row 456 2021-12-16 → 2018-12-16, Connor row 1036 `4/13/202575` → 2025-04-13, Elizabeth row 134 2019-09-15 → 2018-09-15. (Other year typos are on Investment-only rows, which aren't exported.) | Owner |
| D-09 | Kathleen row 430 "Expense (Toy)" −$10.60, typed 2021-12-20 among Aug 2020 rows → **2020-08-09** (prior row's date; estimated). | Owner |
| D-10 | Kathleen rows 844–845 "Extra (Cash)" +$31.00 and "Extra (from gift)" +$7.92, typed 2025-04-13 but placed in late July 2025 → **2025-07-27** (neighbour date; estimated). | Owner |
| D-11 | Gifts recorded in Spending or Savings before the Gift columns existed (gift columns were first used in **April 2021**) **stay where they were recorded**. | Owner |
| D-12 | Connor's allowance at the full-age rate from age 11 (2022-04-03 → 2024-03-24) is **kept as recorded**, not recomputed at the age-13 rule. See R-04. | Owner |
| D-13 | **Investment is excluded** from the export and from v1; see the v2 requirements. | Owner |
| D-14 | Elizabeth's date of birth is **2015-09-01**. The `9/1/2025` in `kinder-ledger-1.0-notes.md` is a typo. | Owner |
| D-15 | **Rounding**: `balance` = sheet balance rounded to cents (half-up); `amount` = this balance − previous balance. Balances match the sheet exactly; a few interest amounts differ by ±$0.01 from the unrounded figure. | Owner |
| D-16 | Output: `wip/export/<first>-<last>-<type>.csv` (9 files), header `date,description,amount,balance,owner,type`, ISO dates, 2-decimal amounts, descriptions verbatim. Owners: Connor Bouchard, Kathleen Bouchard, Elizabeth Rose. Types: Spending, Savings, Gift. | Owner |
| D-17 | Audit rows are described as `Audit (reconciliation)` (2021-02-07) and `Audit (reconciliation after data loss)` (2024-05-26). Elizabeth row 589, a hard-coded balance reset labelled as a second "Interest (12.68% APR)" row, is treated as her 2024-05-26 audit. | Analyst (confirmed by owner 2026-10-03) |
| D-19 | **Single general-ledger option**: `python wip/export_ledger.py --single` writes only `wip/export/kinder-ledger.csv` (same columns). It has **no Gift rows**: Gift is merged into Spending (D-25). Each row's Spending balance = sheet Spending + Gift balance in cents, and the amount is the change from the prior row. Gift↔Spending transfers net to $0 and are dropped (D-06). Row order is set by D-26. Without the flag, the 9 per-account files are written as before. | Owner |
| D-26 | `kinder-ledger.csv` rows are **ascending by transaction date**. Same-day rows keep the order owner (Connor, Kathleen, Elizabeth), then Spending before Savings, then sheet order. `balance` is **recomputed per owner and account in date order**, so back-dated entries still read as previous balance + amount. The balance belongs to that child's account (e.g. Connor's Spending), not to the account type across all children. To read one account's running balance, filter on `owner` and `type`; consecutive lines in the unfiltered file usually belong to different accounts. End balances and all audit balances are unchanged. The 9 per-account files keep sheet order (D-08). | Owner (date order); Analyst (tie-break, balance recompute; confirmed by owner 2026-10-03) |
| D-18 | The workbook is **re-evaluated from its formulas** instead of trusting Excel's cached values (needed for D-03). The evaluator reproduces every cached numeric value on all three sheets. | Analyst (confirmed by owner 2026-10-03) |

## Product (Kinder Ledger 1.0)

| ID | Decision | Made by |
|----|----------|---------|
| D-20 | Allowance and interest schedules continue **until each child turns 21**. | Owner |
| D-21 | The full-age rate starts at **13 for every child**. | Owner |
| D-22 | For children 13+, any week's allowance can be overridden to **half rate** or **no pay**. Children under 13 can't be overridden. The override can be **set before Sunday** or applied by **adjusting the posted transaction** afterwards. | Owner |
| D-23 | The "Market APR" tier (savings ≥ $10,000) is **entered manually in v1**; automatic lookup is v2. | Owner |
| D-24 | Withdrawals that take an account below $0 are **allowed with a warning**; no interest is charged on negative balances. | Owner |
| D-25 | The app has **two accounts per child (Spending, Savings)**. Gift is **merged into Spending** in the app; the Gift CSVs are still exported separately. | Owner |
| D-27 | **`kinder-ledger.csv` is the source of truth.** It is updated with every transaction (create, edit, delete), so the file is always the complete ledger. | Owner |
| D-28 | **On startup the API reads the CSV and loads it into PostgreSQL**, replacing the ledger table's contents. PostgreSQL is a working copy. Supersedes recommendation 4 (one-off import with a `source` marker). | Owner |
| D-29 | **The API provides all logic and data management; the UI is separate** and talks only to the API. Only the API connects to PostgreSQL or touches the CSV. | Owner |
| D-30 | **Roles:** `ian` is **admin**. `aimee`, `matt`, `michelle`, `kristin`, `laurel` are **read-only for all children**. `connor`, `kate`, and `coop` are **read-only for their own accounts only** (Connor Bouchard, Kathleen Bouchard, Elizabeth Rose). | Owner |
| D-31 | Local `compose.yaml` runs **`postgres:18`** in Docker Desktop. It's bound to **127.0.0.1:5434**, because 5432 (a local PostgreSQL) and 5433 (the `houserose-postgres` container) are already in use on this machine. Credentials are in a git-ignored `.env` (template: `.env.example`), and data is in the `kinder-ledger_pgdata` volume. | Analyst (confirmed by owner 2026-10-03) |
| D-32 | Permissions are **enforced in the API**, not the UI. Own-account users get only their child's rows, balances, and history, and see no totals that include other children. Out-of-scope resources return 404. | Analyst (confirmed by owner 2026-10-03) |

## Implementation (planning interview, 2026-10-03)

The plan is in `kinder-ledger-plan.md`.

| ID | Decision | Made by |
|----|----------|---------|
| D-33 | Milestone **1.0.0-M1 = all of version 1**, delivered in testable phases. | Owner |
| D-34 | Stack: **Kotlin + Spring Boot 4.x on JDK 25**, Gradle Kotlin DSL. UI: **HTMX + JTE** templates. **v2 should offer a Kotlin/WASM UI** using the same JSON API. | Owner |
| D-35 | **Two services**: `ledger-api` (JSON only) and `ledger-ui` (server-rendered HTMX), which calls the API over HTTP. | Owner |
| D-36 | Login is **username + password** (bcrypt). The API issues a **JWT** at `/auth/login`. The UI keeps it in its server-side session and sends it as a Bearer token. | Owner |
| D-37 | First passwords: ian's comes from a one-time `ADMIN_INITIAL_PASSWORD`. Ian sets **temporary passwords** for the other 8, who **must change them at first login**. | Owner |
| D-38 | Read-only users can, within their scope: **see edit history**, **see withholding** (past and future), and **change their own password**. **CSV export is admin only.** | Owner |
| D-39 | Users, withholding overrides, interest settings, and the edit history live in **PostgreSQL tables that the startup load never touches**. A **nightly pg_dump** of those tables goes to `data/backups/` (30 days kept). | Owner |
| D-40 | **CSV v2 format**: `id,date,description,amount,balance,owner,type,kind,rate,status`. A UUID is generated once per row when the v1 seed is migrated. | Owner |
| D-41 | The live CSV is **`data/kinder-ledger.csv`**. `data/` is a **separate git repo**, ignored by the code repo. The API commits after every change and **pushes to `DATA_REPO_REMOTE` when it's set** (the remote is configured later; push is skipped until then). | Owner |
| D-42 | Runs on **Ian's Mac**. The **UI is reachable on the home LAN**; the API and DB are localhost only. No HTTPS in v1. | Owner |
| D-43 | **Everything runs in compose**: `db`, `api`, `ui`, `backup`. Gradle `bootRun` is for development only. | Owner |
| D-44 | Allowance job runs **Sunday 00:05** local time. **Catch-up** runs at startup, hourly, and on demand, posting missed Sundays dated on their Sunday. At most once per child, account and Sunday. Starts after 2026-09-27 (the last allowance in the seed). | Owner |
| D-45 | **Void, don't delete.** `status=void` keeps the row in the CSV and excludes it from balances. | Owner |
| D-46 | Withholding: half rate posts `Allowance (half – withheld)` at the half amount. **No pay posts no rows**; the override (with a required reason) is the record. | Owner |
| D-47 | Admin entries in v1: deposit, withdrawal, edit, void, **audit/adjustment**, **manual interest post**. **No transfers or bulk entry** in v1. | Owner |
| D-48 | Back-dated or edited Savings rows **don't recompute posted interest**. Balances are recomputed, and the API warns with a list of the affected interest rows. | Owner |
| D-49 | The `houserose-postgres` container (`~/src/scratch/house-rose/house-rose-api`) is **unrelated** and is left alone. | Owner |
| D-50 | Imported rows get `kind` from the description prefix (`Beginning Balance` → opening, `Allowance` → allowance, `Interest (` → interest, `Audit` → adjustment, otherwise deposit/withdrawal by sign). **Exception (R-28): a negative `Allowance` row becomes `withdrawal`** (5 rows, Nov 2021); description kept verbatim. Imported interest rows have a **blank `rate`**, because their labels are unreliable (R-18). | Analyst (confirmed by owner 2026-10-03) |
| D-51 | A write that would take any balance below $0 returns **422 `negative-balance`** unless it's resent with `acknowledgeNegativeBalance=true`. This is how "allowed with a warning" (D-24) works. | Analyst (confirmed by owner 2026-10-03) |
| D-52 | The sheet's under-6 rule (all allowance to Savings) is **not implemented**: no child is under 6. Closes open question 15. | Analyst (confirmed by owner 2026-10-03) |
| D-53 | Time zone is **America/New_York** (the Mac's zone) for scheduling and "today". | Analyst (confirmed by owner 2026-10-03) |
| D-54 | Ports: UI `0.0.0.0:8080`, API `127.0.0.1:8081`, DB `127.0.0.1:5434`. | Analyst (confirmed by owner 2026-10-03) |
| D-55 | Libraries: Flyway + `JdbcClient` (no ORM), JGit, springdoc OpenAPI, Testcontainers (`postgres:18`), WireMock, Playwright for Java, Pico.css. | Analyst (confirmed by owner 2026-10-03) |

## Risk review (2026-10-03)

| ID | Decision | Made by |
|----|----------|---------|
| D-56 | **R-01:** Ian sets sheet row 951's rate to 1 today. The seed keeps the **2026-10-03 cutoff**, and the app's catch-up posts 2026-10-04 onwards. Anything else entered in the sheet after 2026-10-03 is **re-entered in the app** during the go-live runbook. The sheet becomes read-only history at go-live. | Owner |
| D-57 | **R-04:** no reversal of Connor's 2022–2024 age-11 overpayment. The 2024-05-26 audit's verified balances already exclude it. | Owner |
| D-58 | **R-25:** `app_user.password_hash` is **excluded from nightly backups**. After a restore, ian signs in with `ADMIN_INITIAL_PASSWORD` and re-issues temporary passwords. The data remote must be private and use a deploy key. | Owner |
| D-59 | **R-02:** entering Aug–Oct 2026 spending (and checking Kathleen's June–July) is a **go-live gate**. | Owner |

## Naming (2026-10-03)

| ID | Decision | Made by |
|----|----------|---------|
| D-60 | **Everything is named kinder-ledger.** The ledger CSV is `kinder-ledger.csv` (seed `wip/export/kinder-ledger.csv`, live `data/kinder-ledger.csv`). The workbook is `wip/kinder-ledger-source.xlsx` (formerly `MiseEnPlace-HouseRoseBank-GeneralLedger.xlsx`; contents unchanged). The Kotlin package and Gradle group are `kinderledger`. **Kept as is:** the two "HouseBank Interest (…)" descriptions in the ledger data (verbatim, D-16, D-56), the workbook's internal sheet titles, and the names of the unrelated `houserose-postgres` / `house-rose-api` project (D-49). | Owner |

## Phase 4 (2026-10-03)

| ID | Decision | Made by |
|----|----------|---------|
| D-61 | **Passwords are 8–72 characters** (72 bytes is bcrypt's limit), and a new password must differ from the current one. | Analyst (confirmed by owner 2026-10-03) |
| D-62 | **R-31: every API call checks the user.** A token works only while its user exists and is enabled, and only if it carries the user's current **token version** (`app_user.token_version`, bumped on every password set or change). Disabling a user or resetting a password ends their logins at once. | Owner |
| D-63 | Non-admin users' edit history shows only events tied to a child (transactions, withholding); user-account events (password changes) are admin only. Transaction lists default to newest first. Errors use problem `type` `urn:kinder-ledger:<code>`. | Analyst (confirmed by owner 2026-10-03) |

## Phase 5 (2026-10-03)

| ID | Decision | Made by |
|----|----------|---------|
| D-64 | Catch-up treats a Sunday as handled for an account if it has **any** allowance row that day, **posted or void**. A voided allowance isn't re-posted; to withhold, use an override. | Analyst (confirmed by owner 2026-10-03) |
| D-65 | Overrides can only be set for Sundays **after 2026-09-27** (the seed's last allowance). Earlier weeks are imported history: edit the transaction instead. Problems: `override-under-13`, `override-before-app`, `override-not-payable` (from the 21st birthday). | Analyst (confirmed by owner 2026-10-03) |
| D-66 | Withholding changes are admin actions and are **posted even if a balance goes below $0**; the response carries the negative-balance warning instead of asking to confirm. | Analyst (confirmed by owner 2026-10-03) |
| D-67 | Scheduled postings are authored by **`system`** (data-repo commits and edit history). One write and commit per Sunday. The ledger clock can be fixed with `ledger.clock.fixed` for tests and E2E only; login tokens always use real time. | Analyst (confirmed by owner 2026-10-03) |

## Phase 6 (2026-10-03)

| ID | Decision | Made by |
|----|----------|---------|
| D-68 | A month counts as done for interest if the child's Savings has **any interest row that month, posted or void** (as D-64). A voided interest row isn't re-posted by catch-up; use a manual post with `replace`. Balances that round to $0.00 interest post nothing. | Analyst (confirmed by owner 2026-10-03) |
| D-69 | **Manual interest post**: only for months after the imported history whose last Sunday has passed; dated on that Sunday; uses the current balance and settings. A month with no applicable interest returns 422 `interest-<reason>` (e.g. `interest-market-rate-missing`). | Analyst (confirmed by owner 2026-10-03) |
| D-70 | **Market rate** is a monthly rate from 0.0000 to 0.1000 with at most 4 decimals. Saving it posts nothing by itself; the next catch-up (hourly, or on demand) does. Interest settings are **admin only** to read and change. Each last Sunday's interest is its own write and commit, after that day's allowance. | Analyst (confirmed by owner 2026-10-03) |

## Phase 7 (2026-10-04)

| ID | Decision | Made by |
|----|----------|---------|
| D-71 | **Amounts in the admin API:** `POST /transactions` takes a positive amount and `kind` (deposit/withdrawal) sets the sign; `PATCH` takes the signed amount as stored, which must fit the row's kind (withdrawals negative; deposits, allowance, interest, opening positive; adjustments non-zero). **No future dates** for new entries, edits or adjustments (guards against year typos, R-12). Descriptions are trimmed, 1–200 characters, no line breaks. | Analyst (confirmed by owner 2026-10-04) |
| D-72 | **Export** includes void rows by default, so an unfiltered export is byte-identical to `kinder-ledger.csv`. Files are named `kinder-ledger[-owner][-type][-from][-to].csv`. | Analyst (confirmed by owner 2026-10-04) |
| D-73 | The **admin account can't be disabled** (422 `cannot-disable-admin`). `/v3/api-docs` is public, because the API is bound to localhost (D-54); its committed snapshot (`ledger-api/src/test/resources/openapi-snapshot.json`) makes contract changes deliberate. | Analyst (confirmed by owner 2026-10-04) |

## Phase 8 (2026-10-28)

| ID | Decision | Made by |
|----|----------|---------|
| D-74 | **HTMX and Pico.css are served from WebJars** inside the UI jar (versions pinned in `libs.versions.toml`), which is how the UI "vendors" them: no CDN, nothing fetched at runtime. The only JavaScript is HTMX. Form problems (validation, the `negative-balance` confirm panel) come back as **422 with the form fragment**; other errors on HTMX requests are retargeted to the page's message area. An API 401 signs the user out and sends them to `/login?expired` (`HX-Redirect` for HTMX). | Analyst (to confirm with owner) |
| D-75 | The OpenAPI snapshot has no examples, so the UI's **WireMock stubs are hand-written JSON fixtures** (`ledger-ui/src/test/resources/stubs`). `StubContractTest` checks each one, field by field, against the snapshot's schemas, so an API contract change fails the UI build until the stubs (and the UI) follow it. | Analyst (to confirm with owner) |
| D-76 | **UI form defaults use the API's today** (`GET /balances` `asOf`), not the UI's clock, so fixed-clock E2E runs work (D-67). The ledger page shows void rows by default, struck through. After a successful deposit or withdrawal the description and amount are cleared, so pressing Post again doesn't post it twice. | Analyst (to confirm with owner) |

## Phase 9 (2026-10-28)

| ID | Decision | Made by |
|----|----------|---------|
| D-77 | **Restore only into an empty database, with the API stopped:** `down -v` → `up -d --wait db` → `ops/restore.sh` → `up -d`. `restore.sh` refuses otherwise. An API started on an empty database would run catch-up before the withholding overrides are back, and post full allowances for withheld weeks. (Smoke step 6 follows this order.) | Analyst (to confirm with owner) |
| D-78 | **Backup file layout:** one plain `kinder-ledger-YYYY-MM-DD.sql` per day holding pre-data + data, a `-- kinder-ledger: post-data` marker line, then post-data. That lets `restore.sh` load the users CSV before the foreign keys that reference `app_user` (e.g. `allowance_override.created_by`). `backup.sh` refuses to keep a dump that contains a bcrypt hash, and records each outcome in `system_event` for the status page. Pruning goes by the date in the file name, since git checkouts reset file times. | Analyst (to confirm with owner) |
| D-79 | **Data-repo push:** in the background after every commit (ledger writes, the v2 migration, the 02:30 backups commit). A failure is recorded and retried hourly. A rejected (diverged) push counts as a failure. For SSH, a `DATA_REPO_KNOWN_HOSTS` file makes host-key checking strict; without one the key is trusted on first use for the life of the API process. | Analyst (to confirm with owner) |
| D-80 | **Compose is parameterised** (`UI_PORT`, `API_PORT`, `POSTGRES_PORT`, `DATA_DIR`), and the db container name follows the project name (still `kinder-ledger-db` by default). That way `ops/smoke.sh` runs a throwaway `kinder-ledger-smoke` project beside the live stack, with its own env file and data repo. Images are `eclipse-temurin:25-jre` with `curl` added for the health check. | Analyst (to confirm with owner) |

## Phase 10 (2026-10-29)

| ID | Decision | Made by |
|----|----------|---------|
| D-81 | **E2E clock:** `LEDGER_FIXED_CLOCK` (a local date-time) fixes the ledger clock, and only then does the API expose `PUT /api/v1/test/clock` (admin only, left out of the OpenAPI contract) to move it. A fixed clock also records a `clock` warning on the status page, so it can't go unnoticed in a real deployment. The E2E suite (`./gradlew :e2e:test`) brings up its own `kinder-ledger-e2e` stack from the frozen seed at 2026-10-03 12:00, like `ops/smoke.sh`. | Analyst (to confirm with owner) |
| D-82 | **This round is the basics:** M1 delivers v1.0.0 of `kinder-ledger-version-notes.md` (HTMX web UI, data model, core functions, tests, API). The v1.1.0+ items (CLI, weekly spending report by email/Slack, TUI, expense entry by other users) are later releases and aren't in M1. Expense entry by READ_ALL users (v1.2.0) will need an access-rule change (D-30), and two of the users it lists, micah and nora, don't exist yet. | Owner (2026-10-29), recorded by analyst |

## After Phase 10 (2026-10-30)

| ID | Decision | Made by |
|----|----------|---------|
| D-83 | **The site is HTTPS** (changes D-42's "no HTTPS in v1"; resolves R-26). A Caddy `proxy` service is the only thing on the LAN: HTTPS on 443 for every name in `SITE_ADDRESSES` (here `loch.local, 10.0.0.105, localhost`), and plain HTTP on 8080 that only redirects to it or serves the root certificate. The UI moves to `127.0.0.1:8082`, trusts the proxy's `X-Forwarded-*` headers, and its session cookie is `Secure` over HTTPS. Certificates come from **Caddy's own local CA**; each device trusts its root once (`ops/export-ca.sh` prints the fingerprint and steps). The CA is kept in `certs/caddy` on the host (git-ignored), so `down -v` doesn't replace it. Port 80 stays with the Mac's own Apache. Still LAN-only; no remote access. | Owner (2026-10-30) |

## v1.1.0 interview (2026-11-01)

The plan is in `kinder-ledger-1.1-plan.md`.

| ID | Decision | Made by |
|----|----------|---------|
| D-84 | **v1.1.0 runs on a Synology NAS (Intel/AMD, DSM 7.2+ with Container Manager)** instead of the Mac. Database and application are installed and configured by one `compose.yaml` plus `.env`. | Owner |
| D-85 | **Prebuilt images:** the code moves to a private **GitHub** repo; GitHub Actions builds versioned images on each `v*` tag and pushes them to **GHCR**. The NAS only needs `compose.yaml` and `.env` (`docker compose pull && up`): no source, JDK or git on the NAS. | Owner |
| D-86 | **The site is served on port 8050, home network only, with a real certificate** for `kinder.<domain>`. No domain is owned yet: buying one and putting its DNS on Cloudflare is a prerequisite, and the certificate is issued by DNS challenge (no ports opened to the internet). Until then the Caddy local CA (D-83) is the fallback. "Public" in the version notes is read as "publicly trusted certificate", not "reachable from the internet". | Owner |
| D-87 | **Move the Mac's live data to the NAS** (the `./data` repo plus the latest backup, restored as usual). The Mac stack stops for good at cut-over; both must never run at once, or allowance would post twice. | Owner |
| D-88 | **The data repo is also pushed to a private GitHub repo** (deploy key, D-41/D-79), so the source of truth survives the NAS. | Owner |
| D-89 | **The seven adults (michelle, matt, aimee, micah, nora, kristin, laurel) can add expense lines:** Spending withdrawals for any child. **Add only**: they can't edit or void, not even their own; ian corrects. Every entry is audited with their name. **micah and nora are new users.** | Owner |
| D-90 | **An adult's expense that takes a Spending balance below $0 asks for confirmation, then posts** with the warning, the same as ian's entries (D-51). | Owner |
| D-91 | **Kids stay read-only, for their own child only** (D-30/D-32 unchanged). **Admin-issued passwords become single-use**: they work for one sign-in, which must end in a password change. | Owner |
| D-92 | **Reports are Spending balances only**, scoped to what the requester can see (a kid sees only their own). | Owner |
| D-93 | **Notification preferences are per user:** email and Slack are each switched on per user, **only by the admin**; the default is **off**, and with no SMTP or Slack settings configured the feature is unavailable. Email goes by **SMTP to the requester's own address**; Slack posts to **one family channel by incoming webhook**. | Owner |
| D-94 | **CLI: a native `kl` binary** (macOS arm64, Linux amd64) that signs in to the server's API over HTTPS like the web UI and covers every web action, under the same role rules (enforced by the server). | Owner |
| D-95 | **Import is CSV v2 only** (as exported). "Add" appends the file's new rows; "truncate and add" **replaces the whole ledger**. Both preview first, need a typed confirmation, and commit to the data repo, so they can be undone with git. | Owner |
| D-96 | **Docs:** a generic `README.md` (any Docker host) plus `docs/install-synology.md`, the concrete runbook for this NAS. | Owner |
| D-97 | **Build order: deploy first**: port 8050, images and the NAS move; then users and roles; import/export and the dashboard; reports; the CLI; and the real certificate once the domain exists. | Owner |

## v1.1.0 review (2026-11-21)

| ID | Decision | Made by |
|----|----------|---------|
| D-98 | **Withholding applies to Spending only; Savings always gets the full allowance** (changes D-46 for Savings). Half rate posts Spending as `Allowance (half – withheld)` at age × $0.50 and Savings as a full `Allowance`; no pay posts **no Spending row** but still posts Savings. Saving an override again on a Sunday already posted under the old rule repairs its Savings row (edit, or re-post where it was voided). Catch-up posts Savings even under a `none` override. | Owner |
| D-99 | **Admin-issued single-use passwords expire after 7 days** unused (`SINGLE_USE_PASSWORD_DAYS`, default 7). Confirms the 1.1 plan proposal. | Owner |
| D-100 | **The CLI reaches the API through the proxy:** Caddy routes only `/api/v1/*` on 8050 to the API (changes D-54). Login is throttled (5 failures per username or IP in 15 minutes → 429 for 15 minutes) and CORS stays off. **Import limits:** 10 MB per file, previews expire after 15 minutes. | Owner |
| D-101 | **Four custom images on GHCR** (`kinder-ledger-api`, `-ui`, `-proxy`, `-backup`), multi-arch (amd64, arm64), with the ops commands built in (`api init`, `backup restore`, `proxy export-ca`). The server needs only `compose.yaml` and `.env`. | Owner |
| D-102 | **New `CONTRIBUTOR` role** for the seven adults (READ_ALL plus adding Spending expenses). `READ_ALL` stays as a view-only role nobody holds after the migration. | Owner |
| D-103 | **The GHCR owner is a parameter** until the GitHub repo exists: compose uses `${GHCR_OWNER}`, CI uses `github.repository_owner`. | Owner |

## v1.1.0 Phase 1 (2026-11-21)

Choices made while building Phase 1 (`kinder-ledger-1.1-phase1-tasks.md`).

| ID | Decision | Made by |
|----|----------|---------|
| D-104 | **One HTTPS port, no HTTP port:** Caddy runs as uid 10001 on 8443 inside the container, published as `${HTTPS_PORT:-8050}`. Plain HTTP sent to that port is redirected by the `http_redirect` listener wrapper. The 8080 redirect/CA-download port of D-83 is dropped (`HTTP_PORT` removed). Phones fetch the root from `https://<server>:8050/kinder-ledger-ca.crt` after one warning, and check the fingerprint shown by `docker compose exec proxy export-ca`. | Analyst (to confirm with owner) |
| D-105 | **In-image ops:** `api init --seed -\|--empty` is a JGit subcommand of the API jar, reading the seed on stdin. `backup restore [file]` refuses while any other client is connected to the database (`pg_stat_activity`), or when the database isn't empty (D-77 kept without docker access). `proxy export-ca` is used with `exec`, not `run`. The repo's `ops/*.sh` 1.0 scripts stay frozen, because the live Mac stack bind-mounts them, and are removed after the move. | Analyst (to confirm with owner) |
| D-106 | **Image tags:** releases use semver tags; an `rc` gets only `<version>` and `sha-*`. `1.1` and `latest` move only on final releases, which differs from the literal §6 of the 1.1 plan. Image paths use the lowercased GitHub owner, and the release bundle's `compose.yaml` presets the owner and version. | Analyst (to confirm with owner) |
| D-107 | **Compose stays portable** (R-1.1-02): smoke and E2E pass `--env-file` on every call (no `COMPOSE_ENV_FILES`), and always export `COMPOSE_PROJECT_NAME`, because the db `container_name` interpolates it. The optional key-file mounts default to `/dev/null`. `compose.yaml` refuses to run without `GHCR_OWNER`. | Analyst (to confirm with owner) |

## Hosting change (2026-11-21)

| ID | Decision | Made by |
|----|----------|---------|
| D-108 | **The server is an Intel Mac mini running Ubuntu Server LTS with Docker Engine and the compose plugin**, instead of the Synology NAS (changes D-84). It runs the same linux/amd64 images from GHCR, with only `compose.yaml` + `.env` on the box (D-85 unchanged). The NAS isn't used to run the app; it may serve as a backup target later. The runbook is `docs/install-macmini.md`; `docs/install-synology.md` is kept for reference, not maintained. | Owner |
| D-109 | **Internet access comes later through Cloudflare Tunnel plus Cloudflare Access**, from the same home server: a `cloudflared` container connects out, with no port forwarding, and Access (email one-time code, free tier) sits in front of the app's own login. Until then the site stays LAN-only (D-86's "home network only" holds for 1.1.0). If home hosting proves unreliable, the same compose bundle moves to a small VPS by backup and restore. | Owner |
| D-110 | **No Kubernetes in 1.1.x.** Docker Compose on the Mac mini; k3s is reconsidered with the v2.0.0 "kubernetes support" item. | Owner |

## v1.1.0 Phase 2 (2026-12-01)

Choices made while building Phase 2 (`kinder-ledger-1.1-phase2-tasks.md`).

| ID | Decision | Made by |
|----|----------|---------|
| D-111 | **Single-use passwords:** the first sign-in clears the stored hash (a compare-and-set, so of two racing sign-ins exactly one wins) and returns a `pwd_change` token that can call only `/me` and the password change. That first change needs no current password. Expiry is checked at sign-in against real time and fails with the same generic 401. A user may choose the same string ian issued; nothing is left to compare against. Using a single-use password isn't audited; issuing and changing are. | Analyst (to confirm with owner) |
| D-112 | **`ADMIN_INITIAL_PASSWORD` is re-applied at start** while ian has no password or an expired single-use one (his only recovery from a lost session). Blank it in `.env` once live. At the V3 upgrade, pending 1.0 temporary passwords become single-use with 7 days from the upgrade. | Analyst (to confirm with owner) |
| D-113 | **Roles change only between CONTRIBUTOR and READ_ALL**, by ian; there is never a second admin, and kids stay READ_OWN. A role change signs the user out (`token_version`). Contributors' expenses are audited as `create` under their own name. | Analyst (to confirm with owner) |
| D-114 | **Phase 4 will have to extend the users backup** (`email`, `email_enabled`, `slack_enabled` aren't in it), which ends the byte-identical rule between `ledger-backup/*.sh` and the frozen `ops/` copies. | Analyst (to confirm with owner) |
