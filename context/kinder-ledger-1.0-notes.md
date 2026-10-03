# Kinder Ledger 1.0

## Overview
This is a simple banking application where I track the balances of my three kids: Connor, Kate, and Elizabeth across two accounts: a spending and a savings account. This is all managed by a single ledger which maintains a history and balances. Each kid gets an allowance deposit of half of their age per week on Sundays in their Spending Account and the same amount in their savings account until they are 13 years old. Once they are 13 years old, they get their full age deposited in their spending and savings account. Connor was born on 4/2/2011, Kate on 10/9/2013, and Elizabeth on 9/1/2015.

There should be a user interface that allows me to filter and view the ledger history and balances for each kid and account. Allowance deposits should happen automatically on Sundays. The user interface should also allow me to make deposits and withdrawals from the ledger, as well as, make edits to individual transactions. The ledger should be a table in a postgresql database, but I should be able to export the data to a csv entirely or filtered.

## Confirmed rules (interview 2026-10-03)
Details and rationale are in `kinder-ledger-requirements.md` and `kinder-ledger-decisions.md`.

- **Schedule length:** the allowance and interest schedules continue until each child turns 21: Connor 4/2/2032, Kate 10/9/2034, Elizabeth 9/1/2036.
- **Allowance:** paid every Sunday. Under 13: age × $0.50 to Spending and age × $0.50 to Savings. From 13: age × $1 to each. Age is calculated from the calendar birthday.
- **Withholding (13+ only):** if agreements aren't met for a week, that week can be paid at the half rate or not at all. This can be set before Sunday or applied afterwards by adjusting the posted allowance.
- **Savings interest:** posted monthly on the last Sunday of the month, at a monthly rate set by the savings balance: under $1,000 is 2.00%, $1,000–1,999 is 1.50%, $2,000–2,999 is 1.00%, $3,000–4,999 is 0.50%, $5,000–9,999 is 0.25%, and $10,000+ is the market rate, entered manually.
- **Accounts:** Spending and Savings. Historic Gift money is merged into Spending.
- **Negative balances:** allowed with a warning; no interest is charged.
- **Source of truth:** `house-rose-general-ledger.csv` is updated with every transaction. On startup it's loaded into PostgreSQL, which a local `compose.yaml` runs in Docker Desktop.
- **Architecture:** the API provides all logic and data management; the UI is separate.
- **Access:** `ian` is admin. `aimee`, `matt`, `michelle`, `kristin`, and `laurel` are read-only for all children. `connor`, `kate` (Kathleen), and `coop` (Elizabeth) are read-only for their own accounts only.
- **Implementation (planning interview 2026-10-03):** Kotlin/Spring Boot 4 API and a separate HTMX UI, all in Docker compose on Ian's Mac (UI on the home LAN). The CSV is versioned in its own `data/` git repo. Username/password login. Transactions are voided rather than deleted. See `kinder-ledger-plan.md`.
- **Version 2:** investments (shares, prices, cost basis), Ameriprise sync for investment cash and fees, an automatic market rate, and a Kotlin/WASM UI option.

