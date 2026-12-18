"""Gym page: went/skip logging, the gym-only block calendar, sick-until, and
the calendar cell's click-to-cycle state machine."""
import datetime
from urllib.parse import quote
from fastapi import APIRouter, Form, Request
from fastapi.responses import HTMLResponse, RedirectResponse
from ..domains import gym_panel
from . import core
from .deps import (HistoryDep, StateDep, KvDep, LocalKvDep, RunDomainDep, NewFlowSavvyDep,
                   CanvasProfileDirDep, NowDep, CalendarsDep)

router = APIRouter()


@router.get("/gym", response_class=HTMLResponse)
def gym_page(request: Request, history: HistoryDep, state: StateDep, kv: KvDep,
             local_kv: LocalKvDep, canvas_profile_dir: CanvasProfileDirDep):
    return core._page(request, "gym.html", "gym", history=history, state=state, kv=kv, local_kv=local_kv,
                       canvas_profile_dir=canvas_profile_dir)

@router.post("/gym-nocount")
def gym_nocount(history: HistoryDep, run_domain: RunDomainDep, now: NowDep):
    gym_panel.log_nocount(now, history=history)
    run_domain("gym")     # re-plan immediately, consistent with the other gym controls
    return RedirectResponse("/gym", 303)

@router.post("/gym/block-date")
def gym_block_date(state: StateDep, run_domain: RunDomainDep, now: NowDep, date: str = Form(...)):
    try:
        datetime.date.fromisoformat(date)  # validate
    except ValueError:
        return RedirectResponse(f"/gym?msg={quote('invalid date')}", 303)
    gym_panel.block_gym_date(date, now.date(), state=state)
    run_domain("gym")
    return RedirectResponse("/gym", 303)

@router.post("/gym/unblock-date")
def gym_unblock_date(state: StateDep, run_domain: RunDomainDep, now: NowDep, date: str = Form(...)):
    gym_panel.unblock_gym_date(date, now.date(), state=state)
    run_domain("gym")
    return RedirectResponse("/gym", 303)

@router.post("/gym/cycle-date")
def gym_cycle_date(history: HistoryDep, state: StateDep, run_domain: RunDomainDep,
                   new_flowsavvy: NewFlowSavvyDep, calendars: CalendarsDep,
                   now: NowDep, date: str = Form(...)):
    """Advances one calendar cell one step through its cycle (the rules are in
    lifeops.gym_cycle; this only translates the request)."""
    try:
        d = datetime.date.fromisoformat(date)
    except ValueError:
        return RedirectResponse(f"/?msg={quote('invalid date')}#calendar", 303)
    warn = gym_panel.cycle_date(d, now.date(), history=history, state=state,
                                new_flowsavvy=new_flowsavvy, block_cal=calendars.block_cal)
    run_domain("gym")
    return RedirectResponse(f"/?msg={quote(warn)}#calendar" if warn else "/#calendar", 303)

@router.post("/gym/sick-until")
def gym_sick_until(state: StateDep, run_domain: RunDomainDep, date: str = Form("")):
    if date:
        try:
            datetime.date.fromisoformat(date)
        except ValueError:
            return RedirectResponse(f"/gym?msg={quote('invalid date')}", 303)
    gym_panel.set_sick_until(date, state=state)
    run_domain("gym")
    return RedirectResponse("/gym", 303)
