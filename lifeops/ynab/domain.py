"""YNAB domain: plain values and pure rules. No I/O, no imports from outside the stdlib.

All money is integer milliunits (YNAB's unit: $1.00 == 1000, outflows negative).
"""
from dataclasses import dataclass, field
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


@dataclass(frozen=True)
class UpdateResult:
    """What a batch of transaction updates did: how many were sent, and how many YNAB
    says it changed. `changed < requested` means some were silently dropped upstream."""
    requested: int
    changed: int

    @property
    def short(self):
        return self.changed < self.requested


# ---- the hold rules (one place, used by the scheduled run and the CLI alike) -----------

HOLD_PROTECTED = "assigned to protected fund"
HOLD_LARGE = "large/unusual"


@dataclass(frozen=True)
class HoldPolicy:
    """Which spends must never be auto-approved. Both fields are required on purpose:
    a caller that forgets them must fail loudly, not quietly skip the rule.

    no_assign: category names that are pure money-move funds (a card swipe is never
               "Savings"); a transaction sitting in one is held, and nothing is ever
               assigned into one by a machine or the CLI.
    review:    milliunits; an outflow of at least this much is categorized but never
               auto-approved.
    """
    no_assign: tuple
    review: int

    def __post_init__(self):
        object.__setattr__(self, "no_assign", tuple(self.no_assign))


@dataclass(frozen=True)
class Hold:
    txn: "Txn"
    why: str


@dataclass(frozen=True)
class Assignment:
    txn_id: str
    category_id: str


@dataclass(frozen=True)
class BudgetChange:
    category_id: str
    budgeted: int      # the new budgeted milliunits for that category this month


@dataclass(frozen=True)
class Plan:
    """What the scheduled run decided. Pure data: applying it is the use case's job."""
    categorize: list = field(default_factory=list)   # [Assignment]
    approve: list = field(default_factory=list)      # [txn id]
    novel: list = field(default_factory=list)        # [Txn] no confident category
    holds: list = field(default_factory=list)        # [Hold]
    cover: list = field(default_factory=list)        # [BudgetChange]


def protected_ids(categories, policy):
    names = set(policy.no_assign)
    return {c.id for c in categories if c.name in names}


def hold_reason(amount, category_id, protected, policy):
    """Why this transaction, sitting in (or about to land in) `category_id`, must not be
    auto-approved; None when it may be. Inflows are never held for size."""
    if category_id is not None and category_id in protected:
        return HOLD_PROTECTED
    if amount < 0 and -amount >= policy.review:
        return HOLD_LARGE
    return None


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
