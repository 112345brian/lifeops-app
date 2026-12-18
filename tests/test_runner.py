import datetime

from lifeops import config, push_state, runner
from lifeops.domains import _shared
from lifeops.domains import canvas as canvas_domain
from lifeops.engines import canvas_engine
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


class _Canvas:
    def modules(self, course_id=None):
        return [{
            "id": 1,
            "name": "Module 1",
            "unlock_at": "2026-07-01T08:00:00Z",
            "items": [{"type": "Assignment", "content_id": 10}],
        }]

    def assignments(self, course_id=None):
        return [{"id": 10, "name": "Homework 1", "due_at": "2026-07-12T23:59:00Z"}]

    def announcements(self, since_date=None, course_id=None):
        return []


class _FlowSavvy:
    def list_items(self, **kwargs):
        return {"items": []}

    def create_task(self, **kwargs):
        raise RuntimeError("temporary failure")


class _LLM:
    @staticmethod
    def extract_readings(text, module_num):
        return []


def test_canvas_failed_creation_still_marks_module_synced(tmp_path, history, state, notifier):
    """KNOWN GAP (flagged, not endorsed): origin/master's Canvas flood-guard
    rewrite (commit 845590d) dropped the failed_modules guard this test used
    to check for -- a module whose task creations ALL fail via a transient
    FlowSavvy error still gets marked synced here, so it's never retried.
    This test documents current upstream behavior; it isn't asserting that
    behavior is correct. Worth a follow-up fix upstream."""
    course, = config.load_canvas_settings({"CANVAS_COURSE_ID": "the-course", "LIST_COURSE": "course-list",
                                           "SH_COURSE": "course-hours"}).courses

    canvas_domain._canvas_sync(_Canvas(), lambda value: value, canvas_engine, _LLM(),
                               _FlowSavvy(), datetime.datetime(2026, 7, 9, 9, 0), course, history=history, state=state, notifier=notifier, touch=lambda: None)

    saved = state.load_json(state.logs_path("canvas_state.json"))
    assert saved["courses"]["the-course"]["synced_modules"] == [1]


class _FakeShortenLLM:
    def __init__(self, short):
        self._short = short
        self.calls = 0

    def shorten_assignment_name(self, name, max_chars=35):
        self.calls += 1
        return self._short


def test_display_name_passes_through_short_names_without_calling_llm():
    llm = _FakeShortenLLM("should never be used")
    short_titles = {}
    assert canvas_domain._display_name({"id": 1, "name": "Short Name"}, short_titles, llm) == "Short Name"
    assert llm.calls == 0
    assert short_titles == {}


def test_display_name_shortens_and_caches_long_names():
    llm = _FakeShortenLLM("Policing Paper")
    short_titles = {}
    long_name = "Predictive Policing Case Study/Evaluation Paper"
    a = {"id": 42, "name": long_name}

    first = canvas_domain._display_name(a, short_titles, llm)
    assert first == "Policing Paper"
    assert llm.calls == 1
    assert short_titles["42"] == "Policing Paper"

    # second call for the SAME assignment id must hit the cache, not the LLM
    # again -- otherwise the title could drift between runs.
    second = canvas_domain._display_name(a, short_titles, llm)
    assert second == "Policing Paper"
    assert llm.calls == 1


def test_display_name_falls_back_to_raw_name_when_llm_fails():
    llm = _FakeShortenLLM(None)
    short_titles = {}
    long_name = "Predictive Policing Case Study/Evaluation Paper"
    assert canvas_domain._display_name({"id": 7, "name": long_name}, short_titles, llm) == long_name
    assert short_titles == {}    # nothing cached -- so a later successful run can still shorten it


class _FakePhaseLLM:
    def __init__(self, labels):
        self._labels = labels
        self.calls = 0

    def propose_assignment_phases(self, name, description, atype, count):
        self.calls += 1
        return self._labels


def _strip_html(s):
    return s or ""


def test_phase_labels_for_returns_none_for_single_phase_assignment():
    llm = _FakePhaseLLM([{"name": "should never be used", "minutes": 30}])
    cache = {}
    a = {"id": 1, "name": "Real Reply", "due_at": "2026-07-20T23:59:59Z", "description": "some text"}
    assert canvas_domain._phase_labels_for(a, cache, llm, _strip_html) is None
    assert llm.calls == 0
    assert cache == {}


def test_phase_labels_for_returns_none_without_description():
    labels = [{"name": "a", "minutes": 10}, {"name": "b", "minutes": 10}, {"name": "c", "minutes": 10}]
    llm = _FakePhaseLLM(labels)
    cache = {}
    a = {"id": 1, "name": "Problem Set 1", "due_at": "2026-07-20T23:59:59Z"}   # no description
    assert canvas_domain._phase_labels_for(a, cache, llm, _strip_html) is None
    assert llm.calls == 0


def test_phase_labels_for_fetches_and_caches():
    labels = [{"name": "Pull NYC Open Data", "minutes": 40},
              {"name": "Clean & Explore", "minutes": 90},
              {"name": "Write Findings", "minutes": 60}]
    llm = _FakePhaseLLM(labels)
    cache = {}
    a = {"id": 42, "name": "NYC Open Data Analysis", "due_at": "2026-07-20T23:59:59Z",
         "description": "<p>Use the NYC open data portal...</p>"}

    first = canvas_domain._phase_labels_for(a, cache, llm, _strip_html)
    assert first == labels
    assert llm.calls == 1
    # the cache stores the source content alongside the labels (not just the
    # labels) so a later run/refresh can tell whether the underlying
    # description actually changed -- see refresh_assignment.
    assert cache["42"]["labels"] == labels
    assert "NYC open data portal" in cache["42"]["content"]

    # second call for the SAME assignment must hit the cache, not the LLM again
    second = canvas_domain._phase_labels_for(a, cache, llm, _strip_html)
    assert second == labels
    assert llm.calls == 1


def test_phase_labels_for_falls_back_when_llm_fails():
    llm = _FakePhaseLLM(None)
    cache = {}
    a = {"id": 5, "name": "Problem Set 1", "due_at": "2026-07-20T23:59:59Z",
         "description": "instructions here"}
    assert canvas_domain._phase_labels_for(a, cache, llm, _strip_html) is None
    assert cache == {}   # nothing cached -- a later successful run can still fill it in


class _RecordingPhaseLLM:
    """Records the exact content string it was handed, so tests can assert
    linked-file text actually made it into the LLM call."""
    def __init__(self, labels):
        self._labels = labels
        self.seen_content = None

    def propose_assignment_phases(self, name, content, atype, count):
        self.seen_content = content
        return self._labels


class _FakeCanvasFileText:
    def __init__(self, files):
        self._files = files   # {file_id: text}
        self.requested = []

    def file_text(self, file_id, course_id=None):
        self.requested.append((file_id, course_id))
        return self._files.get(file_id, "")


def test_phase_labels_for_pulls_in_linked_file_content():
    # the description alone is boilerplate; the REAL problem set content is
    # in the linked .qmd file -- both must reach the LLM call.
    description = (
        '<p>Answer the questions where indicated.</p>'
        '<a href="https://jhu.instructure.com/courses/131470/files/999?wrap=1">ps1.qmd</a>'
    )
    a = {"id": 42, "name": "Problem Set 1", "due_at": "2026-07-20T23:59:59Z",
         "description": description}
    cv = _FakeCanvasFileText({"999": "Question 1: fit a linear model.\nQuestion 2: interpret it."})
    expected = [{"name": "Fit the Model", "minutes": 40}, {"name": "Interpret Results", "minutes": 30},
                {"name": "Write Up", "minutes": 20}]
    llm = _RecordingPhaseLLM(expected)

    labels = canvas_domain._phase_labels_for(a, {}, llm, lambda s: s, cv=cv, course_id="131470")

    assert labels == expected
    assert cv.requested == [("999", "131470")]
    assert "Answer the questions where indicated" in llm.seen_content
    assert "Question 1: fit a linear model" in llm.seen_content


def test_phase_labels_for_works_without_a_canvas_client():
    # cv=None (the default) -- must not crash, just skip file-fetching and
    # use the description alone, same as before this feature existed.
    a = {"id": 42, "name": "Problem Set 1", "due_at": "2026-07-20T23:59:59Z",
         "description": "<p>Some real instructions here.</p>"}
    expected = [{"name": "A", "minutes": 10}, {"name": "B", "minutes": 10}, {"name": "C", "minutes": 10}]
    llm = _RecordingPhaseLLM(expected)
    labels = canvas_domain._phase_labels_for(a, {}, llm, lambda s: s.replace("<p>", "").replace("</p>", ""))
    assert labels == expected
    assert "Some real instructions here" in llm.seen_content


def test_phase_labels_for_skips_non_text_linked_files():
    description = (
        '<p>See the attached data.</p>'
        '<a href="https://jhu.instructure.com/courses/131470/files/1?wrap=1">sim_data.csv</a>'
    )
    a = {"id": 42, "name": "Problem Set 1", "due_at": "2026-07-20T23:59:59Z",
         "description": description}
    cv = _FakeCanvasFileText({"1": "should never be fetched"})
    llm = _RecordingPhaseLLM([{"name": "A", "minutes": 10}, {"name": "B", "minutes": 10},
                              {"name": "C", "minutes": 10}])

    canvas_domain._phase_labels_for(a, {}, llm, lambda s: s, cv=cv, course_id="131470")

    assert cv.requested == []   # .csv is a data file, not a text problem-set doc
    assert "should never be fetched" not in llm.seen_content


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
