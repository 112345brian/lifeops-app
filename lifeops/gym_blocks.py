"""Who owns a "Gym" block on the calendar: the system or the user. Pure.

LifeOps stamps every block it creates with a marker in the notes. A block
WITHOUT the marker is one the user put there on purpose (or a past session
being backfilled), so it is "manual": the scheduling engine must leave it alone
(e.g. during a sick week) and the backfill may treat it as attendance. This is
the single definition of that rule.

It is also the single definition of "is this calendar item a gym session at
all" (`is_gym_session`). That question used to be answered by title substring
checks scattered over the runner, the household domain and gather, so a "Gym
bag repair" task was deleted as a stale gym block and logged as attendance.
"""
import re

AUTO_MARKER = "Auto-scheduled by LifeOps"
AUTO_NOTE = AUTO_MARKER + "."


def is_auto_scheduled(item):
    """True if LifeOps created this block (its notes carry the marker)."""
    return AUTO_MARKER in ((item or {}).get("notes") or "")


def is_manual(item):
    return not is_auto_scheduled(item)


# Legacy matching, for items LifeOps did not stamp: the user's own "Gym" block,
# or one renamed by the backfill ("✅ Gym (logged)"). The title must be "gym"
# plus, at most, words that describe the session itself or say it happened. Any
# other word ("Gym bag repair", "Gym membership renewal", "Wind down — early
# gym") means the item is about something else.
_SESSION_WORDS = frozenset({
    "session", "workout", "time", "day", "today", "yesterday",
    "logged", "completed", "went", "did", "it", "attended", "done",
    "leg", "legs", "arm", "arms", "chest", "back", "push", "pull", "cardio",
    "upper", "lower", "core", "run",
    "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
    "am", "pm",
})
_WORD = re.compile(r"[^\W_]+")
_CLOCK_TOKEN = re.compile(r"\d{1,2}(?:am|pm)?")


def _is_legacy_gym_title(title):
    words = _WORD.findall((title or "").lower())
    if words.count("gym") != 1:
        return False
    rest = [w for w in words if w != "gym"]
    # "gym" leads the title; a title that only ends in it ("early gym") is
    # about a different kind of item.
    return words[0] == "gym" and all(w in _SESSION_WORDS or _CLOCK_TOKEN.fullmatch(w) for w in rest)


def is_gym_session(item):
    """True if this calendar item is a gym session: one LifeOps stamped with its
    marker, or (legacy, user-made) one whose whole title is a gym title."""
    item = item or {}
    return is_auto_scheduled(item) or _is_legacy_gym_title(item.get("title"))
