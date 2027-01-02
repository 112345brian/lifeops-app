"""finance.run_ynab over a BudgetGateway: categorize known payees, hold REVIEW-sized and
protected-fund swipes, cover overspend, report what YNAB says it changed.

These began as characterization tests of the raw-wire behaviour (same scenarios, same
expectations); the fakes now speak the port instead of YNAB JSON. The last section runs
the real RestBudgetGateway over a stub wire client for the rules that live at the
boundary (hidden categories, chunking).
"""
import datetime

import pytest

from lifeops.domains import finance
from lifeops.ynab import adapter
from tests.fakes import RecordingNotifier
from lifeops.ynab.domain import (Category, HoldPolicy, MonthCategory, Txn, TxnUpdate,
                                 UpdateResult)

NOW = datetime.datetime(2026, 10, 15, 9, 0)
POLICY = HoldPolicy(("Savings",), 150_000)
COVER = ("Shopping",)
CATS = [Category("c-eat", "Eating Out"), Category("c-shop", "Shopping"),
        Category("c-sav", "Savings")]


def tx(id, amount=-12_000, payee="Chipotle", cid=None, approved=False, transfer=False):
    return Txn(id, "2026-10-01", amount, payee, cid, None, approved, "", transfer)


def hist(payee, cid, n):
    return [tx(f"h{i}", payee=payee, cid=cid, approved=True) for i in range(n)]


class FakeBudget:
    def __init__(self, history=(), unapproved=(), month=(), fail_budget=False, short=False):
        self._h, self._u, self._m = list(history), list(unapproved), list(month)
        self.fail_budget, self.short = fail_budget, short
        self.updates, self.budgeted, self.since = [], [], []

    def categories(self): return list(CATS)
    def history(self, since_date):
        self.since.append(since_date)
        return list(self._h)
    def unapproved(self): return list(self._u)
    def month_categories(self): return list(self._m)
    def update(self, updates):
        self.updates.append(list(updates))
        return UpdateResult(len(updates), len(updates) - (1 if self.short else 0))
    def assign_budget(self, cid, m):
        if self.fail_budget:
            raise TimeoutError("boom")
        self.budgeted.append((cid, m))


MONTH = [MonthCategory("c-eat", "Eating Out", 0, -10_000),
         MonthCategory("c-shop", "Shopping", 40_000, 30_000)]


@pytest.fixture
def notifier():
    return RecordingNotifier()


@pytest.fixture
def alerts(notifier):
    return notifier.texts


def run(budget, notifier, llm=None):
    finance.run_ynab(None, budget, NOW, notifier=notifier, llm=llm, policy=POLICY, cover_order=COVER)


def test_known_payee_categorized_and_approved(alerts, notifier):
    b = FakeBudget(hist("Chipotle", "c-eat", 4), [tx("t1")])
    run(b, notifier)
    assert b.updates == [[TxnUpdate("t1", category_id="c-eat", approved=True)]]
    assert "categorized 1, approved 1" in alerts[0]

def test_history_window_is_120_days(alerts, notifier):
    b = FakeBudget()
    run(b, notifier)
    assert b.since == ["2026-06-17"]

def test_review_sized_precategorized_swipe_is_held(alerts, notifier):
    b = FakeBudget(unapproved=[tx("t1", amount=-900_000, cid="c-eat")])
    run(b, notifier)
    assert b.updates == [] and "1 held" in alerts[0]

def test_protected_fund_swipe_is_held(alerts, notifier):
    b = FakeBudget(unapproved=[tx("t1", cid="c-sav")])
    run(b, notifier)
    assert b.updates == [] and "1 held" in alerts[0]

def test_cover_flow(alerts, notifier):
    b = FakeBudget(month=MONTH)
    run(b, notifier)
    assert dict(b.budgeted) == {"c-eat": 10_000, "c-shop": 30_000}
    assert alerts == []

def test_empty_month_does_nothing(alerts, notifier):
    b = FakeBudget()
    run(b, notifier)
    assert b.updates == [] and b.budgeted == [] and alerts == []

def test_failure_on_second_call_propagates_after_first_applied(alerts, notifier):
    b = FakeBudget(hist("Chipotle", "c-eat", 4), [tx("t1")], MONTH, fail_budget=True)
    with pytest.raises(TimeoutError):
        run(b, notifier)
    assert len(b.updates) == 1 and alerts == []

def test_failure_on_a_read_writes_nothing(alerts, notifier):
    class Down(FakeBudget):
        def month_categories(self): raise TimeoutError("down")
    b = Down(hist("Chipotle", "c-eat", 4), [tx("t1")])
    with pytest.raises(TimeoutError):
        run(b, notifier)
    assert b.updates == []

def test_novel_payee_goes_through_llm_and_large_one_is_held_not_approved(alerts, notifier):
    seen = []
    class L:
        def categorize_unknown(self, payee, amount, names):
            seen.append((payee, amount, names))
            return "Shopping"
    b = FakeBudget(unapproved=[tx("t1", payee="New"), tx("t2", amount=-200_000, payee="New2")])
    run(b, notifier, llm=L())
    got = {u.id: u for u in b.updates[0]}
    assert got["t1"] == TxnUpdate("t1", category_id="c-shop", approved=True)
    assert got["t2"] == TxnUpdate("t2", category_id="c-shop", approved=None)
    assert seen[0] == ("New", -12.0, ["Eating Out", "Shopping"])     # dollars, no protected funds
    assert "1 held" in alerts[0]                                      # the large one is now counted

def test_llm_answer_outside_the_categories_is_ignored(alerts, notifier):
    class L:
        def categorize_unknown(self, *a): return "Nonsense"
    b = FakeBudget(unapproved=[tx("t1", payee="New")])
    run(b, notifier, llm=L())
    assert b.updates == []

def test_no_llm_leaves_novel_payees_alone(alerts, notifier):
    b = FakeBudget(unapproved=[tx("t1", payee="New")])
    run(b, notifier, llm=None)
    assert b.updates == [] and b.budgeted == []

def test_a_short_update_count_is_reported_not_ignored(alerts, notifier):
    b = FakeBudget(hist("Chipotle", "c-eat", 4), [tx("t1")], short=True)
    run(b, notifier)
    assert "YNAB changed only 0 of 1 updates" in alerts[0]

def test_bind_domains_gives_ynab_llm_only_when_a_key_is_configured(domain_binder):
    from lifeops import config, gather
    from lifeops.domains._shared import ScheduleChange
    llm = object()

    def bound(key):
        return domain_binder(llm=llm, llm_settings=config.load_llm_settings({"ANTHROPIC_API_KEY": key}),
                             touch=ScheduleChange().touch, all_events=gather.AllEventsCache())["ynab"]
    assert bound("").keywords["llm"] is None
    fn = bound("k")
    assert fn.keywords["llm"] is llm
    rules = config.load_ynab_policy_settings({})
    assert fn.keywords["policy"] == HoldPolicy(rules.no_assign, rules.review_milli)
    assert fn.keywords["cover_order"] == rules.cover_order


def test_bind_domains_gives_the_digest_llm_only_when_a_key_is_configured(domain_binder):
    from lifeops import config, gather
    from lifeops.domains._shared import ScheduleChange
    llm = object()

    def bound(key):
        return domain_binder(llm=llm, llm_settings=config.load_llm_settings({"ANTHROPIC_API_KEY": key}),
                             touch=ScheduleChange().touch, all_events=gather.AllEventsCache())["digest"]
    assert bound("").keywords["llm"] is None
    assert bound("k").keywords["llm"] is llm


# ---- real gateway over a stub wire client ---------------------------------------------

class Wire:
    """Stands in for rest_client.YNAB: YNAB JSON in, calls recorded."""
    def __init__(self, month=(), unapproved=(), history=()):
        self._month, self._u, self._h = list(month), list(unapproved), list(history)
        self.patches, self.budgeted = [], []
    def categories(self):
        return [{"name": "g", "categories": [{"id": c.id, "name": c.name} for c in CATS]}]
    def transactions(self, since_date=None, ttype=None):
        return self._u if ttype == "unapproved" else self._h
    def month(self): return {"categories": self._month}
    def update_transactions(self, body):
        self.patches.append(body)
        return {"transaction_ids": [b["id"] for b in body]}
    def set_budgeted(self, cid, m): self.budgeted.append((cid, m))


def test_hidden_category_in_cover_order_is_not_drained_on_the_scheduled_path(alerts, notifier):
    month = [{"id": "c-eat", "name": "Eating Out", "balance": -10_000, "budgeted": 0},
             {"id": "c-shop", "name": "Shopping", "balance": 30_000, "budgeted": 40_000,
              "hidden": True}]
    w = Wire(month)
    run(adapter.RestBudgetGateway(w), notifier)
    assert w.budgeted == []

def test_deleted_category_in_month_is_not_a_cover_source(alerts, notifier):
    month = [{"id": "c-eat", "name": "Eating Out", "balance": -10_000, "budgeted": 0},
             {"id": "c-shop", "name": "Shopping", "balance": 30_000, "budgeted": 40_000,
              "deleted": True}]
    w = Wire(month)
    run(adapter.RestBudgetGateway(w), notifier)
    assert w.budgeted == []

def test_adapter_chunks_updates_at_100_and_sums_counts(alerts, notifier):
    unapproved = [{"id": f"t{i:03}", "date": "2026-10-01", "amount": -1000, "payee_name": "Chipotle",
                   "category_id": "c-eat", "approved": False} for i in range(250)]
    w = Wire(unapproved=unapproved)
    gw = adapter.RestBudgetGateway(w)
    res = gw.update([TxnUpdate(t["id"], approved=True) for t in unapproved])
    assert [len(p) for p in w.patches] == [100, 100, 50]
    assert res == UpdateResult(250, 250)
    assert w.patches[0][0] == {"id": "t000", "approved": True}

def test_adapter_failure_on_second_chunk_propagates_with_first_applied():
    class Flaky(Wire):
        def update_transactions(self, body):
            if self.patches:
                raise TimeoutError("second chunk")
            return super().update_transactions(body)
    w = Flaky()
    with pytest.raises(TimeoutError):
        adapter.RestBudgetGateway(w).update([TxnUpdate(f"t{i}", approved=True) for i in range(150)])
    assert len(w.patches) == 1 and len(w.patches[0]) == 100

def test_adapter_reports_a_short_count_from_ynab():
    class Drops(Wire):
        def update_transactions(self, body): return {"transaction_ids": [b["id"] for b in body][:-1]}
    res = adapter.RestBudgetGateway(Drops()).update([TxnUpdate("a", approved=True), TxnUpdate("b", approved=True)])
    assert res.short and (res.requested, res.changed) == (2, 1)

def test_adapter_history_maps_wire_rows_and_skips_deleted():
    h = [{"id": "a", "date": "2026-10-01", "amount": -5000, "payee_name": None, "approved": True,
          "category_id": "c-eat", "transfer_account_id": "x"},
         {"id": "b", "date": "2026-10-01", "amount": -5000, "payee_name": "P", "deleted": True}]
    (t,) = adapter.RestBudgetGateway(Wire(history=h)).history("2026-01-01")
    assert (t.id, t.payee, t.approved, t.is_transfer) == ("a", "", True, True)
