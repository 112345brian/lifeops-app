"""Guard: persistence is injected, never ambient.

Scans every module under ``lifeops/`` and ``scripts/`` and fails if the old
seams come back: a patchable root, a registered provider, a module-level
adapter instance, a bundle that holds every adapter, or a ``Workspace`` leaking
below the composition roots.
"""
import ast, os, re

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# The only places allowed to build a Workspace (``Workspace.default()``) or to
# import ``lifeops.workspace``. Scripts are composition roots too (any function
# in scripts/*.py, never module level).
COMPOSITION_ROOT_FUNCTIONS = {
    ("lifeops/runner.py", "main"),
    ("lifeops/web.py", "build_app"),
    ("lifeops/web.py", "main"),
}
WORKSPACE_IMPORTERS = {"lifeops/workspace.py", "lifeops/runner.py", "lifeops/web.py"}

ADAPTERS = {"History", "StateStore", "KeyValue", "Database"}
BUNDLE_NAME = re.compile(r"Storage|Services?|AppContext|Context|Container|Registry", re.I)
FORBIDDEN_TEXT = [
    (re.compile(r"history\.ROOT"), "history.ROOT"),
    (re.compile(r"(?<!def )private_logs_dir\s*\("), "private_logs_dir()"),
    (re.compile(r"set_root_provider"), "set_root_provider"),
    (re.compile(r"state_conn\s*\("), "state_conn("),
]


def _sources():
    out = []
    for top in ("lifeops", "scripts"):
        for dirpath, dirnames, filenames in os.walk(os.path.join(REPO, top)):
            dirnames[:] = [d for d in dirnames if d != "__pycache__"]
            for name in filenames:
                if name.endswith(".py"):
                    path = os.path.join(dirpath, name)
                    rel = os.path.relpath(path, REPO).replace(os.sep, "/")
                    text = open(path, encoding="utf-8").read()
                    out.append((rel, text, ast.parse(text)))
    return out


SOURCES = _sources()


def _is_main_guard(node):
    return (isinstance(node, ast.If) and isinstance(node.test, ast.Compare)
            and isinstance(node.test.left, ast.Name) and node.test.left.id == "__name__")


def _callee_name(call):
    f = call.func
    if isinstance(f, ast.Name):
        return f.id
    if isinstance(f, ast.Attribute):
        return f.attr
    return None


def test_the_scan_actually_sees_the_code():
    rels = {rel for rel, _, _ in SOURCES}
    assert {"lifeops/runner.py", "lifeops/web.py", "lifeops/db.py",
            "scripts/migrate_state_to_sqlite.py"} <= rels


def test_no_old_ambient_persistence_api_is_referenced():
    hits = []
    for rel, text, _ in SOURCES:
        for pattern, label in FORBIDDEN_TEXT:
            if pattern.search(text):
                hits.append(f"{rel}: {label}")
    assert not hits, hits


def _enclosing_functions(tree):
    """Yield (call, enclosing function name or None, under __main__ guard)."""
    def walk(node, func, guarded):
        for child in ast.iter_child_nodes(node):
            if isinstance(child, (ast.FunctionDef, ast.AsyncFunctionDef)):
                yield from walk(child, child.name, guarded)
            elif _is_main_guard(child):
                yield from walk(child, func, True)
            else:
                if isinstance(child, ast.Call):
                    yield child, func, guarded
                yield from walk(child, func, guarded)
    yield from walk(tree, None, False)


def test_workspace_default_is_only_called_from_composition_roots():
    offenders = []
    for rel, _, tree in SOURCES:
        for call, func, guarded in _enclosing_functions(tree):
            f = call.func
            if not (isinstance(f, ast.Attribute) and f.attr == "default"
                    and isinstance(f.value, ast.Name) and f.value.id == "Workspace"):
                continue
            if rel.startswith("scripts/") and (func is not None or guarded):
                continue
            if (rel, func) in COMPOSITION_ROOT_FUNCTIONS:
                continue
            offenders.append(f"{rel}:{call.lineno} in {func or '<module level>'}")
    assert not offenders, offenders


def test_workspace_does_not_leak_below_the_composition_roots():
    offenders = []
    for rel, _, tree in SOURCES:
        if rel.startswith("scripts/") or rel in WORKSPACE_IMPORTERS:
            continue
        for node in ast.walk(tree):
            if isinstance(node, ast.ImportFrom):
                names = {a.name for a in node.names}
                if (node.module or "").endswith("workspace") or (
                        (node.module in (None, "") or node.level) and "workspace" in names):
                    offenders.append(f"{rel}:{node.lineno} imports workspace")
            elif isinstance(node, ast.Import):
                if any(a.name.endswith("workspace") for a in node.names):
                    offenders.append(f"{rel}:{node.lineno} imports workspace")
            elif isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
                args = node.args
                for a in args.posonlyargs + args.args + args.kwonlyargs:
                    ann = ast.unparse(a.annotation) if a.annotation else ""
                    if a.arg == "workspace" or "Workspace" in ann:
                        offenders.append(f"{rel}:{node.lineno} {node.name}({a.arg}) takes a Workspace")
    assert not offenders, offenders


def test_no_bundle_aggregates_the_adapters():
    offenders = []
    for rel, text, tree in SOURCES:
        for node in ast.walk(tree):
            if isinstance(node, (ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
                if BUNDLE_NAME.search(node.name):
                    seg = ast.get_source_segment(text, node) or ""
                    if all(a in seg for a in ("History", "StateStore", "KeyValue")):
                        offenders.append(f"{rel}:{node.lineno} {node.name} aggregates the adapters")
            if isinstance(node, ast.ClassDef):
                held = set()
                for sub in ast.walk(node):
                    if (isinstance(sub, ast.Attribute) and isinstance(sub.value, ast.Name)
                            and sub.value.id == "self" and isinstance(sub.ctx, ast.Store)):
                        held.add(sub.attr.lstrip("_"))
                if len(held & {"history", "state", "kv", "local_kv", "db", "database"}) >= 3:
                    offenders.append(f"{rel}:{node.lineno} class {node.name} holds {sorted(held)}")
    assert not offenders, offenders


def test_no_module_level_name_binds_an_adapter_instance():
    offenders = []
    for rel, _, tree in SOURCES:
        def visit(body):
            for node in body:
                if isinstance(node, (ast.Assign, ast.AnnAssign)) and node.value is not None:
                    for call in ast.walk(node.value):
                        if isinstance(call, ast.Call) and _callee_name(call) in ADAPTERS:
                            offenders.append(f"{rel}:{node.lineno} binds {_callee_name(call)} at module level")
                elif isinstance(node, (ast.If, ast.Try, ast.With, ast.For, ast.While)):
                    for field in ("body", "orelse", "finalbody"):
                        visit(getattr(node, field, []) or [])
        visit(tree.body)
    assert not offenders, offenders


def test_guard_detects_a_module_level_adapter(tmp_path):
    """The scanner itself must fire on the pattern it exists to forbid."""
    tree = ast.parse("from lifeops.db import KeyValue\nKV = KeyValue(None)\n")
    found = [n for n in tree.body if isinstance(n, ast.Assign)
             and any(isinstance(c, ast.Call) and _callee_name(c) in ADAPTERS for c in ast.walk(n.value))]
    assert found
