"""lifeops.actions — the 'what did LifeOps do?' audit feed + undo tracking,
plus lifeops.domains._shared._logged_create wiring."""
from lifeops import actions
from lifeops.domains import _shared


def test_log_and_recent_newest_first(state):
    actions.log("gym", "scheduled gym", "Gym", item_id="a1", undoable=True, state=state)
    actions.log("homework", "created course task", "M08 Reading", item_id="c1", undoable=True, state=state)
    r = actions.recent(10, state=state)
    assert [a["op"] for a in r] == ["created course task", "scheduled gym"]  # newest first
    assert all(not a["undone"] for a in r)


def test_undoable_requires_item_id(state):
    actions.log("gym", "removed stale block", "Gym", item_id=None, undoable=True, state=state)
    assert actions.recent(1, state=state)[0]["undoable"] is False   # no id → not undoable


def test_mark_undone_flags_the_feed(state):
    actions.log("homework", "created course task", "M08 Reading", item_id="c1", undoable=True, state=state)
    actions.mark_undone("c1", state=state)
    a = actions.recent(1, state=state)[0]
    assert a["undone"] is True and a["undoable"] is True


def test_recent_empty_when_no_log(state):
    assert actions.recent(state=state) == []


class _FakeFS:
    def __init__(self):
        self.created = []

    def create_task(self, **kwargs):
        self.created.append(kwargs)
        return {"id": "new-123"}


def test_logged_create_records_an_undoable_action(state):
    fs = _FakeFS()
    r = _shared._logged_create(fs, "meal", op="added groceries",
                               title="Groceries", listId="x", state=state)
    assert r == {"id": "new-123"}
    assert fs.created and fs.created[0]["title"] == "Groceries"   # still creates
    a = actions.recent(1, state=state)[0]
    assert a["domain"] == "meal" and a["op"] == "added groceries"
    assert a["item_id"] == "new-123" and a["undoable"] is True
