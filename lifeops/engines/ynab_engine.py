#!/usr/bin/env python3
"""Deterministic YNAB decision engine.

Pure: given domain values (categories, history, unapproved txns, the month's
categories) and a HoldPolicy, decide what to categorize / approve / hold / cover.
The novel-payee judgment (the only subjective bit) is handed back as `novel` for
the LLM to resolve, and `resolve_novel` folds its answers back in under the same
hold rules. All money is integer milliunits.
"""
from collections import defaultdict, Counter

from ..ynab.domain import (Assignment, BudgetChange, Hold, Plan, hold_reason,
                           protected_ids)


def _payee_map(history):
    m = defaultdict(Counter)
    for t in history:
        if t.approved and t.category_id and t.payee:
            m[t.payee.lower()][t.category_id] += 1
    return m


def plan(categories, history, unapproved, month, *, cover_order, policy):
    pmap = _payee_map(history)
    protected = protected_ids(categories, policy)
    categorize, approve, novel, holds = [], [], [], []
    for t in unapproved:
        if t.amount > 0 or t.is_transfer:
            continue                                  # income / transfer / refund - leave it
        cid = t.category_id
        if cid and cid in protected:
            # Pre-categorized straight into a pure fund (import rule / fat-finger).
            # A card swipe is never "Savings" - hold it for review, never auto-approve.
            holds.append(Hold(t, hold_reason(t.amount, cid, protected, policy)))
            continue
        if not cid:
            counts = pmap.get(t.payee.lower())
            if counts:
                best, n = counts.most_common(1)[0]
                total = sum(counts.values())
                # confident: 3+ sightings at >=70%, or a UNANIMOUS small sample of 2+.
                # (a single historical txn is not a rule - that goes to the LLM)
                ok = (n >= 3 and n / total >= 0.7) or (n == total and n >= 2)
                if ok and best not in protected:       # never auto-assign a pure fund
                    cid = best
            if not cid:
                novel.append(t)
                continue
            categorize.append(Assignment(t.id, cid))
        why = hold_reason(t.amount, cid, protected, policy)
        if why:
            holds.append(Hold(t, why))
        else:
            approve.append(t.id)
    return Plan(categorize, approve, novel, holds, _cover(month, cover_order))


def resolve_novel(plan_, choices, categories, policy):
    """Fold the LLM's answers (txn id -> category id) into the plan under the same rules:
    an unknown or protected category is ignored (the payee stays novel), a large outflow
    is categorized but held, anything else is categorized and approved."""
    known = {c.id for c in categories}
    protected = protected_ids(categories, policy)
    categorize, approve, holds = list(plan_.categorize), list(plan_.approve), list(plan_.holds)
    for t in plan_.novel:
        cid = choices.get(t.id)
        if cid not in known or cid in protected:
            continue
        categorize.append(Assignment(t.id, cid))
        why = hold_reason(t.amount, cid, protected, policy)
        if why:
            holds.append(Hold(t, why))
        else:
            approve.append(t.id)
    return Plan(categorize, approve, list(plan_.novel), holds, list(plan_.cover))


def _cover(month, cover_order):
    """Cover overspent categories by draining discretionary WANTS in priority
    order. Never touches anything not in cover_order (so savings/funds are safe).
    Sources are never driven below zero; uncovered overspend is left red.
    `month` is a list of MonthCategory (hidden/deleted ones are already gone)."""
    if not cover_order:
        return []
    by_name = {c.name.lower(): c for c in month}
    sources = [by_name[n.lower()] for n in cover_order if n.lower() in by_name]
    avail = {s.id: s.balance for s in sources}
    new_budget = {}                                   # category_id -> updated budgeted
    def cur(c): return new_budget.get(c.id, c.budgeted)
    for c in month:
        if c.balance >= 0:
            continue
        deficit = -c.balance
        for s in sources:
            if deficit <= 0:
                break
            if s.id == c.id:
                continue
            give = min(deficit, avail.get(s.id, 0))
            if give <= 0:
                continue
            new_budget[c.id] = cur(c) + give
            new_budget[s.id] = cur(s) - give
            avail[s.id] -= give
            deficit -= give
    return [BudgetChange(cid, b) for cid, b in new_budget.items()]


def plan_cover(month, cover_order):
    """Public entry to the cover rule (the CLI's `cover` command uses it)."""
    return _cover(month, cover_order)
