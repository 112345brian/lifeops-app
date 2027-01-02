"""YNAB use cases. Each takes a BudgetGateway and returns an explicit result, so a caller
can tell "changed" from "nothing matched" from "refused" instead of assuming success."""
from dataclasses import dataclass, field

from ..engines import ynab_engine
from .domain import (HOLD_PROTECTED, Hold, NewTxn, StatementRow, TxnUpdate, YnabError,
                     hold_reason, import_ids, protected_ids, resolve_category, resolve_txn_ids)
from .ports import BudgetGateway


@dataclass(frozen=True)
class CategorizeResult:
    """matched: every transaction the request selected.
    refused:  Holds for matches that were NOT written at all (the category is a protected
              fund). A caller must look: `applied` is False when anything was refused.
    held:     Holds for matches that were categorized but not approved (a large outflow).
    changed:  how many transactions YNAB says it changed."""
    category: str
    matched: list
    applied: bool
    approved: bool
    refused: list = field(default_factory=list)
    held: list = field(default_factory=list)
    changed: int = 0


@dataclass(frozen=True)
class ApproveResult:
    """approved: sent for approval. held: categorized ones NOT approved because the hold
    rules (protected fund, large outflow) say a person must look first."""
    approved: list
    skipped_uncategorized: list
    applied: bool
    held: list = field(default_factory=list)
    changed: int = 0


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


@dataclass(frozen=True)
class TriageDraft:
    """The scheduled run's decision before anything is written, plus the categories it
    was made against (the LLM step needs their names and ids)."""
    plan: object
    categories: list


@dataclass(frozen=True)
class TriageResult:
    categorized: int
    approved: int
    novel: int
    held: list
    covered: int
    sent: int          # transaction updates sent to YNAB
    changed: int       # transactions YNAB reports it changed

    @property
    def short(self):
        return self.changed < self.sent


def list_unapproved(gw: BudgetGateway, only_uncategorized=False):
    txns = gw.unapproved()
    if only_uncategorized:
        txns = [t for t in txns if not t.category_id]
    return sorted(txns, key=lambda t: (t.date, t.payee))


def categorize(gw: BudgetGateway, category_name, *, policy, ids=(), payee=None, approve=True,
               dry_run=False) -> CategorizeResult:
    """Put unapproved transactions (picked by id prefix or exact payee) into one category.
    A protected fund is refused outright (nothing is written); a large outflow is
    categorized but left unapproved."""
    if not ids and not payee:
        raise YnabError("pick transactions with --id or --payee")
    categories = gw.categories()
    category = resolve_category(categories, category_name)
    unapproved = gw.unapproved()
    matched = resolve_txn_ids(unapproved, ids) if ids else []
    if payee:
        want = payee.strip().lower()
        matched += [t for t in unapproved if t.payee.lower() == want and t not in matched]
    if not matched:
        raise YnabError(f"no unapproved transaction matches payee {payee!r}")
    protected = protected_ids(categories, policy)
    if category.id in protected:
        return CategorizeResult(category.name, matched, applied=False, approved=approve,
                                refused=[Hold(t, HOLD_PROTECTED) for t in matched])
    held = [Hold(t, why) for t in matched
            if (why := hold_reason(t.amount, category.id, protected, policy))]
    held_ids = {h.txn.id for h in held}
    changed = 0
    if not dry_run:
        changed = gw.update([
            TxnUpdate(t.id, category_id=category.id,
                      approved=True if approve and t.id not in held_ids else None)
            for t in matched]).changed
    return CategorizeResult(category.name, matched, applied=not dry_run, approved=approve,
                            held=held if approve else [], changed=changed)


def approve(gw: BudgetGateway, *, policy, ids=(), all_categorized=False,
            dry_run=False) -> ApproveResult:
    """Approve transactions that already have a category, plus transfers between your own
    accounts (they take no category). Any other uncategorized one is never approved here:
    it is reported back as skipped. Ones the hold rules flag (sitting in a protected fund,
    or a large outflow) are never approved here either: they come back as held."""
    if not ids and not all_categorized:
        raise YnabError("pick transactions with --id, or pass --all for every categorized one")
    unapproved = gw.unapproved()
    pool = resolve_txn_ids(unapproved, ids) if ids else unapproved
    ok = [t for t in pool if t.category_id or t.is_transfer]
    skipped = [t for t in pool if not (t.category_id or t.is_transfer)] if ids else []
    protected = protected_ids(gw.categories(), policy)
    held = [Hold(t, why) for t in ok
            if not t.is_transfer and (why := hold_reason(t.amount, t.category_id, protected, policy))]
    held_ids = {h.txn.id for h in held}
    ok = [t for t in ok if t.id not in held_ids]
    changed = 0
    if ok and not dry_run:
        changed = gw.update([TxnUpdate(t.id, approved=True) for t in ok]).changed
    return ApproveResult(ok, skipped, applied=not dry_run, held=held, changed=changed)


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
    changes = ynab_engine.plan_cover(month, list(source_names))
    by_id = {m.id: m for m in month}
    moves = [CoverMove(by_id[c.category_id].name, c.budgeted - by_id[c.category_id].budgeted)
             for c in changes]
    if apply:
        _apply_cover(gw, changes)
    return CoverResult(moves, applied=apply)


def _apply_cover(gw, changes):
    for c in changes:
        gw.assign_budget(c.category_id, c.budgeted)


def plan_triage(gw: BudgetGateway, *, since, policy, cover_order) -> TriageDraft:
    """The scheduled run's gather + decide: categories, history, unapproved, this month ->
    a pure Plan. Writes nothing. A failure on any read propagates."""
    categories = gw.categories()
    plan = ynab_engine.plan(categories, gw.history(since), gw.unapproved(),
                            gw.month_categories(), cover_order=cover_order, policy=policy)
    return TriageDraft(plan, categories)


def apply_triage(gw: BudgetGateway, plan) -> TriageResult:
    """Write a Plan: one combined update per transaction (the adapter chunks), then the
    cover moves. Reports what YNAB says it changed; a failure on the second call
    propagates after the first has been applied."""
    cat = {a.txn_id: a.category_id for a in plan.categorize}
    appr = set(plan.approve)
    updates = [TxnUpdate(tid, category_id=cat.get(tid), approved=True if tid in appr else None)
               for tid in sorted(set(cat) | appr)]
    sent = changed = 0
    if updates:
        res = gw.update(updates)
        sent, changed = res.requested, res.changed
    _apply_cover(gw, plan.cover)
    return TriageResult(len(plan.categorize), len(appr), len(plan.novel), list(plan.holds),
                        len(plan.cover), sent, changed)
