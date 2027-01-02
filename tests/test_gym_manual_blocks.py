"""Whether a Gym block is the user's or the system's is decided by one rule
(the "Auto-scheduled by LifeOps" note marker), and the engine's sick-week
protection of manual blocks actually fires because gather feeds it."""
import datetime

import pytest

from lifeops import gather, gym_blocks
from lifeops.engines import gym_engine
from tests.fakes import gym_input_settings

NOW = datetime.datetime(2026, 7, 13, 9, 0)        # Monday
SICK = "2026-07-19"


class _GymBlocksFlowSavvy:
    def __init__(self, tasks):
        self.tasks = tasks

    def list_items(self, **kwargs):
        return {"items": self.tasks if kwargs.get("query") == "Gym" else []}


def _block(iid, day, notes=None):
    t = {"id": iid, "title": "Gym", "startDateTime": f"2026-07-{day}T18:00:00",
         "endDateTime": f"2026-07-{day}T19:00:00"}
    if notes is not None:
        t["notes"] = notes
    return t


def test_predicate_is_the_single_definition():
    assert gym_blocks.is_auto_scheduled({"notes": gym_blocks.AUTO_NOTE})
    assert gym_blocks.is_auto_scheduled({"notes": "x\nAuto-scheduled by LifeOps.\ny"})
    assert gym_blocks.is_manual({"notes": "my own session"})
    assert gym_blocks.is_manual({"notes": None})
    assert gym_blocks.is_manual({})
    assert gym_blocks.is_manual(None)


def test_gym_input_marks_blocks_manual_from_the_note_marker(history, state):
    fs = _GymBlocksFlowSavvy([_block("auto", "15", gym_blocks.AUTO_NOTE), _block("mine", "16", "leg day"),
                              _block("bare", "17")])
    inp = gather.gym_input(fs, NOW, history=history, state=state, **gym_input_settings())
    assert {s["id"]: s["manual"] for s in inp["scheduled"]} == {"auto": False, "mine": True, "bare": True}


def test_sick_week_keeps_a_deliberate_block_and_deletes_an_auto_one(history, state):
    fs = _GymBlocksFlowSavvy([_block("auto", "15", gym_blocks.AUTO_NOTE), _block("mine", "16", "leg day")])
    inp = gather.gym_input(fs, NOW, sick_until=SICK, history=history, state=state,
                            **gym_input_settings())

    out = gym_engine.plan(inp)

    deleted = {a["date"] for a in out["actions"] if a["op"] == "delete"}
    assert deleted == {"2026-07-15"}                 # the auto-marked one only
    assert "2026-07-16" not in deleted               # the user's own block survives
    assert out["summary"] == "sick week — paused"
