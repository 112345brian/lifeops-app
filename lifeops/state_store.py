"""Durable LifeOps JSON documents and append-only logs, backed by SQLite.

``StateStore`` keeps the original file-shaped API (load_json/save_json_atomic/
append_line/logs_path): each method takes a `path`-shaped string and derives a
stable storage key from its basename, so callers didn't change shape when the
backend moved from individual JSON files to one shared database. It is built
over a ``Database`` and a logs directory by constructor injection; it does not
know the project root.
"""
import json, os, datetime, sqlite3


def _key_from_path(path):
    return os.path.splitext(os.path.basename(path))[0]


class StateStore:
    def __init__(self, database, logs_dir):
        self._db = database
        self.logs_dir = logs_dir

    def logs_path(self, filename):
        return os.path.join(self.logs_dir, filename)

    def load_json(self, path, default=None, require_type=None):
        """Reads never raise -- degrades to `default` on anything from a missing
        key to a locked/corrupt database (any I/O hiccup is a soft miss, never
        a crash). A shared state.db makes lock contention a real possibility
        across unrelated domains' writes, so this matters more now."""
        key = _key_from_path(path)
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
            data = json.loads(row[0])
        except json.JSONDecodeError:
            return default
        if require_type is not None and not isinstance(data, require_type):
            return default
        return data

    def save_json_atomic(self, path, data):
        key = _key_from_path(path)
        now = datetime.datetime.now().isoformat(timespec="seconds")
        conn = self._db.conn()
        try:
            conn.execute(
                "INSERT INTO kv_state(key, value, updated_at) VALUES (?, ?, ?) "
                "ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at",
                (key, json.dumps(data), now),
            )
            conn.commit()
        finally:
            conn.close()

    def delete_key(self, path):
        """Removes a kv_state entry entirely -- the SQL equivalent of deleting a
        state file outright (as opposed to save_json_atomic's overwrite), used
        where "no entry" and "an empty dict" are meaningfully different."""
        key = _key_from_path(path)
        conn = self._db.conn()
        try:
            conn.execute("DELETE FROM kv_state WHERE key=?", (key,))
            conn.commit()
        finally:
            conn.close()

    def append_line(self, path, line):
        """Appends one opaque line under the log named by `path`'s basename.
        String-in-string-out (not JSON-aware): callers pass a pre-serialized
        JSON line."""
        log_name = _key_from_path(path)
        now = datetime.datetime.now().isoformat(timespec="seconds")
        conn = self._db.conn()
        try:
            conn.execute(
                "INSERT INTO log_lines(log_name, line, inserted_at) VALUES (?, ?, ?)",
                (log_name, line, now),
            )
            conn.commit()
        finally:
            conn.close()

    def recent_lines(self, path, n):
        """Up to the newest `n` lines previously appended via append_line under
        this same path's key, newest first."""
        log_name = _key_from_path(path)
        conn = self._db.conn()
        try:
            rows = conn.execute(
                "SELECT line FROM log_lines WHERE log_name=? ORDER BY id DESC LIMIT ?",
                (log_name, n),
            ).fetchall()
        finally:
            conn.close()
        return [r[0] for r in rows]

    def trim_log(self, path, keep_newest):
        """Deletes everything but the newest `keep_newest` rows for this log."""
        log_name = _key_from_path(path)
        conn = self._db.conn()
        try:
            conn.execute(
                "DELETE FROM log_lines WHERE log_name=? AND id NOT IN ("
                "SELECT id FROM log_lines WHERE log_name=? ORDER BY id DESC LIMIT ?)",
                (log_name, log_name, keep_newest),
            )
            conn.commit()
        finally:
            conn.close()
