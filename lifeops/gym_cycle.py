"""The home calendar's click-to-cycle state machine for one gym cell. Pure:
`today` is a parameter, never read from a clock.

    past or today:  blank -> went -> didn't go -> blank
    today / future: blank -> don't schedule (everything) -> blank

A cell that is already blocked always unblocks first, regardless of date.
"""

UNBLOCK = "unblock"
BLOCK = "block"
MARK_WENT = "mark_went"
MARK_ABSENT = "mark_absent"
CLEAR = "clear"


def next_step(date, today, *, blocked, session):
    """What one click on the cell for `date` (a date) should do.

    `blocked`: ISO dates currently marked don't-schedule (today or later).
    `session`: that date's ``GymSession``, or None if nothing is logged."""
    if date.isoformat() in blocked:
        return UNBLOCK
    if date > today:
        return BLOCK
    if session is not None and session.trained:
        return MARK_ABSENT
    if session is not None and not session.missed:
        return CLEAR          # an explicit "didn't go" mark
    return MARK_WENT
