"""Gym control-panel use cases: what the panel's buttons do, minus HTTP.

The routers translate a request into one of these calls and a response out of
the result; the decisions (`lifeops.gym_cycle`) and the side effects
(FlowSavvy busy events, history, state keys) live here. Nothing reads a clock:
callers pass `today` / `now`.
"""
from .. import attendance, gym_cycle, gym_log, gym_state

SCHED_BLOCKS_KEY = "schedule_blocks.json"


# ── sick-until / per-gym "no gym" dates ─────────────────────────────────────

def set_sick_until(date_str, *, state):
    gym_state.save_sick_until(state, date_str)


def block_gym_date(date, today, *, state):
    """Narrow, gym-only block (does not touch FlowSavvy)."""
    dates = gym_state.blocks(state, today)
    if date not in dates:
        dates.append(date)
    gym_state.save_blocks(state, dates, today)


def unblock_gym_date(date, today, *, state):
    gym_state.save_blocks(state, [d for d in gym_state.blocks(state, today) if d != date], today)


# ── attendance logging ──────────────────────────────────────────────────────

def log_went(date, *, history):
    gym_log.log_went(history, date)


def log_nocount(now, *, history):
    gym_log.log_uncounted(history, now)


# ── all-domains "block this day" (a FlowSavvy busy event + state) ───────────

def sched_blocks(state, today):
    """General FlowSavvy busy-event blocks: [{date, event_id}], future only."""
    entries = state.load_json(state.logs_path(SCHED_BLOCKS_KEY), default=[])
    return sorted((e for e in entries if e.get("date", "") >= today.isoformat()),
                  key=lambda e: e["date"])


def _save_sched_blocks(entries, today, *, state):
    pruned = [e for e in entries if e.get("date", "") >= today.isoformat()]
    state.save_json_atomic(state.logs_path(SCHED_BLOCKS_KEY), pruned)


def block_day(date, today, *, state, new_flowsavvy, block_cal):
    """Blocks a day for EVERYTHING: a FlowSavvy busy event (if `block_cal` is
    configured) plus entries in both the schedule blocks and gym blocks. gym's
    own narrow `block_gym_date` only touches the gym blocks. Returns a warning
    string (possibly empty). `new_flowsavvy`: zero-arg client factory, called
    only when there is a calendar to write to."""
    event_id, warn = None, ""
    if block_cal:
        try:
            fs = new_flowsavvy()
            r = fs.create_event(
                title="Blocked",
                calendarId=block_cal,
                startDateTime=f"{date}T07:00:00",
                endDateTime=f"{date}T22:00:00",
            )
            event_id = r.get("id") or r.get("item", {}).get("id")
            fs.recalculate()
        except Exception as e:
            # do NOT swallow this: without the event, FlowSavvy is NOT blocked
            warn = f"⚠️ FlowSavvy busy event failed ({str(e)[:80]}) — only gym is blocked for {date}."
    entries = sched_blocks(state, today)
    if not any(e["date"] == date for e in entries):
        entries.append({"date": date, "event_id": event_id})
    _save_sched_blocks(entries, today, state=state)
    block_gym_date(date, today, state=state)
    return warn


def unblock_day(date, today, *, state, new_flowsavvy, block_cal):
    """Inverse of `block_day`: clears the schedule + gym blocks and deletes any
    tracked FlowSavvy busy event. Safe if the day was only ever gym-blocked."""
    entries = sched_blocks(state, today)
    to_remove = [e for e in entries if e["date"] == date]
    _save_sched_blocks([e for e in entries if e["date"] != date], today, state=state)
    warn = ""
    if block_cal:
        try:
            fs = new_flowsavvy()
            for e in to_remove:
                if e.get("event_id"):
                    fs.delete_item(e["event_id"])
            fs.recalculate()
        except Exception as e:
            warn = f"⚠️ Couldn't delete the FlowSavvy busy event ({str(e)[:80]}) — remove it manually."
    unblock_gym_date(date, today, state=state)
    return warn


# ── the home calendar cell ──────────────────────────────────────────────────

def cycle_date(date, today, *, history, state, new_flowsavvy, block_cal):
    """Advances one calendar cell (`date`, a date) one step through its cycle
    (see `lifeops.gym_cycle`). Returns a warning string (possibly empty)."""
    blocked = set(gym_state.blocks(state, today))
    session = attendance.session_on(gym_log.sessions(history), date.isoformat())
    step = gym_cycle.next_step(date, today, blocked=blocked, session=session)
    ds = date.isoformat()
    if step == gym_cycle.UNBLOCK:
        return unblock_day(ds, today, state=state, new_flowsavvy=new_flowsavvy, block_cal=block_cal)
    if step == gym_cycle.BLOCK:
        return block_day(ds, today, state=state, new_flowsavvy=new_flowsavvy, block_cal=block_cal)
    if step == gym_cycle.MARK_ABSENT:
        gym_log.mark_absent(history, ds)
    elif step == gym_cycle.CLEAR:
        gym_log.clear_day(history, ds)
    else:
        gym_log.log_went(history, ds)
    return ""
