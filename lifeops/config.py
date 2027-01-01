"""Central config — loads secrets/settings from a .env file (never committed).

Nothing in here is a secret; the actual tokens live in .env on disk.
"""
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ENV_FILE = ROOT / "private" / ".env"
if not ENV_FILE.exists():
    ENV_FILE = ROOT / ".env"

def _load_env():
    # prefer private/.env (submodule) over root .env (legacy / local override)
    if ENV_FILE.exists():
        for line in ENV_FILE.read_text(encoding="utf-8").splitlines():
            line = line.strip()
            if not line or line.startswith("#") or "=" not in line:
                continue
            k, v = line.split("=", 1)
            os.environ.setdefault(k.strip(), v.strip())

_load_env()

def _env_int(name, default):
    try:
        return int(os.environ.get(name, str(default)))
    except (TypeError, ValueError):
        return default

# FlowSavvy — base URL + token come from my.flowsavvy.app/api/docs (you fill these in .env)
FLOWSAVVY_BASE_URL = os.environ.get("FLOWSAVVY_BASE_URL", "https://my.flowsavvy.app/api")
FLOWSAVVY_TOKEN    = os.environ.get("FLOWSAVVY_TOKEN", "")

# Set to the command that starts the LifeOps MCP server on this computer to keep
# Canvas coursework there instead of in FlowSavvy (see lifeops/coursework.py).
LIFEOPS_MCP_COMMAND = os.environ.get("LIFEOPS_MCP_COMMAND", "")

# YNAB
YNAB_TOKEN   = os.environ.get("YNAB_TOKEN", "")
YNAB_BUDGET  = os.environ.get("YNAB_BUDGET", "last-used")
# Pure money-move / savings funds the categorizer must NEVER assign a spend to
# (a card swipe is never "Savings"). Lumpy spend-funds like Gifts/Splurge/Trips
# are NOT here — those do receive real transactions.
YNAB_NO_ASSIGN = [s.strip() for s in os.environ.get(
    "YNAB_NO_ASSIGN", "Savings,Emergency Fund,Stocks").split(",") if s.strip()]
# Overspending is covered by draining discretionary WANTS first, in this order —
# never savings/funds. Blowing a budget costs you fun, not your future; if even
# the wants can't cover it, it stays negative (and you get warned).
YNAB_COVER_ORDER = [s.strip() for s in os.environ.get(
    "YNAB_COVER_ORDER", "Shopping,Entertainment,Eating Out,Shows,Splurge").split(",") if s.strip()]

# Anthropic (judgment calls only)
ANTHROPIC_API_KEY = os.environ.get("ANTHROPIC_API_KEY", "")
# "plan" runs every AI call on this user's Claude plan through the Agent SDK
# (claude_plan.py); "api" bills ANTHROPIC_API_KEY.
AI_BACKEND = os.environ.get("AI_BACKEND", "api").strip().lower()
# A dated snapshot, not a rolling alias -- Anthropic eventually deprecates
# snapshots, so this needs a manual bump every so often (no code-level
# alert when that happens; check the Anthropic model deprecation page
# periodically).
JUDGE_MODEL       = os.environ.get("JUDGE_MODEL", "claude-haiku-4-5-20251001")
# Explicit bound so a hung request doesn't stall a daily-tier run
# indefinitely -- the SDK's own default is much longer than this feature
# needs. The Anthropic client also auto-retries transient failures
# (connection errors, 429, 5xx) up to LLM_MAX_RETRIES times with backoff
# before this timeout even comes into play, per-attempt.
LLM_TIMEOUT_SECONDS = float(os.environ.get("LLM_TIMEOUT_SECONDS", "30"))
LLM_MAX_RETRIES = int(os.environ.get("LLM_MAX_RETRIES", "2"))

# ntfy
NTFY_SIGNAL_TOPIC = os.environ.get("NTFY_SIGNAL_TOPIC", "")   # phone -> app
NTFY_ALERTS_TOPIC = os.environ.get("NTFY_ALERTS_TOPIC", "")   # app -> phone

# Firebase Cloud Messaging — reliable push for the Android widget's briefing
# (the ntfy path above can't wake a stopped app; see lifeops/fcm.py). Key file
# is gitignored -- download from Firebase console: gear icon -> Project
# settings -> Service accounts -> Generate new private key.
FCM_SERVICE_ACCOUNT_FILE = os.environ.get(
    "FCM_SERVICE_ACCOUNT_FILE", str(ROOT / "firebase-service-account.json"))

# FlowSavvy ids (from your account; the connector already revealed these)
LIST_PERSONAL = os.environ.get("LIST_PERSONAL", "")
LIST_COURSE   = os.environ.get("LIST_COURSE", "")
# Must-apply jobs from bripe-job-search (domains/jobsearch.py). Blank = that sync is off.
LIST_JOBSEARCH = os.environ.get("LIST_JOBSEARCH", "")
SH_EVENINGS   = os.environ.get("SH_EVENINGS", "")
SH_PERSONAL   = os.environ.get("SH_PERSONAL", "")

TZ = "America/Los_Angeles"

# --- personal identifiers: NEVER hardcode these; real values live in .env ---
PARTNER_NAME = os.environ.get("PARTNER_NAME", "Partner")
PARTNER_TASK = os.environ.get("PARTNER_TASK", f"{PARTNER_NAME} time")   # FlowSavvy task title
PARTNER_SIGNAL = os.environ.get("PARTNER_SIGNAL", f"saw {PARTNER_NAME.lower()}")  # ntfy body
FRIENDS_TASK = os.environ.get("FRIENDS_TASK", "Friends")
# Names that count as a friend hangout when they appear in a task title
# (e.g. "Jarod") even though the title isn't literally "Friends" — like
# PARTNER_NAME but for everyone else. Comma-separated, e.g. "Jarod,Alex,Sam".
FRIEND_NAMES = [s.strip() for s in os.environ.get("FRIEND_NAMES", "").split(",") if s.strip()]
SOCIAL_CAL = os.environ.get("SOCIAL_CAL", "")          # partner's FlowSavvy calendar id
BLOCK_CAL  = os.environ.get("BLOCK_CAL",  "")          # calendar for UI-created busy blocks

# Calendar event titles you already know are routine/recurring -- checked
# case-insensitively by notable_events.py BEFORE its inferred title-history
# heuristic, for events whose recurrence the heuristic hasn't picked up on
# yet (e.g. a brand-new-to-us standing meeting) or that will never repeat
# often enough in a single FlowSavvy pull/local history window to be
# detected automatically. Comma-separated, e.g. "Team Standup,Book Club".
ROUTINE_EVENT_TITLES = [s.strip() for s in os.environ.get("ROUTINE_EVENT_TITLES", "").split(",") if s.strip()]

# Web panel shared secret. If set, every request must present it once as
# ?token=... (a cookie is set after that). Unset = open (localhost-only use).
WEB_TOKEN  = os.environ.get("WEB_TOKEN", "")
# Public URL of the panel (your Tailscale HTTPS hostname, e.g.
# https://mypc.tailxxxx.ts.net) — used to deep-link ntfy notifications
# straight into the relevant panel section. Blank = notifications just
# don't include a tap-through link.
PANEL_URL  = os.environ.get("PANEL_URL", "")

# Publishing the panel and the Claude connector through a Cloudflare Tunnel
# (see README "Public hostname and Claude connector").
PUBLIC_HOST     = os.environ.get("PUBLIC_HOST", "").strip().lower()
ACCESS_ISSUER   = os.environ.get("ACCESS_ISSUER", "").strip().rstrip("/")
ACCESS_AUDIENCE = os.environ.get("ACCESS_AUDIENCE", "").strip()
MCP_JAVA = os.environ.get("MCP_JAVA", "") or "java"
MCP_LIB  = os.environ.get("MCP_LIB", "") or str(ROOT / "android" / "desktop" / "build" / "mcp" / "lib")

# Where runner.py's daily backup step copies private/logs/state.db snapshots
# (see runner._backup_state_db) -- out-of-git, since a binary SQLite file
# doesn't diff/compact in git the way the old JSONL appends did. Defaults to
# a OneDrive-synced folder when one exists on this machine so backups leave
# the device without any extra setup; override in .env to point elsewhere.
_DEFAULT_BACKUP_DIR = os.path.join(os.path.expanduser("~"), "OneDrive", "LifeOps-Backups")
if not os.path.isdir(os.path.join(os.path.expanduser("~"), "OneDrive")):
    _DEFAULT_BACKUP_DIR = os.path.join(str(ROOT), "private", "backups")
SQLITE_BACKUP_DIR = os.environ.get("SQLITE_BACKUP_DIR", _DEFAULT_BACKUP_DIR)
SQLITE_BACKUP_KEEP = _env_int("SQLITE_BACKUP_KEEP", 30)

# Canvas LMS — CANVAS_TOKEN (API token) preferred. If unset (JHU disables
# self-service tokens), lifeops.canvas_browser drives an authenticated browser
# session instead (see scripts/canvas_login.py for the one-time setup).
CANVAS_TOKEN     = os.environ.get("CANVAS_TOKEN", "")
CANVAS_BASE_URL  = os.environ.get("CANVAS_BASE_URL", "https://jhu.instructure.com")
CANVAS_COURSE_ID = os.environ.get("CANVAS_COURSE_ID", "124987")
SH_COURSE        = os.environ.get("SH_COURSE", "428026")  # FlowSavvy scheduling hours for coursework

# Multiple courses in the same semester (or across semesters, before the old
# one is removed): "course_id:list_id[:sh_id],..." — one entry per Canvas
# course, each with its own FlowSavvy list (sh_id optional, defaults to
# SH_COURSE). Unset = fall back to the single CANVAS_COURSE_ID/LIST_COURSE/
# SH_COURSE trio above, so existing single-course .env files keep working.
CANVAS_COURSES   = os.environ.get("CANVAS_COURSES", "")


def canvas_courses():
    """[{'course_id', 'list_id', 'sh_id'}, ...] — one dict per configured
    course. State (logs/canvas_state.json) is keyed by course_id, which is
    already stable and semester-specific (a new semester is a new Canvas
    course id), so this doubles as the per-semester dedup boundary: an old
    semester's course just stops appearing here and its state bucket is
    never touched again — no separate archive/rollover step needed."""
    if not CANVAS_COURSES:
        if not CANVAS_COURSE_ID:
            return []
        return [{"course_id": CANVAS_COURSE_ID, "list_id": LIST_COURSE, "sh_id": SH_COURSE}]
    courses = []
    for entry in CANVAS_COURSES.split(","):
        parts = [p.strip() for p in entry.split(":") if p.strip()]
        if len(parts) < 2:
            continue
        course_id, list_id = parts[0], parts[1]
        sh_id = parts[2] if len(parts) > 2 else SH_COURSE
        courses.append({"course_id": course_id, "list_id": list_id, "sh_id": sh_id})
    return courses
HEARTBEAT_URL = os.environ.get("HEARTBEAT_URL", "")   # healthchecks.io ping (dead-man's switch)
SLEEP_OK_MIN = _env_int("SLEEP_OK_MIN", 330)  # min minutes of real sleep to count "rested"

# Deliberate priority hierarchy (FlowSavvy: asap > high > normal > low).
# Intended order: hard deadlines (Canvas, bumped by load-watcher) > gym (fixed
# block, immovable) > meal/coordination (normal) > chores (low).
PRIO_MEAL = os.environ.get("PRIO_MEAL", "normal")
PRIO_JOBSEARCH = os.environ.get("PRIO_JOBSEARCH", "high")

# Event calendars that block evenings / drive social spend: "id:type,id:type"
EVENT_CALS = dict(p.split(":") for p in os.environ.get("EVENT_CALS", "").split(",") if ":" in p)

# Discretionary "fun money" category names
DISCRETIONARY = [s.strip().lower() for s in os.environ.get(
    "DISCRETIONARY", "Shopping,Entertainment,Eating Out,Shows,Splurge").split(",") if s.strip()]

# Weather (NOAA/NWS api.weather.gov -- free, no API key). Blank = feature
# disabled (weather.current() returns None), same "blank = off" convention
# as PANEL_URL/WEB_TOKEN above.
WEATHER_LAT = os.environ.get("WEATHER_LAT", "")
WEATHER_LON = os.environ.get("WEATHER_LON", "")
# NWS requires a descriptive User-Agent identifying the app (their API
# policy, not a formality) -- override in .env if you want your own contact
# info in it.
WEATHER_USER_AGENT = os.environ.get("WEATHER_USER_AGENT", "lifeops-app (personal use)")

# Per-outing marginal cost by type
COSTS = {}
for _p in os.environ.get("OUTING_COSTS", "concert:40,party:35,date:50,friends:35").split(","):
    if ":" in _p:
        _k, _v = _p.split(":")
        try:
            COSTS[_k.strip()] = float(_v)
        except ValueError:
            pass
