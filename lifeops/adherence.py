"""Adherence learning — the feedback loop that makes the system *effective*.

It reads the durable history to measure what the user ACTUALLY does, so the engines
schedule what he'll follow through on instead of an aspirational plan he ignores.
The whole point: maximize real adherence, not scheduling elegance.
"""
import datetime
from . import attendance, gym_log

MIN_SAMPLES = 3   # don't "learn" from noise

# The hour/slot rules live in lifeops.attendance (one morning/evening cutoff).
_hour = attendance.hour_of
_slot = attendance.slot_for_ts

def gym(now, days=42, *, history):
    """How reliably he completes gym by slot-type, and his real preferred time."""
    cut = (now - datetime.timedelta(days=days)).isoformat()
    sessions = [s for s in gym_log.sessions(history) if s.ts >= cut]
    done = [s for s in sessions if s.trained]
    missed = [s for s in sessions if s.missed]

    def rate(slot):
        d = sum(1 for s in done if attendance.slot_for_ts(s.ts) == slot)
        m = sum(1 for s in missed if s.slot == slot)
        return (d / (d + m)) if (d + m) >= MIN_SAMPLES else None

    eve = sorted(attendance.hour_of(s.ts) for s in done
                 if attendance.slot_for_ts(s.ts) == "evening")
    return {"morning_rate": rate("morning"), "evening_rate": rate("evening"),
            "pref_evening_hour": eve[len(eve) // 2] if eve else None,
            "done": len(done), "missed": len(missed)}

def streak(action, now=None, *, history):
    """Current consecutive-day streak for an action (for momentum framing).
    Pass `now` to make it truly *current*: a streak whose latest day is before
    yesterday already broke and reports 0 instead of its stale length."""
    dates = sorted({e["ts"][:10] for e in history.events(action)}, reverse=True)
    if not dates:
        return 0
    latest = datetime.date.fromisoformat(dates[0])
    if now is not None and (now.date() - latest).days > 1:
        return 0
    n, cur = 0, latest
    for ds in dates:
        if datetime.date.fromisoformat(ds) == cur:
            n += 1; cur -= datetime.timedelta(days=1)
        else:
            break
    return n
