"""Settings page: env-var config editing and server restart. Canvas-account
controls live in routers.canvas even though they render on this same page --
see that module for why they're split out."""
import os, sys, subprocess, datetime
from urllib.parse import quote
from fastapi import APIRouter, Form, Request
from fastapi.responses import HTMLResponse, RedirectResponse
from .. import envfile
from ..panel import config_form
from . import core
from .deps import (HistoryDep, StateDep, KvDep, LocalKvDep, ProjectRootDep, CanvasProfileDirDep)

router = APIRouter()


def _set_env(env_file, key, val):
    envfile.set_value(env_file, key, val)

def _relogin_canvas(project_root):
    subprocess.Popen([sys.executable, os.path.join(project_root, "scripts", "canvas_relogin.py")],
                     cwd=project_root, creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))

def _restart_server():
    """Restarts the LifeOps-web scheduled task from a detached helper process,
    since stopping the task kills this process before it could run the restart
    itself. Falls back to just exiting if it's not running as that service
    (e.g. a manual `uvicorn` dev run) — nothing else will bring it back up.

    Uses CREATE_NO_WINDOW rather than DETACHED_PROCESS for the helper: with no
    console at all (DETACHED_PROCESS), powershell.exe silently exits without
    running the script — CREATE_NO_WINDOW gives it a real (hidden) console so
    it actually executes.

    The delay before `schtasks /end` has to outlast this request's own
    303 redirect actually reaching the browser -- 800ms was too tight over
    a real network hop (confirmed 2026-07-14: the caller's browser was
    still sitting on the bare POST URL when the process died mid-response,
    so a reload/retry hit it as a GET and 405'd, reading as "the button
    doesn't work" when the restart itself had actually already fired)."""
    check = subprocess.run(["schtasks", "/query", "/tn", "LifeOps-web"],
                           capture_output=True,
                           creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    if check.returncode == 0:
        script = ('Start-Sleep -Milliseconds 3000; '
                  'schtasks /end /tn "LifeOps-web"; '
                  'Start-Sleep -Seconds 2; '
                  'schtasks /run /tn "LifeOps-web"')
        subprocess.Popen(["powershell", "-NoProfile", "-Command", script],
                         creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
    else:
        os._exit(0)


@router.get("/settings", response_class=HTMLResponse)
def settings_page(request: Request, history: HistoryDep, state: StateDep, kv: KvDep,
                  local_kv: LocalKvDep, canvas_profile_dir: CanvasProfileDirDep):
    return core._page(request, "settings.html", "settings", history=history, state=state, kv=kv, local_kv=local_kv,
                       canvas_profile_dir=canvas_profile_dir)

@router.post("/config")
async def set_config_bulk(request: Request):
    """Saves every EDITABLE field from the settings form in one submit --
    the page used to have a separate form + save button per row (14 of
    them), which was both visually noisy and meant 14 individual clicks to
    change more than one setting at once. Only keys already in EDITABLE are
    ever written; anything else in the POST body is ignored (an unexpected
    key can't smuggle in a new env var this way)."""
    env_file = request.app.state.env_file
    form = await request.form()
    changed = False
    for key in config_form.EDITABLE:
        if key not in form:
            continue
        # newlines would inject extra lines into .env — flatten them
        value = str(form[key]).replace("\r", " ").replace("\n", " ").strip()
        if value != core._env_value(env_file, key):
            _set_env(env_file, key, value)
            changed = True
    msg = quote("Saved." if changed else "No changes.")
    return RedirectResponse(f"/settings?msg={msg}#config", 303)

@router.post("/account/canvas/relogin")
def account_canvas_relogin(project_root: ProjectRootDep):
    """Opens a real, visible Chrome window on this machine (the same
    persistent profile the Canvas sync uses) for the user to sign back in —
    triggered from the control panel after a 'Canvas session expired' ntfy
    alert, since that alert can't itself open a browser on the PC."""
    _relogin_canvas(project_root)
    return RedirectResponse(f"/settings?msg={quote('Opening Chrome for Canvas — sign in, then it saves automatically.')}#accounts", 303)

@router.post("/system/restart")
def system_restart():
    """Restarts the control panel itself. Triggered from the Config card
    after editing a setting, since env-var changes only take effect on
    process start."""
    _restart_server()
    return RedirectResponse(f"/settings?msg={quote('Restarting server — give it a few seconds, then refresh.')}#config", 303)
