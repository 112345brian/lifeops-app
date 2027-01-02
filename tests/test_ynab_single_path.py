"""One YNAB path: everything reads and writes through a BudgetGateway.

Scans lifeops/ and scripts/ so the raw wire client, and the wire dict shapes, cannot leak
back out of ynab/adapter.py (+ the two composition roots that build the gateway), and so
no caller can discard a use case's or the gateway's outcome.
"""
import ast
import os

from lifeops import gather
from lifeops.ynab import adapter
from tests.test_gather import _FakeSpendFlowSavvy, _spend_settings
import datetime

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WIRE_OWNERS = {"lifeops/ynab/adapter.py", "lifeops/ynab/rest_client.py"}
# Composition roots: the only other modules allowed to build the wire client.
ROOTS = {("lifeops/runner.py", "_run"), ("lifeops/ynab/cli.py", "main")}
WIRE_NAMES = {"update_transactions", "set_budgeted", "create_transactions"}
WIRE_KEYS = {"payee_name", "transfer_account_id"}
OUTCOME_CALLS = {"categorize", "approve", "import_rows", "cover_overspend", "plan_triage",
                 "apply_triage"}                      # usecases.<name>(...)
GATEWAY_WRITES = {"update", "create", "assign_budget"}  # <gw|budget>.<name>(...)


def _modules():
    for top in ("lifeops", "scripts"):
        for dirpath, dirnames, files in os.walk(os.path.join(REPO, top)):
            dirnames[:] = [d for d in dirnames if d != "__pycache__"]
            for f in files:
                if f.endswith(".py"):
                    path = os.path.join(dirpath, f)
                    rel = os.path.relpath(path, REPO).replace(os.sep, "/")
                    yield rel, ast.parse(open(path, encoding="utf-8").read())


def _enclosing(tree):
    """node -> name of the innermost function containing it ('' at module level)."""
    out = {}
    def visit(node, fn):
        for child in ast.iter_child_nodes(node):
            name = child.name if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)) else fn
            out[child] = name
            visit(child, name)
    visit(tree, "")
    return out


def test_only_the_adapter_and_client_touch_the_wire():
    bad = []
    for rel, tree in _modules():
        if rel in WIRE_OWNERS:
            continue
        for n in ast.walk(tree):
            if isinstance(n, ast.Attribute) and n.attr in WIRE_NAMES:
                bad.append(f"{rel}:{n.lineno} .{n.attr}")
            elif isinstance(n, ast.Name) and n.id in WIRE_NAMES:
                bad.append(f"{rel}:{n.lineno} {n.id}")
            elif isinstance(n, ast.Constant) and n.value in WIRE_KEYS:
                bad.append(f"{rel}:{n.lineno} wire key {n.value!r}")
    assert not bad, bad


def test_rest_client_is_imported_only_by_the_composition_roots():
    bad = []
    for rel, tree in _modules():
        if rel in WIRE_OWNERS:
            continue
        enclosing = _enclosing(tree)
        for n in ast.walk(tree):
            mentions = (
                (isinstance(n, ast.ImportFrom) and ("rest_client" in (n.module or "")
                                                    or any(a.name == "rest_client" for a in n.names)))
                or (isinstance(n, ast.Import) and any("rest_client" in a.name for a in n.names))
                or (isinstance(n, ast.Attribute) and isinstance(n.value, ast.Name)
                    and n.value.id == "rest_client"))
            if not mentions:
                continue
            if isinstance(n, (ast.Import, ast.ImportFrom)):
                if rel in {r for r, _ in ROOTS}:
                    continue                      # the import line itself; use is checked below
            elif (rel, enclosing.get(n, "")) in ROOTS:
                continue
            bad.append(f"{rel}:{n.lineno}")
    assert not bad, bad


def test_no_caller_discards_a_use_case_or_gateway_write_result():
    bad = []
    for rel, tree in _modules():
        for n in ast.walk(tree):
            if not (isinstance(n, ast.Expr) and isinstance(n.value, ast.Call)):
                continue
            f = n.value.func
            if not (isinstance(f, ast.Attribute) and isinstance(f.value, ast.Name)):
                continue
            recv, name = f.value.id, f.attr
            if (recv == "usecases" and name in OUTCOME_CALLS) or \
               (recv in {"gw", "budget"} and name in GATEWAY_WRITES and rel != "lifeops/ynab/usecases.py"):
                bad.append(f"{rel}:{n.lineno} {recv}.{name}(...) result dropped")
    assert not bad, bad


def test_scan_actually_detects_a_leak():
    """Guard the guard: the same walk flags a planted wire call."""
    tree = ast.parse("def f(x):\n    x.update_transactions([])\n")
    assert any(isinstance(n, ast.Attribute) and n.attr in WIRE_NAMES for n in ast.walk(tree))


def test_every_domain_takes_the_gateway_as_budget_not_yn():
    for rel, tree in _modules():
        for n in ast.walk(tree):
            if isinstance(n, ast.FunctionDef):
                assert "yn" not in [a.arg for a in n.args.args], f"{rel}:{n.lineno} {n.name}"


# ---- spend_input reads the gateway, so hidden categories never count -------------------

class _Wire:
    def __init__(self, cats): self._c = cats
    def month(self): return {"categories": self._c}


def test_spend_input_excludes_hidden_and_deleted_categories():
    settings = _spend_settings(discretionary=["shopping", "old fun", "gone"])
    wire = _Wire([
        {"id": "a", "name": "Shopping", "balance": 40_000},
        {"id": "b", "name": "Old Fun", "balance": 500_000, "hidden": True},
        {"id": "c", "name": "Gone", "balance": 900_000, "deleted": True},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)
    out = gather.spend_input(_FakeSpendFlowSavvy({}), adapter.RestBudgetGateway(wire), now,
                             all_events=gather.AllEventsCache(), **settings)
    assert out["fun_money"] == 40.0
    assert out["ynab_category_balances"] == {"Shopping": 40.0}
