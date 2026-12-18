"""Shared infrastructure for the control-panel routers: constants, the
page-context assembler, and helpers used by more than one router. Anything
used by only a single router lives as a private helper in that router's
own module instead of here. The read-side views the context is assembled from
(calendars, briefing/attention, cashflow, canvas status, history rows, config
form, last-run status) live in ``lifeops.panel``; fcm health in ``lifeops.fcm``.
"""
import sys, subprocess, datetime, functools
from contextlib import contextmanager
from pathlib import Path
from fastapi import HTTPException, Request
from fastapi.templating import Jinja2Templates
from .. import envfile, actions, attendance, fcm, gym_state
from ..domains import gym_panel
from ..lock import Locked
from ..panel import (briefing_view, calendars, canvas_status, cashflow_view, config_form,
                     cycle_tasks as cycle_tasks_view, history_view, run_status)

STATIC_DIR = Path(__file__).parent.parent / "static"
TEMPLATES = Jinja2Templates(directory=str(Path(__file__).parent.parent / "templates"))

# StateStore document names. (Gym state keys live in lifeops.gym_state; the
# gym blocks key is shared with gather.py's engine-feed reader there; the
# last-run / briefing / cashflow documents belong to their lifeops.panel views.)
DOMAINS_FILE      = "domains.json"

ALL_DOMAINS  = ["gym", "ynab", "chore", "catchup", "homework", "spend", "social", "meal", "digest",
                "canvas", "briefing", "deadlines", "cashflow"]
DOMAIN_ICON  = {"gym": "🏋️", "ynab": "💰", "chore": "🧹", "catchup": "⚡",
                "homework": "📚", "spend": "💸", "social": "👫", "meal": "🍽️", "digest": "📝",
                "canvas": "🎓", "briefing": "☀️", "deadlines": "⏰", "cashflow": "📈"}

# ── shared low-level helpers ────────────────────────────────────────────────

def _domains(state):
    return state.load_json(state.logs_path(DOMAINS_FILE), default={})

def _write_json(state, filename, value):
    state.save_json_atomic(state.logs_path(filename), value)

@contextmanager
def _exclusive(run_lock):
    try:
        run_lock.acquire()
    except Locked:
        raise HTTPException(status_code=409, detail="LifeOps is already running; retry shortly.")
    try:
        yield
    finally:
        run_lock.release()

def _env_value(env_file, key):
    """The value of `key` in the `.env` file at `env_file` (the path the app was built with)."""
    return envfile.read_value(env_file, key)

def launch_domain(project_root, name):
    """Start `python -m lifeops.runner <name>` detached. The web composition
    root binds `project_root` and hands the result to the app as ``run_domain``."""
    subprocess.Popen([sys.executable, "-m", "lifeops.runner", name], cwd=project_root,
                     creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))

def _validate_domain(name):
    """True if `name` is a real, runnable domain -- never pass arbitrary
    argv through to run_domain. Shared by the form and JSON /run routes."""
    return name in ALL_DOMAINS

def _do_block_day(date, today, *, state, run_lock, run_domain, new_flowsavvy, block_cal):
    """Blocks a day under the exclusive run lock, then re-plans gym. Caller
    must validate `date` first. Shared by the form and JSON /schedule/block-day
    routes. Returns the warning string (possibly empty)."""
    with _exclusive(run_lock):
        warn = gym_panel.block_day(date, today, state=state, new_flowsavvy=new_flowsavvy,
                                   block_cal=block_cal)
    run_domain("gym")
    return warn


# ── page context builder ────────────────────────────────────────────────────

def _build_context(*, history, state, kv, local_kv, canvas_profile_dir, canvas_profile_exists, env_file, now,
                   social, calendar_settings, placement, fs=None, include_cycle=False):
    lr  = run_status.last_run(state, now=now)
    dom = _domains(state)
    # Loaded once and threaded through every history-derived section below
    # (stats, both calendars, the history list) instead of each one
    # independently re-reading and re-parsing history.jsonl from disk.
    all_events = history.events()
    today = now.date()
    gym_sessions = attendance.sessions_from_events(all_events)
    gs  = attendance.gym_stats(gym_sessions, today)
    cycle_tasks = []
    cycle_error = ""
    if include_cycle and fs:
        try:
            cycle_tasks = cycle_tasks_view.cycle_tasks(fs)
        except Exception as e:
            cycle_error = f"FlowSavvy is unavailable ({str(e)[:100]})."

    dot, text = run_status.status_bar(lr)

    # domains list
    domains = [{"name": d, "icon": DOMAIN_ICON.get(d, "•"), "enabled": dom.get(d, True)}
               for d in ALL_DOMAINS]

    hist = history_view.rows(all_events)

    # gym controls state
    gym_block_dates = gym_state.blocks(state, today)
    sick_until = gym_state.sick_until(state)
    gym_block_display = [
        {"date": d, "label": datetime.date.fromisoformat(d).strftime("%a %b %d").replace(" 0", " ")}
        for d in gym_block_dates
    ]

    # general schedule blocks
    sched_blocks_raw = gym_panel.sched_blocks(state, today)
    sched_block_display = [
        {**b, "label": datetime.date.fromisoformat(b["date"]).strftime("%a %b %d").replace(" 0", " ")}
        for b in sched_blocks_raw
    ]

    briefing = briefing_view.today_briefing(state, today=today)
    briefing_facts = (briefing or {}).get("facts") or {}
    partner_days_since = briefing_facts.get("partner_days_since")
    friend_days_since = briefing_facts.get("friend_days_since")
    if partner_days_since is None:
        partner_days_since = calendars.days_since_event(all_events, "partner", today)
    if friend_days_since is None:
        friend_days_since = calendars.days_since_event(all_events, "friends", today)
    social_status = [
        calendars.social_status(social.partner_name or "Partner",
                       partner_days_since,
                       briefing_facts.get("partner_days_until")),
        calendars.social_status("Friends",
                       friend_days_since,
                       briefing_facts.get("friend_days_until")),
    ]
    current_attention = briefing_view.current_attention(state, now=now, briefing=briefing, lr=lr)
    return {
        "status_dot":       dot,
        "status_text":      text,
        "gym_stats":        gs,
        "domains":          domains,
        "cycle_tasks":      cycle_tasks,
        "cycle_error":      cycle_error,
        "config_groups":    config_form.config_groups(functools.partial(_env_value, env_file)),
        "history":          hist,
        "list_personal":    placement.list_personal,
        "last_run_domains": ", ".join(lr["ran"]) if lr and lr["ran"] else "",
        "last_run_errors":  str(lr["errors"]) if lr and lr["errors"] else "",
        "gym_calendar":     calendars.gym_calendar(gym_sessions, state, today),
        "partner_calendar": calendars.social_calendar(all_events, "partner", today),
        "friends_calendar": calendars.social_calendar(all_events, "friends", today),
        "social_status":    social_status,
        "partner_name":     social.partner_name,
        "gym_blocks":       gym_block_display,
        "gym_sick_until":   sick_until,
        "today":            today.isoformat(),
        "tomorrow":         (today + datetime.timedelta(days=1)).isoformat(),
        "sched_blocks":     sched_block_display,
        "block_cal_set":    bool(calendar_settings.block_cal),
        "canvas_status":    canvas_status.canvas_status(canvas_profile_dir, kv, today=today,
                                                         profile_exists=canvas_profile_exists),
        "canvas_pending":   canvas_status.canvas_pending(state),
        "fcm_health":       fcm.health(local_kv=local_kv, now=now),
        "recent_actions":   actions.recent(15, state=state),
        "briefing":         briefing,
        "attention":        current_attention,
        "cashflow":         cashflow_view.cashflow(state, today=today),
    }


def _page(request: Request, template, active_page, *, history, state, kv, local_kv,
          canvas_profile_dir, include_cycle=False):
    """Renders a full panel page: builds the shared context (cheap enough for
    a single-user app to rebuild on every request) and hands it to the given
    template, tagging which nav item is active and pulling any one-shot flash
    message off the query string."""
    app_state = request.app.state
    fs = app_state.new_flowsavvy() if include_cycle else None
    ctx = _build_context(history=history, state=state, kv=kv, local_kv=local_kv,
                         canvas_profile_dir=canvas_profile_dir,
                         canvas_profile_exists=app_state.canvas_profile_exists,
                         env_file=app_state.env_file,
                         social=app_state.social, calendar_settings=app_state.calendars,
                         placement=app_state.placement,
                         now=app_state.clock(), fs=fs, include_cycle=include_cycle)
    ctx["flash"] = (request.query_params.get("msg") or "")[:200]
    ctx["active_page"] = active_page
    return TEMPLATES.TemplateResponse(request, template, ctx)
