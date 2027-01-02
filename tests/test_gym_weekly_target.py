"""The weekly gym target is the persisted gym routine's `times`, read through
routine_store.weekly_gym_target by every consumer (ring, digest, briefing,
attention). It used to be a literal 4 in five places."""
import ast, datetime, os

import pytest

from lifeops import attention, briefing_service, config, gather, routine_store
from lifeops.domains import planning
from tests.fakes import FakeInputs, NoWeather, RecordingNotifier

NOW = datetime.datetime(2026, 7, 12, 9, 0)      # Sunday
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


class _NoGymFlowSavvy:
    def list_items(self, **kwargs):
        return {"items": []}


def _three_sessions(history):
    for d in ("2026-07-07", "2026-07-09", "2026-07-10"):
        history.append("gym", ts=f"{d}T18:00:00")


def test_default_target_is_the_routines_default(state):
    assert routine_store.weekly_gym_target(state=state) == 4


def test_ring_judges_against_the_saved_target(history, state):
    _three_sessions(history)
    routine_store.save_routine("gym", state=state, times=5)

    ring = gather.gym_ring_now(_NoGymFlowSavvy(), NOW, history=history, state=state)

    assert ring["gym_target"] == 5
    assert ring["fill"] == 0.6                      # 3 / 5, not 3 / 4


def test_digest_reports_the_saved_target(history, state, notifier):
    _three_sessions(history)
    routine_store.save_routine("gym", state=state, times=5)
    seen = {}

    class _Llm:
        def weekly_digest(self, facts):
            seen.update(facts)
            return "digest"

    planning.run_digest(None, None, NOW, history=history, state=state, notifier=notifier, llm=_Llm())

    assert seen["gym_target"] == 5
    assert seen["gym_done"] == 3


@pytest.fixture
def briefing_inputs():
    return FakeInputs(spend={"fun_money": 500.0, "today_budget": 20.0,
                             "ynab_category_balances": {}, "events": []})


def _briefing(history, state, inputs):
    return briefing_service.build(_NoGymFlowSavvy(), object(), NOW,
                                  history=history, state=state, weather=NoWeather(),
                                  homework_input=inputs.homework_input,
                                  deadline_input=inputs.deadline_input,
                                  spend_input=inputs.spend_input, social_input=inputs.social_input,
                                  upcoming_schedule=inputs.upcoming_schedule,
                                  job_search_input=lambda now: None, routine_events=config.load_routine_event_settings({}))


def test_briefing_and_attention_judge_against_the_saved_target(briefing_inputs, history, state):
    _three_sessions(history)      # 3 in the trailing 7 days

    default = _briefing(history, state, briefing_inputs)["facts"]
    assert default["gym_target"] == 4
    assert "gym" not in {r["domain"] for r in default["attention"]["reasons"]}   # 3 of 4: fine

    routine_store.save_routine("gym", state=state, times=5)
    five = _briefing(history, state, briefing_inputs)["facts"]
    assert five["gym_target"] == 5
    assert five["gym_ring"]["gym_target"] == 5
    assert "gym" in {r["domain"] for r in five["attention"]["reasons"]}          # 3 of 5: behind


def test_attention_reads_the_target_from_facts_not_a_default():
    behind = attention.compute({"gym_last_7d": 3, "gym_target": 5})
    fine = attention.compute({"gym_last_7d": 3, "gym_target": 4})
    assert any(r["domain"] == "gym" for r in behind["reasons"])
    assert not any(r["domain"] == "gym" for r in fine["reasons"])


def test_no_non_test_code_hardcodes_the_gym_target_as_four():
    """gym_target / target assigned or defaulted to a literal 4 outside the
    one named default (routine.DEFAULT_GYM_TARGET)."""
    bad = []
    for dirpath, dirnames, filenames in os.walk(os.path.join(REPO, "lifeops")):
        dirnames[:] = [d for d in dirnames if d != "__pycache__"]
        for name in filenames:
            if not name.endswith(".py"):
                continue
            path = os.path.join(dirpath, name)
            rel = os.path.relpath(path, REPO).replace(os.sep, "/")
            for node in ast.walk(ast.parse(open(path, encoding="utf-8").read())):
                pairs = []
                if isinstance(node, ast.Dict):
                    pairs = [(k.value, v) for k, v in zip(node.keys, node.values)
                             if isinstance(k, ast.Constant) and isinstance(k.value, str)]
                elif isinstance(node, ast.keyword) and node.arg:
                    pairs = [(node.arg, node.value)]
                elif isinstance(node, ast.Assign):
                    pairs = [(t.id, node.value) for t in node.targets if isinstance(t, ast.Name)]
                for key, value in pairs:
                    if (key in ("gym_target", "target") and isinstance(value, ast.Constant)
                            and value.value == 4):
                        bad.append(f"{rel}:{node.lineno} {key}=4")
    assert not bad, bad
