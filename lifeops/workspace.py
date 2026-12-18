"""Where LifeOps state lives, as an immutable value.

``Workspace`` is just a project root and the paths derived from it. It owns no
connections and no behaviour, and there is no module-level instance: composition
roots (``runner.main``, the web app factory, scripts, tests) build one and use it
to construct the narrow adapters they need::

    ws      = Workspace.default()
    state_db = Database(ws.state_db_path)
    history = History(state_db)
    state   = StateStore(state_db, ws.private_logs_dir)
    kv      = KeyValue(state_db)
    local   = KeyValue(Database(ws.local_db_path))

Each consumer then receives only the collaborator(s) it actually uses
(``history``, ``state``, ``kv``), never a bundle of all of them.
"""
import os
from dataclasses import dataclass


@dataclass(frozen=True)
class Workspace:
    root: str

    @property
    def private_logs_dir(self):
        """Durable app state: inside the `private` submodule (tracked, backed up
        out-of-git by the runner's periodic snapshot)."""
        return os.path.join(self.root, "private", "logs")

    @property
    def logs_dir(self):
        """Gitignored, ephemeral/local-only files (local.db, web.log, lock)."""
        return os.path.join(self.root, "logs")

    @property
    def state_db_path(self):
        return os.path.join(self.private_logs_dir, "state.db")

    @property
    def local_db_path(self):
        return os.path.join(self.logs_dir, "local.db")

    @property
    def lock_path(self):
        """The single run-lock file (see lifeops/lock.py)."""
        return os.path.join(self.logs_dir, "lifeops.lock")

    @property
    def web_log_path(self):
        return os.path.join(self.logs_dir, "web.log")

    @property
    def canvas_profile_dir(self):
        """Dedicated Chrome profile for the authenticated Canvas session."""
        return os.path.join(self.root, "data", "browser_profiles", "canvas")

    @property
    def canvas_session_state_file(self):
        return os.path.join(self.root, "data", "browser_profiles", "canvas_session_state.json")

    @classmethod
    def default(cls):
        """The checkout this code lives in. Composition roots call this; library
        code never does."""
        return cls(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
