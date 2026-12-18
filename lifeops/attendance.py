"""Gym attendance as a value, derived from history events. Pure: no persistence.

History stores attendance as bare verbs. This module gives each verb one clear
meaning in code (the on-disk strings are unchanged so every existing row keeps
working) and derives ONE ``GymSession`` per calendar date from them:

    on-disk verb   meaning                              trained  counts
    ------------   -----------------------------------  -------  ------
    gym            went, counts toward the target       yes      yes
    gym_skip       went, but flagged "don't count"      yes      no
                   (ntfy `gym-nocount`, /gym-nocount)
    gym_absent     did NOT go (calendar "didn't go")    no       no
    gym_missed     a scheduled block lapsed unattended  no       no
                   (the nightly cleanup's marker)

``trained`` is what the body did (the consecutive-day cap cares); ``counts`` is
what the scoreboard credits (the weekly target cares).

Legacy rows: before ``gym_absent`` existed the calendar's "didn't go" state was
stored as ``gym_skip`` with source ``ui`` stamped exactly ``T12:00:00``. That
signature is read back as "absent" so old rows are not misread as "went".
"""
import datetime
from dataclasses import dataclass

# On-disk history verbs (backward compatible; never rename the strings).
ATTENDED = "gym"
UNCOUNTED = "gym_skip"
ABSENT = "gym_absent"
MISSED = "gym_missed"
VERBS = (ATTENDED, UNCOUNTED, ABSENT, MISSED)

# The one morning/evening boundary: a session that starts before this hour is a
# "morning" session, otherwise "evening".
MORNING_CUTOFF_HOUR = 11
_LEGACY_ABSENT_TIME = "T12:00:00"


def slot_for_hour(hour):
    return "morning" if hour < MORNING_CUTOFF_HOUR else "evening"


def hour_of(ts):
    """Robust hour extraction -- handles offsets, 'Z', space separators; a fixed
    string slice silently misreads anything non-canonical. Unparseable -> 12."""
    try:
        return datetime.datetime.fromisoformat((ts or "").replace("Z", "+00:00")).hour
    except (ValueError, TypeError):
        try:
            return int(ts[11:13])
        except (ValueError, TypeError, IndexError):
            return 12


def slot_for_ts(ts):
    return slot_for_hour(hour_of(ts))


@dataclass(frozen=True)
class GymSession:
    date: str          # YYYY-MM-DD
    trained: bool      # he physically trained that day
    counts: bool       # ...and it counts toward the weekly target
    ts: str = ""       # the event timestamp the session was derived from
    missed: bool = False   # a scheduled block lapsed (nothing else happened)
    slot: str = ""     # "morning" | "evening" for a missed block, else ""


def _is_legacy_absent(event):
    return (event.get("action") == UNCOUNTED and event.get("source") == "ui"
            and not event.get("meta")
            and (event.get("ts") or "").endswith(_LEGACY_ABSENT_TIME))


def sessions_from_events(events):
    """One session per date that has any attendance event, sorted by date.
    Unknown verbs and malformed events are ignored."""
    by_date = {}
    for e in events:
        action, ts = e.get("action"), e.get("ts") or ""
        if action not in VERBS or len(ts) < 10:
            continue
        kind = ABSENT if (action == ABSENT or _is_legacy_absent(e)) else action
        by_date.setdefault(ts[:10], {}).setdefault(kind, []).append(e)

    out = []
    for date in sorted(by_date):
        kinds = by_date[date]
        attended = ATTENDED in kinds
        uncounted = UNCOUNTED in kinds
        trained = attended or uncounted
        first = (kinds.get(ATTENDED) or kinds.get(UNCOUNTED) or kinds.get(ABSENT)
                 or kinds.get(MISSED))[0]
        missed = MISSED in kinds and not trained and ABSENT not in kinds
        slot = ""
        if missed:
            slot = (kinds[MISSED][0].get("meta") or {}).get("slot") or ""
        out.append(GymSession(date=date, trained=trained, counts=attended and not uncounted,
                              ts=first["ts"], missed=missed, slot=slot))
    return out


def _in_window(session, start, end):
    return start <= session.date <= end


def counted_dates(sessions, start, end):
    """Dates in [start, end] (ISO strings, inclusive) that count toward the target."""
    return {s.date for s in sessions if s.counts and _in_window(s, start, end)}


def trained_dates(sessions, start, end):
    """Dates in [start, end] he physically trained, counted or not."""
    return {s.date for s in sessions if s.trained and _in_window(s, start, end)}


def absent_dates(sessions, start, end):
    return {s.date for s in sessions if not s.trained and not s.missed
            and _in_window(s, start, end)}


def tally(sessions, start, end):
    """THE count: how many sessions in [start, end] count toward the target."""
    return len(counted_dates(sessions, start, end))


def trailing_window(today, days=7):
    """(start, end) ISO strings of the trailing `days` days ending on `today`."""
    return ((today - datetime.timedelta(days=days - 1)).isoformat(), today.isoformat())


def weekly_tally(sessions, today):
    """Counted sessions in the trailing 7 days (what the ring/briefing show)."""
    return tally(sessions, *trailing_window(today))


def gym_stats(sessions, today):
    """Panel stats: counted sessions over the last 4 weeks, split by slot, plus
    the Monday-based current week."""
    cutoff = (today - datetime.timedelta(weeks=4)).isoformat()
    week_start = (today - datetime.timedelta(days=today.weekday())).isoformat()
    real = [s for s in sessions if s.counts and s.date >= cutoff]
    morning = sum(1 for s in real if slot_for_ts(s.ts) == "morning")
    return {"total_4w": len(real), "morning": morning,
            "evening": len(real) - morning,
            "this_week": sum(1 for s in real if s.date >= week_start)}


def session_on(sessions, date):
    for s in sessions:
        if s.date == date:
            return s
    return None
