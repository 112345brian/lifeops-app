"""The Canvas engine returns domain types; the FlowSavvy wire shape is built by
the adapter (lifeops/domains/canvas_wire.py)."""
import datetime, os, re

import pytest

from lifeops.domains import canvas as canvas_domain
from lifeops.domains import canvas_wire
from lifeops.engines import canvas_engine
from lifeops.engines.canvas_tasks import PlannedTask

from tests.test_canvas_sync import COURSE, COURSE_ID, NOW, FakeCanvas, FakeFS, FakeLLM, _write_state

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def _sync(history, state, notifier, modules, assignments):
    _write_state(state, synced_modules=[], task_titles=[])
    fs = FakeFS(course_tasks=[])
    canvas_domain._canvas_sync(FakeCanvas(modules, assignments), lambda s: s, canvas_engine, FakeLLM(), fs,
                               NOW, COURSE, history=history, state=state, notifier=notifier, touch=lambda: None)
    return fs


def test_the_wire_kwargs_a_paper_sync_sends_to_flowsavvy(history, state, notifier):
    """Pins the exact create_task() payload so the wire shape cannot drift."""
    fs = _sync(history, state, notifier,
               [{"id": 100, "name": "Module 4", "unlock_at": "2026-06-20T00:00:00Z",
                 "items": [{"type": "Assignment", "content_id": 9}]}],
               [{"id": 9, "name": "Case Study/Evaluation Paper", "due_at": "2026-07-20T23:59:59Z"}])
    outline, draft, revise = fs.created
    assert set(outline) == {"listId", "schedulingHoursId", "isAutoScheduled", "title", "durationMinutes",
                            "minLengthMinutes", "dueDateTime", "canBeStartedAt", "priority", "notes"}
    assert outline["listId"] == "list-course" and outline["isAutoScheduled"] is True
    assert outline["title"] == "Case Study/Evaluation Paper — Outline & Notes"
    assert (outline["durationMinutes"], outline["minLengthMinutes"]) == (45, 45)
    assert outline["dueDateTime"] == "2026-07-13T23:59:00"
    assert outline["canBeStartedAt"] == "2026-07-18T08:00:00"   # max(unlock, readings_due)
    assert outline["priority"] == "normal"
    assert outline["notes"].startswith("Module: M04") and "[canvas-ref: assignment:9" in outline["notes"]
    assert draft["blockedByIds"] == ["new-1"] and revise["blockedByIds"] == ["new-2"]
    assert revise["dueDateTime"] == "2026-07-20T23:59:00"
    for kw in fs.created:                       # no engine-private field reaches FlowSavvy
        assert not [k for k in kw if k.startswith("_")], kw


def test_an_assignment_without_a_due_date_sends_no_due_field(history, state, notifier):
    fs = _sync(history, state, notifier,
               [{"id": 100, "name": "Module 4", "unlock_at": "2026-06-20T00:00:00Z",
                 "items": [{"type": "Assignment", "content_id": 9}]}],
               [{"id": 9, "name": "Case Study/Evaluation Paper"}])
    (only,) = fs.created
    assert "dueDateTime" not in only and only["canBeStartedAt"] == "2026-07-08T08:00:00"   # readings_due floor: today (late sync)


# ── the engine speaks domain types ──────────────────────────────────────────

D = datetime.date
TASK = PlannedTask(title="T", duration_minutes=60, min_length_minutes=45, can_start=D(2026, 7, 1),
                   priority="high", notes="n", due=D(2026, 7, 9))


def test_plan_returns_planned_tasks_with_dates_not_timestamps():
    mod = {"module_num": 4, "unlock_date": D(2026, 7, 1),
           "assignments": [{"id": 9, "name": "Case Study Paper", "due_at": "2026-07-20T23:59:59Z"}],
           "readings": [{"author": "A, B.", "title": "Some Article", "type": "article"}]}
    creates = canvas_engine.plan([mod], set(), D(2026, 7, 8))["creates"]
    assert creates and all(isinstance(t, PlannedTask) for t in creates)
    assert all(isinstance(t.can_start, D) and (t.due is None or isinstance(t.due, D)) for t in creates)
    assert {t.module_num for t in creates} == {4}


def test_planned_tasks_are_immutable():
    with pytest.raises(Exception):
        TASK.title = "other"


def test_the_engine_modules_do_not_speak_flowsavvy():
    forbidden = re.compile(r"durationMinutes|minLengthMinutes|dueDateTime|canBeStartedAt|T23:59:00|T08:00:00|"
                           r"blockedByIds|schedulingHoursId|isAutoScheduled")
    for name in ("canvas_engine.py", "canvas_tasks.py", "canvas_dedup.py"):
        text = open(os.path.join(REPO, "lifeops", "engines", name), encoding="utf-8").read()
        assert not forbidden.search(text), (name, forbidden.search(text).group())


def test_only_the_wire_adapter_spells_the_canvas_timestamps():
    files = [os.path.join(REPO, "lifeops", "domains", "canvas.py")] + [
        os.path.join(REPO, "lifeops", "engines", n) for n in os.listdir(os.path.join(REPO, "lifeops", "engines"))
        if n.startswith("canvas_") and n.endswith(".py")]
    hits = [os.path.basename(f) for f in files if re.search(r"T23:59:00|T08:00:00", open(f, encoding="utf-8").read())]
    assert not hits, hits


# ── the adapter ─────────────────────────────────────────────────────────────

def test_create_kwargs_wire_shape_and_key_order():
    kw = canvas_wire.create_kwargs(TASK, notes="final notes", list_id="L", scheduling_hours_id="S", blocked_by_id="B")
    assert kw == {"listId": "L", "schedulingHoursId": "S", "isAutoScheduled": True, "title": "T",
                  "durationMinutes": 60, "minLengthMinutes": 45, "dueDateTime": "2026-07-09T23:59:00",
                  "canBeStartedAt": "2026-07-01T08:00:00", "priority": "high", "notes": "final notes",
                  "blockedByIds": ["B"]}
    assert list(kw)[:3] == ["listId", "schedulingHoursId", "isAutoScheduled"]


def test_create_kwargs_omits_due_and_dependency_when_absent():
    import dataclasses
    kw = canvas_wire.create_kwargs(dataclasses.replace(TASK, due=None), notes="n", list_id="L",
                                   scheduling_hours_id="S")
    assert "dueDateTime" not in kw and "blockedByIds" not in kw


def test_the_notes_argument_wins_over_the_planners_notes():
    kw = canvas_wire.create_kwargs(TASK, notes="stamped", list_id="L", scheduling_hours_id="S")
    assert kw["notes"] == "stamped"


def test_update_helpers():
    assert canvas_wire.phase_update_kwargs(TASK, notes="x") == {
        "title": "T", "durationMinutes": 60, "minLengthMinutes": 45, "notes": "x"}
    assert canvas_wire.due_update_kwargs("2026-07-20") == {"dueDateTime": "2026-07-20T23:59:00"}
    assert canvas_wire.due_update_kwargs(D(2026, 7, 20)) == {"dueDateTime": "2026-07-20T23:59:00"}
