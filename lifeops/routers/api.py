"""JSON API surface consumed by the Android widget: status/health polling,
next-tasks + completion, quick-action gym/schedule mutations, and
push-token/location registration."""
import datetime
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import JSONResponse
from starlette.concurrency import run_in_threadpool
from .. import attendance, claude_plan, fcm, gather, location
from ..domains import gym_panel
from ..panel import briefing_view, run_status
from . import core
from .deps import (HistoryDep, StateDep, LocalKvDep, RunLockDep, RunDomainDep, NewFlowSavvyDep,
                   NowDep, WeatherDep, CalendarsDep,
                   BoardDep, AskClaudeDep)

router = APIRouter()


def _tasks_and_events(fs, now, n, *, history, state, weather):
    """Shared next-tasks + today's-events fetch: one FlowSavvy schedule
    round trip, reused by both /api/next-tasks and the completion endpoint.
    Deliberately does NOT catch exceptions -- see gather._upcoming_schedule's
    own docstring on why a genuine fetch failure must propagate rather than
    return a false-empty result. Callers decide how to surface that.

    weather is included here (not just in the once-daily briefing facts) so
    the widget's temperature refreshes on the same ~15-min cadence as
    gym_ring, via NextTasksRefreshWorker's existing periodic pull -- before
    this, weather.current() was only ever called once/day inside
    run_briefing, so a widget checked mid-afternoon still showed whatever
    NOAA said that morning (confirmed 2026-07-15: "that would only happen
    with server inconsistency" -- it wasn't inconsistency, it was staleness).
    weather.current() is already best-effort (returns None on any failure),
    so no extra try/except needed here."""
    schedule_items = gather._upcoming_schedule(fs, now)
    return {"tasks": gather.next_tasks_input(fs, now, n, schedule_items=schedule_items),
            "events": gather.today_events_input(fs, now, schedule_items=schedule_items),
            "gym_ring": gather.gym_ring_now(fs, now, history=history, state=state),
            "weather": weather.current(now, state=state)}


@router.get("/api/status")
def api_status(history: HistoryDep, state: StateDep, now: NowDep):
    lr  = run_status.last_run(state, now=now)
    dom = core._domains(state)
    return JSONResponse({
        "last_run":  lr,
        "domains":   {d: dom.get(d, True) for d in core.ALL_DOMAINS},
        "gym_stats": attendance.gym_stats(attendance.sessions_from_events(history.events()),
                                          now.date()),
    })

@router.get("/api/health")
def api_health(state: StateDep, local_kv: LocalKvDep, now: NowDep):
    return JSONResponse({**fcm.health(local_kv=local_kv, now=now), "last_run": run_status.last_run(state, now=now)})

@router.get("/api/history")
def api_history(history: HistoryDep, n: int = 50):
    return JSONResponse(history.events()[-n:][::-1])

@router.get("/api/briefing")
def api_briefing(state: StateDep, now: NowDep):
    b = briefing_view.today_briefing_raw(state, today=now.date())
    if b is None:
        return JSONResponse({"briefing": None}, status_code=404)
    return JSONResponse(b)

@router.get("/api/next-tasks")
def api_next_tasks(history: HistoryDep, state: StateDep, weather: WeatherDep,
                   new_flowsavvy: NewFlowSavvyDep, now: NowDep, n: int = 8):
    fs = new_flowsavvy()
    try:
        return JSONResponse(_tasks_and_events(fs, now, n, history=history, state=state,
                                              weather=weather))
    except Exception as e:
        # A real FlowSavvy fetch failure must fail this request, not
        # silently return {"tasks": [], "events": []} -- that used to be
        # indistinguishable from genuine emptiness and would overwrite the
        # widget's perfectly good existing state with "nothing to show."
        # The Android client already treats any non-200 as "leave state
        # alone, retry later" (NextTasksRefreshWorker), so failing loudly
        # here is strictly safer than succeeding with a false empty result.
        raise HTTPException(502, f"FlowSavvy fetch failed: {e}")

@router.post("/api/tasks/{task_id}/complete")
def api_task_complete(task_id: str, history: HistoryDep, state: StateDep,
                      weather: WeatherDep, new_flowsavvy: NewFlowSavvyDep, now: NowDep, n: int = 8):
    """Completes a task straight from the widget's checkbox tap and returns
    the fresh next-tasks list (+ today's events) in the same response, so
    the widget updates immediately without a follow-up GET. This is the
    primary completion path when the phone is reachable on the tailnet; the
    ntfy `complete:<id>` signal handled by runner.py's ingest() cycle is the
    fallback for when it isn't (see notify.py's docstring)."""
    fs = new_flowsavvy()
    fs.complete_task(task_id)
    fs.recalculate()
    try:
        fresh = _tasks_and_events(fs, now, n, history=history, state=state, weather=weather)
    except Exception as e:
        # The completion itself already succeeded above -- only the
        # post-completion state refresh failed. Still a 502 (matching
        # /api/next-tasks): the client needs to know the returned
        # tasks/events aren't trustworthy, even though the task IS done.
        raise HTTPException(502, f"task completed, but refreshing state failed: {e}")
    return JSONResponse({"completed_id": task_id, **fresh})

@router.post("/api/gym/log")
def api_gym_log(history: HistoryDep, state: StateDep, run_domain: RunDomainDep, now: NowDep):
    """Logs a same-day gym session, same as ticking today on the home
    calendar. Quick-action equivalent of the calendar click-through, scoped
    to "today" since that's the only case a one-tap action needs."""
    gym_panel.log_went(now.date().isoformat(), history=history)
    run_domain("gym")
    return JSONResponse({"ok": True, "attention": briefing_view.current_attention(state, now=now)})

@router.post("/api/gym/skip")
def api_gym_skip(history: HistoryDep, state: StateDep, run_domain: RunDomainDep, now: NowDep):
    """JSON equivalent of the /gym-nocount form action: logs today as trained
    but not counting, and re-plans immediately."""
    gym_panel.log_nocount(now, history=history)
    run_domain("gym")
    return JSONResponse({"ok": True, "attention": briefing_view.current_attention(state, now=now)})

@router.post("/api/schedule/block-day")
async def api_schedule_block_day(request: Request, state: StateDep, run_lock: RunLockDep,
                                 run_domain: RunDomainDep, new_flowsavvy: NewFlowSavvyDep,
                                 calendars: CalendarsDep, now: NowDep):
    """JSON equivalent of the /schedule/block-day form action. Body:
    {"date": "YYYY-MM-DD"}."""
    try:
        body = await request.json()
    except Exception:
        raise HTTPException(400, "malformed JSON body")
    date = (body or {}).get("date", "")
    try:
        datetime.date.fromisoformat(date)
    except ValueError:
        raise HTTPException(400, "date required (YYYY-MM-DD)")
    warn = core._do_block_day(date, now.date(), state=state, run_lock=run_lock,
                              run_domain=run_domain, new_flowsavvy=new_flowsavvy,
                              block_cal=calendars.block_cal)
    return JSONResponse({"ok": True, "warning": warn or None,
                         "attention": briefing_view.current_attention(state, now=now)})

@router.post("/api/domains/{name}/run")
def api_domain_run(name: str, run_domain: RunDomainDep):
    """JSON equivalent of the /run form action -- triggers one domain
    out-of-cycle (e.g. after a manual schedule change)."""
    if not core._validate_domain(name):
        raise HTTPException(404, f"unknown domain: {name[:24]}")
    run_domain(name)
    return JSONResponse({"ok": True, "domain": name})

@router.post("/api/register-fcm-token")
async def api_register_fcm_token(request: Request, local_kv: LocalKvDep):
    """The widget calls this once per token (install, or whenever Firebase
    rotates it) so run_briefing knows where to push. Direct, Tailscale-gated
    path; runner.py's ntfy `token:<value>` signal handler is the relay
    fallback for when the phone isn't on the tailnet at registration time.
    Single-user app -- one token on file, last write wins."""
    try:
        body = await request.json()
    except Exception:
        raise HTTPException(400, "malformed JSON body")
    if not isinstance(body, dict):
        raise HTTPException(400, "expected a JSON object")
    if not fcm.register_token(body.get("fcm_token"), local_kv=local_kv):
        raise HTTPException(400, "fcm_token required (string, 10-4096 chars)")
    return JSONResponse({"ok": True})

@router.post("/api/location")
async def api_location(request: Request, state: StateDep):
    """The widget POSTs the phone's last GPS fix here a few times a day
    (piggybacked on NextTasksRefreshWorker's existing periodic cycle, not a
    continuous background track) so weather.py can forecast for wherever
    the user actually is instead of a fixed WEATHER_LAT/WEATHER_LON.
    Direct, Tailscale-gated path only -- unlike the FCM token, a stale
    location just means weather.py falls back to the static config value
    (see location.get_location), so there's no ntfy relay fallback needed
    here. Single-user app -- one location on file, last write wins."""
    try:
        body = await request.json()
    except Exception:
        raise HTTPException(400, "malformed JSON body")
    if not isinstance(body, dict):
        raise HTTPException(400, "expected a JSON object")
    if not location.set_location(body.get("lat"), body.get("lon"), state=state):
        raise HTTPException(400, "lat/lon required (numeric, valid coordinates)")
    return JSONResponse({"ok": True})

@router.get("/api/board")
def api_board(board: BoardDep):
    """The server's cards for the phone's scheduled widgets; see board.py."""
    return JSONResponse(board.snapshot())

@router.post("/api/board/cards")
async def api_board_set_card(request: Request, board: BoardDep):
    """Body: {"key", "title"?, "headline"?, "lines"?, "ttl_seconds"?}."""
    body = await _board_body(request, {"key", "title", "headline", "lines", "ttl_seconds"})
    try:
        pushed = board.set_card(**{"key": "", **body})
    except ValueError as error:
        raise HTTPException(400, str(error))
    return JSONResponse({"ok": True, "pushed": pushed})

@router.delete("/api/board/cards/{key}")
def api_board_remove_card(key: str, board: BoardDep):
    return JSONResponse({"ok": True, "pushed": board.remove_card(key)})

@router.post("/api/board/notify")
async def api_board_notify(request: Request, board: BoardDep):
    """Body: {"title", "text"?, "key"?}."""
    body = await _board_body(request, {"title", "text", "key"})
    try:
        pushed = board.notify(**{"title": "", **body})
    except ValueError as error:
        raise HTTPException(400, str(error))
    return JSONResponse({"ok": True, "pushed": pushed})

async def _board_body(request, allowed):
    try:
        body = await request.json()
    except Exception:
        raise HTTPException(400, "malformed JSON body")
    if not isinstance(body, dict) or set(body) - allowed:
        raise HTTPException(400, "expected a JSON object with " + ", ".join(sorted(allowed)))
    return body


@router.post("/api/ai")
async def api_ai(request: Request, ask_claude: AskClaudeDep):
    """One prompt from the phone or desktop app, answered on the user's Claude plan."""
    # A web page cannot send this type across sites without being allowed to.
    if request.headers.get("content-type", "").split(";")[0].strip() != "application/json":
        raise HTTPException(415, "send JSON")
    try:
        body = await request.json()
    except Exception:
        raise HTTPException(400, "malformed JSON body")
    prompt = body.get("prompt") if isinstance(body, dict) else None
    if not isinstance(prompt, str) or not prompt.strip() or len(prompt) > claude_plan.MAX_PROMPT:
        raise HTTPException(400, f"prompt required (text, up to {claude_plan.MAX_PROMPT} characters)")
    try:
        text, _usage = await run_in_threadpool(ask_claude, prompt)
    except claude_plan.PlanError as error:
        raise HTTPException(502, str(error))
    return JSONResponse({"text": text})
