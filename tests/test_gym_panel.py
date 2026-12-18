"""The gym panel's decisions (cycle state machine, blocking) are pure /
application-level and take `today`/`now` as parameters; the routers only
translate HTTP. Also: the calendar's "didn't go" is explicitly absent, not a
verb that elsewhere means "went"."""
import ast, datetime, os

import pytest
from fastapi.testclient import TestClient

from lifeops import attendance, config, gym_cycle, gym_log, gym_state, web
from lifeops.domains import gym_panel
from lifeops.lock import RunLock
from lifeops.routers import core

TODAY = datetime.date(2026, 7, 14)
NOW = datetime.datetime(2026, 7, 14, 21, 0)
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def _session(trained, missed=False):
    return attendance.GymSession(date="2026-07-12", trained=trained, counts=trained,
                                 ts="2026-07-12T12:00:00", missed=missed)


# ── the pure state machine ─────────────────────────────────────────────────

def test_cycle_for_a_past_day_is_blank_went_absent_blank():
    past = datetime.date(2026, 7, 12)
    step = lambda session: gym_cycle.next_step(past, TODAY, blocked=set(), session=session)
    assert step(None) == gym_cycle.MARK_WENT
    assert step(_session(trained=True)) == gym_cycle.MARK_ABSENT
    assert step(_session(trained=False)) == gym_cycle.CLEAR


def test_a_lapsed_block_marker_reads_as_blank_so_the_next_tap_logs_went():
    past = datetime.date(2026, 7, 12)
    assert gym_cycle.next_step(past, TODAY, blocked=set(),
                               session=_session(trained=False, missed=True)) == gym_cycle.MARK_WENT


def test_cycle_for_future_and_blocked_days():
    fut = datetime.date(2026, 7, 20)
    assert gym_cycle.next_step(fut, TODAY, blocked=set(), session=None) == gym_cycle.BLOCK
    assert gym_cycle.next_step(fut, TODAY, blocked={"2026-07-20"}, session=None) == gym_cycle.UNBLOCK
    # today is NOT future: it logs attendance, and unblocks if blocked
    assert gym_cycle.next_step(TODAY, TODAY, blocked=set(), session=None) == gym_cycle.MARK_WENT
    assert gym_cycle.next_step(TODAY, TODAY, blocked={"2026-07-14"}, session=None) == gym_cycle.UNBLOCK


def test_the_clock_decides_not_the_system_date():
    d = datetime.date(2026, 7, 20)
    assert gym_cycle.next_step(d, datetime.date(2026, 7, 10), blocked=set(), session=None) == gym_cycle.BLOCK
    assert gym_cycle.next_step(d, datetime.date(2026, 7, 25), blocked=set(), session=None) == gym_cycle.MARK_WENT


# ── the application function ───────────────────────────────────────────────

def _cycle(date, history, state, today=TODAY):
    return gym_panel.cycle_date(date, today, history=history, state=state,
                                new_flowsavvy=lambda: pytest.fail("no calendar configured"),
                                block_cal="")


def test_cycling_a_past_day_walks_went_absent_blank_and_stores_clear_verbs(history, state):
    day = datetime.date(2026, 7, 12)
    _cycle(day, history, state)
    assert [e["action"] for e in history.events()] == ["gym"]
    _cycle(day, history, state)
    assert [e["action"] for e in history.events()] == ["gym_absent"]
    (s,) = gym_log.sessions(history)
    assert not s.trained
    _cycle(day, history, state)
    assert history.events() == []


def test_cycling_a_flagged_day_goes_to_absent_and_removes_the_flag(history, state):
    gym_log.log_uncounted(history, datetime.datetime(2026, 7, 12, 20, 15))
    _cycle(datetime.date(2026, 7, 12), history, state)
    assert [e["action"] for e in history.events()] == ["gym_absent"]


def test_a_legacy_didnt_go_row_clears_on_the_next_tap(history, state):
    history.append("gym_skip", ts="2026-07-12T12:00:00", source="ui")     # old storage of "didn't go"
    _cycle(datetime.date(2026, 7, 12), history, state)
    assert history.events() == []


def test_cycling_a_future_day_blocks_then_unblocks_both_stores(history, state):
    day = datetime.date(2026, 7, 20)
    _cycle(day, history, state)
    assert "2026-07-20" in gym_state.blocks(state, TODAY)
    assert [b["date"] for b in gym_panel.sched_blocks(state, TODAY)] == ["2026-07-20"]
    _cycle(day, history, state)
    assert gym_state.blocks(state, TODAY) == [] and gym_panel.sched_blocks(state, TODAY) == []
    assert history.events() == []


def test_block_day_with_a_calendar_creates_and_unblock_deletes_the_busy_event(state):
    calls = []

    class _FS:
        def create_event(self, **kw):
            calls.append(("create", kw["startDateTime"]))
            return {"id": "ev9"}
        def delete_item(self, iid):
            calls.append(("delete", iid))
        def recalculate(self):
            calls.append(("recalc",))

    assert gym_panel.block_day("2026-07-20", TODAY, state=state, new_flowsavvy=_FS, block_cal="cal") == ""
    assert gym_panel.sched_blocks(state, TODAY)[0]["event_id"] == "ev9"
    assert gym_panel.unblock_day("2026-07-20", TODAY, state=state, new_flowsavvy=_FS, block_cal="cal") == ""
    assert calls == [("create", "2026-07-20T07:00:00"), ("recalc",), ("delete", "ev9"), ("recalc",)]


def test_block_day_reports_a_failed_busy_event_but_still_blocks_gym(state):
    class _Broken:
        def create_event(self, **kw):
            raise RuntimeError("boom")
    warn = gym_panel.block_day("2026-07-20", TODAY, state=state, new_flowsavvy=_Broken, block_cal="cal")
    assert "FlowSavvy busy event failed" in warn
    assert gym_state.blocks(state, TODAY) == ["2026-07-20"]


def test_blocks_in_the_past_relative_to_today_are_pruned(state):
    gym_state.save_blocks(state, ["2026-07-01", "2026-07-20"], TODAY)
    assert gym_state.blocks(state, TODAY) == ["2026-07-20"]


def test_unblocking_a_day_that_was_never_blocked_is_safe(state):
    assert gym_panel.unblock_day("2026-07-20", TODAY, state=state,
                                 new_flowsavvy=lambda: pytest.fail("no calendar"), block_cal="") == ""


# ── through HTTP, on an injected clock ─────────────────────────────────────

@pytest.fixture
def client(app_factory, ran_domains):
    c = TestClient(app_factory(clock=lambda: NOW), follow_redirects=False)
    c.ran = ran_domains
    return c


def test_cycle_route_uses_the_injected_clock(client, history, state):
    # relative to the app's clock (2026-07-14) this date is the past, whatever today really is
    r = client.post("/gym/cycle-date", data={"date": "2026-07-13"})
    assert r.status_code == 303
    assert [e["action"] for e in history.events()] == ["gym"]
    assert client.ran == ["gym"]
    # ...and 2026-07-20 is the future: it blocks instead of logging
    client.post("/gym/cycle-date", data={"date": "2026-07-20"})
    assert gym_state.blocks(state, TODAY) == ["2026-07-20"]
    assert [e["action"] for e in history.events()] == ["gym"]


def test_cycle_route_rejects_a_bad_date_without_side_effects(client, history):
    r = client.post("/gym/cycle-date", data={"date": "nope"})
    assert r.status_code == 303 and "invalid" in r.headers["location"]
    assert history.events() == [] and client.ran == []


def test_api_status_stats_use_the_injected_clock(client, history):
    history.append("gym", ts="2026-07-13T07:00:00")
    stats = client.get("/api/status").json()["gym_stats"]
    assert stats == {"total_4w": 1, "morning": 1, "evening": 0, "this_week": 1}


def test_home_calendar_marks_trained_absent_and_blocked_days(client, history, state):
    gym_log.log_went(history, "2026-07-13")
    gym_log.mark_absent(history, "2026-07-12")
    gym_state.save_blocks(state, ["2026-07-18"], TODAY)       # inside the 2-week grid
    html = client.get("/").text
    assert 'cal-day cal-day-went' in html and 'cal-day cal-day-absent' in html
    assert 'cal-day cal-day-blocked' in html
    assert 'cal-day-skip' not in html


def test_nocount_route_logs_a_trained_uncounted_day_at_the_injected_time(client, history):
    client.post("/gym-nocount")
    (e,) = history.events()
    assert e["action"] == "gym_skip" and e["ts"] == "2026-07-14T21:00:00"
    (s,) = gym_log.sessions(history)
    assert (s.trained, s.counts) == (True, False)


# ── controllers don't read the clock or hold the rules ─────────────────────

def _calls(path):
    tree = ast.parse(open(os.path.join(REPO, path), encoding="utf-8").read())
    return {(n.func.value.attr if isinstance(n.func.value, ast.Attribute) else getattr(n.func.value, "id", ""),
             n.func.attr) for n in ast.walk(tree)
            if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute)}


@pytest.mark.parametrize("path", ["lifeops/routers/gym.py", "lifeops/domains/gym_panel.py",
                                  "lifeops/gym_cycle.py", "lifeops/gym_state.py", "lifeops/attendance.py",
                                  "lifeops/gym_log.py"])
def test_gym_panel_code_never_reads_the_system_clock(path):
    assert not {c for c in _calls(path) if c[1] in ("today", "now", "utcnow")}, path


def test_gym_controllers_hold_no_gym_rules():
    """The cycle decision, FlowSavvy side effects and gym state writes are in
    domains/gym_panel + gym_cycle; routers/gym.py only calls them."""
    src = open(os.path.join(REPO, "lifeops/routers/gym.py"), encoding="utf-8").read()
    for forbidden in ("history.remove_day", "history.append", "state.save_json_atomic",
                      "FlowSavvy()", "create_event", "gym_cycle.next_step"):
        assert forbidden not in src
