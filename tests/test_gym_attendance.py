"""Gym attendance: how history events become sessions, and how the five
consumers (ring, engine feed, panel stats, adherence, ntfy ingest) use them.

Section 1 pins the behavior every caller relies on today; section 2 is the
Mon/Tue/nocount regression; later sections cover the model itself.
"""
import datetime

import pytest

from lifeops import adherence, attendance, config, gather, gym_log
from lifeops.engines import gym_engine
from tests.fakes import gym_input_settings

# Mon 2026-07-13, Tue 2026-07-14, Wed 2026-07-15
MON, TUE, WED = "2026-07-13", "2026-07-14", "2026-07-15"
NOW_TUE = datetime.datetime(2026, 7, 14, 21, 0)


class _EmptyFlowSavvy:
    """No tasks, no events: the plan is driven by history alone."""
    def list_items(self, **kwargs):
        return {"items": []}


# ── 1. current behavior callers depend on ───────────────────────────────────

def test_ring_counts_went_days_and_not_days_flagged_dont_count(history, state):
    for d in ("2026-07-10", "2026-07-11", "2026-07-12"):
        history.append("gym", ts=f"{d}T18:00:00")
    history.append("gym_skip", ts="2026-07-12T20:00:00", source="ntfy")   # 12th: went, don't count
    now = datetime.datetime(2026, 7, 13, 9, 0)

    ring = gather.gym_ring_now(_EmptyFlowSavvy(), now, history=history, state=state)

    assert ring["gym_last_7d"] == 2


def test_gym_input_completed_count_excludes_flagged_days_but_dates_include_them(history, state):
    history.append("gym", ts="2026-07-10T18:00:00")
    history.append("gym", ts="2026-07-11T18:00:00")
    history.append("gym_skip", ts="2026-07-11T20:00:00", source="ntfy")

    inp = gather.gym_input(_EmptyFlowSavvy(), NOW_TUE, history=history, state=state,
                              **gym_input_settings())

    assert inp["completed_count"] == 1
    assert inp["completed_dates"] == ["2026-07-10", "2026-07-11"]


def test_adherence_splits_morning_and_evening_at_11(history):
    now = datetime.datetime(2026, 7, 6, 10, 0)
    for d in ("2026-06-20", "2026-06-22", "2026-06-24"):
        history.append("gym", ts=f"{d}T10:30:00")      # 10:30 is a morning session
    assert adherence.gym(now, history=history)["morning_rate"] == 1.0
    assert adherence.gym(now, history=history)["evening_rate"] is None


def test_adherence_counts_missed_by_their_recorded_slot(history):
    now = datetime.datetime(2026, 7, 6, 10, 0)
    for d in ("2026-06-20", "2026-06-22", "2026-06-24"):
        history.append("gym", ts=f"{d}T19:30:00")
    history.append("gym_missed", ts="2026-06-21T19:00:00", meta={"slot": "evening"})
    assert adherence.gym(now, history=history)["evening_rate"] == pytest.approx(0.75)


# ── 2. the Mon/Tue/nocount bug ──────────────────────────────────────────────

def test_nocount_only_day_stops_engine_booking_a_third_straight_day(history, state):
    """Trained Mon and Tue; Tue was flagged nocount and the FlowSavvy task was
    never checked off, so Tue has ONLY a gym_skip row. Tue is still a day he
    trained, so Wednesday would be a third straight day (max_consecutive=2)."""
    history.append("gym", ts=f"{MON}T18:00:00", source="ntfy")
    history.append("gym_skip", ts=f"{TUE}T19:00:00", source="ntfy")     # nocount only

    inp = gather.gym_input(_EmptyFlowSavvy(), NOW_TUE, history=history, state=state,
                              **gym_input_settings())
    out = gym_engine.plan(inp)

    assert TUE in inp["completed_dates"]
    booked = {a["date"] for a in out["actions"] if a["op"] == "create"}
    assert WED not in booked


# ── 3. the model ────────────────────────────────────────────────────────────

def _ev(action, ts, source="test", meta=None):
    e = {"action": action, "ts": ts, "source": source}
    if meta:
        e["meta"] = meta
    return e


def test_each_verb_has_one_meaning():
    ss = {s.date: s for s in attendance.sessions_from_events([
        _ev("gym", "2026-07-10T18:00:00"),
        _ev("gym_skip", "2026-07-11T19:00:00", source="ntfy"),
        _ev("gym_absent", "2026-07-12T12:00:00", source="ui"),
        _ev("gym_missed", "2026-07-13T19:00:00", source="cleanup", meta={"slot": "evening"}),
    ])}
    assert (ss["2026-07-10"].trained, ss["2026-07-10"].counts) == (True, True)
    assert (ss["2026-07-11"].trained, ss["2026-07-11"].counts) == (True, False)   # went, don't count
    assert (ss["2026-07-12"].trained, ss["2026-07-12"].counts) == (False, False)  # didn't go
    assert ss["2026-07-13"].missed and not ss["2026-07-13"].trained
    assert ss["2026-07-13"].slot == "evening"


def test_went_and_flagged_same_day_trained_but_does_not_count():
    (s,) = attendance.sessions_from_events([_ev("gym", "2026-07-10T18:00:00"),
                                            _ev("gym_skip", "2026-07-10T20:00:00", source="ntfy")])
    assert (s.trained, s.counts) == (True, False)


def test_legacy_ui_didnt_go_row_is_read_as_absent_not_trained():
    """Before gym_absent existed the calendar stored "didn't go" as gym_skip,
    source=ui, stamped T12:00:00 with no meta. Those stored rows must not be
    reinterpreted as 'went, don't count'."""
    (legacy,) = attendance.sessions_from_events([_ev("gym_skip", "2026-07-10T12:00:00", source="ui")])
    assert (legacy.trained, legacy.counts) == (False, False)
    # ...but a real nocount tap (ui, but carries meta / a real time) is trained
    (tap,) = attendance.sessions_from_events([_ev("gym_skip", "2026-07-10T21:14:05", source="ui")])
    assert tap.trained
    (tap2,) = attendance.sessions_from_events(
        [_ev("gym_skip", "2026-07-10T12:00:00", source="ui", meta={"counts": False})])
    assert tap2.trained


def test_unknown_and_malformed_events_are_ignored():
    assert attendance.sessions_from_events([_ev("laundry", "2026-07-10T18:00:00"),
                                            {"action": "gym", "ts": ""},
                                            {"action": "gym"}, {}]) == []


def test_tally_counts_only_counted_days_in_the_window():
    sessions = attendance.sessions_from_events([
        _ev("gym", "2026-07-07T18:00:00"), _ev("gym", "2026-07-08T18:00:00"),
        _ev("gym_skip", "2026-07-09T18:00:00"), _ev("gym", "2026-07-20T18:00:00")])
    assert attendance.tally(sessions, "2026-07-07", "2026-07-13") == 2
    assert attendance.trained_dates(sessions, "2026-07-07", "2026-07-13") == {
        "2026-07-07", "2026-07-08", "2026-07-09"}


def test_morning_cutoff_is_shared_between_panel_stats_and_adherence(history):
    assert attendance.slot_for_hour(10) == "morning"
    assert attendance.slot_for_hour(11) == "evening"      # the boundary: 11:00 is evening
    now = datetime.datetime(2026, 7, 14, 21, 0)
    for d, hh in (("2026-07-10", 10), ("2026-07-11", 11), ("2026-07-12", 11)):
        history.append("gym", ts=f"{d}T{hh:02d}:30:00")
    stats = attendance.gym_stats(gym_log.sessions(history), now.date())
    assert (stats["morning"], stats["evening"]) == (1, 2)
    adh = adherence.gym(now, history=history)
    assert adh["evening_rate"] is None and adh["done"] == 3   # 2 evening samples < MIN_SAMPLES


def test_gym_stats_matches_old_panel_numbers(history):
    history.append("gym", ts="2026-07-13T07:00:00")       # Mon this week, morning
    history.append("gym", ts="2026-07-10T19:00:00")       # last week, evening
    history.append("gym_skip", ts="2026-07-10T21:00:00")  # ...flagged: not counted
    history.append("gym", ts="2026-05-01T19:00:00")       # outside 4 weeks
    stats = attendance.gym_stats(gym_log.sessions(history), datetime.date(2026, 7, 14))
    assert stats == {"total_4w": 1, "morning": 1, "evening": 0, "this_week": 1}


def test_ntfy_nocount_is_ingested_as_a_trained_uncounted_session(history, state, local_kv):
    from lifeops import runner
    from tests.fakes import FakeNtfy
    ntfy = FakeNtfy([{"id": "m1", "time": 1784070000, "message": "gym-nocount"}])
    runner.ingest(_EmptyFlowSavvy(), NOW_TUE, history=history, state=state, local_kv=local_kv, ntfy=ntfy,
                  social=config.load_social_settings({}))
    (s,) = gym_log.sessions(history)
    assert (s.trained, s.counts) == (True, False)
    assert [e["action"] for e in history.events()] == ["gym_skip"]    # on-disk verb unchanged


def test_logging_helpers_write_the_documented_verbs(history):
    gym_log.log_went(history, "2026-07-10")
    gym_log.log_uncounted(history, datetime.datetime(2026, 7, 11, 12, 0, 0))
    gym_log.mark_absent(history, "2026-07-12")
    by_day = {s.date: s for s in gym_log.sessions(history)}
    assert by_day["2026-07-10"].counts
    # a nocount tapped at exactly 12:00:00 must not be mistaken for a legacy "didn't go"
    assert by_day["2026-07-11"].trained and not by_day["2026-07-11"].counts
    assert not by_day["2026-07-12"].trained
    assert [e["action"] for e in history.events()] == ["gym", "gym_skip", "gym_absent"]
