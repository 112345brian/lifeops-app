"""Recurring page: cycle-tasks CRUD (FlowSavvy tasks tagged [cycle:Nd])."""
import datetime
from fastapi import APIRouter, Form, Request
from fastapi.responses import HTMLResponse, RedirectResponse
from ..engines import cycle_tag
from ..panel import cycle_tasks as cycle_tasks_view
from . import core
from .deps import (HistoryDep, StateDep, KvDep, LocalKvDep, RunLockDep, CanvasProfileDirDep, NowDep, NewFlowSavvyDep,
                   PlacementDep)

router = APIRouter()


@router.get("/recurring", response_class=HTMLResponse)
def recurring_page(request: Request, history: HistoryDep, state: StateDep, kv: KvDep,
                   local_kv: LocalKvDep, canvas_profile_dir: CanvasProfileDirDep):
    return core._page(request, "recurring.html", "recurring", history=history, state=state, kv=kv, local_kv=local_kv,
                       canvas_profile_dir=canvas_profile_dir,
                      include_cycle=True)

@router.post("/cycle/new")
def cycle_new(run_lock: RunLockDep, new_flowsavvy: NewFlowSavvyDep, placement: PlacementDep, now: NowDep, title: str = Form(...), days: int = Form(7), duration: int = Form(30),
              listId: str = Form("")):
    with core._exclusive(run_lock):
        fs = new_flowsavvy()
        d  = (now.date() + datetime.timedelta(days=days)).isoformat()
        fs.create_task(
            title=title,
            listId=listId or placement.list_personal,
            durationMinutes=duration,
            minLengthMinutes=duration,
            schedulingHoursId=placement.sh_personal,
            isAutoIgnored=False,
            dueDateTime=f"{d}T20:00:00",
            canBeStartedAt=f"{now.date().isoformat()}T08:00:00",
            notes=cycle_tag.build_notes(days),
        )
        fs.recalculate()
    return RedirectResponse("/recurring", 303)

@router.post("/cycle/del")
def cycle_del(run_lock: RunLockDep, new_flowsavvy: NewFlowSavvyDep, id: str = Form(...)):
    with core._exclusive(run_lock):
        fs = new_flowsavvy()
        fs.delete_item(id)
        fs.recalculate()
    return RedirectResponse("/recurring", 303)

@router.post("/cycle/edit")
def cycle_edit(run_lock: RunLockDep, new_flowsavvy: NewFlowSavvyDep, placement: PlacementDep, now: NowDep, id: str = Form(...), days: int = Form(...)):
    with core._exclusive(run_lock):
        fs = new_flowsavvy()
        for c in cycle_tasks_view.cycle_tasks(fs):
            if c["id"] == id:
                d = (now.date() + datetime.timedelta(days=days)).isoformat()
                fs.create_task(
                    title=c["title"],
                    listId=c["list"] or placement.list_personal,
                    durationMinutes=c["dur"],
                    minLengthMinutes=c["dur"],
                    schedulingHoursId=c["sh"] or placement.sh_personal,
                    isAutoIgnored=False,
                    dueDateTime=f"{d}T20:00:00",
                    canBeStartedAt=f"{now.date().isoformat()}T08:00:00",
                    notes=cycle_tag.build_notes(days),
                )
                fs.delete_item(id)
                fs.recalculate()
                break
    return RedirectResponse("/recurring", 303)
