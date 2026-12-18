"""Guard: attendance is derived in ONE place.

The three history verbs used to be re-derived by hand in five modules, and one
of them (the engine feed) quietly dropped the nocount-only day. Every consumer
now goes through ``lifeops.attendance`` / ``lifeops.gym_log``; this scans the
source so a sixth copy (or a caller bypassing the model) fails loudly instead
of drifting again.
"""
import ast, os

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ALLOWED = {"lifeops/attendance.py"}                      # the verbs are defined here
VERB_LITERALS = {"gym_skip", "gym_missed", "gym_absent"}
HISTORY_READS_AND_WRITES = {"events", "days_with", "append", "remove_day", "last"}


def _sources():
    for dirpath, dirnames, filenames in os.walk(os.path.join(REPO, "lifeops")):
        dirnames[:] = [d for d in dirnames if d != "__pycache__"]
        for name in filenames:
            if name.endswith(".py"):
                path = os.path.join(dirpath, name)
                rel = os.path.relpath(path, REPO).replace(os.sep, "/")
                yield rel, ast.parse(open(path, encoding="utf-8").read())


def _docstring_ids(tree):
    ids = set()
    for node in ast.walk(tree):
        if isinstance(node, (ast.Module, ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            body = node.body
            if body and isinstance(body[0], ast.Expr) and isinstance(getattr(body[0], "value", None), ast.Constant):
                ids.add(id(body[0].value))
    return ids


def test_no_module_spells_an_attendance_verb_outside_the_model():
    bad = []
    for rel, tree in _sources():
        if rel in ALLOWED:
            continue
        docs = _docstring_ids(tree)
        for node in ast.walk(tree):
            if (isinstance(node, ast.Constant) and isinstance(node.value, str)
                    and node.value in VERB_LITERALS and id(node) not in docs):
                bad.append(f"{rel}:{node.lineno} {node.value!r}")
    assert not bad, "use lifeops.attendance constants / gym_log instead: " + ", ".join(bad)


def test_no_module_reads_or_writes_the_bare_gym_verb_on_history():
    bad = []
    for rel, tree in _sources():
        if rel in ALLOWED:
            continue
        for node in ast.walk(tree):
            if (isinstance(node, ast.Call) and isinstance(node.func, ast.Attribute)
                    and node.func.attr in HISTORY_READS_AND_WRITES and node.args
                    and isinstance(node.args[0], ast.Constant) and node.args[0].value == "gym"):
                bad.append(f"{rel}:{node.lineno} .{node.func.attr}('gym', ...)")
    assert not bad, "go through lifeops.attendance / gym_log: " + ", ".join(bad)


def test_no_module_hardcodes_a_morning_cutoff_hour():
    """`hour < 11` / `hour < 12` copies are what disagreed before."""
    bad = []
    for rel, tree in _sources():
        if rel in ALLOWED:
            continue
        for node in ast.walk(tree):
            if (isinstance(node, ast.Compare) and len(node.ops) == 1 and isinstance(node.ops[0], ast.Lt)
                    and isinstance(node.comparators[0], ast.Constant)
                    and node.comparators[0].value in (11, 12)
                    and "hour" in ast.dump(node.left).lower()):
                bad.append(f"{rel}:{node.lineno}")
    assert not bad, "use attendance.slot_for_hour/slot_for_ts: " + ", ".join(bad)
