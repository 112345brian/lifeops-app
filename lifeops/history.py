"""Append-only completion history — the durable record of WHEN things happened.

This is the system's memory. ntfy signals expire (~12h cache) and FlowSavvy
task-state is lossy, so completions are logged here permanently. Every engine
reads cadence ("when was X last done", "how many gyms this week") from here, not
from ephemeral sources.

Backed by the `history_events` SQLite table of the ``Database`` it is built
over (see lifeops/db.py); `last`/`days_with` are indexed queries. It takes the
database by constructor injection and knows nothing about where it lives.
"""
import json, datetime, sqlite3


def _row_to_event(row):
    action, ts, source, meta = row
    rec = {"action": action, "ts": ts, "source": source}
    if meta:
        rec["meta"] = json.loads(meta)
    return rec


class History:
    def __init__(self, database):
        self._db = database

    def append(self, action, ts=None, source="", meta=None):
        rec_ts = ts or datetime.datetime.now().isoformat(timespec="seconds")
        conn = self._db.conn()
        try:
            conn.execute(
                "INSERT INTO history_events(action, ts, source, meta) VALUES (?, ?, ?, ?)",
                (action, rec_ts, source, json.dumps(meta) if meta else None),
            )
            conn.commit()
        finally:
            conn.close()
        rec = {"action": action, "ts": rec_ts, "source": source}
        if meta:
            rec["meta"] = meta
        return rec

    def events(self, action=None):
        # Degrades to [] on a locked/corrupt database rather than raising --
        # every engine reads cadence from here, so a transient lock must not
        # crash a whole domain run.
        try:
            conn = self._db.conn()
            try:
                if action is None:
                    rows = conn.execute(
                        "SELECT action, ts, source, meta FROM history_events ORDER BY id"
                    ).fetchall()
                else:
                    rows = conn.execute(
                        "SELECT action, ts, source, meta FROM history_events WHERE action=? ORDER BY id",
                        (action,),
                    ).fetchall()
            finally:
                conn.close()
        except sqlite3.Error:
            return []
        return [_row_to_event(r) for r in rows]

    def last(self, action):
        try:
            conn = self._db.conn()
            try:
                row = conn.execute(
                    "SELECT MAX(ts) FROM history_events WHERE action=?", (action,)
                ).fetchone()
            finally:
                conn.close()
        except sqlite3.Error:
            return None
        return row[0]

    def days_with(self, action, start_date, end_date):
        """Distinct dates (YYYY-MM-DD) an action happened within [start,end] inclusive."""
        try:
            conn = self._db.conn()
            try:
                rows = conn.execute(
                    "SELECT DISTINCT substr(ts, 1, 10) FROM history_events "
                    "WHERE action=? AND substr(ts, 1, 10) BETWEEN ? AND ?",
                    (action, start_date, end_date),
                ).fetchall()
            finally:
                conn.close()
        except sqlite3.Error:
            return set()
        return {r[0] for r in rows}

    def remove_day(self, action, date):
        """Delete every entry for `action` on `date` (YYYY-MM-DD), regardless of
        source. Used to undo a manual log/unlog toggle from the UI."""
        conn = self._db.conn()
        try:
            conn.execute(
                "DELETE FROM history_events WHERE action=? AND substr(ts, 1, 10)=?",
                (action, date),
            )
            conn.commit()
        finally:
            conn.close()

    def remove_at(self, index, expect_ts=None, expect_action=None):
        """Delete a single event by its position in insertion order (0-based,
        oldest first). Used by the History page's undo button to strike a
        specific entry (e.g. a duplicate) without touching every other entry
        for that action/date the way remove_day would.

        If expect_ts/expect_action are given, the record at that position must
        match both or nothing is deleted (returns False) -- protects against
        acting on a stale index: another tab/tick logging or undoing something
        else in between the page load and the click can shift every later
        record's position, so the position alone isn't a safe identifier."""
        if index < 0:
            return False
        conn = self._db.conn()
        try:
            row = conn.execute(
                "SELECT id, action, ts FROM history_events ORDER BY id LIMIT 1 OFFSET ?",
                (index,),
            ).fetchone()
            if row is None:
                return False
            target_id, target_action, target_ts = row
            if expect_ts is not None and target_ts != expect_ts:
                return False
            if expect_action is not None and target_action != expect_action:
                return False
            conn.execute("DELETE FROM history_events WHERE id=?", (target_id,))
            conn.commit()
        finally:
            conn.close()
        return True
