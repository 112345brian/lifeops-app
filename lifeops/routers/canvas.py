"""Canvas panel: approve/dismiss syncs the flood guard (runner.py) held for
review. Renders inline on the settings page (settings.html#canvas), but the
mutations are their own concern -- separate from general env-var config --
so they get their own router."""
from urllib.parse import quote
from fastapi import APIRouter, Form
from fastapi.responses import RedirectResponse
from . import core
from .deps import StateDep, RunDomainDep, NowDep

router = APIRouter()


@router.post("/canvas/approve-sync")
def canvas_approve_sync(state: StateDep, run_domain: RunDomainDep, now: NowDep, course_id: str = Form(...)):
    """Approve a Canvas sync the flood guard held for one course. Sets a
    one-shot `flood_ack` (today) on that course's bucket in canvas_state.json,
    then re-runs canvas — the guard bypasses for the day and creates the held
    tasks through the normal path (no replay). Other courses' holds, if any,
    are untouched."""
    sp = state.logs_path("canvas_state.json")
    st_root = state.load_json(sp, default={}) or {}
    st_root.setdefault("courses", {}).setdefault(course_id, {})["flood_ack"] = \
        now.date().isoformat()
    state.save_json_atomic(sp, st_root)
    run_domain("canvas")
    return RedirectResponse(f"/settings?msg={quote('Approved — creating the held Canvas tasks.')}#canvas", 303)

@router.post("/canvas/dismiss-pending")
def canvas_dismiss_pending(state: StateDep, course_id: str = Form(...)):
    """Discard a held Canvas sync for one course without creating anything
    (e.g. you restored canvas_state.json instead). Removes just that course's
    entry from the pending file."""
    pp = state.logs_path("canvas_pending.json")
    pending_all = state.load_json(pp, default={}) or {}
    pending_all.pop(course_id, None)
    if pending_all:
        state.save_json_atomic(pp, pending_all)
    else:
        state.delete_key(pp)
    return RedirectResponse(f"/settings?msg={quote('Dismissed the held Canvas sync.')}#canvas", 303)
