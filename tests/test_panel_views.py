"""routers/core.py was split: the read-side views live in lifeops.panel, take
their clock as an argument, and routers stay thin."""
import ast, datetime, glob, os

import pytest
from fastapi.testclient import TestClient

from lifeops import config, web
from lifeops.lock import RunLock
from lifeops.panel import (briefing_view, calendars, canvas_status, cashflow_view, config_form,
                           history_view, run_status)
from lifeops.routers import recurring

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
NOW = datetime.datetime(2026, 7, 14, 9, 0)      # deliberately not the real date
TODAY = NOW.date()


@pytest.fixture
def client(app_factory):
    return TestClient(app_factory(clock=lambda: NOW), follow_redirects=False)


# ── the clock is an argument ────────────────────────────────────────────────

def test_briefing_is_fresh_relative_to_the_given_day_not_the_system_day(state):
    state.save_json_atomic(state.logs_path("briefing.json"),
                           {"date": "2026-07-14", "text": "**Hi**\nthere", "facts": {"x": 1}})
    assert briefing_view.today_briefing(state, today=TODAY)["facts"] == {"x": 1}
    assert "<strong>Hi</strong><br>there" in str(briefing_view.today_briefing(state, today=TODAY)["text"])
    assert briefing_view.today_briefing(state, today=TODAY + datetime.timedelta(days=1)) is None
    assert briefing_view.today_briefing_raw(state, today=TODAY + datetime.timedelta(days=1)) is None


def test_briefing_text_is_escaped():
    assert str(briefing_view.format_briefing_text("<script>**b**")) == "&lt;script&gt;<strong>b</strong>"
    assert str(briefing_view.format_briefing_text(None)) == ""


def test_cashflow_is_fresh_relative_to_the_given_day(state):
    state.save_json_atomic(state.logs_path("cashflow.json"),
                           {"date": "2026-07-14", "start_balance": 100, "weeks": [{"balance": 50}, {"balance": -10}]})
    cf = cashflow_view.cashflow(state, today=TODAY)
    assert [w["bar_pct"] for w in cf["weeks"]] == [50, 0] and cf["weeks"][1]["negative"]
    assert cashflow_view.cashflow(state, today=TODAY + datetime.timedelta(days=1)) is None


def test_cashflow_with_zero_or_missing_balances_does_not_divide_by_zero(state):
    state.save_json_atomic(state.logs_path("cashflow.json"), {"date": "2026-07-14", "weeks": [{}]})
    assert cashflow_view.cashflow(state, today=TODAY)["weeks"][0]["bar_pct"] == 0


def test_last_run_age_is_measured_against_the_given_now(state):
    state.save_json_atomic(state.logs_path("last_run.json"), {"ts": "2026-07-14T07:00:00", "ran": ["gym"]})
    assert run_status.last_run(state, now=NOW)["age_mins"] == 120
    assert run_status.last_run(state, now=NOW + datetime.timedelta(hours=1))["age_mins"] == 180


def test_last_run_tolerates_a_bad_timestamp(state):
    state.save_json_atomic(state.logs_path("last_run.json"), {"ts": "not a time"})
    assert run_status.last_run(state, now=NOW)["age_mins"] is None


@pytest.mark.parametrize("age, dot", [(5, "🟢"), (60, "🟡"), (600, "🔴")])
def test_status_bar_colours(age, dot):
    lr = {"ts": "t", "ran": ["gym"], "errors": {"ynab": "x"}, "details": {}, "age_mins": age}
    got_dot, text = run_status.status_bar(lr)
    assert got_dot == dot and "errors: ynab" in text and "ran: gym" in text
    assert run_status.status_bar(None) == ("⚫", "never run")
    assert run_status.status_bar({**lr, "age_mins": None, "errors": {}, "ran": []}) == ("⚫", "t")


def test_canvas_status_needs_relogin_is_per_given_day(kv, local_kv, workspace):
    from lifeops.notify import Notifier
    from tests.fakes import FakeFcm, FakeNtfy
    notifier = Notifier(ntfy=FakeNtfy(), fcm=FakeFcm(), kv=kv)
    notifier.alert("expired", dedup_key="canvas:session:2026-07-14")
    no_profile = lambda d: False
    assert canvas_status.canvas_status(workspace.canvas_profile_dir, kv, today=TODAY,
                                       profile_exists=no_profile) == {
        "profile_exists": False, "needs_relogin": True}
    assert canvas_status.canvas_status(workspace.canvas_profile_dir, kv,
                                       today=TODAY + datetime.timedelta(days=1),
                                       profile_exists=no_profile)["needs_relogin"] is False


def test_canvas_pending_lists_held_courses(state):
    assert canvas_status.canvas_pending(state) == []
    state.save_json_atomic(state.logs_path("canvas_pending.json"),
                           {"c1": {"count": 3, "at": "t", "titles": [f"t{i}" for i in range(40)]}})
    (row,) = canvas_status.canvas_pending(state)
    assert row["course_id"] == "c1" and len(row["titles"]) == 30


# ── the HTTP routes use the app's clock ─────────────────────────────────────

def test_api_briefing_uses_the_app_clock(client, state):
    state.save_json_atomic(state.logs_path("briefing.json"), {"date": "2026-07-14", "text": "ok", "facts": {}})
    assert client.get("/api/briefing").json() == {"date": "2026-07-14", "text": "ok", "facts": {}}
    state.save_json_atomic(state.logs_path("briefing.json"), {"date": "2026-07-13", "text": "old", "facts": {}})
    assert client.get("/api/briefing").status_code == 404


def test_api_health_age_comes_from_the_app_clock(client, local_kv):
    local_kv.set("fcm_token", {"token": "t" * 20, "registered_at": "2026-07-14T06:00:00"})
    assert client.get("/api/health").json()["fcm_token_age_hours"] == 3.0


def test_canvas_approve_sync_stamps_the_app_clock_date(client, state):
    assert client.post("/canvas/approve-sync", data={"course_id": "c1"}).status_code == 303
    assert state.load_json(state.logs_path("canvas_state.json"))["courses"]["c1"]["flood_ack"] == "2026-07-14"


def test_new_cycle_task_dates_come_from_the_app_clock(app_factory):
    created = []

    class FS:
        def create_task(self, **kw): created.append(kw)
        def recalculate(self): pass
    client = TestClient(app_factory(clock=lambda: NOW, new_flowsavvy=FS), follow_redirects=False)
    assert client.post("/cycle/new", data={"title": "Laundry", "days": 7}).status_code == 303
    assert created[0]["dueDateTime"] == "2026-07-21T20:00:00"
    assert created[0]["canBeStartedAt"] == "2026-07-14T08:00:00"


# ── history rows / calendars / config form ──────────────────────────────────

def test_history_rows_are_newest_first_with_file_positions():
    events = [{"ts": "2026-07-01T10:00:00", "action": "gym", "source": "ntfy", "meta": {"a": 1}},
              {"ts": "bad", "action": "weird"}]
    rows = history_view.rows(events)
    assert [r["idx"] for r in rows] == [1, 0]
    assert rows[0]["display_ts"] == "bad" and rows[0]["color"] == "#9ca3af"
    assert rows[1]["display_ts"] == "07-01 10:00" and rows[1]["meta_str"] == "a=1"
    assert len(history_view.rows([{"ts": "x"}] * 80)) == 50


def test_calendar_grid_covers_last_week_and_this_week():
    days = calendars.calendar_days({"2026-07-14"}, TODAY, absent={"2026-07-08"}, blocked={"2026-07-15"})
    assert days[0]["date"] == "2026-07-06" and days[-1]["date"] == "2026-07-19"
    by = {d["date"]: d for d in days}
    assert (by["2026-07-14"]["state"], by["2026-07-14"]["today"]) == ("went", True)
    assert by["2026-07-08"]["state"] == "absent" and by["2026-07-15"]["state"] == "blocked"
    assert by["2026-07-16"]["future"] is True


def test_days_since_event_and_social_status():
    events = [{"action": "partner", "ts": "2026-07-10T10:00:00"}, {"action": "partner", "ts": "bad"},
              {"action": "partner", "ts": "2026-07-20T10:00:00"}]
    assert calendars.days_since_event(events, "partner", TODAY) == 4
    assert calendars.days_since_event(events, "friends", TODAY) is None
    assert calendars.social_status("P", None, None)["tone"] == "empty"
    assert calendars.social_status("P", 9, None)["tone"] == "watch"
    assert calendars.social_status("P", 2, None)["tone"] == "ok"
    assert calendars.social_status("P", 2, 3)["tone"] == "planned"


def test_config_groups_use_the_given_reader():
    groups = config_form.config_groups(lambda key: f"<{key}>")
    assert {f["key"] for g in groups for f in g["fields"]} == set(config_form.EDITABLE)
    assert groups[0]["fields"][0]["value"] == f"<{groups[0]['fields'][0]['key']}>"


# ── structure guards ────────────────────────────────────────────────────────

def _tree(path):
    return ast.parse(open(path, encoding="utf-8").read())


PANEL = sorted(glob.glob(os.path.join(REPO, "lifeops", "panel", "*.py")))
ROUTERS = sorted(p for p in glob.glob(os.path.join(REPO, "lifeops", "routers", "*.py")))


@pytest.mark.parametrize("path", PANEL + ROUTERS, ids=os.path.basename)
def test_panel_views_and_routers_never_read_the_system_clock(path):
    bad = []
    for n in ast.walk(_tree(path)):
        if isinstance(n, ast.Call) and isinstance(n.func, ast.Attribute) and n.func.attr in ("today", "now", "utcnow"):
            bad.append(n.func.attr)
    assert not bad, (os.path.basename(path), bad)


@pytest.mark.parametrize("path", PANEL, ids=os.path.basename)
def test_panel_views_do_not_depend_on_fastapi_or_routers(path):
    for n in ast.walk(_tree(path)):
        if isinstance(n, ast.ImportFrom):
            assert not (n.module or "").startswith(("fastapi", "starlette")), n.module
            assert "routers" not in (n.module or "") and not (n.level == 2 and (n.module or "") .startswith("routers")), n.module
        elif isinstance(n, ast.Import):
            assert not any(a.name.startswith(("fastapi", "starlette")) for a in n.names)


def test_core_no_longer_holds_the_moved_views():
    from lifeops.routers import core
    for name in ("_cashflow", "_today_briefing", "_today_briefing_raw", "_canvas_status", "_canvas_pending",
                 "_last_run", "_current_attention", "_config_groups", "_cycle_tasks", "_fcm_health",
                 "_gym_calendar", "_social_calendar", "_format_briefing_text", "EDITABLE", "CONFIG_META"):
        assert not hasattr(core, name), name


def test_every_route_is_still_registered(app):
    paths = set(app.openapi()["paths"])
    for p in ("/", "/gym", "/settings", "/recurring", "/config", "/cycle/new", "/cycle/edit", "/cycle/del",
              "/canvas/approve-sync", "/canvas/dismiss-pending", "/api/status", "/api/health",
              "/api/briefing", "/api/next-tasks", "/api/tasks/{task_id}/complete", "/api/gym/log",
              "/api/gym/skip", "/api/schedule/block-day", "/api/domains/{name}/run",
              "/api/register-fcm-token", "/api/location", "/api/history", "/system/restart",
              "/account/canvas/relogin"):
        assert p in paths, p
