"""SQLite connection + schema + key/value access for LifeOps runtime state.

Two databases, mirroring the boundary the old flat-file design already drew:

- ``state.db`` under ``private/logs/`` -- durable, tracked state (everything
  that used to be an individual JSON/JSONL file in the private submodule).
  Backed up out-of-git by the runner's periodic snapshot step rather than
  committed to git, since a binary SQLite file doesn't diff/compact.
- ``local.db`` under the top-level (gitignored) ``logs/`` -- purely
  ephemeral, never-backed-up state (FCM device token, weather grid cache).

Both are opened in WAL mode so the long-lived web server process and the
runner's short-lived subprocess invocations can read/write concurrently -- WAL
allows any number of concurrent readers alongside a single writer, and
``timeout=30`` makes a transient writer-lock collision retry instead of
immediately raising ``sqlite3.OperationalError: database is locked``.

A ``Database`` is constructed with the path it owns; nothing here knows about
the project root. ``lifeops.storage`` composes the two databases from a
``Workspace``.
"""
import datetime, json, os, sqlite3

_SCHEMA = """
CREATE TABLE IF NOT EXISTS kv_state (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS log_lines (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    log_name TEXT NOT NULL,
    line TEXT NOT NULL,
    inserted_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_log_lines_name ON log_lines(log_name, id);
CREATE TABLE IF NOT EXISTS history_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    action TEXT NOT NULL,
    ts TEXT NOT NULL,
    source TEXT,
    meta TEXT
);
CREATE INDEX IF NOT EXISTS idx_history_action_ts ON history_events(action, ts);
"""


class Database:
    """One SQLite file. ``conn()`` opens a fresh WAL connection (and ensures
    the schema) each call -- no cached connection to go stale across forks or
    threads."""

    def __init__(self, path):
        self.path = path

    def conn(self):
        os.makedirs(os.path.dirname(self.path), exist_ok=True)
        conn = sqlite3.connect(self.path, timeout=30)
        conn.execute("PRAGMA journal_mode=WAL")
        conn.execute("PRAGMA synchronous=NORMAL")
        conn.executescript(_SCHEMA)
        return conn


class KeyValue:
    """Single-key JSON upserts against a ``Database``'s ``kv_state`` table.

    ``get`` degrades to ``default`` on any read/decode failure, the same broad
    safety net the original file-based readers had (any I/O hiccup is a soft
    miss, never a crash). ``set`` is one SQL statement, so there is no
    read-modify-write race."""

    def __init__(self, database):
        self._db = database

    def get(self, key, default=None):
        try:
            conn = self._db.conn()
            try:
                row = conn.execute("SELECT value FROM kv_state WHERE key=?", (key,)).fetchone()
            finally:
                conn.close()
        except sqlite3.Error:
            return default
        if row is None:
            return default
        try:
            return json.loads(row[0])
        except json.JSONDecodeError:
            return default

    def set(self, key, value):
        # Python-side timestamp (local time), not SQL's datetime('now') (UTC),
        # so updated_at means the same thing in every table.
        now = datetime.datetime.now().isoformat(timespec="seconds")
        conn = self._db.conn()
        try:
            conn.execute(
                "INSERT INTO kv_state(key, value, updated_at) VALUES (?, ?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
                (key, json.dumps(value), now),
            )
            conn.commit()
        finally:
            conn.close()
