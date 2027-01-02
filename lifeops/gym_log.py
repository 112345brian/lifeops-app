"""Reads and writes gym attendance through a ``History``. The only place that
touches the attendance verbs; the meaning of each verb lives in
``lifeops.attendance`` (pure)."""
from . import attendance


def sessions(history):
    """Every attendance session on record (one per date), oldest first."""
    events = []
    for verb in attendance.VERBS:
        events.extend(history.events(verb))
    return attendance.sessions_from_events(events)


def log_went(history, date):
    """Records that he trained on `date` and it counts. Clears the other
    outcomes for that date first (a lapsed-block marker, an absent mark) so the
    day reads one way only."""
    history.remove_day(attendance.MISSED, date)
    history.remove_day(attendance.ABSENT, date)
    history.append(attendance.ATTENDED, ts=f"{date}T12:00:00", source="ui")


def log_uncounted(history, now):
    """Records that he trained today but it must not count (`gym-nocount`).
    Appends only the uncounted verb: ``attendance.sessions_from_events`` reads
    that as 'trained, does not count'."""
    history.append(attendance.UNCOUNTED, ts=now.isoformat(timespec="seconds"), source="ui",
                   meta={"counts": False})


def mark_absent(history, date):
    """The calendar's "didn't go": removes any attendance for `date` and records
    an explicit absence."""
    history.remove_day(attendance.ATTENDED, date)
    history.remove_day(attendance.UNCOUNTED, date)
    history.append(attendance.ABSENT, ts=f"{date}T12:00:00", source="ui")


def clear_day(history, date):
    """Back to blank: removes every attendance mark the calendar can show for
    `date`. Absent days stored under the legacy ``gym_skip`` signature are
    cleared too."""
    history.remove_day(attendance.ABSENT, date)
    history.remove_day(attendance.UNCOUNTED, date)
    history.remove_day(attendance.ATTENDED, date)
