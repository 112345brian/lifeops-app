"""The daily briefing and the attention state as the panel/widget see them."""
import re
from markupsafe import Markup, escape

from .. import attention
from . import run_status

BRIEFING_FILE = "briefing.json"


def format_briefing_text(text):
    """Briefing text from the LLM uses **bold** and newlines as plain markup —
    escape it first (it's untrusted-ish free text), then turn those two markers
    into real HTML so bold renders and each line is its own line."""
    html = str(escape(text or ""))
    html = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", html)
    html = html.replace("\n", "<br>")
    return Markup(html)


def _todays(state, today):
    b = state.load_json(state.logs_path(BRIEFING_FILE))
    if not b or b.get("date") != today.isoformat():
        return None
    return b


def today_briefing(state, *, today):
    """The daily briefing (run_briefing) writes briefing.json.
    Show it only if it's from `today` (a datetime.date) — a stale briefing is
    worse than none."""
    b = _todays(state, today)
    if b is None:
        return None
    facts = b.get("facts") or {}
    return {"text": format_briefing_text(b.get("text", "")), "facts": facts,
            "attention": facts.get("attention")}


def today_briefing_raw(state, *, today):
    """Same staleness check as today_briefing(), but without the HTML
    formatting step — for API clients (e.g. the Android widget) that want the
    raw **bold**/\\n markup to style themselves rather than <strong>/<br>."""
    b = _todays(state, today)
    if b is None:
        return None
    return {"date": b.get("date"), "text": b.get("text", ""), "facts": b.get("facts") or {}}


def current_attention(state, *, now, briefing=None, lr=None):
    """Deterministic attention state for the given (or freshly-loaded)
    briefing facts + last-run health. Shared by the page context builder and
    the mutation endpoints, so a POST can hand the caller a fresh read of
    system-health reasons (panel stale/erroring) without a second round trip.
    NOTE: this is NOT fresh for domain facts like gym_last_7d -- those only get
    recomputed by the once-daily run_briefing tier, so a gym/coursework/money-
    related reason can still reflect this morning's numbers even right after a
    mutation that would change them.

    `lr` must stay None (not {}) when there's genuinely no last-run data --
    attention.compute distinguishes "no system data" (system=None) from
    "system data present but everything empty" (system={}), so coercing
    with `lr or {}` here previously turned a fresh install's missing
    last_run.json into a false 'risk: LifeOps data is stale' reading."""
    briefing = today_briefing(state, today=now.date()) if briefing is None else briefing
    lr = run_status.last_run(state, now=now) if lr is None else lr
    return attention.compute((briefing or {}).get("facts") or {}, lr)
