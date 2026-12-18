"""Gym (and routine) identity is explicit or strictly matched, in one place."""
import datetime

import pytest

from lifeops import attendance, config, gather, gym_blocks, runner, task_kinds
from lifeops.domains import household
from tests.fakes import gym_input_reader

NOW = datetime.datetime(2026, 7, 10, 12, 0)

SESSION_TITLES = ["Gym", "gym", "Gym - completed", "Gym ✅", "✅ Gym (logged)", "Gym session",
                  "Gym workout", "Gym 6pm", "Gym legs", "Gym - went"]
NOT_SESSIONS = ["Gym bag repair", "Gym membership renewal", "Wind down — early gym",
                "Buy gym shoes", "Gymnastics class", "Clean gym bag", "", None, "Gym gym"]


@pytest.mark.parametrize("title", SESSION_TITLES)
def test_session_titles_match(title):
    assert gym_blocks.is_gym_session({"title": title})


@pytest.mark.parametrize("title", NOT_SESSIONS)
def test_other_titles_do_not_match(title):
    assert not gym_blocks.is_gym_session({"title": title})


def test_the_marker_makes_it_a_session_whatever_the_title():
    assert gym_blocks.is_gym_session({"title": "Leg day", "notes": gym_blocks.AUTO_NOTE})
    assert not gym_blocks.is_gym_session(None)
    assert not gym_blocks.is_gym_session({})


def test_classify_does_not_log_a_gym_bag_task_as_attendance():
    social = config.load_social_settings({})
    assert runner._classify("Gym bag repair", social=social) is None
    assert runner._classify("Gym", social=social) == attendance.ATTENDED
    assert runner._classify("✅ Gym (logged)", social=social) == attendance.ATTENDED
    assert runner._classify("Wind down — early gym", social=social) is None
    assert runner._classify("x", gym_blocks.AUTO_NOTE, social=social) == attendance.ATTENDED


def test_other_routine_phrases_match_whole_words_only():
    assert task_kinds.kind_of("Do laundry") == "laundry"
    assert task_kinds.kind_of("Car wash") == "car_wash"
    assert task_kinds.kind_of("Laundromat visit") is None
    assert task_kinds.kind_of("Pre-studios tour") is None
    assert task_kinds.kind_of("M07: Read Smith") == "course"
    assert task_kinds.kind_of(None) is None


class _FS:
    def __init__(self, tasks):
        self.tasks = tasks
        self.deleted, self.updated = [], []

    def list_items(self, **kw):
        return {"items": [] if kw.get("itemType") == "event" else self.tasks}

    def delete_item(self, iid):
        self.deleted.append(iid)

    def update_task(self, iid, **kw):
        self.updated.append((iid, kw))


def _task(iid, title, start):
    return {"id": iid, "itemType": "task", "title": title, "startDateTime": start,
            "endDateTime": start[:11] + "11:00:00", "notes": ""}


def test_backfill_ignores_a_gym_bag_task_in_the_past(history, state):
    bag = _task("b1", "Gym bag repair", "2026-07-05T10:00:00")
    handled = household._gym_backfill(_FS([bag]), NOW, [bag], history=history, state=state, touch=lambda: None)
    assert handled == set()
    assert history.days_with(attendance.ATTENDED, "2026-07-05", "2026-07-05") == set()


def test_run_gym_leaves_a_past_gym_bag_task_alone(history, state, notifier):
    bag = _task("b1", "Gym bag repair", "2026-07-05T10:00:00")
    fs = _FS([bag])
    fs.create_task = lambda **kw: {"id": "n"}
    household.run_gym(fs, None, NOW, history=history, state=state, notifier=notifier, touch=lambda: None,
                      gym_input=gym_input_reader(), placement=config.load_placement_settings({}))
    assert "b1" not in fs.deleted


def test_gather_gym_filters_use_the_same_predicate():
    class FS:
        def list_items(self, **kw):
            return {"items": [{"title": "Gym bag repair", "startDateTime": "2026-07-10T18:00:00"}]}
    assert gather._gym_scheduled_today(FS(), NOW) is False


def test_no_module_decides_gym_identity_from_a_title_prefix_or_substring():
    import os, re
    root = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "lifeops")
    pattern = re.compile(r"""startswith\(\s*["']gym|["']gym["']\s+in\s+(?:t|title)\b""", re.I)
    hits = []
    for dirpath, dirnames, files in os.walk(root):
        dirnames[:] = [d for d in dirnames if d != "__pycache__"]
        for f in files:
            if f.endswith(".py") and f != "gym_blocks.py":
                text = open(os.path.join(dirpath, f), encoding="utf-8").read()
                if pattern.search(text):
                    hits.append(f)
    assert not hits, hits
