# Kinder Ledger — Recommendations

Decision IDs refer to `kinder-ledger-decisions.md`; risk IDs refer to `kinder-ledger-risks.md`.

## Immediately
1. **Fix sheet row 951 today** (rate → 1) so the sheet doesn't overpay Kathleen on 2026-10-04 (R-01, D-56). Keep using the corrected sheet until go-live; it becomes read-only history at go-live.
2. **Enter Aug–Oct 2026 spending** during go-live (R-02). Kathleen's last manual entry is 2026-05-28, so check whether June–July spending is missing too. **Go-live gate** (D-59).
3. ~~Re-run `wip/export_ledger.py` if the workbook changes.~~ Superseded by D-56: **the seed is frozen** at the 2026-10-03 cutoff. Sheet changes after that are re-entered in the app at go-live. The script stays in the repo for traceability; it's deterministic and needs `openpyxl`.

## Importing history into PostgreSQL
4. ~~Import the 9 CSVs with a `source = 'spreadsheet-import'` marker.~~ Superseded by D-27/D-28: the general-ledger CSV is the source of truth and is reloaded on every start.
5. **Gift → Spending merge (D-25):** done by `wip/export_ledger.py --single` (D-19). **Import `house-rose-general-ledger.csv`** rather than the 9 per-account files. Gift↔Spending transfers are already netted out (21 rows). Merged Spending end balances as of 2026-10-03: Connor $194.46, Kathleen $116.42, Elizabeth $116.01.
6. Keep audit rows as their own transaction kind (e.g. `adjustment`) rather than a deposit or withdrawal, so reports can exclude them.
7. Store money as `numeric(12,2)`. Round interest to cents when posting, so balances are always the sum of amounts (avoids R-16).

## App behaviour
8. **Compute age from calendar birthdays**, not days/365 (R-05). Apply the 13+ rate starting the first Sunday on or after the 13th birthday. Stop allowance and interest at the 21st birthday.
9. Model allowance overrides as a per-child, per-week record (`full` / `half` / `none`). It's consulted when the Sunday job runs and editable afterwards, which adjusts the posted transaction (D-22).
10. Make the Sunday job **idempotent and catch-up capable**: one allowance per child per Sunday, and backfill missed Sundays if the job didn't run.
11. Derive the interest tier and its label from the **same pre-interest balance** (R-18). Store the rate used on the transaction.
12. Keep the interest tier table and the manual Market APR in a settings table, not in code (D-23).
13. Show a warning but allow negative balances (D-24). Highlight negative balances in the UI.
14. Record edits with an audit trail (who/when/before/after). The 2024 data loss (R-03) shows why history needs protecting. Back up the database regularly.

## Source of truth, API & access
17. **Give the live CSV its own home**: decided as `data/house-rose-general-ledger.csv` in a separate git repo (D-41, R-20).
18. **Add a stable `id` column to the CSV**: approved as CSV v2 with `id,kind,rate,status` (D-40).
19. On startup, **truncate and reload only the ledger table**, inside one database transaction, and check that balances equal the running sum of amounts. Fail fast on a malformed CSV rather than starting with partial data.
20. **Write path:** validate → recompute balances → write CSV to a temp file → atomic rename → update PostgreSQL. One writer at a time (R-22, R-23).
21. Keep users/roles, withholding overrides, interest settings, and the edit audit trail in their own tables, which the startup load doesn't touch (R-21).
22. Implement the roles from D-30 as data (user → role, plus an owner scope for own-account users) and check them in API middleware on every endpoint, including export (D-32).
23. Start the stack with `docker compose up -d` (D-31, D-43). `docker compose down -v` deletes the volume; restore with `ops/restore.sh`.

## Risk & decision review (2026-10-03)
27. **Make an initial commit before Phase 0**: context docs, compose files, `.gitignore`, `.env.example`, and `wip/` (script, workbook, frozen seed). Never commit `.env`. Phase 0 then starts on branch `m1/phase-0`.
28. **Go-live cross-check:** run catch-up as a dry run (`POST /jobs/catch-up?dryRun=true`) and compare the planned rows for 2026-10-04 → go-live against the corrected sheet's rows for the same Sundays. Expect only cent-level interest differences (the sheet doesn't round, R-16) and label differences (R-18). Anything else is explained or fixed before the real run.
29. **Restore drill** at go-live: run `ops/restore.sh` once against a scratch volume to prove the backups work. Password hashes aren't in backups, so test the re-issue flow (D-58).

## Open questions for later
15. ~~Should children under 6 get the whole allowance in Savings?~~ Closed: not implemented, as no child is under 6 (D-52).
16. ~~Update `kinder-ledger-1.0-notes.md`~~ Done 2026-10-03: Elizabeth's date of birth corrected and a "Confirmed rules" section added.
24. ~~Authentication method?~~ Answered: username + password, API-issued JWT, temporary passwords (D-36, D-37).
25. ~~Can read-only users export CSV?~~ Answered: **no**, export is admin only (D-38).
26. ~~Can read-only users see the edit history?~~ Answered: **yes**, within their scope, plus withholding and changing their own password (D-38).

All open questions are closed. Implementation: `kinder-ledger-plan.md`.
