"""The engines are the pure core: no persistence, no I/O, no clients.

`gym_engine` claimed purity ("plan(inp) is pure; the runner handles I/O") but
imported state_store and wrote SQLite from log(), so importing it pulled in
db/history/sqlite3. This scans every engine's imports so that can't creep back.
"""
import ast, glob, json, os

import pytest

ENGINES = os.path.join(os.path.dirname(__file__), "..", "lifeops", "engines")
FILES = sorted(p for p in glob.glob(os.path.join(ENGINES, "*.py"))
               if not p.endswith("__init__.py"))

# Package-internal modules an engine may depend on: sibling engines and the
# pure routine primitive. Anything else (state_store, db, history, config,
# flowsavvy, notify, gather, ...) is infrastructure or application code.
ALLOWED_LIFEOPS = {"routine"}
# Pure value modules (stdlib-only, checked below) an engine may import by dotted name.
ALLOWED_PURE_MODULES = {"ynab.domain"}
FORBIDDEN_STDLIB = {"sqlite3", "os", "sys", "subprocess", "socket", "urllib",
                    "http", "requests", "shutil", "pathlib", "logging"}


def _imports(path):
    tree = ast.parse(open(path, encoding="utf-8").read())
    for node in ast.walk(tree):
        if isinstance(node, ast.Import):
            for a in node.names:
                yield 0, a.name.split(".")[0], a.name
        elif isinstance(node, ast.ImportFrom):
            yield node.level, (node.module or ""), ", ".join(a.name for a in node.names)


@pytest.mark.parametrize("path", FILES, ids=lambda p: os.path.basename(p))
def test_engine_imports_only_pure_dependencies(path):
    bad = []
    for level, module, names in _imports(path):
        if level == 0:
            if module in FORBIDDEN_STDLIB:
                bad.append(f"stdlib I/O module: {module}")
            continue
        top = module.split(".")[0]
        if level == 1:                                    # sibling: `from .x import y`
            continue
        # level 2: `from .. import state_store` / `from ..routine import X`
        if module == "":
            for n in names.split(", "):
                if n not in ALLOWED_LIFEOPS:
                    bad.append(f"lifeops.{n}")
        elif top not in ALLOWED_LIFEOPS and module not in ALLOWED_PURE_MODULES:
            bad.append(f"lifeops.{module}")
    assert not bad, f"{os.path.basename(path)} imports non-pure deps: {bad}"


def test_allowed_pure_modules_import_only_the_stdlib():
    """The exemption above is only safe while those modules stay free of lifeops and I/O."""
    for dotted in ALLOWED_PURE_MODULES:
        path = os.path.join(ENGINES, "..", *dotted.split(".")) + ".py"
        for level, module, _ in _imports(path):
            assert level == 0, f"{dotted} imports a lifeops module: {module}"
            assert module not in FORBIDDEN_STDLIB, f"{dotted} imports {module}"


@pytest.mark.parametrize("path", FILES, ids=lambda p: os.path.basename(p))
def test_engine_does_no_file_io_or_printing(path):
    tree = ast.parse(open(path, encoding="utf-8").read())
    calls = {n.func.id for n in ast.walk(tree)
             if isinstance(n, ast.Call) and isinstance(n.func, ast.Name)}
    assert not calls & {"open", "print", "input"}, (
        f"{os.path.basename(path)} does I/O: {sorted(calls & {'open', 'print', 'input'})}")


def test_household_logs_gym_plan_in_the_original_format(state):
    """The gym plan log moved out of the engine; its line format is unchanged."""
    from lifeops.domains import household
    household._log_gym_plan(
        {"now": "2026-07-13T09:00:00"},
        {"summary": "have=2", "actions": [1, 2, 3], "alert": {"level": "none"}},
        state=state)
    path = state.logs_path("gym_log.jsonl")
    line = json.loads(state.recent_lines(path, 1)[-1])
    assert line == {"ts": "2026-07-13T09:00:00", "summary": "have=2",
                    "n_actions": 3, "alert": "none"}
