"""Export per-child, per-account transaction history CSVs from the HouseRoseBank workbook.

Usage (requires openpyxl):
    python wip/export_ledger.py            # one CSV per child and account (9 files)
    python wip/export_ledger.py --single   # one house-rose-general-ledger.csv, Gift merged into Spending

The workbook's formulas are re-evaluated here rather than read from Excel's cached
values because Kathleen's sheet caches #VALUE! for 2014-2021 (see
context/kinder-ledger-risks.md). The evaluator reproduces every cached numeric value
on all three sheets. Interpretation rules are documented in
context/kinder-ledger-decisions.md; the numbered references (D-xx) point there.
"""
import argparse
import csv
import datetime
import math
import re
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path

import openpyxl
from openpyxl.utils import column_index_from_string

ROOT = Path(__file__).resolve().parent.parent
WORKBOOK = ROOT / "wip" / "MiseEnPlace-HouseRoseBank-GeneralLedger.xlsx"
OUT_DIR = ROOT / "wip" / "export"
SINGLE_FILE = "house-rose-general-ledger.csv"
HEADER = ["date", "description", "amount", "balance", "owner", "type"]
CUTOFF = datetime.date(2026, 10, 3)  # D-01: history through 2026-10-03, no future schedule rows
EPOCH = datetime.datetime(1899, 12, 30)
PREV = "=INDIRECT(ADDRESS(ROW()-1,COLUMN()))"

# Column numbers in each child's ledger sheet.
DATE, DESC = 1, 2
SPENDING_BAL, SAVINGS_BAL, GIFT_BAL = 14, 10, 32

# Exported account type -> sheet balance columns that make it up.
PER_ACCOUNT_LAYOUT = {"Spending": [SPENDING_BAL], "Savings": [SAVINGS_BAL], "Gift": [GIFT_BAL]}
# D-25: the app has no Gift account; Gift balances are folded into Spending.
MERGED_LAYOUT = {"Spending": [SPENDING_BAL, GIFT_BAL], "Savings": [SAVINGS_BAL]}

AUDIT_2021 = "Audit (reconciliation)"
AUDIT_2024 = "Audit (reconciliation after data loss)"

CHILDREN = [
    {
        "sheet": "Connor Ledger",
        "owner": "Connor Bouchard",
        "formula_fixes": {},
        # D-08: year typos fixed on the label only; amounts stay as recorded.
        "date_fixes": {456: datetime.date(2018, 12, 16), 1036: datetime.date(2025, 4, 13)},
        "audit_rows": {696: AUDIT_2021, 946: AUDIT_2024},
    },
    {
        "sheet": "Kathleen Ledger",
        "owner": "Kathleen Bouchard",
        # D-03: repair the three cells that break the 2014-2021 block.
        "formula_fixes": {
            (12, DATE): PREV,  # description had been typed into the date cell
            (12, DESC): "HouseBank Interest (Bad Batch Loan)",
            (58, DATE): PREV + "+7",  # stray "Expense (Toy)" / 9.97 typed over date and rate
            (58, 4): "=IF(C58<11,1,2)",
            (405, DATE): datetime.datetime(2020, 5, 31),  # typed as 1930-05-31
        },
        "date_fixes": {
            430: datetime.date(2020, 8, 9),  # D-09: typed 2021-12-20, use the prior row's date
            844: datetime.date(2025, 7, 27),  # D-10: typed 2025-04-13, use the neighbour date
            845: datetime.date(2025, 7, 27),
        },
        "audit_rows": {488: AUDIT_2021, 731: AUDIT_2024},
    },
    {
        "sheet": "Elizabeth Ledger",
        "owner": "Elizabeth Rose",
        "formula_fixes": {},
        "date_fixes": {134: datetime.date(2018, 9, 15)},
        # Row 589 is a hard-coded balance reset labelled as a second interest row.
        "audit_rows": {353: AUDIT_2021, 589: AUDIT_2024},
    },
]


def _num(x):
    if isinstance(x, datetime.datetime):
        return (x - EPOCH).days
    return 0 if x is None else x


def _rounddown(x, n):
    f = 10 ** n
    return math.floor(x * f) / f if x >= 0 else math.ceil(x * f) / f


def evaluate(ws, fixes, max_col=34):
    """Evaluate the sheet's formulas top-down. Only the handful of functions the
    ledger uses are supported. Each row is evaluated twice so audit formulas that
    reference a cell further right in the same row resolve."""
    vals = {}
    get = lambda r, c: vals.get((r, c), 0)
    env = {"get": get, "IF": lambda a, b, c=False: b if a else c, "ROUNDDOWN": _rounddown,
           "SUM": lambda *a: sum(a)}
    for r in range(1, ws.max_row + 1):
        for _ in range(2):
            for c in range(1, max_col + 1):
                raw = fixes.get((r, c), ws.cell(r, c).value)
                if not (isinstance(raw, str) and raw.startswith("=")):
                    vals[(r, c)] = raw if isinstance(raw, str) else _num(raw)
                    continue
                expr = re.sub(r"INDIRECT\(ADDRESS\(ROW\(\)-1,COLUMN\(\)(?:\+(\d+))?\)\)",
                              lambda m: f"get({r - 1},{c + int(m.group(1) or 0)})", raw[1:])
                expr = re.sub(r"\$?([A-Z]{1,2})\$?(\d+)",
                              lambda m: f"get({m.group(2)},{column_index_from_string(m.group(1))})", expr)
                expr = re.sub(r"(?<![<>!])=", "==", expr).replace("<>", "!=")
                try:
                    vals[(r, c)] = eval(expr, env)
                except (TypeError, ValueError, ZeroDivisionError):
                    vals[(r, c)] = None
    return vals


def cents(x):
    # Adding 0 normalises float noise like -5.9e-15 from "-0.00" to "0.00".
    return Decimal(str(x)).quantize(Decimal("0.01"), ROUND_HALF_UP) + 0


def export_child(wb, child, layout):
    """Return {account type: rows}. `layout` maps each exported account type to the
    sheet balance columns it is made of (more than one column merges accounts)."""
    ws = wb[child["sheet"]]
    vals = evaluate(ws, child["formula_fixes"])
    rows = {t: [] for t in layout}
    prev_bal = {t: Decimal("0.00") for t in layout}
    for r in range(3, ws.max_row + 1):
        raw_date = vals.get((r, DATE))
        if r in child["date_fixes"]:
            date = child["date_fixes"][r]
        elif isinstance(raw_date, (int, float)) and raw_date > 0:
            date = (EPOCH + datetime.timedelta(days=raw_date)).date()
        else:
            date = None
        if date is not None and date > CUTOFF:
            break
        desc = child["audit_rows"].get(r) or str(vals.get((r, DESC)) or "").strip()
        for acct_type, bal_cols in layout.items():
            parts = [vals.get((r, c)) for c in bal_cols]
            if not all(isinstance(p, (int, float)) for p in parts):
                continue
            # D-15: balance is the sheet balance in cents; amount is the change from the prior row.
            bal = sum(cents(p) for p in parts)
            amount = bal - prev_bal[acct_type]
            prev_bal[acct_type] = bal
            if amount == 0:  # D-06: drop rows that don't move money in this account
                continue
            if date is None:
                raise ValueError(f"{child['sheet']} row {r}: money moved on a row with no valid date")
            rows[acct_type].append([date.isoformat(), desc, f"{amount:.2f}", f"{bal:.2f}",
                                    child["owner"], acct_type])
    return rows


def build_ledgers(layout):
    """Yield (owner, account type, rows) for every child and account, in export order."""
    wb = openpyxl.load_workbook(WORKBOOK, data_only=False)
    for child in CHILDREN:
        for acct_type, rows in export_child(wb, child, layout).items():
            yield child["owner"], acct_type, rows


def write_csv(path, rows):
    with path.open("w", newline="") as fh:
        w = csv.writer(fh)
        w.writerow(HEADER)
        w.writerows(rows)


def summarize(label, rows):
    end = rows[-1][3] if rows else "0.00"
    print(f"{label}: {len(rows)} rows, ending balance {end}")


def export_per_account():
    for owner, acct_type, rows in build_ledgers(PER_ACCOUNT_LAYOUT):
        path = OUT_DIR / f"{owner.lower().replace(' ', '-')}-{acct_type.lower()}.csv"
        write_csv(path, rows)
        summarize(path.relative_to(ROOT), rows)


def sort_by_date(rows):
    """D-26: ascending by transaction date. The sort is stable, so same-day rows keep
    owner, account, then sheet order. Balances are re-run per owner and account so
    back-dated entries still read as previous balance + amount."""
    rows = sorted(rows, key=lambda row: row[0])
    running = {}
    for row in rows:
        key = (row[4], row[5])
        running[key] = running.get(key, Decimal("0.00")) + Decimal(row[2])
        row[3] = f"{running[key]:.2f}"
    return rows


def export_single():
    """D-19: one general ledger with Gift merged into Spending (D-25), in date order (D-26)."""
    path = OUT_DIR / SINGLE_FILE
    all_rows = []
    for owner, acct_type, rows in build_ledgers(MERGED_LAYOUT):
        all_rows.extend(rows)
        summarize(f"  {owner} {acct_type}", rows)
    all_rows = sort_by_date(all_rows)
    write_csv(path, all_rows)
    print(f"{path.relative_to(ROOT)}: {len(all_rows)} rows")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--single", action="store_true",
                        help=f"write one combined {SINGLE_FILE} (Gift merged into Spending) "
                             "instead of one file per child and account")
    args = parser.parse_args()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    if args.single:
        export_single()
    else:
        export_per_account()


if __name__ == "__main__":
    main()
