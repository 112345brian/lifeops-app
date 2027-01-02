"""ynab_engine — the engine that touches real money. Every branch tested."""
from lifeops.engines import ynab_engine
from lifeops.ynab.domain import (Assignment, BudgetChange, Category, HoldPolicy, Hold,
                                 MonthCategory, Txn)

CATS = [Category("c-eat", "Eating Out"), Category("c-shop", "Shopping"),
        Category("c-sav", "Savings")]
REVIEW = 150_000

def _txn(id="t1", amount=-12_000, payee="Chipotle", category_id=None, transfer=False,
         approved=False):
    return Txn(id, "2026-10-01", amount, payee, category_id, None, approved, "", transfer)

def _hist(payee, cid, n):
    return [_txn(f"h{i}", payee=payee, category_id=cid, approved=True) for i in range(n)]

def _plan(history=(), unapproved=(), month=(), cover_order=(), no_assign=("Savings",)):
    return ynab_engine.plan(CATS, list(history), list(unapproved), list(month),
                            cover_order=cover_order, policy=HoldPolicy(no_assign, REVIEW))


# ── categorize / approve ────────────────────────────────────────────────────────

def test_confident_payee_categorized_and_approved():
    out = _plan(history=_hist("Chipotle", "c-eat", 4), unapproved=[_txn()])
    assert out.categorize == [Assignment("t1", "c-eat")]
    assert out.approve == ["t1"]
    assert out.novel == []

def test_single_occurrence_goes_to_llm_not_auto():
    # one historical sighting must NOT become an auto-rule
    out = _plan(history=_hist("Chipotle", "c-eat", 1), unapproved=[_txn()])
    assert out.categorize == []
    assert len(out.novel) == 1

def test_two_unanimous_occurrences_auto_categorize():
    out = _plan(history=_hist("Chipotle", "c-eat", 2), unapproved=[_txn()])
    assert out.categorize == [Assignment("t1", "c-eat")]

def test_split_small_sample_not_auto():
    # 1x Eating Out + 1x Shopping: not unanimous → LLM decides
    hist = _hist("Chipotle", "c-eat", 1) + _hist("Chipotle", "c-shop", 1)
    out = _plan(history=hist, unapproved=[_txn()])
    assert out.categorize == []
    assert len(out.novel) == 1

def test_majority_below_70pct_not_auto():
    hist = _hist("Chipotle", "c-eat", 3) + _hist("Chipotle", "c-shop", 2)
    out = _plan(history=hist, unapproved=[_txn()])   # 3/5 = 60%
    assert out.categorize == []

def test_never_auto_assigns_pure_fund():
    out = _plan(history=_hist("Weird Payee", "c-sav", 5), unapproved=[_txn(payee="Weird Payee")])
    assert out.categorize == []
    assert len(out.novel) == 1     # falls through to LLM instead

def test_precategorized_fund_txn_held_not_approved():
    # pre-set straight into Savings (import rule / fat-finger) → hold, never approve
    out = _plan(unapproved=[_txn(category_id="c-sav")])
    assert out.approve == []
    assert out.holds == [Hold(_txn(category_id="c-sav"), "assigned to protected fund")]

def test_precategorized_normal_txn_approved():
    out = _plan(unapproved=[_txn(category_id="c-eat")])
    assert out.approve == ["t1"]
    assert out.holds == []

def test_large_txn_held_for_review():
    out = _plan(history=_hist("Chipotle", "c-eat", 4),
                unapproved=[_txn(amount=-200_000)])   # $200 ≥ $150 review line
    assert out.approve == []
    assert out.holds == [Hold(_txn(amount=-200_000), "large/unusual")]
    assert out.categorize == [Assignment("t1", "c-eat")]  # still categorized

def test_income_and_transfers_skipped():
    out = _plan(unapproved=[_txn(amount=50_000), _txn(id="t2", transfer=True)])
    assert out.approve == [] and out.novel == [] and out.holds == []


# ── cover (overspend) ───────────────────────────────────────────────────────────

def _month(**balances):
    """balances: name -> (balance, budgeted)"""
    return [MonthCategory(f"c-{n[:4].lower()}", n, g, b) for n, (b, g) in balances.items()]

def test_cover_moves_from_want_to_deficit():
    m = _month(**{"Eating Out": (-10_000, 50_000), "Shopping": (30_000, 40_000)})
    out = ynab_engine._cover(m, ["Shopping"])
    moves = {c.category_id: c.budgeted for c in out}
    assert moves["c-eati"] == 60_000     # +10k
    assert moves["c-shop"] == 30_000     # -10k

def test_cover_never_drives_source_below_zero():
    m = _month(**{"Eating Out": (-50_000, 50_000), "Shopping": (30_000, 40_000)})
    out = ynab_engine._cover(m, ["Shopping"])
    moves = {c.category_id: c.budgeted for c in out}
    assert moves["c-shop"] == 10_000     # gave only its 30k balance
    assert moves["c-eati"] == 80_000     # covered partially; rest stays red

def test_cover_skips_self_funding():
    m = _month(**{"Shopping": (-10_000, 40_000)})
    assert ynab_engine._cover(m, ["Shopping"]) == []

def test_cover_drains_sources_in_priority_order():
    m = _month(**{"Eating Out": (-40_000, 0),
                  "Shopping": (30_000, 30_000), "Splurge": (30_000, 30_000)})
    out = ynab_engine._cover(m, ["Shopping", "Splurge"])
    moves = {c.category_id: c.budgeted for c in out}
    assert moves["c-shop"] == 0          # fully drained first
    assert moves["c-splu"] == 20_000     # then 10k from second

def test_cover_negative_source_gives_nothing():
    m = _month(**{"Eating Out": (-10_000, 0), "Shopping": (-5_000, 20_000)})
    out = ynab_engine._cover(m, ["Shopping"])
    assert out == []                     # an overdrawn want can't cover anything

def test_cover_empty_order_returns_empty():
    m = _month(**{"Eating Out": (-10_000, 0)})
    assert ynab_engine._cover(m, []) == []


# ── the shared hold rules, new cases ─────────────────────────────────────────────

def test_review_line_is_inclusive_and_inflows_never_held():
    at_line = _plan(unapproved=[_txn(amount=-REVIEW, category_id="c-eat")])
    just_under = _plan(unapproved=[_txn(amount=-REVIEW + 1, category_id="c-eat")])
    assert [h.why for h in at_line.holds] == ["large/unusual"] and at_line.approve == []
    assert just_under.holds == [] and just_under.approve == ["t1"]

def test_resolve_novel_approves_small_holds_large_and_ignores_protected_or_unknown():
    p = _plan(unapproved=[_txn("a"), _txn("b", amount=-200_000), _txn("c"), _txn("d")])
    assert len(p.novel) == 4
    policy = HoldPolicy(("Savings",), REVIEW)
    out = ynab_engine.resolve_novel(
        p, {"a": "c-shop", "b": "c-shop", "c": "c-sav", "d": "no-such"}, CATS, policy)
    assert out.categorize == [Assignment("a", "c-shop"), Assignment("b", "c-shop")]
    assert out.approve == ["a"]
    assert [(h.txn.id, h.why) for h in out.holds] == [("b", "large/unusual")]
    assert len(out.novel) == 4                      # still reported as novel

def test_resolve_novel_with_no_answers_changes_nothing():
    p = _plan(unapproved=[_txn("a")])
    assert ynab_engine.resolve_novel(p, {}, CATS, HoldPolicy(("Savings",), REVIEW)) == p
