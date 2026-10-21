"""YNAB use cases. Each takes a BudgetGateway and returns an explicit result, so a caller
can tell "changed" from "nothing matched" from "refused" instead of assuming success."""
from dataclasses import dataclass, field

from ..engines import ynab_engine
from .domain import (NewTxn, StatementRow, Txn, TxnUpdate, YnabError, import_ids,
                     resolve_category, resolve_txn_ids)
from .ports import BudgetGateway


@dataclass(frozen=True)
class CategorizeResult:
    category: str
    matched: list
    applied: bool
    approved: bool


@dataclass(frozen=True)
class ApproveResult:
    approved: list
    skipped_uncategorized: list
    applied: bool


@dataclass(frozen=True)
class ImportResult:
    account: str
    rows: int
    created: int
    duplicates: int
    applied: bool


@dataclass(frozen=True)
class CoverMove:
    category: str
    amount: int          # milliunits moved in (positive) or out (negative)


@dataclass(frozen=True)
class CoverResult:
    moves: list = field(default_factory=list)
    applied: bool = False


def list_unapproved(gw: BudgetGateway, only_uncategorized=False):
    txns = gw.unapproved()
    if only_uncategorized:
        txns = [t for t in txns if not t.category_id]
    return sorted(txns, key=lambda t: (t.date, t.payee))


def categorize(gw: BudgetGateway, category_name, *, ids=(), payee=None, approve=True,
               dry_run=False) -> CategorizeResult:
    """Put unapproved transactions (picked by id prefix or exact payee) into one category."""
    if not ids and not payee:
        raise YnabError("pick transactions with --id or --payee")
    category = resolve_category(gw.categories(), category_name)
    unapproved = gw.unapproved()
    matched = resolve_txn_ids(unapproved, ids) if ids else []
    if payee:
        want = payee.strip().lower()
        matched += [t for t in unapproved if t.payee.lower() == want and t not in matched]
    if not matched:
        raise YnabError(f"no unapproved transaction matches payee {payee!r}")
    if not dry_run:
        gw.update([TxnUpdate(t.id, category_id=category.id, approved=True if approve else None)
                   for t in matched])
    return CategorizeResult(category.name, matched, applied=not dry_run, approved=approve)


def approve(gw: BudgetGateway, *, ids=(), all_categorized=False, dry_run=False) -> ApproveResult:
    """Approve transactions that already have a category, plus transfers between your own
    accounts (they take no category). Any other uncategorized one is never approved here:
    it is reported back as skipped."""
    if not ids and not all_categorized:
        raise YnabError("pick transactions with --id, or pass --all for every categorized one")
    unapproved = gw.unapproved()
    pool = resolve_txn_ids(unapproved, ids) if ids else unapproved
    ok = [t for t in pool if t.category_id or t.is_transfer]
    skipped = [t for t in pool if not (t.category_id or t.is_transfer)] if ids else []
    if ok and not dry_run:
        gw.update([TxnUpdate(t.id, approved=True) for t in ok])
    return ApproveResult(ok, skipped, applied=not dry_run)


def import_rows(gw: BudgetGateway, rows: list[StatementRow], account_name, *,
                apply=False) -> ImportResult:
    """Create transactions from statement rows. YNAB drops any whose import_id it already
    has, so re-running the same file creates nothing new."""
    want = account_name.strip().lower()
    accounts = [a for a in gw.accounts() if a.name.lower() == want]
    if len(accounts) != 1:
        names = ", ".join(a.name for a in gw.accounts())
        raise YnabError(f"account {account_name!r} not found; accounts are: {names}")
    acct = accounts[0]
    if not apply:
        return ImportResult(acct.name, len(rows), 0, 0, applied=False)
    new = [NewTxn(acct.id, r.date, r.amount, r.payee, iid) for r, iid in zip(rows, import_ids(rows))]
    res = gw.create(new)
    return ImportResult(acct.name, len(rows), res.created, res.duplicates, applied=True)


def cover_overspend(gw: BudgetGateway, source_names, *, apply=False) -> CoverResult:
    """Move budgeted dollars from the named source categories into overspent ones. The
    source never goes below zero (the engine's rule); uncovered overspend stays red."""
    if not source_names:
        raise YnabError("no cover source: pass --from or set YNAB_COVER_ORDER")
    month = gw.month_categories()
    known = {m.name.lower() for m in month}
    missing = [n for n in source_names if n.lower() not in known]
    if missing:
        raise YnabError("unknown cover source: " + ", ".join(missing))
    plan = ynab_engine.plan_cover(
        {"categories": [{"id": m.id, "name": m.name, "budgeted": m.budgeted, "balance": m.balance}
                        for m in month]}, list(source_names))
    by_id = {m.id: m for m in month}
    moves = [CoverMove(by_id[p["category_id"]].name, p["budgeted"] - by_id[p["category_id"]].budgeted)
             for p in plan]
    if apply:
        for p in plan:
            gw.set_budgeted(p["category_id"], p["budgeted"])
    return CoverResult(moves, applied=apply)
