"""Persisted gym state, one key per concern so each writer owns exactly one.

Gym state used to be a single ``gym_state`` document written whole by two
processes: the runner's backfill (load, FlowSavvy calls, save) and the panel's
sick-until control (read-modify-write). A sick-until set during a backfill was
silently overwritten by the backfill's stale copy. Now every field has its own
key, so a writer can only ever replace its own field:

    gym_sick_until   str  ISO date, or "" once cleared       (panel writes)
    gym_backfills    dict FlowSavvy item id -> date logged   (backfill writes)
    gym_blocks       list ISO dates marked "no gym"          (panel writes)

Migration: stored ``gym_state`` content is still honored. A reader falls back
to the legacy document only while its own key has never been written, and no
code writes the legacy document any more, so nothing the user already has is
lost and nothing is rewritten behind their back. ``""`` (cleared) is distinct
from "never written", so clearing sick-until is not undone by a stale legacy
value.
"""

SICK_UNTIL_KEY = "gym_sick_until.json"
BACKFILLS_KEY = "gym_backfills.json"
BLOCKS_FILENAME = "gym_blocks.json"
LEGACY_DOC = "gym_state.json"


def _legacy(state):
    return state.load_json(state.logs_path(LEGACY_DOC), default={}, require_type=dict)


def sick_until(state):
    """ISO date he is sick until, or "" if not set."""
    stored = state.load_json(state.logs_path(SICK_UNTIL_KEY), default=None, require_type=str)
    if stored is None:
        stored = _legacy(state).get("sick_until")
    return stored or ""


def save_sick_until(state, date_str):
    """Writes ONLY the sick-until key. "" clears it."""
    state.save_json_atomic(state.logs_path(SICK_UNTIL_KEY), date_str or "")


def backfills(state):
    """{FlowSavvy item id: ISO date it was logged} for manual-gym receipts."""
    stored = state.load_json(state.logs_path(BACKFILLS_KEY), default=None, require_type=dict)
    if stored is None:
        stored = _legacy(state).get("logged_backfills")
    return dict(stored) if isinstance(stored, dict) else {}


def save_backfills(state, logged):
    """Writes ONLY the backfills key."""
    state.save_json_atomic(state.logs_path(BACKFILLS_KEY), dict(logged))


def blocks(state, today):
    """Future-or-today "no gym" dates, sorted. `today` is a date."""
    dates = state.load_json(state.logs_path(BLOCKS_FILENAME), default=[])
    return sorted(d for d in dates if d >= today.isoformat())


def save_blocks(state, dates, today):
    pruned = sorted({d for d in dates if d >= today.isoformat()})
    state.save_json_atomic(state.logs_path(BLOCKS_FILENAME), pruned)
