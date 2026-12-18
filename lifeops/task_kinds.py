"""What kind of routine a completed FlowSavvy task was, for history logging. Pure.

Gym is identified by `gym_blocks.is_gym_session` (LifeOps' own marker, or a strict
legacy title). The other kinds are legacy title phrases with no marker to key
on; they match whole words only, in this one table, so "Laundry detergent
refill" is the only kind of near miss left and "Studio" no longer matches inside
another word.
"""
import re

from . import attendance, gym_blocks

# (phrase, history action), in priority order.
_LEGACY_PHRASES = (
    ("laundry", "laundry"), ("clean room", "clean_room"),
    ("clean bathroom", "clean_bathroom"), ("tidy car", "tidy_car"),
    ("car wash", "car_wash"), ("oil change", "oil"),
    ("meal prep", "meal"), ("groceries", "groceries"),
    ("studio", "studio"),
)
_LEGACY_PATTERNS = tuple((re.compile(rf"\b{re.escape(p)}\b"), action)
                         for p, action in _LEGACY_PHRASES)
# Coursework created by the (removed) Canvas sync, still present in history/lists: "M07: ... [AS.470.703.81.SU26]"
_COURSE_TITLE = re.compile(r"^m\d{2}\b")


def kind_of(title, notes=None):
    """History action for a completed task, or None if it is not a tracked
    routine. Partner/friend hangouts depend on config and are decided by the
    caller before this."""
    if gym_blocks.is_gym_session({"title": title, "notes": notes}):
        return attendance.ATTENDED
    t = (title or "").lower()
    for pattern, action in _LEGACY_PATTERNS:
        if pattern.search(t):
            return action
    if _COURSE_TITLE.match(t) or "[as." in t:
        return "course"
    return None
