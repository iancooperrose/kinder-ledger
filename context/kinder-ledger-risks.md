# Kinder Ledger — Risks & Data-Quality Findings

Found while analysing `wip/kinder-ledger-source.xlsx` (last saved 2026-07-28) on 2026-10-03. Decision IDs refer to `kinder-ledger-decisions.md`.

## Risk register (reviewed with owner 2026-10-03)

Status: **Action** = owner task with a deadline · **Mitigated** = handled by the design or plan · **Accepted** = known and tolerated · **Resolved** = no longer a risk.

| ID | Risk | Impact | Status | Response |
|----|------|--------|--------|----------|
| R-01 | **The spreadsheet will overpay Kathleen from 2026-10-04.** Her rate was hard-coded to the half rate through 2026-09-27, but row 951 (2026-10-04) goes back to the `IF(age<11,1,2)` formula and pays $12/$12 instead of $6/$6. She turns 13 on 2026-10-09. | +$12 overpaid if the sheet is still used on 2026-10-04. | **Action (Ian, 2026-10-03)** | Ian sets row 951's rate to 1 in Excel today. The seed keeps the 2026-10-03 cutoff (D-01). At go-live the app's catch-up posts 2026-10-04 onwards (D-44), matching the corrected sheet. Anything else entered in the sheet before go-live is re-entered in the app during the go-live runbook (D-56). |
| R-02 | **No spending recorded after the last save.** Rows 2026-07-28 → 2026-10-03 are scheduled allowance/interest only (D-01). Kathleen's last manual entry is 2026-05-28. | Current Spending balances may be too high. | **Mitigated (go-live gate)** | Ian enters Aug–Oct 2026 spending for all three children (and checks Kathleen's June–July) as back-dated withdrawals during the go-live runbook. Go-live isn't complete until this is done (plan Phase 10). |
| R-03 | **Large unexplained adjustments at the 2024-05-26 audit** after a data loss (D-04): Connor Spending −$1,138.32 / Savings −$557.59 / Gift +$97.51; Kathleen Spending −$814.90 / Savings −$29.17; Elizabeth Spending −$408.89 / Savings +$0.08. | History before 2024-05-26 doesn't fully explain the balances. | **Accepted** | The audit balance is the truth (D-04). Audit rows are `kind=adjustment`, so reports can exclude them. |
| R-04 | **Connor received the full-age rate from age 11, not 13** (the formula uses `<11`): 104 Sundays, 2022-04-03 → 2024-03-24, $598.00 extra to each of Savings and Spending. | History shows payments that break the stated rule. | **Resolved by the 2024 audit** | No reversal. The 2024-05-26 audit reset the balances to verified values, so the balance after it is the same whichever rule had been used. Under the age-13 rule, the computed Savings balance would have been within $7.67 of the verified one, which shows the verified balances already exclude the overpayment. Reversing it would charge Connor twice (D-12, D-57). |
| R-05 | **Age is computed as `ROUNDDOWN((date − DOB)/365)`**, which ignores leap days, so birthdays tick over a few days early. | Past rate changes happened up to ~5 days early. | **Resolved (app)** | The app uses calendar birthdays (plan §4.3), with boundary tests in Phase 5. Past payments stay as recorded. |
| R-06 | **Estimated dates** for Kathleen rows 430 and 844–845 (D-09, D-10). | Those rows may be dated up to months off. | **Accepted** | The amounts are right. Logged. |
| R-20 | **Re-running `wip/export_ledger.py --single` would overwrite the source of truth** if it were still the live file. | Loss of all app-entered history. | **Mitigated** | The live CSV is `data/kinder-ledger.csv` in its own git repo (D-41). `ops/init-data-repo.sh` refuses to run if `data/.git` exists. `wip/export/` is a read-only seed. |
| R-21 | The CSV had no transaction ID, kind, or rate; non-ledger data had no home. | — | **Resolved** | CSV v2 adds `id,kind,rate,status` (D-40). Non-ledger tables aren't reloaded and are backed up nightly (D-39). Plan Phases 1–2 and 9. |
| R-22 | **CSV and PostgreSQL can diverge** if one write succeeds and the other fails, or if the CSV is edited by hand while the app is running. | The database differs from the source of truth. | **Mitigated** | CSV first (temp file + atomic rename), then the DB; the writer lock serialises writes. If the DB update fails, the API reloads from the CSV. Hand edits take effect on restart. Parity tests in every write test (plan §4.2, Phase 3). |
| R-23 | **Every edit rewrites the CSV.** Running balances (D-26) mean a back-dated change rewrites every later balance for that account. | Whole-file rewrite (~250 KB) and larger data-repo diffs. | **Accepted** | Small file; an atomic rewrite is simple and safe. |
| R-24 | Authentication not specified. | — | **Resolved** | Username + password, API-issued JWT, temporary passwords that must be changed (D-36, D-37). Access matrix tests in Phase 4. |
| R-25 | **Family data and password hashes would end up in a git remote** once `DATA_REPO_REMOTE` is set. | A leak of the remote exposes balances (and hashes). | **Mitigated** | `app_user.password_hash` is **excluded from backups** (D-58). The remote must be private and use a deploy key. After a restore, ian signs in with `ADMIN_INITIAL_PASSWORD` and re-issues temporary passwords. |
| R-26 | **The UI is plain HTTP on the home LAN** (D-42). | Passwords and session cookies could be sniffed on the home Wi-Fi. | **Accepted (v1)** | Trusted home network; API and DB on localhost only. Revisit TLS if remote access is added. |
| R-27 | **The Mac may be asleep or off on Sunday.** | Allowance and interest post late. | **Mitigated** | Catch-up at startup, hourly, and on demand, dated on the Sunday (D-44). The status page shows the last job run. |
| R-28 | **Seed anomalies:** same-day duplicate rows (Connor Spending 2021-11-07 and 2021-11-21), and **5 negative "Allowance" rows** that are really expenses with the wrong label (Connor 2021-11-07 −8.49, 2021-11-11 −1.00, 2021-11-21 −8.49; Kathleen 2021-11-11 −8.00; Elizabeth 2021-11-11 −3.00). | A uniqueness rule would reject the seed, and the kind rule would tag expenses as allowance. | **Mitigated** | Negative `Allowance` rows → `kind=withdrawal`, description kept verbatim (D-50). No uniqueness on history; catch-up idempotency applies only after 2026-09-27 (plan §3, §4.4). |
| R-29 | **Posted interest isn't recomputed** after a back-dated Savings edit (D-48). | Interest may not match the corrected balance. | **Accepted** | A warning lists the affected interest rows; fix them with a manual interest post (`replace`) if needed. |
| R-30 | **Kathleen's Savings interest was posted twice on 2022-04-24** (+$24.67, +$24.92, both "Interest (12.68% APR)"). | $24.92 overpaid in 2022. | **Accepted** | Kept as recorded. The 2024-05-26 audit (truth) came after it, as with R-04. |
| R-31 | **Login tokens couldn't be cancelled early**: disabling a user or resetting a password left their current login working for up to 8 hours. | A removed or compromised login keeps access. | **Resolved** | Every call checks the user is enabled and the token carries their current token version, bumped on every password change (D-62). Tested in Phase 4. |

## Resolved in the export (for traceability)

| ID | Finding | Resolution |
|----|---------|------------|
| R-10 | Kathleen's sheet caches `#VALUE!` for rows 13–487 (2014-11 → 2021-01) because a description was typed into date cell A12; A58 and A405 were also corrupted. | Rebuilt (D-03, D-18). Spending reconciles exactly to the 2021-02-07 audit; Savings is $26.53 short, which that audit absorbs. |
| R-11 | The stray Kathleen row-58 entry "Expense (Toy)" $9.97 was never deducted (keeping it would break the audit match). | Dropped (D-03). |
| R-12 | Year typos on dates: Connor rows 456, 568, 682, 691, 731, 1036 (`4/13/202575`); Kathleen rows 405 (1930), 430, 478–482, 484, 520; Elizabeth rows 134, 184, 343, 380. | Corrected or not exported (Investment-only rows) (D-08). |
| R-13 | Connor 2018-12-16 allowance was typed as 2021-12-16, so it paid at the age-10 rate: **+$1.50 to Savings and +$1.50 to Spending**. | Date corrected; amount kept as recorded (D-08). |
| R-14 | Audit rows' Deposit cells hold misleading helper formulas (e.g. Connor 2021-02-07 shows a 585.89 "deposit" while the balance didn't change). | Amount derived from the balance change instead (D-04). |
| R-15 | Elizabeth's 2024-05-26 audit is hidden in a row labelled as a second interest posting (row 589). | Relabelled as an audit (D-17). |
| R-16 | Fractional-cent interest makes rounded amounts drift up to $0.07 from sheet balances. | Balances taken from the sheet (D-15). |
| R-17 | Negative Spending balances occurred (Connor −$40.62 in 2021 with "HouseBank Interest on Loan" −$0.20; Elizabeth −$18.36 on 2025-07-13). | Kept as recorded. App policy D-24. |
| R-18 | Some interest descriptions name a different tier than the rate applied, because the label is computed from the post-interest balance and the rate from the pre-interest balance. | Descriptions kept verbatim. The app should derive both from the same balance. |
| R-19 | `kinder-ledger-1.0-notes.md` lists Elizabeth's DOB as 2025 and describes only Spending/Savings. | DOB corrected in D-14; accounts in D-25. The notes file was updated on 2026-10-03. |

## Unconfirmed behaviour in the sheet
- **Under age 6, the entire allowance (age × $1) went to Savings** and Spending got $0. Not implemented: no child is under 6 (D-52). Closed.
- Before age 13, the sheet's "allowance" is age × $1 split 50/50, which equals the stated age × $0.50 per account.
