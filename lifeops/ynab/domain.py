"""YNAB domain: plain values and pure rules. No I/O, no imports from outside the stdlib.

All money is integer milliunits (YNAB's unit: $1.00 == 1000, outflows negative).
"""
from dataclasses import dataclass
from typing import Optional


class YnabError(Exception):
    """A user-facing problem (bad name, ambiguous match, malformed file). Never swallowed."""


@dataclass(frozen=True)
class Category:
    id: str
    name: str
    group: str = ""


@dataclass(frozen=True)
class Account:
    id: str
    name: str


@dataclass(frozen=True)
class Txn:
    id: str
    date: str
    amount: int
    payee: str
    category_id: Optional[str]
    category_name: Optional[str]
    approved: bool
    account_name: str = ""
    is_transfer: bool = False


@dataclass(frozen=True)
class TxnUpdate:
    id: str
    category_id: Optional[str] = None   # None = leave the category alone
    approved: Optional[bool] = None     # None = leave approval alone


@dataclass(frozen=True)
class StatementRow:
    date: str      # YYYY-MM-DD
    payee: str
    amount: int    # milliunits, outflow negative


@dataclass(frozen=True)
class NewTxn:
    account_id: str
    date: str
    amount: int
    payee: str
    import_id: str


@dataclass(frozen=True)
class CreateResult:
    created: int
    duplicates: int


@dataclass(frozen=True)
class MonthCategory:
    id: str
    name: str
    budgeted: int
    balance: int


def resolve_category(categories, name):
    """Exact (case-insensitive) name match, else a unique substring match. Anything
    else raises: guessing a category is how a transaction lands in the wrong fund."""
    want = name.strip().lower()
    exact = [c for c in categories if c.name.lower() == want]
    if len(exact) == 1:
        return exact[0]
    if len(exact) > 1:
        raise YnabError(f"category name {name!r} is ambiguous: "
                        + ", ".join(f"{c.group} / {c.name}" for c in exact))
    partial = [c for c in categories if want and want in c.name.lower()]
    if len(partial) == 1:
        return partial[0]
    if not partial:
        raise YnabError(f"no category matches {name!r}")
    raise YnabError(f"category {name!r} matches several: " + ", ".join(c.name for c in partial))


def resolve_txn_ids(txns, prefixes):
    """Map full ids or unique >=6-char prefixes (what `list` prints) to transactions."""
    out = []
    for p in prefixes:
        hits = [t for t in txns if t.id == p or (len(p) >= 6 and t.id.startswith(p))]
        if len(hits) != 1:
            raise YnabError(f"id {p!r} matches {len(hits)} unapproved transactions")
        out.append(hits[0])
    return out


def import_ids(rows):
    """YNAB's own import_id shape, YNAB:<milliamount>:<date>:<occurrence>, so a later bank
    sync dedupes against what we import instead of double counting."""
    seen = {}
    out = []
    for r in rows:
        key = (r.amount, r.date)
        seen[key] = seen.get(key, 0) + 1
        out.append(f"YNAB:{r.amount}:{r.date}:{seen[key]}")
    return out


def money(milli):
    sign = "-" if milli < 0 else ""
    return f"{sign}${abs(milli) / 1000:,.2f}"
