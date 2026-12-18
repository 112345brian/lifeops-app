"""The history list on the home page."""
import datetime

from .. import attendance

ACTION_COLOR = {attendance.ATTENDED: "#4ade80", attendance.UNCOUNTED: "#6b7280",
                attendance.ABSENT: "#6b7280", "chore_done": "#60a5fa",
                "social": "#c084fc", "meal": "#fb923c", "ynab": "#fbbf24",
                "homework": "#38bdf8", "digest": "#a78bfa", "sleep": "#818cf8",
                "course": "#34d399", "course_task": "#22d3ee"}


def rows(all_events, limit=50):
    """Newest-first display rows for the last `limit` events. `idx` is the
    event's position in the full file (file order, oldest first), not its
    position in this trimmed/reversed list; the undo button posts idx/ts/action
    back so history.remove_at() can verify it's still striking the exact record
    the page showed, not whatever now sits at that position."""
    hist = []
    for idx, e in list(enumerate(all_events))[-limit:][::-1]:
        ts = e.get("ts", "")
        try:
            display_ts = datetime.datetime.fromisoformat(ts).strftime("%m-%d %H:%M")
        except Exception:
            display_ts = ts[:16]
        meta = e.get("meta") or {}
        meta_str = (", ".join(f"{k}={v}" for k, v in meta.items())
                    if isinstance(meta, dict) else str(meta))
        hist.append({
            "idx":        idx,
            "ts":         ts,
            "display_ts": display_ts,
            "action":     e.get("action", "?"),
            "source":     e.get("source", ""),
            "color":      ACTION_COLOR.get(e.get("action", ""), "#9ca3af"),
            "meta_str":   meta_str,
        })
    return hist
