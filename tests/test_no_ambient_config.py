"""``lifeops/config.py`` is the only place that reads the environment or ``.env``.

Every other module gets the values it needs as parameters (small frozen values
from ``lifeops/settings.py``). Only the composition roots may import ``config``,
and only to call a loader (``load_*`` / ``default_env_file``) once and hand the
result down; nothing may read a ``config.<NAME>`` constant, and nothing but
``config.py`` may read ``os.environ`` / ``os.getenv``.
"""
import ast
import os

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Composition roots: where settings are built from the environment.
ROOTS = {"lifeops/runner.py", "lifeops/web.py", "lifeops/ynab/cli.py",
         "scripts/canvas_login.py", "scripts/canvas_relogin.py"}
CONFIG = "lifeops/config.py"


def _is_loader(attr):
    return attr.startswith("load_") or attr == "default_env_file"


def _modules():
    for top in ("lifeops", "scripts"):
        for dirpath, dirnames, files in os.walk(os.path.join(REPO, top)):
            dirnames[:] = [d for d in dirnames if d != "__pycache__"]
            for f in sorted(files):
                if f.endswith(".py"):
                    path = os.path.join(dirpath, f)
                    rel = os.path.relpath(path, REPO).replace(os.sep, "/")
                    with open(path, encoding="utf-8") as fh:
                        yield rel, ast.parse(fh.read())


def imports_config(tree):
    """Line numbers of every statement that imports the config module."""
    lines = []
    for n in ast.walk(tree):
        if isinstance(n, ast.ImportFrom):
            names = [a.name for a in n.names]
            if (n.module or "").split(".")[-1] == "config" or (n.module in (None, "lifeops") or n.level) and "config" in names:
                lines.append(n.lineno)
        elif isinstance(n, ast.Import):
            if any(a.name.split(".")[-1] == "config" and a.name.startswith("lifeops") for a in n.names):
                lines.append(n.lineno)
    return lines


def config_attributes(tree):
    """[(line, attr)] for every ``config.<attr>`` access."""
    return [(n.lineno, n.attr) for n in ast.walk(tree)
            if isinstance(n, ast.Attribute) and isinstance(n.value, ast.Name) and n.value.id == "config"]


def environment_reads(tree):
    """Lines that touch ``os.environ`` or call ``os.getenv`` / ``os.putenv``."""
    return [n.lineno for n in ast.walk(tree)
            if isinstance(n, ast.Attribute) and isinstance(n.value, ast.Name) and n.value.id == "os"
            and n.attr in ("environ", "getenv", "putenv", "environb")]


def test_only_composition_roots_import_config():
    bad = [f"{rel}:{line}" for rel, tree in _modules()
           if rel not in ROOTS and rel != CONFIG for line in imports_config(tree)]
    assert not bad, f"pass settings in as parameters instead of importing config: {bad}"


def test_roots_only_call_loaders_on_config():
    bad = [f"{rel}:{line} config.{attr}" for rel, tree in _modules() if rel in ROOTS
           for line, attr in config_attributes(tree) if not _is_loader(attr)]
    assert not bad, bad


def test_no_module_outside_config_reads_a_config_constant():
    bad = [f"{rel}:{line} config.{attr}" for rel, tree in _modules()
           if rel != CONFIG and rel not in ROOTS for line, attr in config_attributes(tree)]
    assert not bad, bad


def test_only_config_reads_the_environment():
    bad = [f"{rel}:{line}" for rel, tree in _modules() if rel != CONFIG for line in environment_reads(tree)]
    assert not bad, bad


def test_every_root_exists_and_really_uses_a_loader():
    seen = {rel: [a for _, a in config_attributes(tree) if _is_loader(a)] for rel, tree in _modules() if rel in ROOTS}
    assert set(seen) == ROOTS
    assert all(seen.values()), seen


def test_engines_do_not_import_config():
    bad = [rel for rel, tree in _modules() if rel.startswith("lifeops/engines/") and imports_config(tree)]
    assert not bad, bad


# ── the scan itself ─────────────────────────────────────────────────────────

def test_the_scan_catches_every_spelling_of_the_leak():
    for source in ("from . import config\n", "from .. import config\n", "from lifeops import config\n",
                   "from lifeops.config import ROOT\n", "from .config import ROOT\n", "import lifeops.config\n"):
        assert imports_config(ast.parse(source)), source
    assert not imports_config(ast.parse("from . import envfile\nimport os\n"))
    assert config_attributes(ast.parse("x = config.WEB_TOKEN\n")) == [(1, "WEB_TOKEN")]
    assert sorted(environment_reads(ast.parse("import os\nx = os.environ.get('A')\ny = os.getenv('B')\n"))) == [2, 3]
    assert not environment_reads(ast.parse("import os\nx = os.path.join('a')\n"))
