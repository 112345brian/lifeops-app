"""A YNAB outage must read as "unknown", never as "$0 of fun money".

gather.spend_input used to swallow a failed budget.month_categories() and report
fun_money=0.0, so a timeout during the daily tick made spend_engine emit a
false "only $0 of fun money. Cool it." alert and made the briefing/cashflow
show a false zero. Every caller of spend_input is pinned here:

- run_spend      -> must NOT alert; the failure propagates (the runner isolates
                    and records per-domain errors, runner.py _run)
- run_cashflow   -> already catches; must write nothing
- briefing build -> already catches; discretionary figures become None
"""
import datetime, functools, os
import pytest

from lifeops import config, gather
from lifeops.domains import finance, planning
from tests.fakes import FakeInputs, NoWeather
from tests.test_gather import _FakeSpendFlowSavvy, _social_settings, _spend_settings

NOW = datetime.datetime(2026, 7, 13, 9, 0)


class _DownYnab:
    def month_categories(self):
        raise TimeoutError("YNAB API timed out")


def _fs_with_paid_event():
    return _FakeSpendFlowSavvy({"cal1": [
        {"id": "e1", "title": "Chloe hangout",
         "startDateTime": "2026-07-15T18:00:00", "notes": None},
    ]})


SETTINGS = _spend_settings(event_cals={"cal1": "friends"})


def _spend_input():
    """The real gather.spend_input, over a fresh per-run all-events cache."""
    return functools.partial(gather.spend_input, all_events=gather.AllEventsCache(), **SETTINGS)


@pytest.fixture
def outage(tmp_path, notifier):
    os.makedirs(os.path.join(str(tmp_path), "private", "logs"), exist_ok=True)
    return tmp_path, notifier.alerts


# --- the fix ---------------------------------------------------------------

def test_spend_input_raises_instead_of_reporting_zero_fun_money(outage):
    with pytest.raises(TimeoutError):
        gather.spend_input(_fs_with_paid_event(), _DownYnab(), NOW, all_events=gather.AllEventsCache(),
                           **SETTINGS)


def test_run_spend_sends_no_false_broke_alert_on_ynab_outage(outage, notifier):
    _, alerts = outage
    with pytest.raises(TimeoutError):
        finance.run_spend(_fs_with_paid_event(), _DownYnab(), NOW, notifier=notifier,
                          spend_input=_spend_input())
    assert alerts == []


# --- callers that already tolerate the failure (pin, don't change) ----------

def test_cashflow_writes_nothing_on_ynab_outage(outage, state):
    tmp, alerts = outage
    finance.run_cashflow(_fs_with_paid_event(), _DownYnab(), NOW, state=state, spend_input=_spend_input())   # must not raise
    # state lives in SQLite, never a file: assert on the stored document
    assert state.load_json(state.logs_path("cashflow.json")) is None
    assert alerts == []


def test_briefing_reports_unknown_not_zero_on_ynab_outage(outage, history, state, notifier):
    tmp, _ = outage
    nothing_due = FakeInputs()      # no homework, no deadlines; spend/social/schedule stay real
    all_events = gather.AllEventsCache()
    planning.run_briefing(_fs_with_paid_event(), _DownYnab(), NOW, history=history, state=state,
                          notifier=notifier, weather=NoWeather(),
                          homework_input=nothing_due.homework_input,
                          deadline_input=nothing_due.deadline_input,
                          spend_input=functools.partial(gather.spend_input, all_events=all_events,
                                                        **SETTINGS),
                          social_input=functools.partial(gather.social_input, all_events=all_events,
                                                         **_social_settings()),
                          upcoming_schedule=gather._upcoming_schedule,
                          routine_events=config.load_routine_event_settings({}),
                          job_search_input=lambda now: None)
    facts = state.load_json(state.logs_path("briefing.json"))["facts"]
    assert facts["discretionary_dollars"] is None
    assert facts["discretionary_current_dollars"] is None
