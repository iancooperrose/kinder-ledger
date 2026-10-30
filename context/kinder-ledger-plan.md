# Kinder Ledger — Implementation Plan for 1.0.0-M1

**Status: final.** Risks, decisions and recommendations were reviewed with the owner on 2026-10-03.

Milestone **1.0.0-M1 delivers all of version 1** (D-33), built in 11 phases. Each phase ends with automated tests and a **gate**: a command that must pass before the next phase starts. Inputs:

- Rules: `kinder-ledger-requirements.md`, `kinder-ledger-1.0-notes.md`
- Decisions: `kinder-ledger-decisions.md` (D-xx)
- Risks: `kinder-ledger-risks.md` (R-xx)
- Recommendations: `kinder-ledger-recommendations.md`
- Terms: `kinder-ledger-terms.md`
- Seed data: `wip/export/kinder-ledger.csv` (3,857 rows, last row 2026-09-27)

Interview date: 2026-10-03.

## 0. Prerequisites (before Phase 0)

| # | Task | Owner | Ref |
|---|------|-------|-----|
| P-1 | Set sheet row 951's rate to 1 (Kathleen, 2026-10-04) **today**. Keep using the corrected sheet until go-live. | Ian | R-01, D-56 |
| P-2 | Initial commit on `main`: `context/`, `compose.yaml`, `.env.example`, `.gitignore`, `wip/` (script, workbook, frozen seed). Not `.env`. Then branch `m1/phase-0`. | Claude | Rec 27 |
| P-3 | Don't re-run `wip/export_ledger.py`. The seed is frozen at the 2026-10-03 cutoff. | All | D-56, R-20 |

---

## 1. Target architecture

```
 browser (home LAN)                        Mac (Docker Desktop, compose project "kinder-ledger")
 ─────────────────                         ──────────────────────────────────────────────────────
  HTMX pages  ──HTTP :8080──▶  ledger-ui  ──HTTP + Bearer JWT──▶  ledger-api  ──JDBC──▶  db (postgres:18)
                               (Spring Boot,                       (Spring Boot,           127.0.0.1:5434
                                JTE + HTMX,                         JSON only)
                                session cookie)                         │
                                                                         │ read/write + JGit commit/push
                                                                         ▼
                                                                 ./data  (separate git repo)
                                                                   kinder-ledger.csv              ← source of truth
                                                                   backups/*.sql                  ← nightly, from "backup"
                                                                         ▲
                                                     backup (postgres:18 image, pg_dump at 02:15)
```

| Concern | Choice | Decision |
|---------|--------|----------|
| Language / runtime | Kotlin 2.x, **JDK 25**, **Spring Boot 4.x**, Gradle Kotlin DSL with a version catalog | D-34 |
| API | `ledger-api`: Spring Web MVC, JSON only, RFC 9457 problem details, OpenAPI via springdoc | D-29, D-35 |
| UI | `ledger-ui`: Spring Web MVC + **JTE** (`.kte`) + **HTMX 2** (served from a WebJar in the jar). Calls the API with `RestClient` | D-34, D-35, D-74 |
| Future UI | v2 Kotlin/WASM UI uses the same JSON API and login flow | D-34 |
| Persistence | PostgreSQL 18, **Flyway** migrations, Spring `JdbcClient` (no ORM) | D-55 |
| Source of truth | `data/kinder-ledger.csv`, CSV **v2** format (§2) | D-27, D-40, D-41 |
| CSV versioning | `data/` is its own git repo, ignored by the code repo. The API commits with **JGit** after every change and pushes if `DATA_REPO_REMOTE` is set | D-41 |
| Auth | Username + password (bcrypt). API `POST /auth/login` → HS256 **JWT** (8 h). The UI keeps the JWT in its server-side session | D-36 |
| Roles | `ADMIN`, `READ_ALL`, `READ_OWN` (+ owner scope) | D-30, D-38 |
| Scheduling | Spring `@Scheduled`, zone `America/New_York`, injected `java.time.Clock` | D-44, D-53 |
| Runtime | Everything in `compose.yaml`: `db`, `api`, `ui`, `backup` | D-43 |
| Network | HTTPS proxy (Caddy, local CA) on `0.0.0.0:443`, HTTP→HTTPS on `:8080` (LAN); UI on `127.0.0.1:8082`; API on `127.0.0.1:8081`; DB on `127.0.0.1:5434` | D-42, D-54, D-83 |
| Tests | JUnit 5 + Kotest assertions, **Testcontainers** (`postgres:18`), WireMock (UI), **Playwright for Java** (E2E) | D-55 |

### Repository layout (end of M1)

```
kinder-ledger/
├── settings.gradle.kts             # includes ledger-domain, ledger-api, ledger-ui, e2e
├── build.gradle.kts
├── gradle/libs.versions.toml
├── compose.yaml                    # db, api, ui, backup
├── .env.example  .env (ignored)
├── .gitignore                      # .env, data/, build/
├── ledger-domain/                  # pure Kotlin: money, ages, allowance, interest, CSV codec, balances (no Spring)
├── ledger-api/                     # Spring Boot JSON API, Flyway, JGit, schedulers
├── ledger-ui/                      # Spring Boot HTMX/JTE UI
├── e2e/                            # Playwright tests against the running compose stack
├── ops/
│   ├── init-data-repo.sh           # creates ./data git repo from the seed export
│   ├── backup.sh                   # backup container entrypoint (pg_dump loop)
│   ├── restore.sh                  # restore non-ledger tables from a dump
│   └── smoke.sh                    # full-stack smoke test (Phase 9 gate)
├── data/                           # SEPARATE git repo (ignored here)
├── context/                        # these documents
└── wip/                            # export script + seed export (read-only from now on)
```

---

## 2. CSV v2 format (source of truth)

Header (D-40):

```
id,date,description,amount,balance,owner,type,kind,rate,status
```

| Column | Rule |
|--------|------|
| `id` | UUID v7 (time-ordered). Generated **once**, when the v1 seed is first migrated. Never changes. |
| `date` | ISO `YYYY-MM-DD`. |
| `description` | Free text. RFC 4180 quoting (one seed row contains a comma). |
| `amount` | Signed, 2 decimals (D-05). Void rows keep their original amount. |
| `balance` | Running balance per `owner` + `type` over **posted** rows in file order (D-26). A void row carries the balance of the previous posted row. Always recomputed by the API; never trusted on input except for validation. |
| `owner` | `Connor Bouchard` \| `Kathleen Bouchard` \| `Elizabeth Rose`. |
| `type` | `Spending` \| `Savings`. |
| `kind` | `opening` \| `allowance` \| `interest` \| `deposit` \| `withdrawal` \| `adjustment` \| `transfer` (historic only; the seed has none after the Gift merge). |
| `rate` | Monthly rate as a decimal with 4 places (e.g. `0.0200`) on **app-posted** interest rows. Blank otherwise (imported interest labels are unreliable, R-18; D-50). |
| `status` | `posted` \| `void` (D-45). |

**File order:** ascending `date`, then owner (Connor, Kathleen, Elizabeth), then Spending before Savings (D-26). Rows with the same date, owner and account keep **insertion order**: that's sheet order for the seed and posting order for app rows, so a Sunday's allowance comes before that day's interest because it's posted first. Line endings are **CRLF** (RFC 4180, as in the seed). The data repo's `.gitattributes` marks `*.csv -text`.

**Migrating v1 to v2 (one time, on the first API start that sees a v1 header)**, D-50:
- `Beginning Balance` → `opening`; `Allowance…` with amount > 0 → `allowance`; `Interest (…` → `interest`; `Audit…` → `adjustment`; everything else → `deposit` if amount > 0, otherwise `withdrawal`. "Everything else" includes "HouseBank Interest on Loan" (−) and the **5 negative `Allowance` rows** (R-28), which become `withdrawal`.
- `rate` blank, `status` = `posted`, a new `id` per row.
- Balances must be **unchanged**. The migration is committed to the data repo as `migrate ledger to csv v2 (3857 rows)`.

**Validation (on every load):** header exact; ids unique and valid; enums valid; dates parse; 2-decimal amounts; file order as above; every `balance` = recomputed running balance. Any failure stops the API from becoming ready. The database is **not** touched, and the error names the line and the rule that failed.

---

## 3. Database schema (Flyway `V1__init.sql` …)

| Table | Reloaded at startup? | Purpose |
|-------|----------------------|---------|
| `ledger_transaction` | **Yes**, truncated and re-inserted from the CSV in one DB transaction | Mirror of the CSV v2 columns + `seq` (file position). Indexed on (`owner_id`, `type`, `date`), `kind`, `status`. No uniqueness on history (the seed has duplicate same-day allowance and interest rows; R-28). |
| `child` | No (seeded by Flyway) | `id` slug (`connor-bouchard`, `kathleen-bouchard`, `elizabeth-rose`), `owner_name`, `nickname` (Connor, Kate, Coop), `dob`. |
| `app_user` | No | `username`, `password_hash` (nullable until set), `role`, `owner_id` (READ_OWN only), `must_change_password`, `enabled`, timestamps. Seeded: the 9 users from D-30. |
| `allowance_override` | No | (`owner_id`, `sunday`) PK, `mode` (`half` \| `none`), `reason` (required), `created_by`, `created_at`. `full` = no row. |
| `interest_tier` | No (seeded) | `min_balance`, `max_balance`, `monthly_rate` (null = market), `label`. Seeded from the requirements table. |
| `setting` | No | `market_monthly_rate` (null until entered; D-23), `allowance_catch_up_after` = `2026-09-27`. |
| `audit_event` | No | `id`, `at`, `username`, `action` (`create` \| `edit` \| `void` \| `override_set` \| `override_cleared` \| `adjust` \| `interest_post` \| `job_post` \| `user_*` \| `setting_*`), `txn_id` (nullable, no FK because the ledger table is reloaded), `owner_id`, `before` jsonb, `after` jsonb, `data_commit` (git SHA). |
| `system_event` | No | Load, commit, push, backup and job outcomes, used by the status page. |

---

## 4. Core behaviours (implemented in `ledger-domain`, wired in `ledger-api`)

### 4.1 Startup load (D-28, recommendation 19)
1. Flyway migrates.
2. Take the **writer lock** (in-JVM `ReentrantLock` + `pg_advisory_lock`).
3. Read `data/kinder-ledger.csv`. If the header is v1, migrate (§2), write, and commit.
4. Validate (§2). On failure, readiness stays `DOWN` with the reason and the DB is left as it was.
5. In one DB transaction: `TRUNCATE ledger_transaction`, then batch-insert all rows. Commit.
6. Record a `system_event` (row count, file SHA-256, data-repo HEAD).
7. Release the lock, then run **allowance/interest catch-up** (§4.4).
8. Readiness `UP`.

### 4.2 Write path (D-27, R-22, R-23, recommendation 20)
Every change (create, edit, void, adjust, job post, override applied to posted rows) runs this sequence:
1. Take the writer lock.
2. Load the current rows from the DB. If they don't match the CSV (it was edited by hand), reload from the CSV first, so the write keeps the hand edit (R-22).
3. Apply the operations in memory (create / edit / void, all or nothing), re-sort (§2), and recompute all balances.
4. Collect **warnings** for the accounts touched, from the first changed row onwards:
   - any posted row whose balance this change made, or left, below $0 (D-24). Old negative balances elsewhere don't warn (R-17).
   - for Savings, the posted interest rows after the change, which aren't recomputed (D-48).
5. If there's a negative-balance warning and the request doesn't include `acknowledgeNegativeBalance=true`, return **422** `negative-balance` with the projected balances. Nothing is written (D-51).
6. Write the CSV to `data/.kinder-ledger.csv.tmp`, `fsync`, then **atomic rename**. If this fails, return 500; nothing else is written.
7. In one DB transaction, replace the ledger rows and write the `audit_event` rows (before/after in CSV v2 column names).
   - **If the transaction fails, put back the previous CSV** (atomic rename again) and return 500, so a write reported as failed leaves no trace.
   - Only if putting the CSV back also fails does the API reload the DB from the CSV.
8. JGit commit `kinder-ledger.csv`, authored by the user, with one line per operation: `<action> <txn-id> by <username>: <description> <amount>`. Store the SHA on the `audit_event` rows.
   - **A failed commit doesn't fail the request**: the CSV and the DB already agree. It's logged to `system_event`, and the next commit includes the change.
9. If `DATA_REPO_REMOTE` is set, push asynchronously. A failed push is retried hourly and logged to `system_event`; it never fails the request.
10. Release the lock and return `{ transactions, warnings[] }`.

### 4.3 Allowance (requirements, D-20, D-21, D-22, D-46)
- `ageOn(date)` uses the calendar birthday.
- A Sunday `S` is payable for a child if `S < 21st birthday`. Last payable Sundays: Connor **2032-03-28**, Kate **2034-10-08**, Elizabeth **2036-08-31**.
- Base amount per account: age < 13 → `age × 0.50`; age ≥ 13 → `age × 1.00`.
- Overrides apply only if the child is ≥ 13 on `S`, and only to Sundays after 2026-09-27 (D-65); otherwise the API rejects them with 422 (`override-under-13`, `override-before-app`, `override-not-payable`).
  - `half` → `age × 0.50` per account, description `Allowance (half – withheld)`.
  - `none` → no rows. The override record (with its reason) is what shows up.
- Posting is two rows (Spending, then Savings), description `Allowance`, kind `allowance`.
- **Changing an override after the allowance has posted** (D-22):
  - full → half: edit both rows to the half amount and description.
  - full/half → none: void both rows.
  - none → full/half: post fresh rows.
  - half → full: edit back.
  - All of these are audited, and are posted even if a balance goes below $0, with a warning (D-66).
- Sample values: 2026-10-04 Connor $15.00, Kate $6.00, Elizabeth $5.50 (each account). **2026-10-11 Kate $13.00** (13 on 2026-10-09).

### 4.4 Scheduler & catch-up (D-44)
- Cron `0 5 0 * * SUN`, zone `America/New_York`. Catch-up also runs **at startup** and **hourly**, and an admin can trigger it.
- Catch-up: for each child and each Sunday `S` with `allowance_catch_up_after < S ≤ today`:
  - Skip if the child already has an allowance row dated `S` for that account, **posted or void** (D-64), or a `none` override for `S`.
  - Otherwise post allowance for `S` (dated `S`).
  - Then, if `S` is the **last Sunday of its month**, run interest for `S` (§4.5).
- Posts are processed in date order, one write and data-repo commit per Sunday, authored by `system` (D-67), so a long gap backfills correctly. Running it again is a no-op (idempotent).

### 4.5 Savings interest (requirements, D-23, D-24, R-18)
- Runs on the last Sunday of each month, **after** that Sunday's allowance, while the child is under 21.
- `B` = the Savings balance after all posted rows dated ≤ `S`.
- If `B ≤ 0`, nothing is posted. Otherwise pick the tier by `B`; boundaries are inclusive at the lower bound (999.99 → 2.00%; 1000.00 → 1.50%).
- `amount = round_half_up(B × rate, 2)`. If that rounds to 0, nothing is posted.
- Description = that tier's label. Store `rate`. Kind `interest`.
- **Market tier** (B ≥ 10,000) with no `market_monthly_rate` set: post nothing, raise a `system_event` warning shown on the admin status page, and re-check on each catch-up. No child is close today (Connor's Savings is $6,992.64).
- An interest row (posted or void) already exists for that child and month → skip (D-68). Manual re-post: §4.6.
- Each last Sunday's interest is a separate write and commit, after that day's allowance (D-70). A dry run includes it.
- First app-posted interest: **2026-10-25**.

### 4.6 Admin operations (D-47)
- **Deposit / withdrawal:** owner, type, date (not in the future), description (1–200 characters, one line), amount > 0 (sign comes from the kind) (D-71).
- **Edit:** `date`, `description`, signed `amount` of any posted row; the sign must fit the kind (D-71). Owner, type and kind can't change; void the row and re-enter instead.
- **Void:** `status=void` (D-45). Can't be undone in M1 (enter a new row instead).
- **Audit / adjustment:** owner, type, as-of date, verified balance. Posts `Audit (reconciliation)`, kind `adjustment`, amount = verified − computed. A difference of 0 posts nothing (D-04).
- **Manual interest post:** owner + month (after the imported history, last Sunday passed; D-69). If an interest row exists for that month, it's refused unless `replace=true`, which voids the old row and posts a new one using the current balance and settings (e.g. after entering the Market APR).
- **Settings:** Market monthly rate, 0.0000–0.1000 with ≤ 4 decimals (admin only, D-70). Interest tiers are read-only in M1 (seeded).
- **Users:** set temporary password (forces a change), enable/disable (takes effect at once; the admin can't be disabled, D-73).
- **Export CSV:** admin only (D-38). Filters: owner, type, from, to, kind, include void (default yes, so an unfiltered export equals the source of truth, D-72). Columns = CSV v2.

### 4.7 Access control (D-30, D-32, D-38)

| Capability | ADMIN (ian) | READ_ALL (aimee, matt, michelle, kristin, laurel) | READ_OWN (connor, kate, coop) |
|------------|:--:|:--:|:--:|
| View balances & ledger | all | all | own child only |
| View transaction edit history | all | all | own child only |
| View withholding (past & future) | all | all | own child only |
| Change own password | ✓ | ✓ | ✓ |
| Export CSV | ✓ | — | — |
| Any write, settings, users, jobs, status | ✓ | — | — |

- Enforced in API method security plus a repository-level **owner-scope filter**. Every query for a READ_OWN user is constrained to their `owner_id`.
- Requests for another child's resource return **404**, not 403, so they don't reveal that it exists.
- Totals across children are never returned to READ_OWN.
- A JWT with `pwd_change=true` may only call `POST /auth/password` and `GET /me`.
- Every call also checks that the user is still enabled and that the token carries their current token version, bumped on every password set or change (D-62, R-31).

---

## 5. API surface (`/api/v1`, JSON)

| Method & path | Roles |
|---------------|-------|
| `POST /auth/login` → `{token, expiresAt, user}` | public |
| `POST /auth/password` | any authenticated |
| `GET /me` | any |
| `GET /children` | scoped |
| `GET /balances?asOf=` | scoped |
| `GET /transactions?owner&type&from&to&kind&q&includeVoid&page&size&sort` | scoped |
| `GET /transactions/{id}` · `GET /transactions/{id}/history` | scoped |
| `GET /audit-events?owner&from&to&action` | scoped |
| `GET /children/{owner}/overrides?from&to` · `GET /children/{owner}/schedule?weeks=8` | scoped |
| `PUT /children/{owner}/overrides/{sunday}` `{mode, reason}` · `DELETE …` | admin |
| `POST /transactions` · `PATCH /transactions/{id}` · `POST /transactions/{id}/void` | admin |
| `POST /adjustments` · `POST /interest/postings` | admin |
| `GET/PUT /settings/interest` | admin |
| `POST /jobs/catch-up?dryRun=` · `GET /system/status` | admin |
| `GET /export.csv?…` | admin |
| `GET /users` · `POST /users/{username}/password` · `PATCH /users/{username}` | admin |
| `GET /actuator/health/{liveness,readiness}` | public, localhost |

Errors are RFC 9457 problem JSON with a stable `type` (`negative-balance`, `override-under-13`, `interest-exists`, `password-change-required`, `validation`, `not-found`).

## 6. UI pages (`ledger-ui`, HTMX)

| Page | Who | HTMX behaviour |
|------|-----|----------------|
| `/login`, `/password` | all | Forced redirect to `/password` while a change is required |
| `/` Dashboard | all (scoped) | Balance cards per child and account; negative balances in red; next allowance; withholding badge |
| `/ledger` | all (scoped) | Filter bar (child, account, dates, kind, text) → `hx-get` table fragment; paging; voided rows struck through; negative balances highlighted |
| `/transactions/{id}` | all (scoped) | Detail + edit history; admin sees the inline edit and void forms |
| `/transactions/new` | admin | Deposit/withdrawal form; a 422 negative-balance response swaps in a confirm panel |
| `/withholding` | all (scoped), edit = admin | Per child aged 13+: past 8 and next 8 Sundays, with full/half/none and reason |
| `/admin/adjust`, `/admin/interest` | admin | Audit entry; manual interest post / replace |
| `/admin/settings`, `/admin/users`, `/admin/status` | admin | Market rate; temporary passwords; load/commit/push/backup/job status and warnings |
| `/export` | admin | Filter form → download `export.csv` |

- The UI holds the JWT in its HTTP session (`HttpOnly`, `SameSite=Lax` cookie, `Secure` over HTTPS, D-83).
- CSRF protection is on for all UI forms.
- An API 401 → redirect to `/login`.

---

## 7. Phases

Each phase lists its **deliverables**, its **tests**, and a **gate**. Don't start a phase until the previous gate passes. Commit at the end of each phase as `M1-P<n>: <summary>`.

### Phase 0 — Toolchain & skeleton
**Deliverables**
- `sdk install java 25-tem` (keep GraalVM 21 for other work). Add `.sdkmanrc`.
- Gradle wrapper; `settings.gradle.kts` with `ledger-domain`, `ledger-api`, `ledger-ui`, `e2e`; `libs.versions.toml` (Spring Boot 4.x, Kotlin 2.x, Testcontainers, JGit, JTE, Playwright, WireMock, Kotest assertions).
- `ledger-api` and `ledger-ui` each start with an empty Spring Boot app and actuator.
- `.gitignore`: `.env`, `data/`, `build/`, `.gradle/`.
- Keep the existing `compose.yaml` `db` service (D-31).

**Tests:** a context-loads test for each app; one Testcontainers test in `ledger-api` connects to `postgres:18`.

**Gate:** `./gradlew check` is green, and `docker compose up -d db` reports healthy.

### Phase 1 — Data repo & CSV v2 codec (`ledger-domain`)
**Deliverables**
- `ops/init-data-repo.sh`: refuses if `data/.git` already exists. Otherwise it runs `git init data`, copies `wip/export/kinder-ledger.csv`, and commits `seed from spreadsheet export (cutoff 2026-10-03)`.
- `Money` (BigDecimal, scale 2, HALF_UP); `LedgerRow`; `CsvLedgerCodec` (v1 read, v2 read/write, RFC 4180); `LedgerOrdering`; `BalanceCalculator`; `KindClassifier` (D-50); `LedgerValidator`.

**Tests (unit)**
- Golden test on the real seed: 3,857 rows parsed; v1→v2 migration keeps every balance; end balances = Connor Spending 194.46 / Savings 6,992.64; Kathleen 116.42 / 4,782.36; Elizabeth 116.01 / 3,669.07.
- Kind counts: allowance **3,024**, interest **439**, withdrawal **246** (including the 5 negative `Allowance` rows, R-28), deposit **137**, adjustment **8**, opening **3** (total 3,857).
- Round-trip: v2 write → read gives identical rows and identical bytes.
- Validation failures each have a fixture: bad header, duplicate id, bad enum, bad amount, out-of-order date, wrong balance. Each reports the line number.
- Void rows are excluded from balances.

**Gate:** `./gradlew :ledger-domain:test`, and `ops/init-data-repo.sh` produces a data repo with one commit.

### Phase 2 — Schema & startup load (`ledger-api`)
**Deliverables:** Flyway `V1__init.sql` (§3) with seeds for `child`, `app_user` (no passwords), `interest_tier`, `setting`. Also `LedgerLoader` (§4.1) with v1 auto-migration and commit, and a readiness indicator. Config: `ledger.data-dir`, `ledger.csv-file`, `ledger.zone`.

**Tests (integration, Testcontainers + temp data repo)**
- First start on the v1 seed → CSV is v2, one new commit, 3,857 rows in the DB, balances match.
- Second start → no new commit; same ids.
- Corrupt the CSV → readiness `DOWN` with the line number, and the previous DB rows are still present.
- Non-ledger tables (users, overrides, audit) survive a reload.
- A hand edit to the CSV is picked up after a restart (R-22).

**Gate:** `./gradlew :ledger-api:test --tests '*Load*'`.

### Phase 3 — Write path, git commits, audit trail
**Deliverables:** `LedgerWriter` (§4.2), `DataRepo` (JGit commit; push is a stub until Phase 9), `AuditService`. Internal service API for create, edit, void and adjust (no HTTP yet).

**Tests (integration)**
- Create → CSV row added in the right position, balances correct, DB matches the CSV, one commit with the expected message, `audit_event` with before/after and SHA.
- Back-dated edit recomputes every later balance for that account only.
- A Savings edit before an interest row returns a warning listing that row; the interest amount is unchanged (D-48).
- Void → balances exclude the row, and the row stays in the CSV.
- Negative result without acknowledgement → 422-equivalent error, nothing written; with acknowledgement → written plus a warning.
- Failure injection:
  - Temp-file write fails → CSV, DB and git unchanged.
  - DB fails after the rename → the API reloads from the CSV and they agree.
- 20 parallel writes are serialised; the final CSV validates.
- **Parity check:** after each test, the DB rows equal the parsed CSV rows.

**Gate:** `./gradlew :ledger-api:test --tests '*Write*'`.

### Phase 4 — Authentication & authorisation
**Deliverables:** `/auth/login`, `/auth/password`, `/me`; bcrypt (cost 12); JWT HS256 signed with `JWT_SECRET` (≥ 32 bytes, from `.env`), 8 h lifetime, claims `sub`, `role`, `owner`, `pwd_change`. `ADMIN_INITIAL_PASSWORD` sets ian's hash at startup **whenever ian has no hash**: on the first start, and after a restore, because backups have no hashes (D-37, D-58). Admin `POST /users/{u}/password` sets a temporary password and `must_change_password`. Owner-scope filter. Read-only endpoints from §5: `children`, `balances`, `transactions`, `history`, `audit-events`, `overrides` GET. (`schedule` moves to Phase 5, since it needs the allowance rules.) Passwords 8–72 characters (D-61).

**Tests**
- A **parameterised access matrix**: 9 users × every endpoint in §5 → the expected 200/201/403/404.
  - connor gets 404 for Kathleen's transaction id, and gets only Connor rows from `/transactions` with no owner filter or with `owner=kathleen-bouchard`.
  - kate and coop likewise for their own child.
  - READ_ALL gets 403 on every write and on `/export.csv`.
- Login with a wrong password → 401, with a generic message and no difference in timing.
- Users without a password can't log in.
- A `pwd_change` token is blocked everywhere except `/auth/password` and `/me`.
- An expired or tampered JWT → 401.

**Gate:** `./gradlew :ledger-api:test --tests '*Auth*' --tests '*Access*'`.

### Phase 5 — Allowance engine & scheduler
**Deliverables:** `AllowanceCalculator` (domain), `AllowanceService`, overrides API (§5), `GET /children/{owner}/schedule` (moved from Phase 4), `CatchUpJob` (§4.4) with `Clock` injection, `POST /jobs/catch-up`. **`dryRun=true`** returns the planned allowance and interest rows without writing anything, for the go-live cross-check (rec 28). Config `ledger.catch-up-on-start` (env `LEDGER_CATCHUP_ON_START`, default `true`).

**Tests**
- Unit, table-driven:
  - Ages across birthdays: Kate 2026-10-04 → 12 → $6.00; 2026-10-11 → 13 → $13.00.
  - Elizabeth 2028-08-27 → 12 → $6.00; 2028-09-03 → 13 → $13.00.
  - Connor 2032-03-28 paid; 2032-04-04 not paid.
  - Kate 2034-10-08 paid; 2034-10-15 not paid.
- Overrides: half/none for 13+; under-13 → 422; set before Sunday → posted at the override; changed after posting → edit or void per §4.3 and audited.
- Catch-up with the clock at 2026-10-03 → nothing to post. Clock at 2026-10-12 → posts 10/04 and 10/11 (12 rows) in order; running again posts nothing.
- A `none` override counts as "handled".
- Restart mid-gap → no duplicates.
- A dry run returns the same rows a real run then posts, and leaves the CSV, the DB and git unchanged.

**Gate:** `./gradlew :ledger-api:test --tests '*Allowance*' --tests '*CatchUp*'`.

### Phase 6 — Interest engine
**Deliverables:** `InterestCalculator` (domain), interest step in catch-up, `POST /interest/postings` (manual and `replace`), `GET/PUT /settings/interest`.

**Tests**
- Unit:
  - Last-Sunday detection: 2026-10-25, 2026-11-29, 2027-01-31.
  - Tier boundaries at 999.99 / 1000.00 / 1999.99 / 2000.00 / 2999.99 / 3000.00 / 4999.99 / 5000.00 / 9999.99 / 10000.00.
  - Rounding half-up.
  - Label and rate come from the same balance (R-18).
  - B ≤ 0 → no row.
  - Market tier with no rate → no row + warning; with a rate → a row with that rate.
  - No interest from the 21st birthday onwards.
- Integration: catch-up across 2026-10-25 posts the allowance and then interest for each child. Expected amounts are computed in the test from the loaded balances, not hard-coded. Manual post is refused when interest exists; `replace` voids the old row and posts a new one.

**Gate:** `./gradlew :ledger-api:test --tests '*Interest*'`.

### Phase 7 — Remaining admin API
**Deliverables:** HTTP endpoints for the Phase 3 operations (`POST/PATCH /transactions`, `void`, `POST /adjustments`), `GET /export.csv`, `GET/PATCH /users`, `GET /system/status`, OpenAPI document published at `/v3/api-docs`.

**Tests**
- REST integration for each endpoint: happy path, validation errors (problem JSON `type`), the negative-balance confirm flow.
- Export filter combinations; the exported file is byte-compatible with the CSV v2 codec.
- Adjustment with a 0 difference → no row.
- An OpenAPI snapshot test, so contract changes are deliberate.

**Gate:** `./gradlew :ledger-api:check` (all API tests).

### Phase 8 — HTMX UI (`ledger-ui`)
**Deliverables**
- The pages in §6 as JTE templates with full-page and fragment variants.
- `LedgerApiClient` (`RestClient`), session-held JWT, Spring Security form login delegating to the API, CSRF.
- Minimal CSS (Pico.css, served from a WebJar, D-74). No JavaScript beyond HTMX.

**Tests**
- MockMvc + WireMock (hand-written stubs, checked against the Phase 7 OpenAPI snapshot, D-75):
  - Every page renders for each role.
  - Admin-only controls are absent for read-only users.
  - A forced password change redirects.
  - 401 → login.
  - A 422 negative-balance response renders the confirm panel.
  - HTMX requests (`HX-Request`) return fragments only.
- JTE templates compile at build time.

**Gate:** `./gradlew :ledger-ui:check`.

### Phase 9 — Full stack in compose, backups, data push
**Deliverables**
- `ledger-api/Dockerfile` and `ledger-ui/Dockerfile`: multi-stage, `eclipse-temurin:25-jre`, non-root, `TZ=America/New_York`.
- Extend `compose.yaml`:
  - `api`: `127.0.0.1:8081`; mounts `./data:/data`; optionally mounts an SSH key read-only from `${DATA_REPO_SSH_KEY}`; `depends_on: db (healthy)`.
  - `ui`: `0.0.0.0:8080`; `depends_on: api (healthy)`.
  - `backup`: `postgres:18` running `ops/backup.sh`. At 02:15 it runs `pg_dump --exclude-table-data=ledger_transaction --exclude-table-data=app_user` to `data/backups/kinder-ledger-YYYY-MM-DD.sql`. Users are exported separately **without password hashes** (`COPY (SELECT username, role, owner_id, enabled FROM app_user)`) to `…-users.csv` (D-58). Dumps older than 30 days are pruned.
- API nightly job (02:30) commits `data/backups/` and pushes.
- `DataRepo.push` uses JGit SSH, controlled by `DATA_REPO_REMOTE`. If that's empty, push is skipped with a single warning (D-41).
- `.env.example` gains `TZ`, `JWT_SECRET`, `ADMIN_INITIAL_PASSWORD`, `DATA_REPO_REMOTE`, `DATA_REPO_SSH_KEY`, `LEDGER_CATCHUP_ON_START`, and optionally `DATA_REPO_KNOWN_HOSTS`, `UI_PORT`, `API_PORT`, `DATA_DIR` (D-79, D-80).
- `ops/restore.sh` restores the latest dump and users into a fresh, empty volume with the API stopped (D-77, D-78). Every restored user has `password_hash = NULL` and `must_change_password = true`. ian's hash comes back from `ADMIN_INITIAL_PASSWORD` at the next API start (D-58).

**Tests:** `ops/smoke.sh` (bash + curl):
1. `docker compose up -d --build` → all services healthy.
2. Log in as ian; set a temporary password for connor.
3. Post a deposit → the CSV and the data-repo log show it.
4. `docker compose restart api` → the deposit is still there (reloaded from the CSV).
5. Run `backup.sh` once → a dump file exists.
6. `docker compose down -v`, then `up -d db`, then `ops/restore.sh`, then `up` (D-77) → users, overrides and the audit trail are back, and the ledger is intact from the CSV. The dump contains no password hashes (grep for `$2a$`/`$2b$` finds nothing). ian logs in with `ADMIN_INITIAL_PASSWORD`. connor can't log in until ian re-issues a temporary password; after that he can.
7. From another LAN device, or `curl http://<mac>.local:8080/login` → 200; `:8081` and `:5434` are not reachable from the LAN.

**Gate:** `ops/smoke.sh` exits 0.

### Phase 10 — End-to-end acceptance & go-live → tag `v1.0.0-M1`
**Deliverables:** Playwright suite in `e2e/` against the compose stack, run with a fixed clock (`LEDGER_FIXED_CLOCK`, test only, moved with `PUT /api/v1/test/clock`, D-81) and a disposable data repo. `./gradlew :e2e:test` brings that stack up and down itself.

**Acceptance scenarios (all must pass)**
1. **ian:** log in → dashboard shows the 6 seed balances → filter the ledger to Kathleen Savings 2026 → open a row → its edit history.
2. **ian:** deposit $20 to Elizabeth Spending → balance +20 → withdrawal of $200 → confirm the negative warning → balance shown in red → void the withdrawal.
3. **ian:** set Kate 2026-10-18 to half ("room not cleaned") → advance the clock to 2026-10-19 and run catch-up → Kate gets $6.50/$6.50 labelled `Allowance (half – withheld)` → change it to none → the rows are voided.
4. **ian:** advance the clock to 2026-10-26 → the October interest rows have rate and label from the same balance.
5. **ian:** audit Connor Spending to a verified balance → an adjustment row for the difference.
6. **ian:** export Connor 2026 → the file matches the screen.
7. **aimee** (READ_ALL): sees all three children, the withholding and the history; no write controls; `/export` → 403.
8. **connor / kate / coop** (READ_OWN): first login forces a password change → sees only their own child, everywhere. Directly typing another child's transaction URL → not found.

**Go-live runbook (real data)**
1. `ops/init-data-repo.sh` with the frozen seed (P-3).
2. `docker compose up -d --build`. The startup catch-up is **held** (`LEDGER_CATCHUP_ON_START=false` for this first start only).
3. Log in as ian and change the initial password.
4. Check the 6 balances against Phase 1.
5. **Cross-check** (rec 28): run `POST /jobs/catch-up?dryRun=true`, then compare the planned rows for 2026-10-04 → today with the corrected sheet's rows for the same Sundays.
   - Expected differences: interest within ±$0.01 (R-16), and labels (R-18).
   - Explain or fix anything else before continuing.
6. Run catch-up for real. Re-enable `LEDGER_CATCHUP_ON_START`.
7. **Re-enter non-scheduled sheet entries dated after 2026-10-03** (D-56). Then mark the workbook read-only.
8. **Enter the missing Aug–Oct 2026 spending, and check Kathleen's June–July (R-02, D-59).** Go-live is blocked until this is done.
9. Set temporary passwords for the 8 other users.
10. Run a **restore drill** against a scratch compose project (rec 29).
11. Set `DATA_REPO_REMOTE` when it's ready (private, deploy key; R-25).
12. Tag the code repo `v1.0.0-M1`.

**Gate:** `./gradlew :e2e:test` green against `docker compose up`, the runbook completed, and `ops/smoke.sh` green.

---

## 8. Definition of done (1.0.0-M1)
- All phase gates pass in sequence from a clean clone: `./gradlew check && ops/smoke.sh && ./gradlew :e2e:test`.
- The DB always matches the CSV (parity check in tests; `/system/status` shows the CSV SHA, the row count and the last commit).
- Every requirement in `kinder-ledger-requirements.md` → Version 1 is covered by at least one named test. A traceability table is kept in `ledger-api/src/test/README.md`.
- Open risks in `kinder-ledger-risks.md` are either mitigated or explicitly accepted.

## 9. Risk coverage

| Risk | Status | Covered by |
|------|--------|------------|
| R-01 | Action | P-1; runbook steps 5–7 |
| R-02 | Mitigated (gate) | Runbook step 8 |
| R-03, R-06, R-23, R-26, R-29, R-30 | Accepted | Documented. R-29 warning tested in Phase 3 |
| R-04, R-24 | Resolved | — (R-24: Phase 4 access matrix) |
| R-05 | Resolved | Phase 5 birthday boundary tests |
| R-20 | Mitigated | Phase 1 init guard; P-3 |
| R-21 | Resolved | Phases 1, 2, 9 |
| R-22 | Mitigated | Phase 3 failure injection + parity checks |
| R-25 | Mitigated | Phase 9 backup without hashes; smoke step 6 |
| R-27 | Mitigated | Phase 5 catch-up tests; status page |
| R-28 | Mitigated | Phase 1 kind counts; no history uniqueness (Phase 2) |

## 10. Out of scope for M1
Transfers between accounts and bulk entry (D-47); editable interest tiers in the UI; remote access (D-42; HTTPS on the LAN was added after M1, D-83); un-void; the Kotlin/WASM UI (v2); everything in Version 2 of the requirements.
