import datetime
import inspect
import os

import pytest
from fastapi.testclient import TestClient

from lifeops import config, fcm, gym_state, location, web, runner, weather
from lifeops.panel import briefing_view, canvas_status, cashflow_view, config_form, run_status
from lifeops.routers import core, settings
from lifeops.settings import FcmSettings
from tests.fakes import FixedWeather


def test_settings_writer_uses_same_env_file_as_runtime():
    # the web composition root hands the app the very file the runtime loads:
    # config.load_env() reads default_env_file() unless told otherwise
    assert "env_file=str(config.default_env_file())" in inspect.getsource(web.build_app)


def test_every_runner_domain_is_available_in_panel():
    assert set(core.ALL_DOMAINS) == set(runner.DOMAIN_NAMES)


def test_set_env_updates_runtime_env_file_atomically(tmp_path):
    env = tmp_path / ".env"
    env.write_text("PARTNER_NAME=Old\nKEEP=value\n", encoding="utf-8")

    settings._set_env(str(env), "PARTNER_NAME", "New")

    assert env.read_text(encoding="utf-8") == "PARTNER_NAME=New\nKEEP=value\n"


def test_config_groups_covers_every_editable_key_with_a_label():
    grouped_keys = {item["key"] for group in config_form.config_groups(lambda key: "") for item in group["fields"]}

    assert grouped_keys == set(config_form.EDITABLE)
    for key in config_form.EDITABLE:
        group, label, _help = config_form.CONFIG_META[key]
        assert group and label  # every key has a real (non-key-name) label


def test_config_bulk_save_writes_only_changed_editable_keys(tmp_path, app_factory):
    env = tmp_path / ".env"
    env.write_text("PARTNER_NAME=Old\nFRIENDS_TASK=Friends\n", encoding="utf-8")
    client = TestClient(app_factory(env_file=str(env)))

    response = client.post("/config", data={
        "PARTNER_NAME": "New",
        "FRIENDS_TASK": "Friends",  # unchanged -- shouldn't cause a rewrite
        "NOT_EDITABLE": "should be ignored",
    }, follow_redirects=False)

    assert response.status_code == 303
    assert response.headers["location"] == "/settings?msg=Saved.#config"
    written = env.read_text(encoding="utf-8")
    assert "PARTNER_NAME=New" in written
    assert "FRIENDS_TASK=Friends" in written
    assert "NOT_EDITABLE" not in written


def test_config_bulk_save_reports_no_changes_when_nothing_differs(tmp_path, app_factory):
    env = tmp_path / ".env"
    env.write_text("PARTNER_NAME=Same\n", encoding="utf-8")
    client = TestClient(app_factory(env_file=str(env)))

    response = client.post("/config", data={"PARTNER_NAME": "Same"}, follow_redirects=False)

    assert response.headers["location"] == "/settings?msg=No%20changes.#config"


def test_token_query_redirects_to_clean_url_and_sets_cookie(app_factory):
    client = TestClient(app_factory(auth=config.load_auth_settings({"WEB_TOKEN": "secret"})))

    response = client.get("/?token=secret", headers={"accept": "text/html"}, follow_redirects=False)

    assert response.status_code == 303
    assert response.headers["location"] == "http://testserver/"
    assert "lifeops_auth=secret" in response.headers["set-cookie"]
    # Lax, not Strict: an ntfy notification's Click link is a top-level GET
    # navigation from outside the app, and Strict cookies can be withheld on
    # exactly that kind of navigation on some OS/browser notification
    # plumbing -- Lax still blocks the cross-site POST/embed cases Strict
    # exists to guard against.
    assert "SameSite=lax" in response.headers["set-cookie"]


def test_api_token_query_returns_json_without_browser_redirect(app_factory):
    app = app_factory(auth=config.load_auth_settings({"WEB_TOKEN": "secret"}))

    response = TestClient(app).get("/api/status?token=secret", follow_redirects=False)

    assert response.status_code == 200
    assert response.headers["content-type"].startswith("application/json")


@pytest.mark.parametrize("path", ["/", "/gym", "/schedule", "/history", "/settings"])
def test_non_recurring_pages_render_without_flowsavvy(path, app):   # the app's default new_flowsavvy raises

    response = TestClient(app).get(path)

    assert response.status_code == 200
    assert "LifeOps" in response.text


def test_recurring_page_shows_flowsavvy_outage_instead_of_500(app_factory):
    class BrokenFlowSavvy:
        def list_items(self, **kwargs):
            raise RuntimeError("offline")

    response = TestClient(app_factory(new_flowsavvy=BrokenFlowSavvy)).get("/recurring")

    assert response.status_code == 200
    assert "FlowSavvy is unavailable" in response.text


def test_home_panel_uses_command_surface_classes(app):

    response = TestClient(app).get("/")

    assert response.status_code == 200
    assert 'class="card ops-hero' in response.text
    assert 'class="ops-headline"' in response.text


def test_home_briefing_renders_kpi_grid(app_factory, state):
    today = datetime.datetime(2026, 7, 13, 9, 0)
    state.save_json_atomic(state.logs_path("briefing.json"), {
        "date": today.date().isoformat(),
        "text": "Briefing text.",
        "facts": {
            "due_today": ["Paper"],
            "coursework_hours_next_7d": 4.5,
            "gym_last_7d": 2,
            "gym_target": 4,
            "discretionary_dollars": 80,
        },
    })
    app = app_factory(clock=lambda: today)

    response = TestClient(app).get("/")

    assert response.status_code == 200
    assert 'class="kpi-grid"' in response.text
    assert "Coursework" in response.text
    assert "Discretionary" in response.text


# ── Actions API ──────────────────────────────────────────────────────────

@pytest.fixture
def sandbox(tmp_path, ran_domains):
    """Isolates every file-backed side effect the Actions API endpoints
    touch (history.jsonl, gym/schedule block files) from the real logs/
    directory. The app's default `run_domain` records instead of spawning a
    subprocess; returns those recorded calls."""
    os.makedirs(os.path.join(str(tmp_path), "logs"), exist_ok=True)
    return ran_domains


def test_api_gym_log_appends_history_and_replans(sandbox, history, app):
    response = TestClient(app).post("/api/gym/log")

    assert response.status_code == 200
    assert response.json()["ok"] is True
    assert [e["action"] for e in history.events()] == ["gym"]
    assert sandbox == ["gym"]


def test_api_gym_skip_appends_history_and_replans(sandbox, history, app):
    response = TestClient(app).post("/api/gym/skip")

    assert response.status_code == 200
    assert [e["action"] for e in history.events()] == ["gym_skip"]
    assert sandbox == ["gym"]


def test_api_schedule_block_day_rejects_bad_date(sandbox, app):
    response = TestClient(app).post("/api/schedule/block-day", json={"date": "not-a-date"})

    assert response.status_code == 400
    assert sandbox == []


def test_api_schedule_block_day_blocks_and_replans(sandbox, app, state):
    # gym_state.blocks() only returns future-or-today dates, so this has to float
    # with the clock rather than a fixed date that inevitably lands in the
    # past and silently empties the assertion.
    date = (datetime.date.today() + datetime.timedelta(days=1)).isoformat()
    response = TestClient(app).post("/api/schedule/block-day", json={"date": date})

    assert response.status_code == 200
    assert response.json()["ok"] is True
    assert date in gym_state.blocks(state, datetime.date.today())
    assert sandbox == ["gym"]


def test_api_domain_run_rejects_unknown_domain(sandbox, app):
    response = TestClient(app).post("/api/domains/not-a-real-domain/run")

    assert response.status_code == 404
    assert sandbox == []


def test_api_domain_run_triggers_named_domain(sandbox, app):
    response = TestClient(app).post("/api/domains/gym/run")

    assert response.status_code == 200
    assert response.json() == {"ok": True, "domain": "gym"}
    assert sandbox == ["gym"]


def test_api_register_fcm_token_persists_valid_token(tmp_path, app, local_kv):
    (tmp_path / "logs").mkdir(exist_ok=True)
    token = "d" * 20 + ":APA91b" + "x" * 100

    response = TestClient(app).post("/api/register-fcm-token", json={"fcm_token": token})

    assert response.status_code == 200
    assert response.json() == {"ok": True}
    assert fcm._device_token(local_kv) == token


def test_api_register_fcm_token_rejects_malformed_token(tmp_path, app, local_kv):
    (tmp_path / "logs").mkdir(exist_ok=True)

    response = TestClient(app).post("/api/register-fcm-token", json={"fcm_token": "short"})

    assert response.status_code == 400
    assert fcm._device_token(local_kv) == ""


def test_api_health_reports_no_token_registered(tmp_path, app):
    (tmp_path / "logs").mkdir(exist_ok=True)

    response = TestClient(app).get("/api/health")

    assert response.status_code == 200
    body = response.json()
    assert body["fcm_token_registered"] is False
    assert body["fcm_token_age_hours"] is None
    assert body["fcm_last_send"] is None
    assert "last_run" in body


def test_api_health_reports_registered_token_and_last_send(tmp_path, app, local_kv):
    (tmp_path / "logs").mkdir(exist_ok=True)
    # Pin to a definitely-nonexistent path so this deterministically hits
    # _send's no-op branch regardless of whether real Firebase credentials
    # happen to be on disk on the machine running the suite (they are, on
    # the live server) -- otherwise this would attempt a real Firebase send
    # with a fake token instead of the no-op path the test expects.
    no_credentials = FcmSettings(service_account_file=str(tmp_path / "no-such-cred.json"))
    token = "d" * 20 + ":APA91b" + "x" * 100
    fcm.register_token(token, local_kv=local_kv)
    class NeverSends:
        def send(self, data, token):
            raise AssertionError("no credentials: must not reach Firebase")
    fcm.Fcm(local_kv=local_kv, transport=NeverSends(), settings=no_credentials).send_briefing(
        "2026-07-13", "text", {"gym": 2}, "v1")  # no-ops, still records an attempt

    response = TestClient(app).get("/api/health")

    assert response.status_code == 200
    body = response.json()
    assert body["fcm_token_registered"] is True
    assert body["fcm_token_age_hours"] >= 0
    assert body["fcm_last_send"] == {"type": "briefing", "ok": False, "at": body["fcm_last_send"]["at"]}


def test_canvas_status_reads_needs_relogin_from_the_shared_alert_dedup_store(tmp_path, kv, workspace):
    """_canvas_status's needs_relogin now reads the same alert_dedup:<key>
    storage notify.alert(dedup_key=...) writes to (migrated off the old
    private/logs/alert_state.json file as part of unifying every
    notification's dedup behind notify.py) -- confirms it reflects a
    same-day canvas:session alert and nothing else."""
    from lifeops.notify import Notifier
    from tests.fakes import FakeFcm, FakeNtfy
    notifier = Notifier(ntfy=FakeNtfy(), fcm=FakeFcm(), kv=kv)
    profile_exists = lambda profile_dir: True

    today_date = datetime.date(2026, 7, 13)
    today = today_date.isoformat()
    assert canvas_status.canvas_status(workspace.canvas_profile_dir, kv, today=today_date,
                                       profile_exists=profile_exists)["needs_relogin"] is False

    notifier.alert("Canvas session expired", dedup_key=f"canvas:session:{today}")

    assert canvas_status.canvas_status(workspace.canvas_profile_dir, kv, today=today_date,
                                       profile_exists=profile_exists) == {"profile_exists": True, "needs_relogin": True}


def test_api_location_persists_valid_coordinates(tmp_path, app, state):
    (tmp_path / "logs").mkdir(exist_ok=True)

    response = TestClient(app).post("/api/location", json={"lat": 39.29, "lon": -76.61})

    assert response.status_code == 200
    assert response.json() == {"ok": True}
    assert location.get_location(state=state) == ("39.29", "-76.61")


def test_api_location_rejects_malformed_coordinates(tmp_path, app, state):
    (tmp_path / "logs").mkdir(exist_ok=True)

    response = TestClient(app).post("/api/location", json={"lat": 200, "lon": -76.61})

    assert response.status_code == 400
    assert location.get_location(state=state) is None


def test_current_attention_treats_missing_last_run_as_no_system_data(state):
    # `state` is empty: no last_run and no briefing are stored
    """A fresh install (or any moment logs/last_run.json is missing/
    unreadable) makes _last_run() return None. _current_attention must pass
    that through as None, not coerce it to {} -- attention.compute treats
    system={} as 'system data present but everything empty' (age_mins
    missing -> stale), which previously produced a false 'risk: LifeOps
    data is stale' reading on a machine that has simply never run yet."""

    result = briefing_view.current_attention(state, now=datetime.datetime(2026, 7, 13, 9, 0))

    assert result["state"] == "ok"
    assert result["reasons"] == []


def test_last_run_reads_through_state_store_not_the_stale_flat_file(tmp_path, state):
    """Regression test: _last_run used to do a raw json.load(open(...)) on
    private/logs/last_run.json, a leftover from before the SQLite migration
    -- since runner.py now writes last_run exclusively via
    state.save_json_atomic, that raw read was frozen forever at
    whatever the flat file contained right when the migration finished
    (confirmed live 2026-07-30: last_run's age kept climbing past the panel's
    stale-data threshold even though the automation was running fine)."""
    now = datetime.datetime(2026, 7, 13, 9, 0)
    ts = (now - datetime.timedelta(seconds=30)).isoformat(timespec="seconds")
    state.save_json_atomic(
        os.path.join(str(tmp_path), "private", "logs", "last_run.json"),
        {"ts": ts, "ran": ["gym"], "errors": {}, "details": {}},
    )

    lr = run_status.last_run(state, now=now)

    assert lr is not None
    assert lr["ts"] == ts
    assert lr["age_mins"] == 0


def test_last_run_returns_none_when_never_run(state):
    assert run_status.last_run(state, now=datetime.datetime(2026, 7, 13, 9, 0)) is None


def test_today_briefing_reads_through_state_store(tmp_path, state):
    """Same regression as _last_run -- _today_briefing/_today_briefing_raw
    must read whatever run_briefing actually wrote via state_store, not a
    frozen flat file."""
    today_date = datetime.date(2026, 7, 13)
    today = today_date.isoformat()
    state.save_json_atomic(
        os.path.join(str(tmp_path), "private", "logs", "briefing.json"),
        {"date": today, "text": "All clear.", "facts": {"gym_last_7d": 3}},
    )

    b = briefing_view.today_briefing(state, today=today_date)
    raw = briefing_view.today_briefing_raw(state, today=today_date)

    assert b is not None and "All clear." in b["text"]
    assert b["facts"]["gym_last_7d"] == 3
    assert raw == {"date": today, "text": "All clear.", "facts": {"gym_last_7d": 3}}


def test_today_briefing_is_none_when_stale(tmp_path, state):
    state.save_json_atomic(
        os.path.join(str(tmp_path), "private", "logs", "briefing.json"),
        {"date": "2020-01-01", "text": "Old news.", "facts": {}},
    )

    assert briefing_view.today_briefing(state, today=datetime.date(2026, 7, 13)) is None
    assert briefing_view.today_briefing_raw(state, today=datetime.date(2026, 7, 13)) is None


def test_cashflow_reads_through_state_store(tmp_path, state):
    today_date = datetime.date(2026, 7, 13)
    today = today_date.isoformat()
    state.save_json_atomic(
        os.path.join(str(tmp_path), "private", "logs", "cashflow.json"),
        {"date": today, "start_balance": 100, "weeks": [{"balance": 50}, {"balance": -20}]},
    )

    cf = cashflow_view.cashflow(state, today=today_date)

    assert cf is not None
    assert cf["weeks"][1]["negative"] is True


def test_cashflow_is_none_when_stale_or_missing(tmp_path, state):
    assert cashflow_view.cashflow(state, today=datetime.date(2026, 7, 13)) is None

    state.save_json_atomic(
        os.path.join(str(tmp_path), "private", "logs", "cashflow.json"),
        {"date": "2020-01-01", "start_balance": 100, "weeks": []},
    )
    assert cashflow_view.cashflow(state, today=datetime.date(2026, 7, 13)) is None


def test_api_task_complete_returns_fresh_tasks_and_events(app_factory):

    class FakeFlowSavvy:
        def __init__(self):
            self.completed = []
            self.recalculated = False

        def complete_task(self, task_id):
            self.completed.append(task_id)

        def recalculate(self):
            self.recalculated = True

        def get_schedule(self, start, end):
            return {"scheduleItems": [
                {"itemType": "task", "itemId": "t2", "title": "Next up",
                 "startTime": "2099-01-01T09:00:00", "completed": False},
            ]}

    fake = FakeFlowSavvy()
    response = TestClient(app_factory(new_flowsavvy=lambda: fake)).post("/api/tasks/t1/complete")

    assert response.status_code == 200
    body = response.json()
    assert body["completed_id"] == "t1"
    assert [t["id"] for t in body["tasks"]] == ["t2"]
    assert body["events"] == []
    assert fake.completed == ["t1"]
    assert fake.recalculated is True


def test_api_next_tasks_includes_weather_refreshed_on_the_same_pull(app_factory):
    """weather.current() is called from the same ~15-min-polled endpoint as
    gym_ring, not just once/day inside run_briefing -- otherwise the widget
    keeps showing whatever NOAA said that morning all day (confirmed
    2026-07-15: a stale 64°F reported mid-afternoon)."""

    class FakeFlowSavvy:
        def get_schedule(self, start, end):
            return {"scheduleItems": []}

    app = app_factory(new_flowsavvy=FakeFlowSavvy, weather=FixedWeather(
        {"temp_f": 71, "high_f": 80, "low_f": 60, "condition": "Cloudy"}))
    response = TestClient(app).get("/api/next-tasks")

    assert response.status_code == 200
    assert response.json()["weather"] == {
        "temp_f": 71, "high_f": 80, "low_f": 60, "condition": "Cloudy"}
