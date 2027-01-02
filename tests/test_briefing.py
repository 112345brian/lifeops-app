"""runner.run_briefing — the daily morning briefing.

Assembles facts the engines already compute (at-risk coursework, today's load,
gym, discretionary money) into a fully deterministic text (attention's own
headline + deadline phrases + notable events, no LLM -- see run_briefing's
docstring), alerts once/day, and persists it for the panel.
"""
import datetime, os
import pytest

from lifeops import briefing_service, config, runner
from lifeops.domains import planning
from tests.fakes import NoWeather

NOW = datetime.datetime(2026, 7, 8, 8, 0, 0)   # Wed morning


class _Inputs:
    """The gather readers the briefing is assembled from, as a test sets them up:
    each method returns the matching field, which a test may reassign."""
    def __init__(self):
        self.homework = [
            {"title": "M08 Paper", "due_in_h": 12, "due_in_days": 0.5,
             "remaining_min": 180, "progress": 0},                       # heavy + due today
            {"title": "M09 Reading", "due_in_h": 100, "due_in_days": 4.2,
             "remaining_min": 60, "progress": 0},
        ]
        self.deadline = []          # generalized crunch: none extra
        self.spend = {
            "fun_money": 42.0, "today_budget": 15.0,
            "ynab_category_balances": {"Fun": 42.0},
            "events": [{"label": "Concert", "days_until": 3, "cost": 40, "type": "concert"}]}
        self.schedule = []

    def homework_input(self, fs, now):
        return self.homework

    def deadline_input(self, fs, now):
        return self.deadline

    def spend_input(self, fs, budget, now):
        return self.spend

    def social_input(self, fs, now, *, history):
        return {}

    def upcoming_schedule(self, fs, now):
        return self.schedule


@pytest.fixture
def sandbox(tmp_path, history, notifier):
    for day in ("2026-07-06", "2026-07-08"):
        history.append("gym", ts=f"{day}T18:00:00")
    os.makedirs(os.path.join(str(tmp_path), "private", "logs"), exist_ok=True)
    return tmp_path, notifier, _Inputs()


def _run_briefing(sandbox, history, state):
    _, notifier, inputs = sandbox
    planning.run_briefing(object(), object(), NOW, history=history, state=state, notifier=notifier,
                          weather=NoWeather(), homework_input=inputs.homework_input,
                          deadline_input=inputs.deadline_input, spend_input=inputs.spend_input,
                          social_input=inputs.social_input, upcoming_schedule=inputs.upcoming_schedule,
                          routine_events=config.load_routine_event_settings({}),
                          job_search_input=lambda now: None)


def _briefing_file(state):
    return state.load_json(state.logs_path("briefing.json"))


def test_briefing_builds_facts_alerts_and_persists(sandbox, history, state):
    tmp, alerts, inputs = sandbox
    _run_briefing(sandbox, history, state)

    assert any(k.startswith("briefing:2026-07-08") for k in alerts.keys)
    b = _briefing_file(state)
    assert b and b["date"] == "2026-07-08"
    f = b["facts"]
    # the pushed text leads with attention's own deterministic headline --
    # no LLM involved (see run_briefing's docstring)
    assert b["text"].startswith(f["attention"]["headline"])
    assert "M08 Paper" in f["due_today"]              # due in 12h → today
    assert "M09 Reading" not in f["due_today"]        # due in 100h → not today
    assert f["coursework_at_risk"]                    # load_engine flagged the heavy+soon paper
    assert f["gym_last_7d"] == 2                       # two gym days in the trailing 7
    assert f["discretionary_dollars"] == 42
    assert f["discretionary_current_dollars"] == 42
    assert f["discretionary_today_dollars"] == 15
    assert f["ynab_category_balances"] == {"Fun": 42}
    assert f["upcoming_paid_events"] == ["Concert in 3d"]


def test_briefing_registered_as_domain_and_daily_tier(wired_domains):
    assert "briefing" in runner.DOMAIN_NAMES
    assert wired_domains["briefing"].func is planning.run_briefing
    assert "briefing" in runner.TIERS["daily"]


def test_briefing_mentions_a_same_day_zero_cost_event(sandbox, history, state):
    """days_until 0 must be named even though a calendar event's cost is
    never otherwise narrated -- "nothing's on fire" shouldn't mean
    "nothing's happening." Deterministic (see today_event_names in
    run_briefing), not dependent on the top-2-nearest-events truncation."""
    tmp, alerts, inputs = sandbox
    inputs.spend = {
        "fun_money": 42.0,
        "events": [{"label": "Family BBQ", "days_until": 0, "cost": 0, "type": "family"}]}

    _run_briefing(sandbox, history, state)

    b = _briefing_file(state)
    assert "Also today: Family BBQ." in b["text"]


def test_briefing_includes_deterministic_deadline_phrase_and_does_not_repeat_it(sandbox, history, state):
    """The newly-at-risk phrase is built with NO LLM involvement (see
    risk_tracking.newly_at_risk) and appended to the pushed text -- and,
    since it's already-known the moment it's first shown, must not repeat
    on a same-day re-run."""
    tmp, alerts, inputs = sandbox
    inputs.homework = [
        {"title": "M08 Paper", "due_in_h": 12, "due_in_days": 0.5,
         "remaining_min": 180, "progress": 0, "due_iso": "2026-07-09T09:00:00"}]

    _run_briefing(sandbox, history, state)
    b = _briefing_file(state)
    assert 'Finish "M08 Paper" by Thursday 9:00am' in b["text"]

    _run_briefing(sandbox, history, state)
    b2 = _briefing_file(state)
    assert 'Finish "M08 Paper"' not in b2["text"]


def test_briefing_includes_upcoming_notable_events(sandbox, history, state):
    schedule_items = [{"itemType": "event", "title": "Family BBQ",
                       "startTime": "2026-07-11T10:00:00", "allDay": False}]
    tmp, alerts, inputs = sandbox
    inputs.schedule = schedule_items

    _run_briefing(sandbox, history, state)

    b = _briefing_file(state)
    assert "Family BBQ (Saturday)" in b["text"]


def test_briefing_dedupes_same_day_event_between_today_and_notable_sections(sandbox, history, state):
    tmp, alerts, inputs = sandbox
    inputs.spend = {
        "fun_money": 42.0,
        "events": [{"label": "Family BBQ", "days_until": 0, "cost": 0, "type": "family"}]}
    schedule_items = [{"itemType": "event", "title": "Family BBQ",
                       "startTime": "2026-07-08T18:00:00", "allDay": False}]
    tmp, alerts, inputs = sandbox
    inputs.schedule = schedule_items

    _run_briefing(sandbox, history, state)

    text = _briefing_file(state)["text"]
    assert "Also today: Family BBQ." in text
    assert "Coming up: Family BBQ" not in text


def test_compose_text_is_a_pure_briefing_formatter():
    text = briefing_service.compose_text(
        "Headline.",
        ["Family BBQ"],
        [{"phrase": 'Finish "M08 Paper" by Thursday 9:00am'}],
        [
            {"title": "Family BBQ", "weekday": "Wednesday"},
            {"title": "Haircut", "weekday": "Saturday"},
        ],
    )

    assert text == (
        "Headline.\n\n"
        "Also today: Family BBQ.\n\n"
        'Finish "M08 Paper" by Thursday 9:00am\n\n'
        "Coming up: Haircut (Saturday)"
    )
