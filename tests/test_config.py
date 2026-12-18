"""``lifeops.config`` is the only reader of the environment and ``.env``. Its
loaders turn a plain mapping into the per-consumer settings values, so every
test here hands them a ``dict`` and none touches ``os.environ``."""
import os

from lifeops import config
from lifeops.settings import CanvasCourse


# ── reading the environment ─────────────────────────────────────────────────

def test_int_falls_back_for_invalid_value():
    assert config._int({"LIFEOPS_TEST_INT": "not-a-number"}, "LIFEOPS_TEST_INT", 17) == 17


def test_int_accepts_valid_value():
    assert config._int({"LIFEOPS_TEST_INT": "42"}, "LIFEOPS_TEST_INT", 17) == 42


def test_int_uses_the_default_when_unset():
    assert config._int({}, "LIFEOPS_TEST_INT", 17) == 17


def test_load_env_overlays_the_given_environment_on_the_file(tmp_path):
    env_file = tmp_path / ".env"
    env_file.write_text("A=file\nB=file\n", encoding="utf-8")
    merged = config.load_env(env_file, environ={"B": "real", "C": "real"})
    assert merged == {"A": "file", "B": "real", "C": "real"}


def test_load_env_never_writes_the_process_environment(tmp_path):
    env_file = tmp_path / ".env"
    env_file.write_text("LIFEOPS_NEVER_EXPORTED=1\n", encoding="utf-8")
    config.load_env(env_file, environ={})
    assert "LIFEOPS_NEVER_EXPORTED" not in os.environ


def test_load_env_with_a_missing_file_is_just_the_environment(tmp_path):
    assert config.load_env(tmp_path / "absent.env", environ={"A": "1"}) == {"A": "1"}


def test_default_env_file_prefers_private_over_the_root_file(tmp_path):
    (tmp_path / ".env").write_text("A=1\n", encoding="utf-8")
    assert config.default_env_file(tmp_path) == tmp_path / ".env"
    (tmp_path / "private").mkdir()
    (tmp_path / "private" / ".env").write_text("A=2\n", encoding="utf-8")
    assert config.default_env_file(tmp_path) == tmp_path / "private" / ".env"


# ── loaders over a dict: defaults and overrides ─────────────────────────────

def test_an_empty_environment_loads_every_settings_value():
    env = {}
    assert config.load_flowsavvy_settings(env).base_url == "https://my.flowsavvy.app/api"
    assert config.load_flowsavvy_settings(env).token == ""
    assert config.load_ynab_settings(env).budget == "last-used"
    assert config.load_auth_settings(env).web_token == ""
    assert config.load_heartbeat_settings(env).url == ""
    assert config.load_sleep_settings(env).ok_min == 330
    assert config.load_placement_settings(env).prio_meal == "normal"
    assert config.load_coursework_settings(env).list_course == ""
    assert config.load_routine_event_settings(env).titles == ()


def test_flowsavvy_and_ynab_credentials_come_from_the_mapping():
    env = {"FLOWSAVVY_BASE_URL": "https://fs.example/api", "FLOWSAVVY_TOKEN": "t1",
           "YNAB_TOKEN": "t2", "YNAB_BUDGET": "b1"}
    assert config.load_flowsavvy_settings(env).token == "t1"
    assert config.load_flowsavvy_settings(env).base_url == "https://fs.example/api"
    assert (config.load_ynab_settings(env).token, config.load_ynab_settings(env).budget) == ("t2", "b1")


def test_ynab_policy_defaults_and_overrides():
    default = config.load_ynab_policy_settings({})
    assert default.no_assign == ("Savings", "Emergency Fund", "Stocks")
    assert default.review_milli == 150000
    assert default.cover_order == ("Shopping", "Entertainment", "Eating Out", "Shows", "Splurge")
    custom = config.load_ynab_policy_settings({"YNAB_NO_ASSIGN": " A , ,B", "YNAB_REVIEW_MILLI": "5000",
                                               "YNAB_COVER_ORDER": "X"})
    assert custom.no_assign == ("A", "B")
    assert custom.review_milli == 5000
    assert custom.cover_order == ("X",)


def test_a_blank_review_threshold_falls_back_to_the_default():
    assert config.load_ynab_policy_settings({"YNAB_REVIEW_MILLI": ""}).review_milli == 150000


def test_llm_settings_defaults_and_overrides():
    default = config.load_llm_settings({})
    assert (default.api_key, default.timeout_seconds, default.max_retries) == ("", 30.0, 2)
    assert default.model.startswith("claude-")
    custom = config.load_llm_settings({"ANTHROPIC_API_KEY": "k", "JUDGE_MODEL": "m",
                                       "LLM_TIMEOUT_SECONDS": "5.5", "LLM_MAX_RETRIES": "0"})
    assert (custom.api_key, custom.model, custom.timeout_seconds, custom.max_retries) == ("k", "m", 5.5, 0)


def test_ntfy_and_fcm_settings():
    ntfy = config.load_ntfy_settings({"NTFY_SIGNAL_TOPIC": "s", "NTFY_ALERTS_TOPIC": "a", "PANEL_URL": "https://p"})
    assert (ntfy.signal_topic, ntfy.alerts_topic, ntfy.panel_url) == ("s", "a", "https://p")
    blank = config.load_ntfy_settings({})
    assert (blank.signal_topic, blank.alerts_topic, blank.panel_url) == ("", "", "")
    assert config.load_fcm_settings({"FCM_SERVICE_ACCOUNT_FILE": "/k.json"}).service_account_file == "/k.json"
    assert config.load_fcm_settings({}, root="/repo").service_account_file.endswith("firebase-service-account.json")


def test_social_defaults_derive_from_the_partner_name():
    default = config.load_social_settings({})
    assert (default.partner_name, default.partner_task, default.partner_signal) == (
        "Partner", "Partner time", "saw partner")
    assert default.friends_task == "Friends"
    assert default.friend_names == ()
    named = config.load_social_settings({"PARTNER_NAME": "Sam", "FRIEND_NAMES": "Jarod, Alex,,"})
    assert (named.partner_task, named.partner_signal) == ("Sam time", "saw sam")
    assert named.friend_names == ("Jarod", "Alex")
    explicit = config.load_social_settings({"PARTNER_NAME": "Sam", "PARTNER_TASK": "Date", "PARTNER_SIGNAL": "hi"})
    assert (explicit.partner_task, explicit.partner_signal) == ("Date", "hi")


def test_calendar_settings_parse_event_cals():
    cals = config.load_calendar_settings({"EVENT_CALS": "c1:friends,c2:date,junk", "SOCIAL_CAL": "s", "BLOCK_CAL": "b"})
    assert dict(cals.event_cals) == {"c1": "friends", "c2": "date"}
    assert (cals.social_cal, cals.block_cal) == ("s", "b")
    assert dict(config.load_calendar_settings({}).event_cals) == {}


def test_spend_settings_defaults_skip_bad_costs_and_lowercase_discretionary():
    default = config.load_spend_settings({})
    assert dict(default.outing_costs) == {"concert": 40.0, "party": 35.0, "date": 50.0, "friends": 35.0}
    assert default.discretionary == ("shopping", "entertainment", "eating out", "shows", "splurge")
    custom = config.load_spend_settings({"OUTING_COSTS": "a:1,b:oops,c", "DISCRETIONARY": "Fun, Gifts"})
    assert dict(custom.outing_costs) == {"a": 1.0}
    assert custom.discretionary == ("fun", "gifts")


def test_routine_event_titles_are_split_and_trimmed():
    assert config.load_routine_event_settings({"ROUTINE_EVENT_TITLES": "Team Standup, Book Club"}).titles == (
        "Team Standup", "Book Club")


def test_weather_settings():
    w = config.load_weather_settings({"WEATHER_LAT": "1", "WEATHER_LON": "2"})
    assert (w.lat, w.lon) == ("1", "2")
    assert config.load_weather_settings({}).user_agent == "lifeops-app (personal use)"
    assert config.load_weather_settings({"WEATHER_USER_AGENT": "me"}).user_agent == "me"


def test_backup_settings_default_to_onedrive_when_it_exists_else_private_backups(tmp_path):
    home = tmp_path / "home"
    home.mkdir()
    no_onedrive = config.load_backup_settings({}, home=str(home), root=str(tmp_path / "repo"))
    assert no_onedrive.dir == os.path.join(str(tmp_path / "repo"), "private", "backups")
    (home / "OneDrive").mkdir()
    onedrive = config.load_backup_settings({}, home=str(home), root=str(tmp_path / "repo"))
    assert onedrive.dir == os.path.join(str(home), "OneDrive", "LifeOps-Backups")
    assert onedrive.keep == 30
    over = config.load_backup_settings({"SQLITE_BACKUP_DIR": "/x", "SQLITE_BACKUP_KEEP": "3"}, home=str(home))
    assert (over.dir, over.keep) == ("/x", 3)
    assert config.load_backup_settings({"SQLITE_BACKUP_KEEP": "nope"}, home=str(home)).keep == 30


# ── canvas courses ──────────────────────────────────────────────────────────

def test_canvas_falls_back_to_the_single_course_trio():
    canvas = config.load_canvas_settings({"CANVAS_COURSE_ID": "c1", "LIST_COURSE": "l1", "SH_COURSE": "s1"})
    assert canvas.courses == (CanvasCourse("c1", "l1", "s1"),)
    assert canvas.course_id == "c1"


def test_canvas_courses_entries_win_and_sh_id_defaults_to_the_course_wide_one():
    canvas = config.load_canvas_settings({"CANVAS_COURSES": "a:la, b:lb:sb , bad", "SH_COURSE": "s0",
                                          "CANVAS_COURSE_ID": "ignored", "LIST_COURSE": "ignored"})
    assert canvas.courses == (CanvasCourse("a", "la", "s0"), CanvasCourse("b", "lb", "sb"))


def test_canvas_with_no_course_configured_has_no_courses():
    assert config.load_canvas_settings({"CANVAS_COURSE_ID": ""}).courses == ()


def test_canvas_base_url_falls_back_when_blank_and_token_is_carried():
    assert config.load_canvas_settings({"CANVAS_BASE_URL": ""}).base_url == "https://jhu.instructure.com"
    canvas = config.load_canvas_settings({"CANVAS_BASE_URL": "https://c.example/", "CANVAS_TOKEN": "tok"})
    assert (canvas.base_url, canvas.token) == ("https://c.example", "tok")
