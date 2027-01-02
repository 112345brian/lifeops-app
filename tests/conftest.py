import os
import pytest

from lifeops import config
from lifeops.access import Access
from lifeops.board import Board
from lifeops.db import Database, KeyValue
from lifeops.history import History
from lifeops.state_store import StateStore
from lifeops.workspace import Workspace
from tests.fakes import FakeNtfy, NoWeather, RecordingNotifier, no_flowsavvy


def _no_claude(prompt):
    raise AssertionError("this test must not call Claude")


@pytest.fixture
def workspace(tmp_path):
    """A fresh per-test project root. Nothing here is patched or global: every
    adapter below is built over this workspace and passed explicitly to the code
    under test, so a test can only ever touch its own tmp_path."""
    return Workspace(str(tmp_path))


@pytest.fixture
def state_db(workspace):
    return Database(workspace.state_db_path)


@pytest.fixture
def history(state_db):
    return History(state_db)


@pytest.fixture
def state(state_db, workspace):
    return StateStore(state_db, workspace.private_logs_dir)


@pytest.fixture
def kv(state_db):
    return KeyValue(state_db)


@pytest.fixture
def local_kv(workspace):
    return KeyValue(Database(workspace.local_db_path))


@pytest.fixture
def ntfy():
    return FakeNtfy()


@pytest.fixture
def notifier():
    return RecordingNotifier()


@pytest.fixture
def ran_domains():
    """Every domain name the web app asked the runner to start."""
    return []


@pytest.fixture
def app_factory(history, state, kv, local_kv, workspace, ran_domains):
    """Builds the web app with the same factory the web process uses, over this
    test's adapters. Outward-facing collaborators default to fakes (no domain is
    really launched, no FlowSavvy client may be built, no weather); pass
    keyword overrides to substitute others, e.g. ``new_flowsavvy=FakeFlowSavvy``."""
    from lifeops import web
    from lifeops.lock import RunLock

    def build(**overrides):
        wiring = dict(history=history, state=state, kv=kv, local_kv=local_kv,
                      run_lock=RunLock(workspace.lock_path), project_root=workspace.root,
                      run_domain=ran_domains.append,
                      new_flowsavvy=no_flowsavvy,
                      weather=NoWeather(),
                      env_file=os.path.join(workspace.root, ".env"),
                      auth=config.load_auth_settings({}),
                      social=config.load_social_settings({}),
                      calendars=config.load_calendar_settings({}),
                      placement=config.load_placement_settings({}),
                      access=Access(config.load_access_settings({})),
                      board=Board(local_kv, lambda payload: False),
                      ask_claude=_no_claude, mcp_bridge=None)
        wiring.update(overrides)
        return web.create_app(**wiring)
    return build


@pytest.fixture
def app(app_factory):
    """The web app with every default collaborator."""
    return app_factory()


@pytest.fixture
def domain_binder(history, state, notifier, ntfy, workspace):
    """``runner.bind_domains`` with everything the composition root binds once
    (adapters and settings built from an empty env) already supplied; call it with
    the per-run ``touch=`` and ``all_events=``, as ``run_cycle`` does."""
    import functools
    from lifeops import runner
    return functools.partial(
        runner.bind_domains, history=history, state=state, notifier=notifier, ntfy=ntfy,
        weather=NoWeather(), llm=None,
        llm_settings=config.load_llm_settings({}), ynab_policy=config.load_ynab_policy_settings({}),
        calendars=config.load_calendar_settings({}), social=config.load_social_settings({}),
        spend=config.load_spend_settings({}), coursework=config.load_coursework_settings({}),
        sleep=config.load_sleep_settings({}), placement=config.load_placement_settings({}),
        routine_events=config.load_routine_event_settings({}),
        jobsearch_settings=config.load_jobsearch_settings({}))


@pytest.fixture
def wired_domains(domain_binder):
    """The runner's name -> ``run(fs, budget, now)`` table, wired over this test's
    adapters (the same call the composition root makes)."""
    from lifeops import gather
    from lifeops.domains._shared import ScheduleChange
    return domain_binder(touch=ScheduleChange().touch, all_events=gather.AllEventsCache())
