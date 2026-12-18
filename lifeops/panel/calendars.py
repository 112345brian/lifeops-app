"""Activity calendar grids and the social-tracker display model (home page)."""
import datetime
from .. import attendance, gym_state

def dates_with(events, action, start, end):
    """In-memory equivalent of history.days_with(), filtering an
    already-loaded events list instead of re-reading history.jsonl."""
    return {e["ts"][:10] for e in events
            if e.get("action") == action and start <= e["ts"][:10] <= end}

def cal_range(today):
    """Mon-aligned 2-week window: last week + this week (which runs a few
    days into the future). Shared by every activity calendar so they all
    line up on the same grid."""
    monday_this_wk = today - datetime.timedelta(days=today.weekday())
    start          = monday_this_wk - datetime.timedelta(weeks=1)
    end            = monday_this_wk + datetime.timedelta(days=6)
    return start, end

def calendar_days(went, today, absent=None, blocked=None):
    """Builds the day-cell list for one activity's calendar grid, given the
    sets of dates (YYYY-MM-DD) in each state."""
    start, end = cal_range(today)
    absent = absent or set()
    blocked = blocked or set()
    days = []
    for i in range((end - start).days + 1):
        d  = start + datetime.timedelta(days=i)
        ds = d.isoformat()
        if ds in blocked:
            state = "blocked"
        elif ds in went:
            state = "went"
        elif ds in absent:
            state = "absent"
        else:
            state = "neutral"
        days.append({"date": ds, "day": d.day, "state": state,
                     "today": d == today, "future": d > today})
    return days

def gym_calendar(sessions, state, today):
    """Past/today cells cycle went -> didn't-go -> blank; today/future cells
    cycle blank -> don't-schedule -> blank (see lifeops.gym_cycle). `sessions`:
    the attendance sessions (lifeops.gym_log.sessions)."""
    start, end = (d.isoformat() for d in cal_range(today))
    return calendar_days(attendance.trained_dates(sessions, start, end), today,
                          attendance.absent_dates(sessions, start, end),
                          set(gym_state.blocks(state, today)))

def social_calendar(events, action, today):
    """Same grid as gym, but for a plain went/didn't-go social activity
    (partner, friends) — no absent or block states, those are gym-scheduling
    concepts that don't apply here."""
    start, end = (d.isoformat() for d in cal_range(today))
    went = dates_with(events, action, start, end)
    return calendar_days(went, today)

def social_status(label, days_since, days_until):
    """Small display model for the home-page social tracker. It keeps the
    log calendar anchored to the current cadence question instead of making
    the user inspect a grid before knowing whether anything needs action."""
    if days_since is None:
        primary = "No history"
        secondary = "Log the last hangout when you know it."
        tone = "empty"
    else:
        primary = f"{days_since}d ago"
        if days_until is not None:
            secondary = f"Next in {days_until}d"
            tone = "planned"
        elif days_since >= 7:
            secondary = "No next plan"
            tone = "watch"
        else:
            secondary = "No next plan"
            tone = "ok"
    return {"label": label, "primary": primary, "secondary": secondary, "tone": tone}

def days_since_event(events, action, today):
    dates = []
    for e in events:
        if e.get("action") != action:
            continue
        try:
            d = datetime.date.fromisoformat(e.get("ts", "")[:10])
        except ValueError:
            continue
        if d <= today:
            dates.append(d)
    return (today - max(dates)).days if dates else None
