"""db and history used to depend on each other (db for the path, history for
the tables). The dependency points one way now -- history -> db -- and neither
knows where the project root is: a ``Workspace`` is a plain value, each adapter
is built over its own path, and two workspaces never share state."""
import os, subprocess, sys

from lifeops import db
from lifeops.db import Database, KeyValue
from lifeops.history import History
from lifeops.state_store import StateStore
from lifeops.workspace import Workspace


def test_db_does_not_import_history():
    code = ("import sys, lifeops.db; "
            "assert 'lifeops.history' not in sys.modules, 'db pulled in history'")
    r = subprocess.run([sys.executable, "-c", code],
                       cwd=os.path.join(os.path.dirname(__file__), ".."),
                       capture_output=True, text=True)
    assert r.returncode == 0, r.stderr


def test_db_has_no_history_import_in_source():
    src = open(db.__file__, encoding="utf-8").read()
    assert "import history" not in src and "from .history" not in src


def _adapters(root):
    ws = Workspace(str(root))
    state_db = Database(ws.state_db_path)
    return (ws, History(state_db), StateStore(state_db, ws.private_logs_dir),
            KeyValue(state_db), KeyValue(Database(ws.local_db_path)))


def test_workspace_paths_derive_from_its_root_only(tmp_path):
    ws = Workspace(str(tmp_path))
    assert ws.state_db_path == os.path.join(str(tmp_path), "private", "logs", "state.db")
    assert ws.local_db_path == os.path.join(str(tmp_path), "logs", "local.db")


def test_adapters_write_to_their_own_workspace_files(tmp_path):
    ws, history, state, kv, local_kv = _adapters(tmp_path)

    kv.set("probe", {"a": 1})
    local_kv.set("probe", {"b": 2})

    assert os.path.exists(ws.state_db_path)
    assert os.path.exists(ws.local_db_path)
    assert kv.get("probe") == {"a": 1}
    assert local_kv.get("probe") == {"b": 2}


def test_two_workspaces_over_different_dirs_are_fully_isolated(tmp_path):
    ws_a, hist_a, state_a, kv_a, local_a = _adapters(tmp_path / "a")
    ws_b, hist_b, state_b, kv_b, local_b = _adapters(tmp_path / "b")

    hist_a.append("gym", ts="2026-07-01T12:00:00")
    state_a.save_json_atomic(state_a.logs_path("doc.json"), {"who": "a"})
    kv_a.set("k", 1)
    local_a.set("k", 1)

    assert hist_b.events() == []
    assert state_b.load_json(state_b.logs_path("doc.json")) is None
    assert kv_b.get("k") is None
    assert local_b.get("k") is None
    assert [e["action"] for e in hist_a.events()] == ["gym"]
    assert ws_a.state_db_path != ws_b.state_db_path
