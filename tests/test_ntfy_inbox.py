"""One ntfy read path: a single cursor, id de-dup, per-consumer positions."""
import datetime, os, re

import pytest

from lifeops import config, ntfy_inbox, runner
from lifeops.domains import household, planning
from tests.fakes import FakeNtfy, RecordingNotifier

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
NOW = datetime.datetime(2026, 7, 13, 9, 0)
SOCIAL = config.load_social_settings({})
PLACEMENT = config.load_placement_settings({})


class Topic:
    """A fake ntfy topic: returns what the real one would for `since`
    (inclusive), and records every cursor it was asked for."""
    def __init__(self, *messages):
        self.messages = list(messages)
        self.asked = []

    def post(self, id, time, message):
        self.messages.append({"id": id, "time": time, "message": message, "event": "message"})

    def poll(self, since=0):
        self.asked.append(since)
        return [dict(m) for m in self.messages if m["time"] >= since]


@pytest.fixture
def topic():
    return Topic()


def test_consumers_each_see_every_message_once_and_do_not_consume_for_each_other(topic, state):
    topic.post("a", 100, "gym"); topic.post("b", 101, "catchup"); topic.post("c", 102, "meal-skip")
    ingest = ntfy_inbox.pending("ingest", state=state, ntfy=topic)
    assert [m["id"] for m in ingest] == ["a", "b", "c"]
    ntfy_inbox.done("ingest", ingest, state=state)
    assert ntfy_inbox.pending("ingest", state=state, ntfy=topic) == []
    # ingest finishing did not use up catchup's / meal's messages
    assert [m["id"] for m in ntfy_inbox.pending("catchup", state=state, ntfy=topic)] == ["a", "b", "c"]
    assert [m["id"] for m in ntfy_inbox.pending("meal", state=state, ntfy=topic)] == ["a", "b", "c"]


def test_polls_with_one_cursor_the_newest_message_time(topic, state):
    topic.post("a", 100, "x")
    ntfy_inbox.pending("ingest", state=state, ntfy=topic)
    topic.post("b", 250, "y")
    ntfy_inbox.pending("meal", state=state, ntfy=topic)
    ntfy_inbox.pending("catchup", state=state, ntfy=topic)
    assert topic.asked == [0, 100, 250]


def test_replayed_message_is_not_delivered_twice(topic, state):
    topic.post("a", 100, "gym")
    first = ntfy_inbox.pending("ingest", state=state, ntfy=topic)
    ntfy_inbox.done("ingest", first, state=state)
    # ntfy's `since` is inclusive: the same message comes back on the next poll
    assert [m["id"] for m in topic.poll(since=100)] == ["a"]
    assert ntfy_inbox.pending("ingest", state=state, ntfy=topic) == []


def test_unfinished_batch_is_redelivered_after_a_crash(topic, state):
    topic.post("a", 100, "gym")
    assert len(ntfy_inbox.pending("ingest", state=state, ntfy=topic)) == 1
    assert len(ntfy_inbox.pending("ingest", state=state, ntfy=topic)) == 1      # never marked done
    ntfy_inbox.done("ingest", ntfy_inbox.pending("ingest", state=state, ntfy=topic), state=state)
    assert ntfy_inbox.pending("ingest", state=state, ntfy=topic) == []


def test_poll_failure_raises_and_changes_nothing(state):
    down = FakeNtfy(poll_error=ConnectionError("down"))
    with pytest.raises(ConnectionError):
        ntfy_inbox.pending("ingest", state=state, ntfy=down)
    assert state.load_json(state.logs_path(ntfy_inbox.INBOX_FILE)) is None


def test_failure_then_success_delivers_the_message(state):
    flaky = FakeNtfy([{"id": "a", "time": 100, "message": "gym", "event": "message"}],
                     poll_error=ConnectionError())
    with pytest.raises(ConnectionError):
        ntfy_inbox.pending("ingest", state=state, ntfy=flaky)
    flaky.poll_error = None
    assert [m["id"] for m in ntfy_inbox.pending("ingest", state=state, ntfy=flaky)] == ["a"]


def test_messages_without_id_or_time_are_kept_once(state):
    bare = FakeNtfy([{"message": "meal-skip"}])
    assert len(ntfy_inbox.pending("meal", state=state, ntfy=bare)) == 1
    ntfy_inbox.done("meal", ntfy_inbox.pending("meal", state=state, ntfy=bare), state=state)
    assert ntfy_inbox.pending("meal", state=state, ntfy=bare) == []


def test_corrupt_inbox_document_starts_fresh(topic, state):
    state.save_json_atomic(state.logs_path(ntfy_inbox.INBOX_FILE), ["not", "a", "dict"])
    topic.post("a", 100, "gym")
    assert [m["id"] for m in ntfy_inbox.pending("ingest", state=state, ntfy=topic)] == ["a"]


def test_retention_is_bounded(topic, state):
    for i in range(ntfy_inbox._KEEP + 50):
        topic.post(f"m{i}", 100 + i, "x")
    got = ntfy_inbox.pending("ingest", state=state, ntfy=topic)
    assert len(got) == ntfy_inbox._KEEP and got[-1]["id"] == f"m{ntfy_inbox._KEEP + 49}"


# ── migration from the three legacy cursors ─────────────────────────────────

def _legacy(state, ingest=None, meal=None, catchup=None):
    if ingest is not None:
        state.save_json_atomic(state.logs_path("ingest_state.json"), {"ntfy_ts": ingest, "logged_ids": []})
    if meal is not None:
        state.save_json_atomic(state.logs_path("meal_state.json"), {"lastSkip": meal})
    if catchup is not None:
        state.save_json_atomic(state.logs_path("catchup_state.json"), {"lastHandled": catchup})


def test_legacy_cursors_are_carried_over_per_consumer(topic, state):
    _legacy(state, ingest=100, meal=150, catchup=200)
    for i, t in enumerate((90, 100, 120, 150, 180, 200, 210)):
        topic.post(f"m{t}", t, "x")
    seen = {c: [m["time"] for m in ntfy_inbox.pending(c, state=state, ntfy=topic)]
            for c in ("ingest", "meal", "catchup")}
    # nobody re-reads what its own cursor already covered (inclusive cursor => +1) ...
    assert seen["ingest"] == [120, 150, 180, 200, 210]
    assert seen["meal"] == [180, 200, 210]
    assert seen["catchup"] == [210]
    # ... and the shared poll started at the oldest cursor, not at zero
    assert topic.asked[0] == 100


def test_legacy_cursor_boundary_message_is_not_replayed(topic, state):
    _legacy(state, ingest=100)
    topic.post("edge", 100, "gym")
    assert ntfy_inbox.pending("ingest", state=state, ntfy=topic) == []


def test_missing_or_garbage_legacy_cursors_mean_start_from_the_beginning(topic, state):
    state.save_json_atomic(state.logs_path("meal_state.json"), {"lastSkip": "oops"})
    topic.post("a", 5, "x")
    assert [m["id"] for m in ntfy_inbox.pending("meal", state=state, ntfy=topic)] == ["a"]


# ── the three callers ───────────────────────────────────────────────────────

class _FS:
    def __init__(self):
        self.recalculated = 0
        self.deleted, self.created = [], []

    def create_task(self, **kw):
        self.created.append(kw["title"])
        return {"id": f"id-{len(self.created)}"}

    def delete_item(self, iid):
        self.deleted.append(iid)

    def recalculate(self, **kw):
        self.recalculated += 1

    def list_items(self, **kw):
        return {"items": []}

    def complete_task(self, tid):
        pass


def test_ingest_replay_does_not_duplicate_history_events(topic, history, state, local_kv):
    topic.post("a", 1784070000, "gym")
    for _ in range(3):
        runner.ingest(_FS(), NOW, history=history, state=state, local_kv=local_kv, ntfy=topic, social=SOCIAL)
    assert [e["action"] for e in history.events()] == ["gym"]


def test_catchup_fires_once_per_message_even_if_replayed(topic, state, notifier):
    topic.post("c1", 100, "catchup")
    fs = _FS()
    planning.run_catchup(fs, None, NOW, state=state, notifier=notifier, ntfy=topic)
    planning.run_catchup(fs, None, NOW, state=state, notifier=notifier, ntfy=topic)
    assert fs.recalculated == 1
    topic.post("c2", 300, "catchup")
    planning.run_catchup(fs, None, NOW, state=state, notifier=notifier, ntfy=topic)
    assert fs.recalculated == 2


def test_catchup_is_not_consumed_by_ingest(topic, history, state, notifier, local_kv):
    topic.post("c1", 1784070000, "catchup")
    runner.ingest(_FS(), NOW, history=history, state=state, local_kv=local_kv, ntfy=topic, social=SOCIAL)
    fs = _FS()
    planning.run_catchup(fs, None, NOW, state=state, notifier=notifier, ntfy=topic)
    assert fs.recalculated == 1


def test_meal_skip_tapped_while_not_due_is_drained_and_cannot_replay(topic, history, state, notifier):
    topic.post("s1", 100, "meal-skip")
    history.append("meal", ts="2026-07-12T09:00:00")          # handled yesterday: not due
    fs = _FS()
    household.run_meal(fs, object(), NOW, history=history, state=state, notifier=notifier, ntfy=topic,
                       touch=lambda: None, placement=PLACEMENT)
    assert ntfy_inbox.pending("meal", state=state, ntfy=topic) == []
    # a week later it is due; the old tap must not wipe the new week
    household.run_meal(fs, object(), NOW + datetime.timedelta(days=8), history=history, state=state,
                       notifier=notifier, ntfy=topic, touch=lambda: None,
                       placement=PLACEMENT)
    assert fs.created == ["Groceries", "Meal prep"]
    assert fs.deleted == []
    assert "skipped" not in [e["source"] for e in history.events() if e["action"] == "meal"]


def test_legacy_cursor_values_still_gate_the_callers(topic, state, notifier):
    _legacy(state, catchup=100)
    topic.post("old", 100, "catchup")
    fs = _FS()
    planning.run_catchup(fs, None, NOW, state=state, notifier=notifier, ntfy=topic)
    assert fs.recalculated == 0


# ── guards: nothing else may poll or keep its own cursor ────────────────────

def _py_files():
    for top in ("lifeops", "scripts"):
        for dirpath, dirnames, filenames in os.walk(os.path.join(REPO, top)):
            dirnames[:] = [d for d in dirnames if d != "__pycache__"]
            for f in filenames:
                if f.endswith(".py"):
                    path = os.path.join(dirpath, f)
                    yield os.path.relpath(path, REPO).replace(os.sep, "/"), open(path, encoding="utf-8").read()


def test_only_the_inbox_polls_ntfy():
    hits = [rel for rel, text in _py_files()
            if rel not in ("lifeops/ntfy.py", "lifeops/ntfy_inbox.py")
            and re.search(r"\bntfy\.poll\s*\(", text)]
    assert not hits, hits


def test_no_other_module_keeps_a_private_ntfy_cursor():
    hits = [rel for rel, text in _py_files()
            if rel not in ("lifeops/ntfy_inbox.py", "scripts/migrate_state_to_sqlite.py")
            and re.search(r"""["'](ntfy_ts|lastSkip|lastHandled)["']""", text)]
    assert not hits, hits
