"""runner._gym_backfill — log a manually-added gym item as attendance.

Backfill a past session by dropping a gym event/task on the calendar. Hybrid
detection: a user-created (unmarked) gym item counts once its slot is past;
an explicit completed/went/✅ keyword forces it regardless of date. Logged
items are tracked in gym_state.json and pruned after ~2 weeks. The whole point
is that this runs BEFORE run_gym's cleanup, so a backfill is never deleted as a
"miss."
"""
import datetime, os
import pytest

from lifeops import gym_state
from lifeops.domains import household


NOW = datetime.datetime(2026, 7, 8, 12, 0, 0)   # Wed noon
TODAY = NOW.date().isoformat()


class _FakeFS:
    def __init__(self, events=None):
        self._events = events or []
        self.updated = []      # (id, kwargs)
        self.deleted = []      # id

    def list_items(self, itemType=None, query=None, completed=False):
        return {"items": self._events if itemType == "event" else []}

    def update_task(self, task_id, **body):
        self.updated.append((task_id, body))
        return {"id": task_id}

    def delete_item(self, item_id, **k):
        self.deleted.append(item_id)
        return {}


class _Logged:
    """What the backfill appended to the (real, empty-by-default) history, as
    [(action, {"ts", "source"})]."""
    def __init__(self, history):
        self._history = history

    def _items(self):
        return [(e["action"], {k: e[k] for k in ("ts", "source") if k in e})
                for e in self._history.events()]

    def __iter__(self):
        return iter(self._items())

    def __eq__(self, other):
        return self._items() == other

    def __contains__(self, item):
        return item in self._items()


@pytest.fixture
def sandbox(tmp_path, history):
    os.makedirs(os.path.join(str(tmp_path), "private", "logs"), exist_ok=True)
    return tmp_path, _Logged(history)


def _task(iid, title, start, end=None, notes=""):
    return {"id": iid, "itemType": "task", "title": title,
            "startDateTime": start, "endDateTime": end, "notes": notes}


def _state(state):
    # backfill receipts now live under their own key (see lifeops.gym_state)
    return {"logged_backfills": gym_state.backfills(state)}


def test_past_unmarked_gym_task_is_logged_and_marked(sandbox, history, state):
    tmp, logged = sandbox
    fs = _FakeFS()
    task = _task("g1", "Gym", "2026-07-05T10:00:00", "2026-07-05T11:00:00")
    handled = household._gym_backfill(fs, NOW, [task], history=history, state=state, touch=lambda: None)

    assert handled == {"g1"}
    assert ("gym", {"ts": "2026-07-05T10:00:00", "source": "manual"}) in logged
    # visible confirmation: renamed with ✅ … (logged)
    assert fs.updated and fs.updated[0][0] == "g1"
    assert fs.updated[0][1]["title"].startswith("✅ Gym")
    assert _state(state)["logged_backfills"]["g1"] == TODAY


def test_system_scheduled_block_is_ignored(sandbox, history, state):
    tmp, logged = sandbox
    fs = _FakeFS()
    block = _task("s1", "Gym", "2026-07-05T18:00:00", "2026-07-05T19:00:00",
                  notes="Auto-scheduled by LifeOps.")
    handled = household._gym_backfill(fs, NOW, [block], history=history, state=state, touch=lambda: None)
    assert handled == set()
    assert logged == []


def test_future_gym_without_keyword_is_left_alone(sandbox, history, state):
    tmp, logged = sandbox
    fs = _FakeFS()
    plan = _task("f1", "Gym", "2026-07-11T18:00:00", "2026-07-11T19:00:00")
    handled = household._gym_backfill(fs, NOW, [plan], history=history, state=state, touch=lambda: None)
    assert handled == set()          # a plan, not attendance
    assert logged == []


def test_future_gym_with_keyword_is_logged(sandbox, history, state):
    tmp, logged = sandbox
    fs = _FakeFS()
    # e.g. logging a session you'll do later today, or an explicit "went"
    t = _task("k1", "Gym - completed", "2026-07-11T18:00:00", "2026-07-11T19:00:00")
    handled = household._gym_backfill(fs, NOW, [t], history=history, state=state, touch=lambda: None)
    assert handled == {"k1"}
    assert any(a == "gym" for a, _ in logged)


def test_already_logged_item_is_not_relogged(sandbox, state, history):
    tmp, logged = sandbox
    state.save_json_atomic(state.logs_path("gym_state.json"),
                                 {"logged_backfills": {"g1": TODAY}})
    fs = _FakeFS()
    task = _task("g1", "✅ Gym (logged)", "2026-07-05T10:00:00", "2026-07-05T11:00:00")
    handled = household._gym_backfill(fs, NOW, [task], history=history, state=state, touch=lambda: None)
    assert handled == set()
    assert logged == []


def test_day_already_recorded_is_not_double_logged(sandbox, history, state):
    tmp, logged = sandbox
    # history already has a gym on that day (e.g. the geofence caught it)
    history.append("gym", ts="2026-07-05T08:00:00", source="geofence")
    fs = _FakeFS()
    task = _task("g1", "Gym", "2026-07-05T10:00:00", "2026-07-05T11:00:00")
    handled = household._gym_backfill(fs, NOW, [task], history=history, state=state, touch=lambda: None)
    # still handled (tracked + renamed) but NOT re-appended to history
    assert handled == {"g1"}
    assert sum(1 for a, _ in logged if a == "gym") == 1     # only the geofence entry


def test_old_logged_backfill_is_pruned_after_ttl(sandbox, state, history):
    tmp, logged = sandbox
    old = (NOW.date() - datetime.timedelta(days=15)).isoformat()
    recent = (NOW.date() - datetime.timedelta(days=3)).isoformat()
    state.save_json_atomic(state.logs_path("gym_state.json"),
                                 {"logged_backfills": {"old1": old, "keep1": recent}})
    fs = _FakeFS()
    household._gym_backfill(fs, NOW, [], history=history, state=state, touch=lambda: None)
    assert fs.deleted == ["old1"]                       # aged out → deleted
    st = _state(state)["logged_backfills"]
    assert "old1" not in st and "keep1" in st           # recent receipt kept


def test_manual_event_is_logged_without_rename(sandbox, history, state):
    tmp, logged = sandbox
    # events are fetched inside _gym_backfill; no update_event on the client
    ev = {"id": "e1", "itemType": "event", "title": "Gym",
          "startDateTime": "2026-07-06T09:00:00", "endDateTime": "2026-07-06T10:00:00",
          "notes": ""}
    fs = _FakeFS(events=[ev])
    handled = household._gym_backfill(fs, NOW, [], history=history, state=state, touch=lambda: None)
    assert handled == {"e1"}
    assert any(a == "gym" for a, _ in logged)
    assert fs.updated == []          # events are not renamed
