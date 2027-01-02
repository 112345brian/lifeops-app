"""LifeOps control panel — FastAPI web UI.

Run:   uvicorn lifeops.web:build_app --factory --host 0.0.0.0 --port 8765
Reach: tailscale serve 8765  →  https://<your-pc>.<tailnet>.ts.net

Routes are split by page/section under lifeops/routers/ (home, gym,
schedule, recurring, settings, history, api) -- this module just
wires up the app itself: auth, static assets, and route registration.
"""
import os, re, sys, datetime, functools, hmac, logging
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, RedirectResponse, FileResponse
from fastapi.staticfiles import StaticFiles
from starlette.concurrency import run_in_threadpool
from . import claude_plan, config, fcm, mcp_bridge as mcp_bridge_module, weather as weather_client
from .access import Access
from .board import Board
from .db import Database, KeyValue
from .flowsavvy import new_flowsavvy_factory
from .history import History
from .lock import RunLock
from .state_store import StateStore
from .workspace import Workspace
from .routers import core, home, gym, schedule, recurring, settings, api, mcp
from .routers import history as history_router

STATIC_DIR = core.STATIC_DIR


def create_app(*, history, state, kv, local_kv, run_lock, project_root,
               run_domain, new_flowsavvy, weather, env_file,
               auth, social, calendars, placement, access, board, ask_claude, mcp_bridge,
               clock=datetime.datetime.now):
    """Build the FastAPI app around the collaborators it is given. Each one is
    stored on ``app.state`` under its role name and handed to route handlers by
    the providers in ``routers.deps``; nothing here reads the project root or
    constructs an adapter. The outward-facing ones come in as parameters:
    ``run_domain(name)`` (start a runner domain),
    ``new_flowsavvy()`` and ``weather`` (``current(now, state=)``). The settings
    it reads come in as values: `auth` (AuthSettings: the shared secret),
    `social` (SocialSettings), `calendars` (CalendarSettings) and `placement`
    (PlacementSettings); each is stored on ``app.state`` under its own name.
    `access` (Access) decides who may come in through the public hostname;
    `board` (Board), ``ask_claude(prompt)`` and `mcp_bridge` (Bridge) serve the
    scheduled widgets, /api/ai and the Claude connector."""
    app = FastAPI()
    app.state.history = history
    app.state.state = state
    app.state.kv = kv
    app.state.local_kv = local_kv
    app.state.run_lock = run_lock
    app.state.project_root = project_root
    app.state.run_domain = run_domain
    app.state.new_flowsavvy = new_flowsavvy
    app.state.weather = weather
    app.state.board = board
    app.state.ask_claude = ask_claude
    app.state.mcp_bridge = mcp_bridge
    app.state.env_file = env_file          # path of the .env the settings page reads and rewrites
    app.state.social = social
    app.state.calendars = calendars
    app.state.placement = placement
    app.state.clock = clock      # () -> datetime; handlers get "now" from it, never the system clock
    app.mount("/static", StaticFiles(directory=str(STATIC_DIR)), name="static")

    for router in (home.router, gym.router, schedule.router, recurring.router,
                   settings.router, history_router.router, api.router,
                   mcp.router):
        app.include_router(router)

    @app.get("/sw.js")
    def service_worker():
        """Served at the root (not /static/sw.js) so its scope covers the whole
        app -- a service worker can only control paths at or below where it's
        registered from."""
        return FileResponse(STATIC_DIR / "sw.js", media_type="application/javascript",
                            headers={"Service-Worker-Allowed": "/"})


    @app.middleware("http")
    async def _auth(request: Request, call_next):
        """Who may come in.

        /mcp (the Claude connector) needs a Cloudflare Access sign-in, always.
        Through the public hostname everything else needs that sign-in or
        WEB_TOKEN (the phone app has no way to sign in), and nothing is open when
        neither is set up. Locally and over Tailscale WEB_TOKEN stays optional:
        open the panel once as /?token=<secret>; a cookie keeps you in."""
        public = access.is_public(request)
        is_mcp = request.url.path.rstrip("/") == "/mcp"
        origin = request.headers.get("origin")
        # MCP clients are not web pages; elsewhere only our own pages may change things.
        if origin and (is_mcp or (public and request.method not in ("GET", "HEAD", "OPTIONS")
                                  and origin != f"https://{access.public_host}")):
            return JSONResponse({"error": "forbidden origin"}, status_code=403)
        web_token = auth.web_token
        if public or is_mcp:
            assertion = request.headers.get("cf-access-jwt-assertion")
            # Off the event loop: checking may fetch Cloudflare's signing keys.
            if await run_in_threadpool(access.signed_in, assertion):
                return await call_next(request)
            if is_mcp or not web_token:
                return JSONResponse({"error": "unauthorized"}, status_code=401)
        if web_token:
            query_token = request.query_params.get("token")
            supplied = query_token or request.cookies.get("lifeops_auth") or ""
            # Constant-time compare -- cheap defense-in-depth against a timing
            # side-channel, even though exploiting it would need tailnet access
            # to begin with under this threat model.
            if not hmac.compare_digest(supplied, web_token):
                return JSONResponse({"error": "unauthorized"}, status_code=401)
            # Behind a TLS-terminating proxy (Tailscale funnel etc.) Uvicorn sees
            # a plain-http request even though the real connection is https --
            # check X-Forwarded-Proto too, consistently, wherever secure= is set.
            forwarded = request.headers.get("x-forwarded-proto", "").split(",", 1)[0]
            secure = request.url.scheme == "https" or forwarded == "https"
            # Lax (not Strict): tapping an ntfy notification's Click link is a
            # top-level GET navigation from outside the app, and Strict cookies
            # are withheld on exactly that kind of navigation on some
            # OS/browser notification plumbing -- Lax still blocks the
            # cross-site POST/embed cases Strict exists to guard against.
            # Gate the redirect/cookie dance on CLIENT CAPABILITY (does this
            # look like a browser navigation?), not a URL-prefix convention --
            # scoping it to "/api/*" meant the identical bug (bare HTTP clients
            # with no CookieHandler redirect-then-401 forever, confirmed via
            # web.log: next-tasks requests 303'd, then immediately 401'd, and
            # NEXT_TASKS_JSON never once populated) would resurface the moment
            # any future non-/api/ integration used a bare client, or a future
            # browser-facing route happened to live under /api/. A real browser
            # top-level navigation sends "text/html" in Accept; the widget's
            # bare HttpURLConnection and any similar client don't.
            accepts_html = "text/html" in request.headers.get("accept", "")
            if query_token and request.method in ("GET", "HEAD") and accepts_html:
                clean_url = request.url.remove_query_params("token")
                resp = RedirectResponse(clean_url, status_code=303)
                resp.set_cookie("lifeops_auth", web_token,
                                max_age=90 * 24 * 3600, httponly=True,
                                secure=secure, samesite="lax")
                return resp
            resp = await call_next(request)
            if accepts_html and query_token == web_token:
                resp.set_cookie("lifeops_auth", web_token,
                                max_age=90 * 24 * 3600, httponly=True,
                                secure=secure, samesite="lax")
            return resp
        return await call_next(request)

    return app


def build_app():
    """Composition root for the web process (``uvicorn --factory
    lifeops.web:build_app``): builds the workspace and each narrow adapter once."""
    workspace = Workspace.default()
    env = config.load_env()
    weather_settings = config.load_weather_settings(env)
    state_db = Database(workspace.state_db_path)
    local_kv = KeyValue(Database(workspace.local_db_path))
    fcm_settings = config.load_fcm_settings(env)
    widget_push = fcm.Fcm(local_kv=local_kv, transport=fcm.FirebaseTransport(fcm_settings),
                          settings=fcm_settings)
    connector = config.load_connector_settings(env)
    return create_app(
        history=History(state_db),
        state=StateStore(state_db, workspace.private_logs_dir),
        kv=KeyValue(state_db),
        local_kv=local_kv,
        run_lock=RunLock(workspace.lock_path),
        project_root=workspace.root,
        env_file=str(config.default_env_file()),
        run_domain=functools.partial(core.launch_domain, workspace.root),
        new_flowsavvy=new_flowsavvy_factory(config.load_flowsavvy_settings(env)),
        weather=weather_client.Weather(
            get_json=functools.partial(weather_client.fetch_json, user_agent=weather_settings.user_agent),
            local_kv=local_kv, settings=weather_settings),
        auth=config.load_auth_settings(env),
        social=config.load_social_settings(env),
        calendars=config.load_calendar_settings(env),
        placement=config.load_placement_settings(env),
        access=Access(config.load_access_settings(env)),
        board=Board(local_kv, widget_push.send_board),
        ask_claude=functools.partial(claude_plan.complete, model=config.load_llm_settings(env).model),
        mcp_bridge=mcp_bridge_module.Bridge(functools.partial(mcp_bridge_module.command, connector),
                                            workspace.logs_dir),
    )


class _RedactTokenFilter(logging.Filter):
    """Strips `token=<value>` out of uvicorn access-log records so WEB_TOKEN
    never lands in logs/web.log in cleartext (see main())."""
    _pat = re.compile(r"token=[^&\s\"]+")

    def filter(self, record):
        if isinstance(record.args, tuple):
            record.args = tuple(
                self._pat.sub("token=REDACTED", a) if isinstance(a, str) else a
                for a in record.args)
        elif isinstance(record.msg, str):
            record.msg = self._pat.sub("token=REDACTED", record.msg)
        return True


def main():
    """Windowless-safe entry point: `pythonw -m lifeops.web`.
    pythonw has no console, so sys.stdout/stderr are None and uvicorn's default
    logging crashes on startup — point them at a logfile before serving. Run via
    the `uvicorn` CLI instead for interactive/console use (see module docstring)."""
    import copy
    import uvicorn

    # Uvicorn's default formatters have no timestamp, which makes root-causing
    # a silent death (no exception, process just stops) impossible after the
    # fact. Prefix every log line with one.
    log_config = copy.deepcopy(uvicorn.config.LOGGING_CONFIG)
    for formatter in log_config["formatters"].values():
        formatter["fmt"] = "%(asctime)s " + formatter["fmt"]

    # The access logger includes the full request path -- e.g.
    # "GET /api/next-tasks?token=<WEB_TOKEN> HTTP/1.1" -- so once /api/*
    # clients started being served directly on every call (no cookie
    # bootstrap), WEB_TOKEN ended up in logs/web.log in cleartext on every
    # single poll, forever, rather than a one-time bootstrap (caught
    # 2026-07-12). Redact it at the logging layer rather than relying on
    # every call site to build token-free URLs for logging.
    logging.getLogger("uvicorn.access").addFilter(_RedactTokenFilter())

    if sys.stdout is None or sys.stderr is None:   # running under pythonw
        log = Workspace.default().web_log_path
        os.makedirs(os.path.dirname(log), exist_ok=True)
        f = open(log, "a", buffering=1, encoding="utf-8")
        sys.stdout = sys.stderr = f

    print(f"=== starting (pid {os.getpid()}) {datetime.datetime.now().isoformat()} ===", flush=True)
    try:
        uvicorn.run("lifeops.web:build_app", factory=True, host="127.0.0.1", port=8765,
                    log_config=log_config)
    finally:
        # If this doesn't print, the process was killed rather than exiting cleanly.
        print(f"=== exiting (pid {os.getpid()}) {datetime.datetime.now().isoformat()} ===", flush=True)


if __name__ == "__main__":
    main()
