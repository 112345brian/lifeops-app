"""Schedule page: general "block this day" (all domains) controls and a
manual FlowSavvy recalculate button."""
import datetime
from urllib.parse import quote
from fastapi import APIRouter, Form, Request
from fastapi.responses import HTMLResponse, RedirectResponse
from ..domains import gym_panel
from . import core
from .deps import (HistoryDep, StateDep, KvDep, LocalKvDep, RunLockDep, RunDomainDep, NewFlowSavvyDep,
                   CanvasProfileDirDep, NowDep, CalendarsDep)

router = APIRouter()


@router.get("/schedule", response_class=HTMLResponse)
def schedule_page(request: Request, history: HistoryDep, state: StateDep, kv: KvDep,
                  local_kv: LocalKvDep, canvas_profile_dir: CanvasProfileDirDep):
    return core._page(request, "schedule.html", "schedule", history=history, state=state, kv=kv, local_kv=local_kv,
                       canvas_profile_dir=canvas_profile_dir)

@router.post("/schedule/block-day")
def schedule_block_day(state: StateDep, run_lock: RunLockDep, run_domain: RunDomainDep,
                       new_flowsavvy: NewFlowSavvyDep, calendars: CalendarsDep,
                       now: NowDep, date: str = Form(...)):
    try:
        datetime.date.fromisoformat(date)
    except ValueError:
        return RedirectResponse(f"/schedule?msg={quote('invalid date')}", 303)
    warn = core._do_block_day(date, now.date(), state=state, run_lock=run_lock,
                              run_domain=run_domain, new_flowsavvy=new_flowsavvy,
                              block_cal=calendars.block_cal)
    return RedirectResponse(f"/schedule?msg={quote(warn)}" if warn else "/schedule", 303)

@router.post("/schedule/unblock-day")
def schedule_unblock_day(state: StateDep, run_lock: RunLockDep, run_domain: RunDomainDep,
                         new_flowsavvy: NewFlowSavvyDep, calendars: CalendarsDep,
                         now: NowDep, date: str = Form(...)):
    with core._exclusive(run_lock):
        warn = gym_panel.unblock_day(date, now.date(), state=state, new_flowsavvy=new_flowsavvy,
                                     block_cal=calendars.block_cal)
    run_domain("gym")
    return RedirectResponse(f"/schedule?msg={quote(warn)}" if warn else "/schedule", 303)

@router.post("/recalc")
def recalc(run_lock: RunLockDep, new_flowsavvy: NewFlowSavvyDep):
    with core._exclusive(run_lock):
        new_flowsavvy().recalculate()
    return RedirectResponse("/schedule", 303)
