"""The runner's last-run record and the status bar derived from it."""
import datetime

LAST_RUN_FILE = "last_run.json"


def last_run(state, *, now):
    """The last run as the panel shows it, with its age measured against `now`
    (the caller's clock), or None if the runner has never recorded one."""
    lr = state.load_json(state.logs_path(LAST_RUN_FILE))
    if lr is None:
        return None
    ts = lr.get("ts")
    age_mins = None
    if ts:
        try:
            delta = now - datetime.datetime.fromisoformat(ts)
            age_mins = int(delta.total_seconds() // 60)
        except Exception:
            pass
    return {"ts": ts, "ran": lr.get("ran", []), "errors": lr.get("errors") or {},
            "details": lr.get("details") or {}, "age_mins": age_mins}


def status_bar(lr):
    """(dot, text) for the page header from a `last_run` result."""
    if lr is None:
        return "⚫", "never run"
    mins = lr["age_mins"]
    if mins is None:
        dot, text = "⚫", lr["ts"] or "?"
    elif mins < 20:
        dot, text = "🟢", f"{mins}m ago"
    elif mins < 120:
        dot, text = "🟡", f"{mins}m ago"
    else:
        dot, text = "🔴", f"{mins // 60}h ago"
    if lr["errors"]:
        text += " · errors: " + ", ".join(lr["errors"])
    if lr["ran"]:
        text += " · ran: " + ", ".join(lr["ran"])
    return dot, text
