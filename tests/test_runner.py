import datetime

from lifeops import config, push_state, runner
from lifeops.domains import _shared
from tests.fakes import FakeNtfy, NoWeather, RecordingNotifier

SOCIAL = config.load_social_settings({"PARTNER_TASK": "Partner time"})


def test_selected_domains_dedupes_tier_and_explicit_domain():
    names, unknown = runner._selected_domains(["tick", "gym"], {})
    assert names == ["catchup", "meal", "gym"]
    assert unknown == []


def test_selected_domains_reports_unknown_argument():
    names, unknown = runner._selected_domains(["not-a-domain"], {})
    assert names == []
    assert unknown == ["not-a-domain"]


def test_explicit_domain_overrides_disabled_tier_setting():
    names, _ = runner._selected_domains(["daily", "social"], {"social": False})
    assert names.count("social") == 1
    assert "social" in names


def test_partner_task_wins_over_generic_friend_note():
    assert runner._classify("Partner time", "Dinner with friends", social=SOCIAL) == "partner"


class _CompleteFakeFlowSavvy:
    def __init__(self):
        self.completed = []

    def complete_task(self, task_id):
        self.completed.append(task_id)

    def recalculate(self):
        pass

    def list_items(self, **kwargs):
        return {"items": []}


def test_ingest_handled_msg_ids_keeps_most_recent_not_arbitrary(tmp_path, state, history, local_kv):
    """handled_ntfy_msg_ids must evict the OLDEST id once past the 1000-entry
    cap, not an arbitrary one -- a plain set has no guaranteed iteration
    order, so truncating `list(a_set)[-1000:]` doesn't reliably keep the
    most-recently-handled ids (see runner.py's comment on this)."""
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)

    old_ids = [f"old-{i}" for i in range(1000)]
    state_path = state.logs_path("ingest_state.json")
    state.save_json_atomic(state_path, {"ntfy_ts": 0, "logged_ids": [],
                                              "handled_ntfy_msg_ids": old_ids})

    fake_message = {"id": "new-msg", "time": 100, "message": "complete:t1"}
    ntfy = FakeNtfy([fake_message])

    fs = _CompleteFakeFlowSavvy()
    runner.ingest(fs, datetime.datetime(2026, 7, 13, 9, 0), history=history, state=state, local_kv=local_kv, ntfy=ntfy, social=SOCIAL)

    assert fs.completed == ["t1"]
    saved = state.load_json(state_path)
    # The oldest id (old-0) must be the one evicted, and the new id must
    # survive at the end -- not an arbitrary member of the old set.
    assert saved["handled_ntfy_msg_ids"] == old_ids[1:] + ["new-msg"]


def test_ingest_token_signal_registers_fcm_token(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)

    token = "d" * 20 + ":APA91b" + "x" * 100
    fake_message = {"id": "msg-1", "time": 100, "message": f"token:{token}"}
    ntfy = FakeNtfy([fake_message])

    runner.ingest(_CompleteFakeFlowSavvy(), datetime.datetime(2026, 7, 13, 9, 0), history=history, state=state, local_kv=local_kv, ntfy=ntfy, social=SOCIAL)

    assert runner.fcm._device_token(local_kv) == token


def test_ingest_token_signal_with_malformed_token_does_not_raise(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)

    fake_message = {"id": "msg-1", "time": 100, "message": "token:too-short"}
    ntfy = FakeNtfy([fake_message])

    runner.ingest(_CompleteFakeFlowSavvy(), datetime.datetime(2026, 7, 13, 9, 0), history=history, state=state, local_kv=local_kv, ntfy=ntfy, social=SOCIAL)  # must not raise

    assert runner.fcm._device_token(local_kv) == ""


class _NextTasksFakeFlowSavvy:
    def get_schedule(self, start, end):
        return {"scheduleItems": [
            {"itemType": "task", "itemId": "t1", "title": "Reading",
             "startTime": "2099-01-01T09:00:00", "completed": False},
        ]}


class _CallsNotifier(RecordingNotifier):
    """A notifier whose push_next_tasks records `record(tasks, events, version)`
    into `calls` and reports the push as sent."""
    def __init__(self, calls, record=lambda tasks, events, version: (tasks, events, version)):
        super().__init__()
        self._calls = calls
        self._record = record

    def push_next_tasks(self, tasks, events, gym_ring, version):
        self._calls.append(self._record(tasks, events, version))
        return True


def test_push_next_tasks_skipped_on_signal_tier(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []
    notifier = _CallsNotifier(calls)

    runner.push_next_tasks(_NextTasksFakeFlowSavvy(), datetime.datetime(2026, 7, 13, 9, 0), ["signal"], history=history, state=state, notifier=notifier)

    assert calls == []


def test_push_next_tasks_fires_on_tick_tier(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []
    notifier = _CallsNotifier(calls)

    runner.push_next_tasks(_NextTasksFakeFlowSavvy(), datetime.datetime(2026, 7, 13, 9, 0), ["tick"], history=history, state=state, notifier=notifier)

    assert len(calls) == 1
    tasks, events, version = calls[0]
    assert [t["id"] for t in tasks] == ["t1"]
    assert version


def test_push_next_tasks_retries_unacked_push_even_if_unchanged(tmp_path, history, state, local_kv):
    """An unacked previous push must be retried on the next call even with
    identical content -- "unacked" is exactly the signal the last attempt
    may not have landed (see _push_with_ack)."""
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []
    notifier = _CallsNotifier(calls)
    fs = _NextTasksFakeFlowSavvy()
    now = datetime.datetime(2026, 7, 13, 9, 0)

    runner.push_next_tasks(fs, now, ["tick"], history=history, state=state, notifier=notifier)   # first call: nothing persisted yet, must push
    runner.push_next_tasks(fs, now, ["tick"], history=history, state=state, notifier=notifier)   # second call: same content, but never acked -- must retry

    assert len(calls) == 2


def test_push_next_tasks_skips_send_when_unchanged_and_acked(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []
    notifier = _CallsNotifier(calls)
    fs = _NextTasksFakeFlowSavvy()
    now = datetime.datetime(2026, 7, 13, 9, 0)

    runner.push_next_tasks(fs, now, ["tick"], history=history, state=state, notifier=notifier)                          # first call: must push
    runner._mark_push_acked("next_tasks", calls[0][2], state=state)                 # phone confirms receipt
    runner.push_next_tasks(fs, now, ["tick"], history=history, state=state, notifier=notifier)                          # second call: unchanged + acked -- must skip

    assert len(calls) == 1


def test_push_next_tasks_sends_again_when_changed(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []
    notifier = _CallsNotifier(calls)
    now = datetime.datetime(2026, 7, 13, 9, 0)

    runner.push_next_tasks(_NextTasksFakeFlowSavvy(), now, ["tick"], history=history, state=state, notifier=notifier)

    class _ChangedFakeFlowSavvy:
        def get_schedule(self, start, end):
            return {"scheduleItems": [
                {"itemType": "task", "itemId": "t2", "title": "Different task",
                 "startTime": "2099-01-01T09:00:00", "completed": False},
            ]}

    runner.push_next_tasks(_ChangedFakeFlowSavvy(), now, ["tick"], history=history, state=state, notifier=notifier)

    assert len(calls) == 2


def test_ingest_ack_signal_marks_push_acked(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []
    notifier = _CallsNotifier(calls, record=lambda tasks, events, version: version)

    runner.push_next_tasks(_NextTasksFakeFlowSavvy(), datetime.datetime(2026, 7, 13, 9, 0), ["tick"], history=history, state=state, notifier=notifier)
    version = calls[0]

    fake_message = {"id": "msg-1", "time": 100, "message": f"ack:next_tasks:{version}"}
    ntfy = FakeNtfy([fake_message])
    runner.ingest(_CompleteFakeFlowSavvy(), datetime.datetime(2026, 7, 13, 9, 5), history=history, state=state, local_kv=local_kv, ntfy=ntfy, social=SOCIAL)

    ack = state.load_json(push_state.state_file("next_tasks", state=state))
    assert ack["acked"] is True
    assert ack["version"] == version


def test_mark_push_acked_ignores_superseded_version(tmp_path, state):
    """An ack for an old version must not mark a newer, already-repushed
    version as acked -- e.g. the phone was slow to respond and the content
    changed again before the ack arrived."""
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)

    state.save_json_atomic(push_state.state_file("next_tasks", state=state),
                             {"snapshot": {"tasks": []}, "version": "current-version", "acked": False})

    runner._mark_push_acked("next_tasks", "stale-version", state=state)

    ack = state.load_json(push_state.state_file("next_tasks", state=state))
    assert ack["acked"] is False
    assert ack["version"] == "current-version"


def test_ingest_malformed_ack_signal_does_not_raise(tmp_path, history, state, local_kv):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)

    fake_message = {"id": "msg-1", "time": 100, "message": "ack:not-enough-parts"}
    ntfy = FakeNtfy([fake_message])

    runner.ingest(_CompleteFakeFlowSavvy(), datetime.datetime(2026, 7, 13, 9, 0), history=history, state=state, local_kv=local_kv, ntfy=ntfy, social=SOCIAL)  # must not raise


def test_push_with_ack_writes_no_state_when_nothing_was_sent(tmp_path, state):
    """A push_fn that returns False (e.g. fcm._send no-op'd because no
    device has registered an FCM token yet) must not persist a fabricated
    "acked" sentinel -- doing so would incorrectly suppress a later, GENUINE
    send for this same unchanged content once a device finally registers a
    token (see test_push_with_ack_sends_after_token_registers_for_unchanged_content)."""
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)

    runner._push_with_ack("next_tasks", {"tasks": []}, lambda version: False, state=state)

    assert state.load_json(push_state.state_file("next_tasks", state=state)) is None


def test_push_with_ack_retries_cheaply_every_call_when_nothing_was_sent(tmp_path, state):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []

    def push_fn(version):
        calls.append(version)
        return False

    runner._push_with_ack("next_tasks", {"tasks": []}, push_fn, state=state)
    runner._push_with_ack("next_tasks", {"tasks": []}, push_fn, state=state)
    runner._push_with_ack("next_tasks", {"tasks": []}, push_fn, state=state)

    assert len(calls) == 3


def test_push_with_ack_sends_after_token_registers_for_unchanged_content(tmp_path, state, local_kv):
    """Reproduces the P1 finding: a device with no FCM token gets a no-op
    "push" for some content; the device then registers a token via
    fcm.register_token; the SAME (unchanged) content must still be sent for
    real on the next call, not skipped as already-acked."""
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    snapshot = {"tasks": [{"id": "t1"}]}
    calls = []

    # First call: no token registered yet -- fcm._send's real no-op path,
    # simulated here as push_fn returning False without doing anything.
    runner._push_with_ack("next_tasks", snapshot, lambda version: calls.append(("noop", version)) or False, state=state)
    assert len(calls) == 1

    # Device registers a token in between (irrelevant to _push_with_ack
    # directly -- what matters is push_fn can now genuinely send).
    runner.fcm.register_token("d" * 20, local_kv=local_kv)

    # Second call: SAME unchanged snapshot, but push_fn can now really send.
    runner._push_with_ack("next_tasks", snapshot, lambda version: calls.append(("sent", version)) or True, state=state)

    assert len(calls) == 2
    assert calls[1][0] == "sent"


def test_push_with_ack_retries_when_send_was_attempted_but_unacked(tmp_path, state):
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    calls = []

    def push_fn(version):
        calls.append(version)
        return True

    runner._push_with_ack("next_tasks", {"tasks": []}, push_fn, state=state)
    runner._push_with_ack("next_tasks", {"tasks": []}, push_fn, state=state)  # same content, never acked -- must retry

    assert len(calls) == 2


def test_mark_push_acked_ignores_non_dict_state(tmp_path, state):
    """A corrupt/non-dict ack state file must not raise -- _mark_push_acked
    runs inside ingest()'s per-message loop, where an uncaught exception
    would also drop that poll batch's other already-processed signals."""
    (tmp_path / "private" / "logs").mkdir(parents=True, exist_ok=True)
    state.save_json_atomic(push_state.state_file("next_tasks", state=state), ["not", "a", "dict"])

    runner._mark_push_acked("next_tasks", "some-version", state=state)  # must not raise


def test_backup_state_db_snapshots_and_prunes_old_ones(tmp_path, state, state_db):
    """_backup_state_db copies the live state.db out to the backup dir
    (replacing the old git-commit-to-private-submodule sync) and keeps only
    the newest `keep` snapshots."""
    backup_dir = tmp_path / "backups"
    backup = config.load_backup_settings({"SQLITE_BACKUP_DIR": str(backup_dir), "SQLITE_BACKUP_KEEP": "2"})

    # a real write establishes state.db on disk
    state.save_json_atomic(state.logs_path("meal_state.json"), {"lastSkip": 1})

    # pre-seed 2 fake older snapshots so pruning has something to remove
    backup_dir.mkdir(parents=True)
    (backup_dir / "state-20260101T000000.db").write_bytes(b"old")
    (backup_dir / "state-20260102T000000.db").write_bytes(b"old2")

    runner._backup_state_db(state_db.path, backup)

    snapshots = sorted(p.name for p in backup_dir.glob("state-*.db"))
    assert len(snapshots) == 2   # pruned down to SQLITE_BACKUP_KEEP
    assert snapshots[-1] not in ("state-20260101T000000.db", "state-20260102T000000.db")


def test_backup_state_db_is_a_noop_when_state_db_does_not_exist_yet(tmp_path, state_db):
    backup_dir = tmp_path / "backups"
    backup = config.load_backup_settings({"SQLITE_BACKUP_DIR": str(backup_dir)})

    runner._backup_state_db(state_db.path, backup)  # must not raise, must not create the dir

    assert not backup_dir.exists()


def test_every_wired_domain_gets_exactly_the_collaborators_it_declares(wired_domains):
    """bind_domains must leave each run_* callable with only (fs, budget, now): a
    run_* that grows a new keyword-only dependency fails here until the wiring
    supplies it, and a binding the function does not accept fails too."""
    import inspect
    assert set(wired_domains) == set(runner.DOMAIN_NAMES)
    for name, bound in wired_domains.items():
        sig = inspect.signature(bound)
        required = [p.name for p in sig.parameters.values()
                    if p.default is inspect.Parameter.empty
                    and p.kind in (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD, p.KEYWORD_ONLY)]
        assert required == ["fs", "budget", "now"], (name, required)


def test_run_cycle_dispatches_a_domain_with_injected_adapters(
        history, state, notifier, ntfy, local_kv, domain_binder):
    heartbeats = []
    panel_checks = []

    class _FS:
        def list_items(self, **kw):
            return {"items": []}
        def recalculate(self, **kw):
            pass
        def get_schedule(self, *a, **k):
            return {"scheduleItems": []}

    backups = []

    runner.run_cycle(_FS(), object(), ["catchup"], history=history, state=state,
                     local_kv=local_kv, notifier=notifier, ntfy=ntfy, social=SOCIAL,
                     bind_domains=domain_binder,
                     panel_health=panel_checks.append, heartbeat=heartbeats.append,
                     backup=lambda: backups.append(1))

    last = state.load_json(state.logs_path("last_run.json"))
    assert last["ran"] == ["catchup"]
    assert last["errors"] == {}
    assert state.recent_lines(state.logs_path("runs.jsonl"), 1)
    assert len(panel_checks) == 1      # the watchdog ran once, with the run's clock
    assert heartbeats == [True]        # and a clean run pings the heartbeat
    assert backups == []               # the snapshot belongs to the daily tier only
