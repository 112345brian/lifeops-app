import datetime

from lifeops import risk_tracking

NOW = datetime.datetime(2026, 7, 14, 8, 0, 0)  # Tuesday


def test_new_item_is_surfaced_with_concrete_phrase(state):
    items = [{"title": "M08 Paper", "due_iso": "2026-07-16T17:00:00"}]

    out = risk_tracking.newly_at_risk(items, NOW, state=state)

    assert len(out) == 1
    assert out[0]["title"] == "M08 Paper"
    assert out[0]["phrase"] == 'Finish "M08 Paper" by Thursday 5:00pm'


def test_already_surfaced_item_is_not_repeated(state):
    items = [{"title": "M08 Paper", "due_iso": "2026-07-16T17:00:00"}]

    risk_tracking.newly_at_risk(items, NOW, state=state)
    out = risk_tracking.newly_at_risk(items, NOW + datetime.timedelta(days=1), state=state)

    assert out == []


def test_same_title_different_due_date_is_surfaced_again(state):
    """A rescheduled deadline is a genuinely new fact worth mentioning
    again, even if the title is unchanged."""
    risk_tracking.newly_at_risk([{"title": "M08 Paper", "due_iso": "2026-07-16T17:00:00"}], NOW, state=state)

    out = risk_tracking.newly_at_risk(
        [{"title": "M08 Paper", "due_iso": "2026-07-20T17:00:00"}], NOW + datetime.timedelta(days=1), state=state)

    assert len(out) == 1


def test_same_title_same_date_different_time_is_surfaced_again(state):
    """The displayed phrase includes the due time, so a same-day reschedule is
    a new actionable fact and must not be suppressed by a date-only key."""
    risk_tracking.newly_at_risk([{"title": "M08 Paper", "due_iso": "2026-07-16T09:00:00"}], NOW, state=state)

    out = risk_tracking.newly_at_risk(
        [{"title": "M08 Paper", "due_iso": "2026-07-16T17:00:00"}], NOW + datetime.timedelta(days=1), state=state)

    assert len(out) == 1
    assert out[0]["phrase"] == 'Finish "M08 Paper" by Thursday 5:00pm'


def test_items_missing_title_or_due_are_skipped(state):
    items = [{"title": "", "due_iso": "2026-07-16T17:00:00"}, {"title": "X", "due_iso": None}]

    assert risk_tracking.newly_at_risk(items, NOW, state=state) == []


def test_malformed_due_iso_is_skipped_not_crashed(state):
    items = [{"title": "X", "due_iso": "not-a-date"}]

    assert risk_tracking.newly_at_risk(items, NOW, state=state) == []


def test_stale_records_are_pruned_and_can_resurface(state):
    due = "2026-07-15T09:00:00"  # 1 day out from NOW -- not stale yet at NOW
    risk_tracking.newly_at_risk([{"title": "Old Task", "due_iso": due}], NOW, state=state)

    # 40 days later -- the due date is now well past _STALE_DAYS (30) in the past.
    out = risk_tracking.newly_at_risk(
        [{"title": "Old Task", "due_iso": due}], NOW + datetime.timedelta(days=40), state=state)

    assert len(out) == 1
