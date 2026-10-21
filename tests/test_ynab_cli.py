"""YNAB use cases + CLI against an in-memory gateway (no network)."""
import re
from pathlib import Path

import pytest

from lifeops.ynab import cli, usecases
from lifeops.ynab.domain import (Account, Category, CreateResult, MonthCategory, StatementRow,
                                 Txn, YnabError, import_ids, resolve_category)
from lifeops.ynab.statement import parse_statement

CATS = [Category("c-groc", "Groceries (Food)", "Necessities"),
        Category("c-fun", "Fun", "Wants"),
        Category("c-trans", "Transportation", "Necessities"),
        Category("c-trans2", "Transportation", "Wants")]


def txn(id, payee="Cava", amount=-10_000, cat=None, date="2026-10-01"):
    return Txn(id, date, amount, payee, cat, cat, False)


class FakeGateway:
    def __init__(self, txns=(), month=(), accounts=(Account("a1", "SF CHECKING"),)):
        self._txns, self._month, self._accounts = list(txns), list(month), list(accounts)
        self.updates, self.created, self.budgeted = [], [], []

    def categories(self): return CATS[:2] + [Category("c-t", "Transportation", "N")]
    def accounts(self): return self._accounts
    def unapproved(self): return list(self._txns)
    def update(self, updates):
        self.updates += updates
        return len(updates)
    def create(self, txns):
        self.created += txns
        return CreateResult(len(txns), 0)
    def month_categories(self): return self._month
    def set_budgeted(self, cid, m): self.budgeted.append((cid, m))


# ---- resolution -----------------------------------------------------------------

def test_exact_name_case_insensitive():
    assert resolve_category(CATS[:2], "fun").id == "c-fun"

def test_unique_substring_ok_but_ambiguous_and_missing_raise():
    assert resolve_category(CATS[:2], "grocer").id == "c-groc"
    with pytest.raises(YnabError):
        resolve_category(CATS, "transportation")      # two exact
    with pytest.raises(YnabError):
        resolve_category(CATS[:2], "nope")
    with pytest.raises(YnabError):
        resolve_category(CATS[:2], "")                 # blank never matches everything

def test_import_ids_count_occurrences_per_amount_and_date():
    rows = [StatementRow("2026-10-01", "A", -5000), StatementRow("2026-10-01", "B", -5000),
            StatementRow("2026-10-02", "C", -5000)]
    assert import_ids(rows) == ["YNAB:-5000:2026-10-01:1", "YNAB:-5000:2026-10-01:2",
                                "YNAB:-5000:2026-10-02:1"]


# ---- categorize -----------------------------------------------------------------

def test_categorize_by_payee_sets_category_and_approves():
    gw = FakeGateway([txn("aaaaaaaa1", "Burger"), txn("bbbbbbbb1", "Burger"), txn("cccccccc1", "Cava")])
    r = usecases.categorize(gw, "groceries", payee="burger")
    assert len(r.matched) == 2 and r.applied
    assert [(u.id, u.category_id, u.approved) for u in gw.updates] == [
        ("aaaaaaaa1", "c-groc", True), ("bbbbbbbb1", "c-groc", True)]

def test_categorize_no_approve_leaves_approval_untouched():
    gw = FakeGateway([txn("aaaaaaaa1", "Burger")])
    usecases.categorize(gw, "fun", payee="Burger", approve=False)
    assert gw.updates[0].approved is None

def test_categorize_dry_run_writes_nothing():
    gw = FakeGateway([txn("aaaaaaaa1", "Burger")])
    r = usecases.categorize(gw, "fun", payee="Burger", dry_run=True)
    assert not r.applied and gw.updates == []

def test_categorize_requires_selector_and_a_match():
    gw = FakeGateway([txn("aaaaaaaa1")])
    with pytest.raises(YnabError):
        usecases.categorize(gw, "fun")
    with pytest.raises(YnabError):
        usecases.categorize(gw, "fun", payee="Nobody")
    with pytest.raises(YnabError):
        usecases.categorize(gw, "fun", ids=["zzzzzzzz"])

def test_short_or_shared_id_prefix_is_refused():
    gw = FakeGateway([txn("abcdef01"), txn("abcdef02")])
    with pytest.raises(YnabError):
        usecases.categorize(gw, "fun", ids=["abcdef"])    # matches both
    with pytest.raises(YnabError):
        usecases.categorize(gw, "fun", ids=["abc"])        # too short


# ---- approve --------------------------------------------------------------------

def test_approve_all_skips_uncategorized_and_never_approves_them():
    gw = FakeGateway([txn("aaaaaaaa1", cat="Fun"), txn("bbbbbbbb1")])
    r = usecases.approve(gw, all_categorized=True)
    assert [t.id for t in r.approved] == ["aaaaaaaa1"]
    assert [u.id for u in gw.updates] == ["aaaaaaaa1"]

def test_approve_explicit_uncategorized_id_is_reported_skipped():
    gw = FakeGateway([txn("bbbbbbbb1")])
    r = usecases.approve(gw, ids=["bbbbbbbb1"])
    assert r.approved == [] and len(r.skipped_uncategorized) == 1 and gw.updates == []

def test_approve_includes_transfers_which_take_no_category():
    xfer = Txn("tttttttt1", "2026-10-01", -35_000, "Transfer : AMAZON", None, None, False, "", True)
    gw = FakeGateway([xfer, txn("bbbbbbbb1")])
    r = usecases.approve(gw, all_categorized=True)
    assert [t.id for t in r.approved] == ["tttttttt1"]

def test_approve_needs_a_selector():
    with pytest.raises(YnabError):
        usecases.approve(FakeGateway(), )


# ---- import ---------------------------------------------------------------------

CSV = "Date,Description,Amount\n2026-10-01,Cava,-12.34\n10/02/2026,Paycheck,\"1,000.00\"\n"

def test_csv_parse_and_milliunits():
    rows = parse_statement("x.csv", CSV)
    assert [(r.date, r.payee, r.amount) for r in rows] == [
        ("2026-10-01", "Cava", -12340), ("2026-10-02", "Paycheck", 1_000_000)]

def test_csv_outflow_inflow_and_parens():
    rows = parse_statement("x.csv", "Date,Payee,Outflow,Inflow\n2026-10-01,A,5.00,\n2026-10-02,B,,2.50\n")
    assert [r.amount for r in rows] == [-5000, 2500]
    assert parse_statement("x.csv", "Date,Payee,Amount\n2026-10-01,A,(3.00)\n")[0].amount == -3000

@pytest.mark.parametrize("text", [
    "", "Date,Description,Amount\n",                                 # nothing to import
    "Date,Description,Amount\nnot-a-date,A,1\n",                      # bad date
    "Date,Description,Amount\n2026-10-01,A,abc\n",                    # bad amount
    "Date,Description\n2026-10-01,A\n",                               # no amount column
])
def test_malformed_statement_raises_not_skips(text):
    with pytest.raises(YnabError):
        parse_statement("x.csv", text)

def test_ofx_parse():
    ofx = ("<OFX><STMTTRN><DTPOSTED>20261001120000<TRNAMT>-4.50<NAME>COFFEE\n</STMTTRN>"
           "<STMTTRN><DTPOSTED>20261002<TRNAMT>10.00<MEMO>REFUND\n</STMTTRN></OFX>")
    rows = parse_statement("a.ofx", ofx)
    assert [(r.date, r.payee, r.amount) for r in rows] == [
        ("2026-10-01", "COFFEE", -4500), ("2026-10-02", "REFUND", 10000)]

def test_import_plan_creates_nothing_until_applied():
    gw = FakeGateway()
    rows = parse_statement("x.csv", CSV)
    r = usecases.import_rows(gw, rows, "sf checking")
    assert not r.applied and gw.created == []
    r = usecases.import_rows(gw, rows, "SF CHECKING", apply=True)
    assert r.created == 2 and gw.created[0].import_id == "YNAB:-12340:2026-10-01:1"

def test_import_unknown_account_raises_and_lists_accounts():
    with pytest.raises(YnabError, match="SF CHECKING"):
        usecases.import_rows(FakeGateway(), [StatementRow("2026-10-01", "A", -1)], "Savings", apply=True)


# ---- cover ----------------------------------------------------------------------

MONTH = [MonthCategory("c-buf", "Buffer", 50_000, 50_000),
         MonthCategory("c-fun", "Fun", 10_000, -20_000),
         MonthCategory("c-groc", "Groceries (Food)", 0, 0)]

def test_cover_plans_then_applies_and_never_overdraws_source():
    gw = FakeGateway(month=MONTH)
    r = usecases.cover_overspend(gw, ["Buffer"])
    assert not r.applied and gw.budgeted == []
    assert {(m.category, m.amount) for m in r.moves} == {("Fun", 20_000), ("Buffer", -20_000)}
    r = usecases.cover_overspend(gw, ["buffer"], apply=True)
    assert dict(gw.budgeted) == {"c-fun": 30_000, "c-buf": 30_000}

def test_cover_short_source_covers_only_what_it_has():
    month = [MonthCategory("c-buf", "Buffer", 5_000, 5_000), MonthCategory("c-fun", "Fun", 0, -20_000)]
    r = usecases.cover_overspend(FakeGateway(month=month), ["Buffer"], apply=True)
    assert {(m.category, m.amount) for m in r.moves} == {("Fun", 5_000), ("Buffer", -5_000)}

def test_cover_needs_a_known_source():
    with pytest.raises(YnabError):
        usecases.cover_overspend(FakeGateway(month=MONTH), [])
    with pytest.raises(YnabError):
        usecases.cover_overspend(FakeGateway(month=MONTH), ["Nope"])


# ---- cli ------------------------------------------------------------------------

def test_cli_list_and_error_exit_code():
    out = []
    gw = FakeGateway([txn("aaaaaaaa1", "Burger")])
    assert cli.run(["list"], gw, out.append) == 0
    assert "Burger" in out[0] and out[-1] == "1 unapproved"
    out.clear()
    assert cli.run(["categorize", "nope", "--payee", "Burger"], gw, out.append) == 2
    assert out[0].startswith("error:") and gw.updates == []

def test_cli_cover_uses_default_sources():
    out = []
    gw = FakeGateway(month=MONTH)
    assert cli.run(["cover", "--yes"], gw, out.append, default_cover_sources=["Buffer"]) == 0
    assert gw.budgeted

def test_cli_never_discards_a_use_case_result():
    src = (Path(cli.__file__)).read_text(encoding="utf-8")
    bare = re.findall(r"^\s+usecases\.\w+\(", src, re.M)      # a call that is not assigned
    assert bare == []
