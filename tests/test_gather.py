import datetime

from lifeops import config, gather, routine_store
from tests.fakes import gym_input_settings


def test_gym_blocked_dates_reads_through_state_store(tmp_path, state):
    """Regression test: _gym_blocked_dates used to do a raw json.load(open(
    GYM_BLOCKS_FILE)) -- a leftover from before the SQLite migration -- so
    days blocked via the panel UI (written through state.save_json_atomic
    by web.py's _save_gym_blocks) were silently never honored by the
    scheduling engine (confirmed 2026-07-30)."""
    state.save_json_atomic(state.logs_path(gather.GYM_BLOCKS_FILENAME), ["2026-08-01", "2026-08-02"])

    assert gather._gym_blocked_dates(state) == {"2026-08-01", "2026-08-02"}


def test_gym_blocked_dates_empty_when_nothing_blocked(state):
    assert gather._gym_blocked_dates(state) == set()


def test_gym_ring_red_when_zero_sessions_in_trailing_week():
    ring = gather.gym_ring(gym_last_7d=0, gym_target=4, today_needed=True, today_done=False)
    assert ring == {"fill": 0.0, "color": "red"}


def test_gym_ring_green_when_behind_target_but_engine_didnt_schedule_today():
    """Behind target alone must NOT turn the ring yellow -- only an actual
    engine-scheduled session today does (today_needed). Otherwise color just
    re-derives fill>=1.0 under a different name instead of being a genuine
    same-day action signal, and stays yellow through legitimate rest days
    the engine already accounted for (confirmed 2026-07-14: "went to the
    gym yesterday and the day before, you can't be overdue, you need to
    rest" -- yet the ring showed yellow with no task scheduled at all)."""
    ring = gather.gym_ring(gym_last_7d=2, gym_target=4, today_needed=False, today_done=False)
    assert ring == {"fill": 0.5, "color": "green"}


def test_gym_ring_yellow_when_at_target_but_engine_scheduled_today():
    """At/above target does NOT mean "done for the week" if the scheduling
    engine already booked a session today -- gym_engine.plan() decided
    today is a go-day, and the ring must reflect that action is still
    needed, not just the raw ratio."""
    ring = gather.gym_ring(gym_last_7d=4, gym_target=4, today_needed=True, today_done=False)
    assert ring == {"fill": 1.0, "color": "yellow"}


def test_gym_ring_green_when_todays_session_already_done():
    """Completing today's session turns color green immediately, without
    waiting for fill to reflect it -- fill only grows via real accumulated
    sessions in the trailing window, per the user's explicit spec."""
    ring = gather.gym_ring(gym_last_7d=2, gym_target=4, today_needed=True, today_done=True)
    assert ring == {"fill": 0.5, "color": "green"}


def test_gym_ring_green_when_at_target_and_nothing_needed_today():
    ring = gather.gym_ring(gym_last_7d=5, gym_target=4, today_needed=False, today_done=False)
    assert ring == {"fill": 1.0, "color": "green"}


def test_gym_ring_fill_clamps_at_one_even_when_over_target():
    ring = gather.gym_ring(gym_last_7d=7, gym_target=4, today_needed=False, today_done=False)
    assert ring["fill"] == 1.0


def test_parse_note_overrides_reads_type_and_cost():
    assert gather._parse_note_overrides("type: friends\ncost: 30") == {
        "type": "friends", "types": ["friends"], "cost": 30.0,
    }


def test_parse_note_overrides_tolerates_dollar_sign_and_case():
    assert gather._parse_note_overrides("Type: Friends\nCost: $30.50") == {
        "type": "friends", "types": ["friends"], "cost": 30.5,
    }


def test_parse_note_overrides_ignores_malformed_cost():
    assert gather._parse_note_overrides("type: friends\ncost: free") == {"type": "friends", "types": ["friends"]}


def test_parse_note_overrides_reads_multiple_types():
    assert gather._parse_note_overrides("type: friends, concerts") == {
        "type": "friends", "types": ["friends", "concert"],
    }


def test_parse_note_overrides_empty_notes():
    assert gather._parse_note_overrides(None) == {}
    assert gather._parse_note_overrides("") == {}


def test_set_cost_override_replaces_existing_cost_line():
    assert gather.set_cost_override("type: friends\ncost: 30", 0) == "type: friends\ncost: 0"


def test_set_cost_override_appends_when_no_cost_line():
    assert gather.set_cost_override("type: friends", 15) == "type: friends\ncost: 15"


def test_set_cost_override_handles_empty_notes():
    assert gather.set_cost_override(None, 20) == "cost: 20"


def test_set_cost_override_formats_float_without_trailing_zero():
    assert gather.set_cost_override("cost: 10", 30.5) == "cost: 30.5"


def test_sleep_minutes_last_night_returns_none_without_watch_data(history):
    now = datetime.datetime(2026, 7, 13, 9, 0)

    assert gather.sleep_minutes_last_night(now, history=history) is None


def test_sleep_minutes_last_night_returns_latest_watch_reading_in_window(history):
    now = datetime.datetime(2026, 7, 13, 9, 0)
    history.append("sleep_dur", ts="2026-07-12T23:00:00", meta={"minutes": 300})
    history.append("sleep_dur", ts="2026-07-13T06:00:00", meta={"minutes": 402})

    assert gather.sleep_minutes_last_night(now, history=history) == 402


def test_sleep_minutes_last_night_ignores_readings_outside_the_18h_window(history):
    now = datetime.datetime(2026, 7, 13, 9, 0)
    history.append("sleep_dur", ts="2026-07-11T06:00:00", meta={"minutes": 402})

    assert gather.sleep_minutes_last_night(now, history=history) is None


class _FakeFlowSavvy:
    def __init__(self, gym_task_today):
        self._gym_task_today = gym_task_today

    def list_items(self, **kwargs):
        if not self._gym_task_today:
            return {"items": []}
        return {"items": [{"title": "Gym", "startDateTime": "2026-07-12T18:00:00"}]}


def test_gym_input_rules_default_to_gym_engines_original_hardcoded_values(tmp_path, history, state):
    """gather.gym_input never used to populate target/floor/max_consecutive
    in `rules` at all -- gym_engine.py's own defaults (4/3/2) always won.
    Now that gym_input sources these from routine_store, a fresh sandbox
    with nothing persisted must reproduce those exact same numbers."""
    now = datetime.datetime(2026, 7, 12, 9, 0)
    fs = _FakeFlowSavvy(gym_task_today=False)

    inp = gather.gym_input(fs, now, history=history, state=state, **gym_input_settings())

    assert inp["rules"]["target"] == 4
    assert inp["rules"]["floor"] == 3
    assert inp["rules"]["max_consecutive"] == 2


def test_gym_input_rules_reflect_a_persisted_override(tmp_path, history, state):
    now = datetime.datetime(2026, 7, 12, 9, 0)
    fs = _FakeFlowSavvy(gym_task_today=False)

    routine_store.save_routine("gym", state=state, times=5, floor=4)
    inp = gather.gym_input(fs, now, history=history, state=state, **gym_input_settings())

    assert inp["rules"]["target"] == 5
    assert inp["rules"]["floor"] == 4
    assert inp["rules"]["max_consecutive"] == 2   # untouched default preserved


def test_gym_ring_now_reflects_trailing_history_and_todays_schedule(tmp_path, history, state):
    now = datetime.datetime(2026, 7, 12, 9, 0)
    for day in ["2026-07-07", "2026-07-09", "2026-07-10"]:
        history.append("gym", ts=f"{day}T18:00:00")

    ring = gather.gym_ring_now(_FakeFlowSavvy(gym_task_today=True), now, history=history, state=state)

    assert ring["gym_last_7d"] == 3
    assert ring["gym_target"] == 4
    assert ring["fill"] == 0.75
    assert ring["color"] == "yellow"


def test_gym_ring_now_green_after_completing_todays_session(tmp_path, history, state):
    now = datetime.datetime(2026, 7, 12, 19, 0)
    for day in ["2026-07-07", "2026-07-09", "2026-07-10", "2026-07-12"]:
        history.append("gym", ts=f"{day}T18:00:00")

    ring = gather.gym_ring_now(_FakeFlowSavvy(gym_task_today=False), now, history=history, state=state)

    assert ring["color"] == "green"
    assert ring["gym_last_7d"] == 4


def test_gym_ring_now_red_after_a_week_with_no_sessions(tmp_path, history, state):
    now = datetime.datetime(2026, 7, 12, 9, 0)

    ring = gather.gym_ring_now(_FakeFlowSavvy(gym_task_today=False), now, history=history, state=state)

    assert ring == {"fill": 0.0, "color": "red", "gym_last_7d": 0, "gym_target": 4, "today_done": False}


class _FakePaginatedFlowSavvy:
    """Splits itemType="event" across multiple pages via nextPageToken, the
    way the real FlowSavvy API does on an account with more events than fit
    in one page -- reproduces the 2026-07-14 bug where the all-events sweep
    made a single unpaginated call and silently never saw anything past
    page 1 (on a real account, that meant every event less than ~a year
    old, including same-day friend/partner hangouts, was invisible)."""

    def __init__(self, pages):
        self._pages = pages

    def list_items(self, **kwargs):
        if kwargs.get("itemType") != "event":
            return {"items": []}
        idx = 0
        token = kwargs.get("pageToken")
        if token is not None:
            idx = int(token)
        items = self._pages[idx]
        next_token = str(idx + 1) if idx + 1 < len(self._pages) else None
        return {"items": items, "nextPageToken": next_token}


def test_all_events_cached_pages_through_every_result():
    old_page = [{"id": "1", "title": "Ancient event"}]
    new_page = [{"id": "2", "title": "Chloe", "notes": "type: friends"}]
    fs = _FakePaginatedFlowSavvy([old_page, new_page])

    events = gather.AllEventsCache().get(fs)

    assert events == old_page + new_page


class _FakeSpendFlowSavvy:
    """calendar_events maps calendarId -> its events; list_items with no
    calendarId returns the union across every calendar (mirrors the real
    FlowSavvy API's "all calendars" behavior), same as spend_input's broad
    sweep pass relies on. tasks is returned for itemType="task"."""

    def __init__(self, calendar_events, tasks=None):
        self._calendar_events = calendar_events
        self._tasks = tasks or []

    def list_items(self, **kwargs):
        if kwargs.get("itemType") == "task":
            return {"items": self._tasks}
        cid = kwargs.get("calendarId")
        if cid is not None:
            return {"items": self._calendar_events.get(cid, [])}
        all_events = [e for evs in self._calendar_events.values() for e in evs]
        return {"items": all_events}


from lifeops.ynab.domain import MonthCategory  # noqa: E402


class _FakeYnab:
    """A BudgetGateway stand-in: only the month's categories, as the port returns them."""
    def __init__(self, balance_dollars):
        self._balance_dollars = balance_dollars

    def month_categories(self):
        return [MonthCategory("c-shop", "Shopping", 0, self._balance_dollars * 1000),
                MonthCategory("c-fun", "Fun", 0, 90_000)]


def _spend_settings(event_cals=None, costs=None, discretionary=("shopping",)):
    """The settings ``gather.spend_input`` reads, as keyword arguments."""
    costs = costs if costs is not None else {"friends": 35, "date": 50}
    return dict(
        calendars=config.load_calendar_settings({"EVENT_CALS": ",".join(f"{k}:{v}" for k, v in (event_cals or {}).items())}),
        social=config.load_social_settings({"PARTNER_TASK": "Partner time", "FRIENDS_TASK": "Friends"}),
        spend=config.load_spend_settings({"OUTING_COSTS": ",".join(f"{k}:{v}" for k, v in costs.items()),
                                          "DISCRETIONARY": ",".join(discretionary)}))


def test_spend_input_uses_projected_cost_for_mapped_calendar_event():
    settings = _spend_settings(event_cals={"cal1": "friends"})
    fs = _FakeSpendFlowSavvy({"cal1": [
        {"id": "e1", "title": "Chloe hangout", "startDateTime": "2026-07-15T18:00:00", "notes": None},
    ]})
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert out["events"] == [
        {"date": "2026-07-15", "type": "friends", "cost": 35, "label": "Chloe hangout", "days_until": 2,
         "item_id": "e1", "item_type": "event"},
    ]
    assert out["fun_money"] == 200
    assert out["net_fun_money"] == 165
    assert out["today_budget"] == 0
    assert out["ynab_category_balances"]["Fun"] == 90


def test_spend_input_today_budget_sums_only_same_day_events():
    """today_budget must total just the days_until == 0 events -- the
    amount already earmarked for what's happening right now -- and ignore
    every other upcoming event's cost, unlike net_fun_money which nets all
    of them against the balance."""
    settings = _spend_settings(event_cals={"cal1": "friends", "cal2": "date"})
    fs = _FakeSpendFlowSavvy({
        "cal1": [{"id": "e1", "title": "Chloe hangout", "startDateTime": "2026-07-13T18:00:00", "notes": None}],
        "cal2": [{"id": "e2", "title": "Date night", "startDateTime": "2026-07-15T18:00:00", "notes": None}],
    })
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert out["today_budget"] == 35
    assert out["net_fun_money"] == 200 - 35 - 50


def test_spend_input_explicit_note_cost_overrides_projected_cost():
    settings = _spend_settings(event_cals={"cal1": "friends"})
    fs = _FakeSpendFlowSavvy({"cal1": [
        {"id": "e1", "title": "Chloe hangout", "startDateTime": "2026-07-15T18:00:00",
         "notes": "cost: 30"},
    ]})
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert out["events"][0]["cost"] == 30
    assert out["net_fun_money"] == 170


def test_spend_input_sweeps_unmapped_calendar_event_with_explicit_type_note():
    """The example from the user's own request: a hangout on a calendar
    never mapped in EVENT_CALS still gets counted, purely from its notes
    declaring "type: friends" (+ an explicit cost)."""
    settings = _spend_settings(event_cals={})
    fs = _FakeSpendFlowSavvy({"personal": [
        {"id": "e1", "title": "Chloe hangout", "startDateTime": "2026-07-15T18:00:00",
         "notes": "type: friends\ncost: 30"},
    ]})
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert out["events"] == [
        {"date": "2026-07-15", "type": "friends", "cost": 30, "label": "Chloe hangout", "days_until": 2,
         "item_id": "e1", "item_type": "event"},
    ]
    assert out["net_fun_money"] == 170


def test_spend_input_ignores_unmapped_calendar_event_with_no_type_note():
    """Without an explicit "type:" note, an event on an unmapped calendar
    must NOT be swept in -- otherwise every appointment on every calendar
    would count as a spend event."""
    settings = _spend_settings(event_cals={})
    fs = _FakeSpendFlowSavvy({"personal": [
        {"id": "e1", "title": "Dentist", "startDateTime": "2026-07-15T18:00:00", "notes": None},
    ]})
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert out["events"] == []
    assert out["net_fun_money"] == 200


def test_spend_input_does_not_double_count_mapped_event_in_broad_sweep():
    """An event that's already captured via its mapped calendar must not
    also get swept in again by the broad "every calendar" pass, even though
    that pass sees it too (same event, no calendarId filter)."""
    settings = _spend_settings(event_cals={"cal1": "friends"})
    fs = _FakeSpendFlowSavvy({"cal1": [
        {"id": "e1", "title": "Chloe hangout", "startDateTime": "2026-07-15T18:00:00",
         "notes": "type: friends"},
    ]})
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert len(out["events"]) == 1


def test_spend_input_task_note_cost_override():
    settings = _spend_settings(event_cals={})
    fs = _FakeSpendFlowSavvy({}, tasks=[
        {"title": "Friends", "startDateTime": "2026-07-15T18:00:00", "notes": "cost: 20"},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert out["events"][0]["cost"] == 20
    assert out["net_fun_money"] == 180


def test_spend_input_fun_money_stays_raw_for_other_consumers():
    """fun_money must stay the RAW balance -- spend_engine.plan() and
    run_cashflow's projection both re-derive "balance vs. upcoming cost"
    from it themselves and would double-subtract event costs if this were
    already netted."""
    settings = _spend_settings(event_cals={"cal1": "friends"})
    fs = _FakeSpendFlowSavvy({"cal1": [
        {"id": "e1", "title": "Chloe hangout", "startDateTime": "2026-07-15T18:00:00", "notes": None},
    ]})
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.spend_input(fs, _FakeYnab(200), now, all_events=gather.AllEventsCache(), **settings)

    assert out["fun_money"] == 200
    assert out["net_fun_money"] == 200 - out["events"][0]["cost"]


def test_spend_input_broad_sweep_is_cached_across_calls_with_same_fs():
    """run_spend/run_briefing/run_cashflow all call spend_input with the
    SAME FlowSavvy instance within one runner.py _run() process -- the
    cross-calendar sweep must not re-fetch on every call (it used to,
    tripling that network round trip every day for identical results)."""
    settings = _spend_settings(event_cals={})
    calls = []
    real_fs = _FakeSpendFlowSavvy({"personal": [
        {"id": "e1", "title": "Chloe hangout", "startDateTime": "2026-07-15T18:00:00",
         "notes": "type: friends"},
    ]})

    def _counting_list_items(**kwargs):
        if kwargs.get("calendarId") is None and kwargs.get("itemType") == "event":
            calls.append(1)
        return _FakeSpendFlowSavvy.list_items(real_fs, **kwargs)
    real_fs.list_items = _counting_list_items
    now = datetime.datetime(2026, 7, 13, 9, 0)

    run_cache = gather.AllEventsCache()      # one per run, shared by every domain in it
    gather.spend_input(real_fs, _FakeYnab(200), now, all_events=run_cache, **settings)
    gather.spend_input(real_fs, _FakeYnab(200), now, all_events=run_cache, **settings)
    gather.spend_input(real_fs, _FakeYnab(200), now, all_events=run_cache, **settings)

    assert len(calls) == 1


def _social_settings(social_cal="", friend_names=()):
    """The settings ``gather.social_input`` reads, as keyword arguments."""
    return dict(
        calendars=config.load_calendar_settings({"SOCIAL_CAL": social_cal}),
        social=config.load_social_settings({"PARTNER_TASK": "Partner time", "FRIENDS_TASK": "Friends",
                                            "FRIEND_NAMES": ",".join(friend_names)}))


def test_social_input_days_until_none_when_nothing_planned(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({}, tasks=[])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_partner"] is False
    assert out["partner_days_until"] is None
    assert out["has_friend"] is False
    assert out["friend_days_until"] is None


def test_social_input_days_until_reads_soonest_scheduled_task(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({}, tasks=[
        {"title": "Friends (proposed)", "startDateTime": "2026-07-20T18:00:00", "completed": False},
        {"title": "Friends", "startDateTime": "2026-07-17T18:00:00", "completed": False},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] == 4


def test_social_input_placeholders_hold_capacity_but_do_not_set_next(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({}, tasks=[
        {"title": "Friends (proposed)", "startDateTime": "2026-07-20T18:00:00", "completed": False},
        {"title": "Plan Friends", "dueDateTime": "2026-07-17T21:00:00", "completed": False},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] is None


def test_social_input_ignores_old_lifeops_locked_social_task_for_next(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({}, tasks=[
        {"title": "Friends", "startDateTime": "2026-07-19T21:00:00", "completed": False,
         "notes": "Locked in (LifeOps)."},
    ])
    now = datetime.datetime(2026, 7, 14, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] is None


def test_social_input_days_until_reads_friend_name_calendar_event(history):
    settings = _social_settings(friend_names=["Chloe"])
    fs = _FakeSpendFlowSavvy({"personal": [
        {"id": "e1", "title": "Chloe tonight", "startDateTime": "2026-07-13T19:00:00"},
    ]}, tasks=[
        {"title": "Friends (proposed)", "startDateTime": "2026-07-20T18:00:00", "completed": False},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] == 0


def test_social_input_days_until_reads_friend_calendar_event_note_type(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({"personal": [
        {"id": "e1", "title": "Dinner", "startDateTime": "2026-07-14T19:00:00",
         "notes": "type: friends"},
    ]}, tasks=[])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] == 1


def test_social_input_days_until_reads_friend_calendar_event_note_types(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({"personal": [
        {"id": "e1", "title": "Show", "startDateTime": "2026-07-14T19:00:00",
         "notes": "type: concerts, friends"},
    ]}, tasks=[])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] == 1


def test_social_input_days_until_reads_friend_task_note_type(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({}, tasks=[
        {"title": "Dinner", "startDateTime": "2026-07-14T19:00:00",
         "notes": "type: friends", "completed": False},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] == 1


def test_social_input_days_until_reads_friend_task_note_types(history):
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({}, tasks=[
        {"title": "Show", "startDateTime": "2026-07-14T19:00:00",
         "notes": "type: concerts, friends", "completed": False},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] == 1


def test_social_input_days_until_reads_social_cal_event(history):
    settings = _social_settings(social_cal="cal1")
    fs = _FakeSpendFlowSavvy({"cal1": [
        {"id": "e1", "title": "Date night", "startDateTime": "2026-07-16T18:00:00"},
    ]}, tasks=[])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_partner"] is True
    assert out["partner_days_until"] == 3


def test_social_input_ignores_undated_open_task_for_days_until(history):
    """A "Friends" task with no scheduled time yet (still up for
    auto-scheduling) counts toward has_friend, same as always, but must not
    claim a phantom "planned for today" (days_until=0) -- only a task that
    actually has a start/due time on the calendar counts as "planned"."""
    settings = _social_settings()
    fs = _FakeSpendFlowSavvy({}, tasks=[
        {"title": "Friends", "startDateTime": None, "completed": False},
    ])
    now = datetime.datetime(2026, 7, 13, 9, 0)

    out = gather.social_input(fs, now, history=history, all_events=gather.AllEventsCache(), **settings)

    assert out["has_friend"] is True
    assert out["friend_days_until"] is None
