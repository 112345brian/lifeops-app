"""Canvas status shown on the settings page: session/profile state and held syncs."""

def canvas_status(canvas_profile_dir, kv, *, today, profile_exists):
    """Cheap status for the Accounts card — asks notify.alerted_today the
    same question runner.py's alert_once/notify alert(dedup_key=...)
    answers when deciding whether to (re-)send, instead of launching a
    browser on every page load. `needs_relogin` is only a same-day signal:
    it's set once the daily sync alerts that the session expired, and
    cleared the next day regardless of whether you actually re-logged in.
    `today` is the caller's date (a datetime.date), not the system clock.
    `profile_exists(dir)` is the browser-profile check the caller injects."""
    from .. import notify
    return {
        "profile_exists": profile_exists(canvas_profile_dir),
        "needs_relogin":  notify.alerted_today("canvas:session:" + today.isoformat(), kv=kv),
    }

def canvas_pending(state):
    """The Canvas flood guard (runner.py) writes logs/canvas_pending.json,
    keyed by course_id, and HOLDS creation when a sync would make an
    implausible number of tasks (the state-loss re-sync signature). Surface
    it so the panel can show what was held per course and offer a one-tap
    approve. Returns a list (possibly empty) — one entry per course with a
    held sync."""
    p = state.load_json(state.logs_path("canvas_pending.json"))
    if not p:
        return []
    return [{"course_id": course_id, "count": info.get("count"), "at": info.get("at"),
             "titles": (info.get("titles") or [])[:30]}
            for course_id, info in p.items()]
