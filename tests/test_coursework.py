"""Coursework goes to LifeOps, is never made twice, and never writes to FlowSavvy."""
import datetime
import sys

import pytest

from lifeops import config, coursework
from lifeops.coursework import CourseworkRouter, McpTools


class Flowsavvy:
    """Reads only: any write to a course task fails the test."""

    def __init__(self, items=(), fail=False):
        self.items, self.fail, self.other = list(items), fail, []

    def list_lists(self):
        return {"lists": [{"id": "77", "name": "Policing"}]}

    def list_items(self, **params):
        if self.fail:
            raise OSError("FlowSavvy is down")
        done = params.get("completed")
        return {"items": [i for i in self.items if done is None or bool(i.get("completed")) == done]}

    def create_task(self, **body):
        assert str(body.get("listId")) != "77", "coursework written to FlowSavvy"
        self.other.append(("create", body["title"]))
        return {"id": "9"}

    def update_task(self, task_id, **body):
        assert task_id == "chore", "coursework changed in FlowSavvy"
        self.other.append(("update", task_id))

    def complete_task(self, task_id):
        assert task_id == "chore"
        self.other.append(("complete", task_id))


class Lifeops:
    def __init__(self, tasks=(), problem=None):
        self.tasks = {t["id"]: dict(t) for t in tasks}
        self.problem, self.calls = problem, []

    def call(self, name, arguments):
        self.calls.append((name, arguments))
        if name == "list_tasks":
            answer = {"tasks": list(self.tasks.values())}
            if self.problem:
                answer["sync_problem"] = self.problem
            return answer
        if name == "add_task":
            task = {**arguments, "id": f"local:{len(self.tasks)}", "done": False}
            self.tasks[task["id"]] = task
            return task
        if name == "complete_task":
            self.tasks[arguments["id"]]["done"] = True
        else:
            self.tasks[arguments["id"]].update(arguments)
        return self.tasks[arguments["id"]]

    def made(self):
        return [args for name, args in self.calls if name == "add_task"]


def router(fs=None, ops=None):
    return CourseworkRouter(fs or Flowsavvy(), ops or Lifeops(), ["77", ""])


def ref(n):
    return f"[canvas-ref: assignment:{n}:phase:1]"


def body(**more):
    return {"listId": "77", "schedulingHoursId": "4", "isAutoScheduled": True, "title": "Draft essay",
            "durationMinutes": 90, "minLengthMinutes": 45, "dueDateTime": "2027-01-10T23:59:00",
            "canBeStartedAt": "2027-01-04T08:00:00", "priority": "high", "notes": ref(1), **more}


def test_a_course_task_is_made_in_lifeops_only():
    ops = Lifeops()
    assert router(ops=ops).create_task(**body()) == {"id": "local:0"}
    assert ops.made() == [{"title": "Draft essay", "minutes": 90, "shortest_block_minutes": 45,
                           "due": "2027-01-10 23:59", "available_from": "2027-01-04 08:00",
                           "priority": 1, "notes": ref(1), "list": "Policing"}]


def test_a_task_without_a_due_date_gives_none():
    ops = Lifeops()
    router(ops=ops).create_task(**body(dueDateTime=None, priority="normal"))
    assert "due" not in ops.made()[0] and ops.made()[0]["priority"] == 0


def test_what_either_side_holds_is_listed_once():
    fs = Flowsavvy([{"id": "1", "title": "Came over"}, {"id": "2", "title": "Only there"}])
    ops = Lifeops([{"id": "flowsavvy:1", "title": "Came over", "done": True},
                   {"id": "local:a", "title": "Made here", "list": "policing", "due": "2027-01-04 17:00",
                    "minutes": 60, "minutes_left": 20},
                   {"id": "local:b", "title": "Laundry", "list": "Home"}])
    route = router(fs, ops)
    open_ = route.list_items(itemType="task", listId="77", completed=False)["items"]
    assert [i["title"] for i in open_] == ["Made here", "Only there"]
    assert open_[0]["dueDateTime"] == "2027-01-04T17:00:00" and open_[0]["progressMinutes"] == 40
    done = route.list_items(itemType="task", listId="77", completed=True)["items"]
    assert [i["title"] for i in done] == ["Came over"]


def test_the_same_canvas_item_is_not_made_again():
    ops = Lifeops([{"id": "flowsavvy:1", "title": "Renamed since", "notes": ref(1), "list": "Elsewhere"}])
    assert router(ops=ops).create_task(**body()) == {"id": "flowsavvy:1"}
    assert ops.made() == []


def test_changes_go_to_the_copy_in_lifeops():
    fs = Flowsavvy([{"id": "1", "title": "Essay"}, {"id": "2", "title": "Only there"}])
    ops = Lifeops([{"id": "flowsavvy:1", "title": "Essay"}])
    route = router(fs, ops)
    route.list_items(itemType="task", listId="77", completed=False)
    route.update_task("1", dueDateTime="2027-02-01T23:59:00", minLengthMinutes=None)
    route.complete_task("1")
    assert ops.tasks["flowsavvy:1"]["due"] == "2027-02-01 23:59" and ops.tasks["flowsavvy:1"]["done"]
    # One that has not come over is left alone on both sides.
    assert route.update_task("2", title="x") == {} and route.complete_task("2") == {}
    assert "flowsavvy:2" not in ops.tasks


def test_waits_for_names_only_tasks_lifeops_holds():
    ops = Lifeops([{"id": "flowsavvy:5", "title": "Reading"}])
    router(ops=ops).create_task(**body(blockedByIds=["5", "6"]))
    assert ops.made()[0]["waits_for"] == ["flowsavvy:5"]


@pytest.mark.parametrize("fs, ops", [
    (Flowsavvy(fail=True), Lifeops()),
    (Flowsavvy(), Lifeops(problem="No connection")),
])
def test_after_a_failed_read_nothing_is_written(fs, ops):
    route = router(fs, ops)
    with pytest.raises(Exception):
        route.list_items(itemType="task", listId="77", completed=False)
    fs.fail, ops.problem = False, None
    with pytest.raises(RuntimeError, match="failed read"):
        route.create_task(**body())
    assert ops.made() == []


def test_everything_else_is_still_flowsavvys():
    fs = Flowsavvy([{"id": "1", "title": "Anything"}])
    ops = Lifeops()
    route = router(fs, ops)
    route.create_task(listId="12", title="Call home")
    route.update_task("chore", title="Done")
    route.complete_task("chore")
    assert route.list_items(itemType="task", completed=False)["items"] == fs.items
    assert [kind for kind, _ in fs.other] == ["create", "update", "complete"]
    assert ops.calls == []


def test_without_a_command_nothing_changes(monkeypatch):
    fs = Flowsavvy()
    monkeypatch.setattr(config, "LIFEOPS_MCP_COMMAND", "")
    assert coursework.route(fs) is fs


def test_the_canvas_sync_makes_each_item_once(monkeypatch):
    from lifeops import canvas, llm
    from lifeops.domains import canvas as domain
    from lifeops.engines import canvas_engine

    class FakeCanvas:
        def __init__(self, modules, assignments):
            self._modules, self._assignments = modules, assignments

        def modules(self, **_):
            return self._modules

        def assignments(self, **_):
            return self._assignments

        def announcements(self, **_):
            return []

    monkeypatch.setattr(llm, "shorten_assignment_name", lambda *a, **k: None, raising=False)
    monkeypatch.setattr(llm, "phase_labels", lambda *a, **k: None, raising=False)
    monkeypatch.setattr(domain, "_phase_labels_for", lambda *a, **k: None)
    cv = FakeCanvas([{"id": 100, "name": "Module 1", "unlock_at": "2026-07-01T00:00:00Z",
                      "items": [{"type": "Assignment", "content_id": 5}]}],
                    [{"id": 5, "name": "Quiz 1", "due_at": "2026-07-20T23:59:00Z",
                      "submission_types": ["online_quiz"], "points_possible": 10}])
    fs, ops = Flowsavvy(), Lifeops()
    course = {"course_id": "c", "list_id": "77", "sh_id": "4"}
    now = datetime.datetime(2026, 7, 8, 9)
    for _ in range(2):
        domain._canvas_sync(cv, canvas.strip_html, canvas_engine, llm, router(fs, ops), now, course)
    titles = [t["title"] for t in ops.tasks.values()]
    assert titles and len(titles) == len(set(titles))


FAKE_SERVER = """
import json, sys
for line in sys.stdin:
    m = json.loads(line)
    if m["method"] == "initialize":
        result = {}
    else:
        name = m["params"]["name"]
        if name == "hang":
            continue
        result = {"content": [{"type": "text", "text": "Bad arguments" if name == "bad" else '{"a": "\\u00e9"}'}],
                  "isError": name == "bad"}
    print(json.dumps({"jsonrpc": "2.0", "id": m["id"], "result": result}), flush=True)
"""


def test_the_server_is_spoken_to_over_stdio(tmp_path):
    script = tmp_path / "server.py"
    script.write_text(FAKE_SERVER)
    tools = McpTools([sys.executable, str(script)], timeout=5)
    try:
        assert tools.call("list_tasks", {}) == {"a": "é"}
        with pytest.raises(RuntimeError, match="Bad arguments"):
            tools.call("bad", {})
        tools.timeout = 0.5
        with pytest.raises(RuntimeError, match="did not answer"):
            tools.call("hang", {})
    finally:
        tools.close()
