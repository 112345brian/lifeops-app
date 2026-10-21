"""Parse a bank export (CSV or OFX) into StatementRows. Pure text in, rows out.
Malformed input raises YnabError naming the row; it is never skipped silently."""
import csv
import io
import re
from datetime import datetime
from decimal import Decimal, InvalidOperation

from .domain import StatementRow, YnabError

_DATE_COLS = ("date", "posted date", "posting date", "transaction date")
_PAYEE_COLS = ("payee", "description", "name", "merchant")
_DATE_FORMATS = ("%Y-%m-%d", "%m/%d/%Y", "%m/%d/%y", "%Y/%m/%d")


def parse_statement(filename, text):
    if filename.lower().endswith(".ofx") or "<OFX>" in text[:2000].upper():
        rows = _parse_ofx(text)
    else:
        rows = _parse_csv(text)
    if not rows:
        raise YnabError(f"{filename}: no transactions found")
    return rows


def _milli(raw, where):
    s = raw.strip().replace("$", "").replace(",", "")
    neg = s.startswith("(") and s.endswith(")")
    s = s.strip("()")
    try:
        v = Decimal(s)
    except InvalidOperation:
        raise YnabError(f"{where}: bad amount {raw!r}") from None
    v = -v if neg else v
    return int(v * 1000)


def _date(raw, where):
    s = raw.strip()
    for fmt in _DATE_FORMATS:
        try:
            return datetime.strptime(s, fmt).strftime("%Y-%m-%d")
        except ValueError:
            continue
    raise YnabError(f"{where}: bad date {raw!r}")


def _pick(row, cols):
    for c in cols:
        if c in row and row[c] is not None:
            return row[c]
    return None


def _parse_csv(text):
    reader = csv.DictReader(io.StringIO(text.lstrip("﻿")))
    rows = []
    for i, raw in enumerate(reader, start=2):
        row = {(k or "").strip().lower(): (v or "") for k, v in raw.items()}
        if not any(row.values()):
            continue
        where = f"csv row {i}"
        d = _pick(row, _DATE_COLS)
        p = _pick(row, _PAYEE_COLS)
        if d is None or p is None:
            raise YnabError(f"{where}: needs a date column {_DATE_COLS} and a payee column {_PAYEE_COLS}")
        if "amount" in row and row["amount"].strip():
            amt = _milli(row["amount"], where)
        elif any(k in row for k in ("outflow", "debit", "inflow", "credit")):
            out = (_pick(row, ("outflow", "debit")) or "").strip()
            inn = (_pick(row, ("inflow", "credit")) or "").strip()
            amt = (_milli(inn, where) if inn else 0) - (abs(_milli(out, where)) if out else 0)
        else:
            raise YnabError(f"{where}: no amount column (amount, or outflow/inflow, or debit/credit)")
        rows.append(StatementRow(_date(d, where), p.strip(), amt))
    return rows


def _tag(block, tag):
    m = re.search(rf"<{tag}>([^<\r\n]*)", block, re.I)
    return m.group(1).strip() if m else ""


def _parse_ofx(text):
    rows = []
    for i, block in enumerate(re.split(r"<STMTTRN>", text, flags=re.I)[1:], start=1):
        where = f"ofx transaction {i}"
        posted = _tag(block, "DTPOSTED")[:8]
        if len(posted) != 8:
            raise YnabError(f"{where}: bad DTPOSTED")
        rows.append(StatementRow(_date(f"{posted[:4]}-{posted[4:6]}-{posted[6:8]}", where),
                                 _tag(block, "NAME") or _tag(block, "MEMO"),
                                 _milli(_tag(block, "TRNAMT"), where)))
    return rows
