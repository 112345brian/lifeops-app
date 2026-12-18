"""FastAPI dependency providers: one per collaborator role.

The web app factory (``lifeops.web.create_app``) stores the narrow adapters it
was given on ``app.state``; each provider here hands exactly one of them to the
route handlers that ask for it. A handler lists only the roles it uses, e.g.
``history: HistoryDep, state: StateDep``. There is no bundle of adapters and no
module-level instance.
"""
from typing import Annotated
from fastapi import Depends, Request


def get_history(request: Request):
    return request.app.state.history


def get_state(request: Request):
    return request.app.state.state


def get_kv(request: Request):
    return request.app.state.kv


def get_local_kv(request: Request):
    return request.app.state.local_kv


def get_run_lock(request: Request):
    return request.app.state.run_lock


def get_project_root(request: Request):
    """Directory helper scripts (e.g. the Canvas re-login) are launched from."""
    return request.app.state.project_root


def get_run_domain(request: Request):
    """``run_domain(name)``: start one runner domain out-of-cycle."""
    return request.app.state.run_domain


def get_new_flowsavvy(request: Request):
    """``new_flowsavvy()``: a fresh FlowSavvy client."""
    return request.app.state.new_flowsavvy


def get_weather(request: Request):
    """The weather client (``current(now, state=)``)."""
    return request.app.state.weather


def get_now(request: Request):
    """The current local datetime, from the app's injected clock. Handlers take
    `now` (or `now.date()`) as a parameter instead of reading the system clock."""
    return request.app.state.clock()


def get_canvas_profile_dir(request: Request):
    return request.app.state.canvas_profile_dir


def get_calendars(request: Request):
    """The CalendarSettings (event calendars, social calendar, busy-block calendar)."""
    return request.app.state.calendars


def get_placement(request: Request):
    """The PlacementSettings (where panel-created tasks land in FlowSavvy)."""
    return request.app.state.placement


HistoryDep = Annotated[object, Depends(get_history)]
StateDep = Annotated[object, Depends(get_state)]
KvDep = Annotated[object, Depends(get_kv)]
LocalKvDep = Annotated[object, Depends(get_local_kv)]
RunLockDep = Annotated[object, Depends(get_run_lock)]
ProjectRootDep = Annotated[str, Depends(get_project_root)]
RunDomainDep = Annotated[object, Depends(get_run_domain)]
NewFlowSavvyDep = Annotated[object, Depends(get_new_flowsavvy)]
WeatherDep = Annotated[object, Depends(get_weather)]
NowDep = Annotated[object, Depends(get_now)]
CanvasProfileDirDep = Annotated[str, Depends(get_canvas_profile_dir)]
CalendarsDep = Annotated[object, Depends(get_calendars)]
PlacementDep = Annotated[object, Depends(get_placement)]
