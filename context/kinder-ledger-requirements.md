# Kinder Ledger — Requirements (from interview, 2026-10-03)

These refine `kinder-ledger-1.0-notes.md`. Decision IDs refer to `kinder-ledger-decisions.md`.

## Children

| Child | Owner name | Username | Date of birth | Turns 13 | Turns 21 |
|-------|------------|----------|---------------|----------|----------|
| Connor | Connor Bouchard | connor | 2011-04-02 | 2024-04-02 | 2032-04-02 |
| Kate | Kathleen Bouchard | kate | 2013-10-09 | 2026-10-09 | 2034-10-09 |
| Elizabeth (Coop) | Elizabeth Rose | coop | 2015-09-01 (D-14) | 2028-09-01 | 2036-09-01 |

## Version 1

### Accounts
- Each child has **Spending** and **Savings** accounts. Historic Gift activity is merged into Spending (D-25).

### Allowance
- Paid automatically **every Sunday** until the child turns **21** (D-20).
- **Under 13:** age × $0.50 to Spending **and** age × $0.50 to Savings each week.
- **13 and over:** age × $1 to Spending **and** age × $1 to Savings each week (D-21).
- **Withholding (13+ only):** if agreements aren't met for a week, that week's **Spending** allowance can be set to **half rate** (the under-13 amount) or **no pay**; **Savings always gets the full allowance** (D-98). This can be set ahead of Sunday or applied afterwards by adjusting the posted allowance (D-22).
- Age is the child's age on the payment date, by calendar birthday.

### Savings interest
- Posted **monthly on the last Sunday of the month**, after that Sunday's allowance, as a monthly rate on the Savings balance:

| Savings balance | Monthly rate | Label used in ledger |
|-----------------|--------------|----------------------|
| < $1,000 | 2.00% | Interest (26.82% APR) |
| $1,000 – $1,999.99 | 1.50% | Interest (18.56% APR) |
| $2,000 – $2,999.99 | 1.00% | Interest (12.68% APR) |
| $3,000 – $4,999.99 | 0.50% | Interest (6.17% APR) |
| $5,000 – $9,999.99 | 0.25% | Interest (3.04% APR) |
| ≥ $10,000 | Market rate, **entered manually** (D-23) | Interest (Market APR) |

- No interest on Spending, and no interest charged on negative balances (D-24).

### Transactions & UI
- Filter and view ledger history and balances by child and account.
- Make deposits and withdrawals; edit individual transactions.
- Withdrawals below $0 are allowed with a warning (D-24).
- Ledger is a PostgreSQL table; export all or filtered data to CSV.

### Source of truth & startup
- **`kinder-ledger.csv` is the source of truth** (D-27). Every transaction the app creates, edits, or voids is written to it. It lives at `data/kinder-ledger.csv` in a separate git repo; every change is committed and pushed to a private remote once one is configured (D-41).
- CSV v2 columns: `id,date,description,amount,balance,owner,type,kind,rate,status` (D-40). Transactions are voided, never deleted (D-45).
- Users, withholding, settings, and the edit history are stored in PostgreSQL and backed up nightly to `data/backups/` (D-39).
- **On startup** the app reads the CSV and loads it into PostgreSQL (D-28). The database is a working copy for queries and the API.
- Starting history is the `wip/export/kinder-ledger.csv` export (D-19). The 9 per-account CSVs are not imported.
- A **local `compose.yaml`** runs the whole app in Docker Desktop: database, API, UI, and backup (D-31, D-43).

### Architecture
- **The API owns all logic and data management**: allowance and interest jobs, balance calculation, CSV writes, the startup load, and permissions (D-29).
- **The UI is a separate application** that only talks to the API. It never reads the database or the CSV directly (D-35).
- Kotlin + Spring Boot 4 on JDK 25; UI in HTMX + JTE. v2 adds a Kotlin/WASM UI option on the same API (D-34).
- Runs on Ian's Mac; the UI is reachable on the home LAN (D-42).

### Scheduling
- Allowance posts Sunday 00:05 (America/New_York). Missed Sundays are posted automatically when the app next runs (D-44).

### Admin entries
- Deposit, withdrawal, edit, void, audit/adjustment (enter a verified balance), manual interest post (D-47).
- Withholding shows on the Spending row as `Allowance (half – withheld)`, or as no Spending row plus the reason; the Savings row is always a full `Allowance` (D-46, D-98).
- Editing earlier Savings rows doesn't change posted interest; the app warns instead (D-48).

### Users & access (D-30)

| User | Role | Can see | Can change |
|------|------|---------|------------|
| ian | Admin | All children, all accounts | Everything: deposits, withdrawals, edits, withholding, Market APR, settings |
| aimee, matt, michelle, kristin, laurel, micah, nora | Contributor (D-102) | All children, all accounts | Add expenses (Spending withdrawals); nothing else, not even their own entries (D-89) |
| (any adult ian chooses) | Read-only (all) | All children, all accounts | Nothing |
| connor | Read-only (own) | Connor Bouchard's accounts only | Nothing |
| kate | Read-only (own) | Kathleen Bouchard's accounts only | Nothing |
| coop | Read-only (own) | Elizabeth Rose's accounts only | Nothing |

- Read-only users can also see the **edit history** and **withholding** within their scope, and **change their own password**. **CSV export is admin only** (D-38).
- Login is username + password. Ian issues single-use passwords: each works for one sign-in and expires (7 days by default), and the user then chooses their own (D-36, D-37, D-91). Ian can move an adult between Contributor and Read-only (all); that signs them out (D-62).
- Access is enforced **by the API on every request**, including lists, balances, totals, and history. A read-only (own) user must not be able to see another child's data, even in totals (D-32).

## Version 2
- **Investments:** track which shares were bought, when, and how many; look up prices; compute cost basis and value for any date (D-13).
- **Ameriprise sync:** automatically manage the investment cash balance and fees.
- **Market APR:** look up the ≥ $10,000 savings rate automatically (D-23).
- **Kotlin/WASM UI** option alongside the HTMX UI, using the same JSON API (D-34).
