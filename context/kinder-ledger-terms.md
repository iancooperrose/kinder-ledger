# Kinder Ledger — Terms

| Term | Meaning |
|------|---------|
| **Ledger** | The single history of all transactions and balances for all children and accounts (a PostgreSQL table in the app). |
| **Owner** | The child an account belongs to: Connor Bouchard, Kathleen Bouchard (Kate), Elizabeth Rose (Coop). |
| **Source of truth** | `kinder-ledger.csv`. Updated on every transaction and loaded into PostgreSQL at startup (D-27, D-28). |
| **API** | The service that holds all logic and data management. The only thing that touches PostgreSQL or the CSV (D-29). |
| **UI** | The separate front end. Talks only to the API. |
| **Admin** | Role with full read/write access. User `ian`. |
| **Read-only (all)** | Role that can view every child's accounts but change nothing: `aimee`, `matt`, `michelle`, `kristin`, `laurel`. |
| **Read-only (own)** | Role that can view only one child's accounts: `connor` → Connor Bouchard, `kate` → Kathleen Bouchard, `coop` → Elizabeth Rose. |
| **Data repo** | `data/`, a separate git repo holding the live CSV and nightly backups. The API commits after every change (D-41). |
| **CSV v2** | The source-of-truth format: `id,date,description,amount,balance,owner,type,kind,rate,status` (D-40). |
| **Kind** | What a row is: opening, allowance, interest, deposit, withdrawal, adjustment, transfer (historic) (D-40, D-50). |
| **Void** | A row marked `status=void`. It stays in the CSV but no longer counts towards balances. Replaces delete (D-45). |
| **Override** | A per-child, per-Sunday withholding record (`half` or `none`, with a reason) for children 13+ (D-46). |
| **Catch-up** | The job that posts any missed Sundays' allowance and month-end interest (D-44). |
| **Writer lock** | Serialises all changes so the CSV, the DB, and git stay in step (plan §4.2). |
| **M1** | Milestone 1.0.0-M1: all of version 1 (D-33). |
| **Account / Type** | Spending, Savings, or (in the historic export only) Gift. The `type` column in the CSVs. |
| **Spending** | Account the child spends from. Gets half of the allowance. No interest. |
| **Savings** | Interest-bearing account. Gets half of the allowance plus monthly interest. |
| **Gift** | Historic sub-account (April 2021 → 2026) for money from relatives (birthdays, holidays). Merged into Spending in the app (D-25). |
| **Investment** | Brokerage cash and holdings (NVDA, FBTAX, BRK.B) tracked in the sheet. Out of scope until v2. |
| **Allowance** | Automatic Sunday deposit to Spending and Savings, based on the child's age. |
| **Half rate** | age × $0.50 to each of Spending and Savings per week. Standard under 13; a withholding option at 13+. |
| **Full rate** | age × $1 to each of Spending and Savings per week, from age 13. |
| **No pay** | Withholding option (13+ only): no allowance that week. |
| **Agreements** | The weekly expectations a 13+ child must meet to earn the full rate. |
| **Withholding** | Reducing a 13+ child's weekly allowance to half rate or no pay. |
| **Interest tier** | The monthly savings rate selected by the Savings balance (see requirements). |
| **APR label** | The rate in the interest description, e.g. "Interest (26.82% APR)". It's actually the compounded annual yield of the monthly rate (1.02¹² − 1 = 26.82%). |
| **Market APR** | The rate for Savings balances ≥ $10,000. Entered manually in v1, looked up automatically in v2. |
| **Kinder Ledger (bank)** | The family "bank" the ledger represents. The spreadsheet called it *House Rose Bank* / *HouseBank*. The two "HouseBank Interest (…)" rows in the history are interest it charged or paid on loans; their descriptions are kept verbatim (D-16). |
| **Audit / Reconciliation** | A row where the balance was reset to a verified true value. 2021-02-07 and 2024-05-26 (after a data loss). |
| **Beginning Balance** | First row of each child's ledger. |
| **Schedule / projected rows** | Formula rows in the sheet that generate future allowance and interest up to age 21. Not history. |
| **Cutoff** | Last date included in the export: 2026-10-03. |
| **Back-dated entry** | A transaction typed with a date a few days earlier than the rows around it. Kept as typed. |
| **Year typo** | A date with the wrong year (e.g. 2021 for 2018). Corrected in the export. |
| **Net amount** | A row's total effect on one account (deposits − withdrawals). |
| **Description prefixes** | Conventions in the sheet: `Allowance`, `Interest (…)`, `Expense (…)` purchase, `Gift (…)` money from relatives (or spending of gift money), `Birthday (…)` / `Christmas` / `Passover (…)` gifts, `Extra (…)` ad-hoc deposits (tooth fairy, cash), `Bonus (…)`, `Goal (…)` e.g. miles walked, `Task (…)` chores, `Transfer` between accounts, `Loan (…)`, `Charity (…)`, `Audit`. |
