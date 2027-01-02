"""Planning domain: catch-up reschedule, homework/deadline risk, weekly digest, daily briefing."""
import datetime, os
from .. import adherence, attendance, briefing_service, gym_log, ntfy_inbox, routine_store
from ._shared import _push_with_ack, _utc_iso


def run_catchup(fs, budget, now, *, state, notifier, ntfy):
    signals = ntfy_inbox.pending("catchup", state=state, ntfy=ntfy)
    fired = any((m.get("message") or "").strip().lower() == "catchup" for m in signals)
    if fired:
        fs.recalculate(reschedule_past=True)
        # The recalculate already happened -- a failed/rate-limited alert
        # (the ntfy-backed alert path raises on non-2xx) must not stop the consumer
        # position from being persisted below, or the same trigger message gets
        # replayed on every future tick, re-firing a full reschedule each
        # time until an alert happens to succeed.
        try:
            notifier.alert("Catch-up: re-packed your whole schedule around what's left.")
        except Exception as e:
            print(f"[catchup] alert failed (non-fatal): {e}")
        print("[catchup] re-packed")
    else:
        print("[catchup] no trigger")
    ntfy_inbox.done("catchup", signals, state=state)


def run_homework(fs, budget, now, *, notifier, homework_input):
    from ..engines import load_engine
    out = load_engine.plan(homework_input(fs, now))
    for text, lvl in out["alerts"]:
        notifier.alert_once("hw:" + text[:24], text, lvl)
    print(f"[homework] {len(out['alerts'])} alert(s)")


def run_digest(fs, budget, now, *, history, state, notifier, llm):
    """Weekly accountability digest (Sundays) — the one LLM-as-coach use.
    `llm` is None when no API key is configured."""
    if now.strftime("%a") != "Sun" or llm is None:
        print("[digest] skip (not Sunday / no key)"); return
    mon = now.date() - datetime.timedelta(days=now.date().weekday())
    sun = mon + datetime.timedelta(days=6)
    wk = lambda a: len(history.days_with(a, mon.isoformat(), sun.isoformat()))
    gym_done = attendance.tally(gym_log.sessions(history), mon.isoformat(), sun.isoformat())
    facts = {"gym_done": gym_done, "gym_target": routine_store.weekly_gym_target(state=state), "gym_adherence": adherence.gym(now, history=history),
             "chores_done": wk("laundry") + wk("clean_room") + wk("clean_bathroom"),
             "saw_partner": wk("partner"), "saw_friends": wk("friends")}
    try:
        notifier.alert_once("digest:" + now.date().isoformat(), llm.weekly_digest(facts))
        print("[digest] sent")
    except Exception as e:
        print(f"[digest] error: {e}")


def run_briefing(fs, budget, now, *, history, state, notifier, weather, homework_input,
                 deadline_input, spend_input, social_input, upcoming_schedule, routine_events,
                 job_search_input):
    """Daily morning briefing (once/day) — the daily counterpart to the weekly
    Sunday digest. Surfaces the risk/forecast the engines ALREADY compute
    (at-risk coursework, today's load vs. capacity, gym status, discretionary
    money) as one glanceable ntfy + a panel card, so a looming deadline or a
    dwindling budget shows up proactively instead of only when you go looking.
    Inspired by Motion's deadline-risk surfacing + Sunsama's morning plan.

    Fully deterministic, no LLM call -- see briefing_service.build for fact
    assembly and text composition."""
    briefing = briefing_service.build(fs, budget, now, history=history, state=state, weather=weather,
                                      homework_input=homework_input, deadline_input=deadline_input,
                                      spend_input=spend_input, social_input=social_input,
                                      upcoming_schedule=upcoming_schedule,
                                      routine_events=routine_events,
                                      job_search_input=job_search_input)
    date, text, facts = briefing["date"], briefing["text"], briefing["facts"]

    notifier.alert_once("briefing:" + date, text, click_anchor="#briefing")
    try:
        _push_with_ack("briefing", briefing,
                       lambda version: notifier.push_briefing(date, text, facts, version),
                       state=state)
    except Exception as e:
        print(f"[briefing] fcm send error: {e}")
    state.save_json_atomic(state.logs_path("briefing.json"), briefing)
    print("[briefing] sent")


def run_deadlines(fs, budget, now, *, notifier, deadline_input):
    """Generalized deadline-risk watchdog (Motion-style) over ALL deadline-bearing
    tasks, not just coursework: alerts when the cumulative work due by a deadline
    can't realistically fit before it. deadline_risk emits only the earliest
    binding deadline, so this pushes at most one crunch alert per day."""
    from ..engines import load_engine
    out = load_engine.deadline_risk(deadline_input(fs, now))
    for text, lvl in out["alerts"]:
        notifier.alert_once("deadline:" + now.date().isoformat(), text, lvl)
    print(f"[deadlines] {len(out['alerts'])} at-risk")
