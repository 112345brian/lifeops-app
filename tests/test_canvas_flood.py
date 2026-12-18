"""runner._canvas_sync — flood guard.

A healthy incremental sync creates a handful of tasks; a state-loss re-sync
tries to create the whole course (~59). The guard HOLDS when a run would create
more than _CANVAS_FLOOD_MAX, writing a pending file + alert instead of flooding,
and only proceeds once approved (flood_ack).
"""
import datetime, os
import pytest

from lifeops.settings import CanvasCourse
from lifeops import runner
from lifeops.domains import canvas as canvas_domain
from lifeops.engines import canvas_engine

NOW = datetime.datetime(2026, 7, 8, 9, 0, 0)
COURSE_ID = "test-course"
COURSE = CanvasCourse(COURSE_ID, "list-course", "sh-course")


def _strip_html(s):
    return s or ""


class _FakeCanvas:
    def __init__(self, n_readings):
        self._n = n_readings

    def modules(self, course_id=None):
        return [{"id": 9, "name": "Module 9", "unlock_at": "2026-01-01T00:00:00Z",
                 "items": [{"type": "Page", "title": "Readings", "page_url": "rp"}]}]

    def assignments(self, course_id=None):
        return []

    def page(self, slug, course_id=None):
        return {"body": "x"}

    def announcements(self, since_date=None, course_id=None):
        return []


class _FakeLLM:
    def __init__(self, n):
        self._n = n

    def extract_readings(self, text, module_num):
        # n genuinely distinct readings (unrelated words) so none collapse under
        # the 0.93 similarity dedup — we want the raw count to reach the guard
        auth = ["Alvarez", "Bennett", "Chen", "Diaz", "Ellis", "Ford", "Gupta",
                "Hughes", "Ito", "Jones", "Kim", "Lopez", "Mata", "Novak"]
        topic = ["Rivers", "Mountains", "Deserts", "Oceans", "Forests", "Glaciers",
                 "Volcanoes", "Prairies", "Canyons", "Coral Reefs", "Tundra",
                 "Wetlands", "Savannahs", "Estuaries"]
        return [{"author": auth[i], "title": topic[i], "type": "article"}
                for i in range(self._n)]


class _FakeFS:
    def __init__(self):
        self.created = []

    def list_items(self, itemType=None, listId=None, completed=False, query=None, **k):
        return {"items": []}

    def create_task(self, **kwargs):
        self.created.append(kwargs)
        return {"id": f"new{len(self.created)}"}

    def update_task(self, *a, **k):
        return {}


@pytest.fixture
def sandbox(tmp_path, notifier):
    os.makedirs(os.path.join(str(tmp_path), "private", "logs"), exist_ok=True)
    return tmp_path, notifier.keys


def _sp(state):
    return state.logs_path("canvas_state.json")


def _course_state(state):
    """This course's bucket, unwrapped from the top-level {"courses": {...}}."""
    st = state.load_json(_sp(state)) or {}
    return st.get("courses", {}).get(COURSE_ID, {})


def _pending(state):
    """This course's held-sync receipt, unwrapped from the top-level
    {course_id: {...}} pending file."""
    p = state.load_json(state.logs_path("canvas_pending.json"))
    return (p or {}).get(COURSE_ID)


def _run(fs, n_readings, history, state, notifier):
    state.save_json_atomic(_sp(state), {"courses": {COURSE_ID: {"synced_modules": [], "task_titles": []}}})
    canvas_domain._canvas_sync(_FakeCanvas(n_readings), _strip_html, canvas_engine,
                        _FakeLLM(n_readings), fs, NOW, COURSE, history=history, state=state, notifier=notifier, touch=lambda: None)


def test_big_run_is_held_not_flooded(sandbox, history, state, notifier):
    tmp, alerts = sandbox
    fs = _FakeFS()
    _run(fs, 12, history, state, notifier)                                   # 12 > _CANVAS_FLOOD_MAX (8)
    assert fs.created == []                             # nothing created
    p = _pending(state)
    assert p and p["count"] == 12                       # held, with a pending receipt
    assert any(k.startswith("canvas:flood:") for k in alerts)
    # state NOT advanced — module 9 must not be marked synced while held
    assert 9 not in _course_state(state).get("synced_modules", [])


def test_small_run_creates_normally(sandbox, history, state, notifier):
    tmp, alerts = sandbox
    fs = _FakeFS()
    _run(fs, 3, history, state, notifier)                                    # 3 <= 8
    assert len(fs.created) == 3
    assert _pending(state) is None
    assert not any(k.startswith("canvas:flood:") for k in alerts)


class _FakeDriftingLLM:
    """Like _FakeLLM but returns DIFFERENT readings on every call, simulating
    extract_readings' real non-determinism -- used to prove a held run's
    cache survives so a second held run (e.g. someone re-triggering sync
    while still deciding whether to approve) reuses the first run's output
    instead of drifting."""
    def __init__(self, n):
        self._n = n
        self.calls = 0

    def extract_readings(self, text, module_num):
        self.calls += 1
        return [{"author": f"Author{self.calls}", "title": f"Topic{i}-v{self.calls}",
                 "type": "article"} for i in range(self._n)]


def test_held_run_persists_cache_so_a_retry_does_not_drift(sandbox, state, history, notifier):
    tmp, alerts = sandbox
    fs = _FakeFS()
    llm = _FakeDriftingLLM(12)                          # 12 > _CANVAS_FLOOD_MAX (8)
    state.save_json_atomic(_sp(state), {"courses": {COURSE_ID: {"synced_modules": [], "task_titles": []}}})
    canvas_domain._canvas_sync(_FakeCanvas(12), _strip_html, canvas_engine, llm, fs, NOW, COURSE, history=history, state=state, notifier=notifier, touch=lambda: None)
    first_titles = _pending(state)["titles"]
    assert llm.calls == 1
    # the readings cache must have been persisted despite the early return
    st = _course_state(state)
    assert st.get("readings"), "held run must still save its LLM cache to state"

    # re-run while still held (unchanged content) -- must reuse the cache,
    # not call the drifting LLM again and produce different titles
    canvas_domain._canvas_sync(_FakeCanvas(12), _strip_html, canvas_engine, llm, fs, NOW, COURSE, history=history, state=state, notifier=notifier, touch=lambda: None)
    assert llm.calls == 1, "a held re-sync of unchanged content must not re-invoke the LLM"
    second_titles = _pending(state)["titles"]
    assert second_titles == first_titles, "pending preview must stay stable across held retries"
    assert fs.created == []


def test_approved_run_bypasses_guard_and_clears_pending(sandbox, state, history, notifier):
    tmp, alerts = sandbox
    fs = _FakeFS()
    # a stale pending file + a same-day ack (what the panel's approve writes)
    state.save_json_atomic(state.logs_path("canvas_pending.json"), {COURSE_ID: {"count": 12}})
    state.save_json_atomic(_sp(state), {"courses": {COURSE_ID: {
        "synced_modules": [], "task_titles": [], "flood_ack": NOW.date().isoformat()}}})
    canvas_domain._canvas_sync(_FakeCanvas(12), _strip_html, canvas_engine,
                        _FakeLLM(12), fs, NOW, COURSE, history=history, state=state, notifier=notifier, touch=lambda: None)
    assert len(fs.created) == 12                        # bypassed → created
    assert _pending(state) is None                        # pending cleared
    st = _course_state(state)
    assert "flood_ack" not in st                        # one-shot ack consumed
    assert 9 in st.get("synced_modules", [])
