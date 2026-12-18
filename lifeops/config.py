"""Central config: the only module that reads the environment or the ``.env`` file.

Nothing in here is a secret; the actual tokens live in .env on disk (never
committed). ``load_env()`` gives a plain mapping (the file overridden by the
process environment); each ``load_*_settings(env)`` turns a mapping into the
small frozen value one consumer needs (see ``lifeops/settings.py``). The
composition roots (runner, web, ynab/cli, scripts) call these once and pass the
results down as parameters; nothing else imports this module.
"""
import os
from pathlib import Path

from . import envfile

ROOT = Path(__file__).resolve().parent.parent


# ═══════════════════════════════════════════════════════════════════════════
# Loaders: env mapping -> per-consumer settings (see lifeops/settings.py)
# ═══════════════════════════════════════════════════════════════════════════
from .settings import (AuthSettings, BackupSettings, CalendarSettings, CanvasCourse, CanvasSettings,
                       CourseworkSettings, FcmSettings, FlowSavvySettings, HeartbeatSettings,
                       LlmSettings, NtfySettings, PlacementSettings, RoutineEventSettings,
                       SleepSettings, SocialSettings, SpendSettings, WeatherSettings,
                       YnabPolicySettings, YnabSettings)


def default_env_file(root=ROOT):
    """The ``.env`` in use: ``private/.env`` (submodule) if it exists, else the
    legacy root ``.env``."""
    private = Path(root) / "private" / ".env"
    return private if private.exists() else Path(root) / ".env"


def load_env(env_file=None, environ=None):
    """The mapping every ``load_*_settings`` reads: the ``.env`` file's values,
    overridden by the process environment (what ``os.environ.setdefault`` used
    to give). The only function in the project that reads ``os.environ``."""
    merged = dict(envfile.read(default_env_file() if env_file is None else env_file))
    merged.update(os.environ if environ is None else environ)
    return merged


def _int(env, name, default):
    try:
        return int(env.get(name, str(default)))
    except (TypeError, ValueError):
        return default


def _csv(env, name, default=""):
    return [s.strip() for s in env.get(name, default).split(",") if s.strip()]


def load_flowsavvy_settings(env):
    return FlowSavvySettings(
        base_url=env.get("FLOWSAVVY_BASE_URL", "https://my.flowsavvy.app/api"),
        token=env.get("FLOWSAVVY_TOKEN", ""))


def load_ynab_settings(env):
    return YnabSettings(token=env.get("YNAB_TOKEN", ""), budget=env.get("YNAB_BUDGET", "last-used"))


# Policy rule data (code, not deployment config): the category defaults below are
# only what an unset env var falls back to.
# Pure money-move / savings funds the categorizer must NEVER assign a spend to
# (a card swipe is never "Savings"). Lumpy spend-funds like Gifts/Splurge/Trips
# are NOT here -- those do receive real transactions.
DEFAULT_YNAB_NO_ASSIGN = "Savings,Emergency Fund,Stocks"
# An outflow at/above this many milliunits ($150) is categorized but never auto-approved.
DEFAULT_YNAB_REVIEW_MILLI = "150000"
# Overspending is covered by draining discretionary WANTS first, in this order --
# never savings/funds.
DEFAULT_YNAB_COVER_ORDER = "Shopping,Entertainment,Eating Out,Shows,Splurge"
# Discretionary "fun money" category names.
DEFAULT_DISCRETIONARY = "Shopping,Entertainment,Eating Out,Shows,Splurge"


def load_ynab_policy_settings(env):
    return YnabPolicySettings(
        no_assign=_csv(env, "YNAB_NO_ASSIGN", DEFAULT_YNAB_NO_ASSIGN),
        review_milli=int(env.get("YNAB_REVIEW_MILLI", DEFAULT_YNAB_REVIEW_MILLI) or DEFAULT_YNAB_REVIEW_MILLI),
        cover_order=_csv(env, "YNAB_COVER_ORDER", DEFAULT_YNAB_COVER_ORDER))


def load_llm_settings(env):
    # A dated snapshot, not a rolling alias -- Anthropic eventually deprecates
    # snapshots, so the default needs a manual bump every so often. The timeout
    # bounds a hung request; the client auto-retries transient failures up to
    # LLM_MAX_RETRIES times before it comes into play, per attempt.
    return LlmSettings(
        api_key=env.get("ANTHROPIC_API_KEY", ""),
        model=env.get("JUDGE_MODEL", "claude-haiku-4-5-20251001"),
        timeout_seconds=float(env.get("LLM_TIMEOUT_SECONDS", "30")),
        max_retries=int(env.get("LLM_MAX_RETRIES", "2")))


def load_ntfy_settings(env):
    return NtfySettings(signal_topic=env.get("NTFY_SIGNAL_TOPIC", ""),
                        alerts_topic=env.get("NTFY_ALERTS_TOPIC", ""),
                        panel_url=env.get("PANEL_URL", ""))


def load_fcm_settings(env, root=ROOT):
    return FcmSettings(service_account_file=env.get(
        "FCM_SERVICE_ACCOUNT_FILE", str(Path(root) / "firebase-service-account.json")))


def load_placement_settings(env):
    return PlacementSettings(list_personal=env.get("LIST_PERSONAL", ""),
                             sh_personal=env.get("SH_PERSONAL", ""),
                             sh_evenings=env.get("SH_EVENINGS", ""),
                             prio_meal=env.get("PRIO_MEAL", "normal"))


def load_social_settings(env):
    partner_name = env.get("PARTNER_NAME", "Partner")
    return SocialSettings(
        partner_name=partner_name,
        partner_task=env.get("PARTNER_TASK", f"{partner_name} time"),
        partner_signal=env.get("PARTNER_SIGNAL", f"saw {partner_name.lower()}"),
        friends_task=env.get("FRIENDS_TASK", "Friends"),
        friend_names=_csv(env, "FRIEND_NAMES"))


def load_calendar_settings(env):
    return CalendarSettings(
        event_cals=dict(p.split(":") for p in env.get("EVENT_CALS", "").split(",") if ":" in p),
        social_cal=env.get("SOCIAL_CAL", ""),
        block_cal=env.get("BLOCK_CAL", ""))


def load_spend_settings(env):
    costs = {}
    for part in env.get("OUTING_COSTS", "concert:40,party:35,date:50,friends:35").split(","):
        if ":" in part:
            kind, value = part.split(":")
            try:
                costs[kind.strip()] = float(value)
            except ValueError:
                pass
    return SpendSettings(
        outing_costs=costs,
        discretionary=[s.lower() for s in _csv(env, "DISCRETIONARY", DEFAULT_DISCRETIONARY)])


def load_coursework_settings(env):
    return CourseworkSettings(list_course=env.get("LIST_COURSE", ""))


def load_sleep_settings(env):
    return SleepSettings(ok_min=_int(env, "SLEEP_OK_MIN", 330))


def load_routine_event_settings(env):
    return RoutineEventSettings(titles=_csv(env, "ROUTINE_EVENT_TITLES"))


def load_weather_settings(env):
    return WeatherSettings(lat=env.get("WEATHER_LAT", ""), lon=env.get("WEATHER_LON", ""),
                           user_agent=env.get("WEATHER_USER_AGENT", "lifeops-app (personal use)"))


def load_auth_settings(env):
    return AuthSettings(web_token=env.get("WEB_TOKEN", ""))


def load_backup_settings(env, home=None, root=ROOT):
    """A OneDrive-synced folder when one exists on this machine, so backups leave
    the device without any extra setup; else ``private/backups``. SQLITE_BACKUP_DIR
    overrides."""
    home = os.path.expanduser("~") if home is None else home
    default = (os.path.join(home, "OneDrive", "LifeOps-Backups")
               if os.path.isdir(os.path.join(home, "OneDrive"))
               else os.path.join(str(root), "private", "backups"))
    return BackupSettings(dir=env.get("SQLITE_BACKUP_DIR", default),
                          keep=_int(env, "SQLITE_BACKUP_KEEP", 30))


def load_heartbeat_settings(env):
    return HeartbeatSettings(url=env.get("HEARTBEAT_URL", ""))


def load_canvas_settings(env):
    """``CANVAS_COURSES`` ("course_id:list_id[:sh_id],...", one entry per Canvas
    course) wins; unset falls back to the single CANVAS_COURSE_ID / LIST_COURSE /
    SH_COURSE trio, so single-course ``.env`` files keep working. State is keyed
    by course id, which is semester-specific, so this doubles as the dedup boundary."""
    course_id = env.get("CANVAS_COURSE_ID", "124987")
    list_course = env.get("LIST_COURSE", "")
    sh_course = env.get("SH_COURSE", "428026")   # FlowSavvy scheduling hours for coursework
    spec = env.get("CANVAS_COURSES", "")
    if not spec:
        courses = [CanvasCourse(course_id, list_course, sh_course)] if course_id else []
    else:
        courses = []
        for entry in spec.split(","):
            parts = [p.strip() for p in entry.split(":") if p.strip()]
            if len(parts) < 2:
                continue
            courses.append(CanvasCourse(parts[0], parts[1], parts[2] if len(parts) > 2 else sh_course))
    return CanvasSettings(token=env.get("CANVAS_TOKEN", ""),
                          base_url=(env.get("CANVAS_BASE_URL") or "https://jhu.instructure.com").rstrip("/"),
                          course_id=course_id, courses=courses)
