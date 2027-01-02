"""Tests hand their collaborators and their settings in through constructors and
parameters; they do not reach into a module and swap an attribute, and they do
not touch the process environment.

This scans every file under tests/ and fails on any call that patches something:
``monkeypatch.setattr / delattr / setitem / delitem / setenv / delenv`` or
``mock.patch`` / ``patch(...)`` / ``patch.object`` / ``patch.dict``, and on any
test or fixture that even asks for the ``monkeypatch`` fixture. Settings are
built with a ``lifeops.config.load_*_settings`` loader over a plain ``dict`` (or
constructed directly) and passed in.

``ALLOWED`` is the only way past it: the (file, target) pairs that are still
patched. It is empty and stays empty.
"""
import ast
import os

TESTS = os.path.dirname(os.path.abspath(__file__))

_MONKEYPATCH_METHODS = {"setattr", "delattr", "setitem", "delitem", "setenv", "delenv"}
_PATCH_METHODS = {"object", "dict", "multiple"}

# (file under tests/, patch target). Nothing is allowed.
ALLOWED = frozenset()


def _is_name(node, *names):
    return isinstance(node, ast.Name) and node.id in names


def _is_patch_call(call):
    """True for monkeypatch.<setattr|delattr|setitem|delitem>(...), patch(...),
    mock.patch(...), unittest.mock.patch(...), and patch.object/dict/multiple(...)."""
    f = call.func
    if isinstance(f, ast.Attribute):
        if f.attr in _MONKEYPATCH_METHODS and _is_name(f.value, "monkeypatch"):
            return True
        if f.attr == "patch":
            return True                                 # mock.patch / unittest.mock.patch
        if f.attr in _PATCH_METHODS and _is_name(f.value, "patch"):
            return True
        if f.attr in _PATCH_METHODS and isinstance(f.value, ast.Attribute) and f.value.attr == "patch":
            return True                                 # mock.patch.object
        return False
    return _is_name(f, "patch")


def _target(call):
    """The thing being patched, as source text: the first positional argument."""
    if call.args:
        return ast.unparse(call.args[0])
    return "<no target>"


def violations(source, filename, allowed=ALLOWED):
    """[(filename, line, target)] for every patching call in `source` that is not allowed."""
    found = []
    for node in ast.walk(ast.parse(source)):
        if isinstance(node, ast.Call) and _is_patch_call(node):
            target = _target(node)
            if (filename, target) not in allowed:
                found.append((filename, node.lineno, target))
    return found


def _test_files():
    for name in sorted(os.listdir(TESTS)):
        if name.endswith(".py") and name != os.path.basename(__file__):
            with open(os.path.join(TESTS, name), encoding="utf-8") as f:
                yield name, f.read()


def fixture_requests(source, filename):
    """[(filename, line)] for every function that takes a `monkeypatch` parameter."""
    return [(filename, n.lineno) for n in ast.walk(ast.parse(source))
            if isinstance(n, (ast.FunctionDef, ast.AsyncFunctionDef))
            and "monkeypatch" in [a.arg for a in n.args.args + n.args.kwonlyargs]]


def test_no_test_patches_anything():
    bad = []
    for name, source in _test_files():
        bad += violations(source, name)
    assert not bad, "patching in tests (pass a fake or a settings value in instead):\n" + \
        "\n".join(f"  tests/{n}:{line}  patches {t}" for n, line, t in bad)


def test_no_test_asks_for_the_monkeypatch_fixture():
    bad = []
    for name, source in _test_files():
        bad += fixture_requests(source, name)
    assert not bad, bad


def test_the_allowlist_is_empty():
    assert ALLOWED == frozenset()


# ── the guard itself ────────────────────────────────────────────────────────

def test_the_guard_catches_a_planted_module_attribute_patch():
    planted = (
        "def test_x(monkeypatch):\n"
        "    monkeypatch.setattr(notify, 'alert', lambda *a, **k: None)\n"
    )
    assert violations(planted, "test_planted.py") == [("test_planted.py", 2, "notify")]


def test_the_guard_catches_every_patching_spelling():
    for call in ("monkeypatch.setattr('lifeops.ntfy.poll', f)",
                 "monkeypatch.delattr(llm, '_c')",
                 "monkeypatch.setitem(gather._CACHE, 'k', 1)",
                 "monkeypatch.delitem(gather._CACHE, 'k')",
                 "mock.patch('lifeops.fcm._send')",
                 "unittest.mock.patch('requests.get')",
                 "patch('requests.get')",
                 "patch.object(core, 'FlowSavvy')",
                 "mock.patch.object(core, 'FlowSavvy')",
                 "patch.dict(os.environ, {})"):
        assert violations(f"def test_x(monkeypatch):\n    {call}\n", "test_planted.py"), call


def test_the_guard_catches_a_patch_used_as_a_decorator_or_context_manager():
    source = (
        "@patch('lifeops.notify.alert')\n"
        "def test_a(m):\n"
        "    with patch('requests.get'):\n"
        "        pass\n"
    )
    assert len(violations(source, "test_planted.py")) == 2


def test_the_guard_flags_config_patches_and_environment_changes():
    source = (
        "def test_x(monkeypatch):\n"
        "    monkeypatch.setattr(config, 'WEB_TOKEN', '')\n"
        "    monkeypatch.setenv('HOME', '/x')\n"
        "    monkeypatch.delenv('HOME', raising=False)\n"
    )
    assert violations(source, "test_web.py") == [
        ("test_web.py", 2, "config"), ("test_web.py", 3, "'HOME'"), ("test_web.py", 4, "'HOME'")]


def test_the_guard_still_honours_an_explicit_allowance():
    source = "def test_x(monkeypatch):\n    monkeypatch.setattr(config, 'WEB_TOKEN', '')\n"
    assert violations(source, "test_web.py", allowed=frozenset({("test_web.py", "config")})) == []
    assert violations(source, "test_other.py", allowed=frozenset({("test_web.py", "config")})) == [
        ("test_other.py", 2, "config")]


def test_the_fixture_scan_catches_a_planted_request():
    assert fixture_requests("def test_x(tmp_path, monkeypatch):\n    pass\n", "t.py") == [("t.py", 1)]
    assert fixture_requests("@pytest.fixture\ndef f(monkeypatch):\n    pass\n", "t.py") == [("t.py", 2)]
    assert fixture_requests("def test_x(tmp_path):\n    pass\n", "t.py") == []


def test_the_guard_ignores_code_that_only_mentions_patching_in_text():
    source = 'def test_x():\n    """no monkeypatch.setattr(notify, "alert") here"""\n    s = "patch(x)"\n'
    assert violations(source, "test_planted.py") == []
