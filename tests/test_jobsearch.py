"""Job-search domain: the nightly summary from bripe-job-search -> history -> FlowSavvy tasks."""
import datetime, functools

import pytest
import requests

from lifeops import attention, config, fcm, gather, runner
from lifeops.domains import jobsearch
from tests.fakes import FakeNtfy

NOW = datetime.datetime(2026, 7, 8, 8, 0, 0)


class FS:
    def __init__(self):
        self.created, self.completed, self.deleted = [], [], []
        self.fail = {}

    def create_task(self, **kw):
        if "create" in self.fail and kw["title"] == self.fail["create"]:
            raise RuntimeError("boom")
        self.created.append(kw)
        return {"id": f"t{len(self.created)}"}

    def complete_task(self, tid):
        if "complete" in self.fail:
            raise self.fail["complete"]
        self.completed.append(tid)

    def delete_item(self, tid):
        self.deleted.append(tid)


class Sandbox:
    """The job-search domain over this test's adapters."""

    def __init__(self, history, state):
        self.history, self.state = history, state
        self.list_id = "jobs-list"
        self.touched = []

    def summary(self, payload, at=NOW - datetime.timedelta(hours=8)):
        self.history.append("job_search_update", ts=at.isoformat(timespec="seconds"),
                            source="ntfy", meta=payload)

    def run(self, fs, now=NOW):
        jobsearch.run_jobsearch(
            fs, None, now, state=self.state, touch=lambda: self.touched.append(True),
            settings=config.load_jobsearch_settings({"LIST_JOBSEARCH": self.list_id}),
            job_search_input=functools.partial(gather.job_search_input, history=self.history))

    def sync(self, fs, *jobs, at=NOW):
        self.summary({"must_apply": len(jobs), "must_apply_jobs": list(jobs)},
                     at - datetime.timedelta(hours=1))
        self.run(fs, at)


@pytest.fixture
def box(history, state):
    return Sandbox(history, state)


def job(i, closing=None):
    return {"id": i, "title": f"Job {i}", "org": "Org", "url": "https://x", "closing_date": closing}


def later(days):
    return NOW + datetime.timedelta(days=days)


def test_creates_once_due_the_day_before_closing(box):
    fs = FS()
    box.sync(fs, job("a", "2026-07-20"))
    box.sync(fs, job("a", "2026-07-20"), at=later(1))
    assert [t["title"] for t in fs.created] == ["Job a"]
    assert fs.created[0]["dueDateTime"] == "2026-07-19T20:00:00"
    assert fs.created[0]["listId"] == "jobs-list"
    assert box.touched


def test_dropped_job_is_completed_and_expired_job_deleted(box):
    fs = FS()
    box.sync(fs, job("a"), job("b", "2026-07-08"))
    box.sync(fs, job("b", "2026-07-08"), at=later(1))
    assert fs.completed == ["t1"] and fs.deleted == ["t2"]
    assert len(fs.created) == 2


def test_extended_deadline_keeps_the_task(box):
    fs = FS()
    box.sync(fs, job("a", "2026-07-08"))
    box.sync(fs, job("a", "2026-07-30"), at=later(1))
    assert fs.deleted == [] and len(fs.created) == 1


@pytest.mark.parametrize("payload", [
    {}, {"must_apply": 0}, {"must_apply_jobs": None}, {"must_apply_jobs": "x"},
    {"must_apply_jobs": ["x"]}, {"must_apply_jobs": [{"title": "no id"}]}, [1],
])
def test_unusable_summary_never_touches_tracked_tasks(box, payload):
    fs = FS()
    box.sync(fs, job("a"))
    box.summary(payload, later(1) - datetime.timedelta(hours=1))
    box.run(fs, later(1))
    assert fs.completed == [] and fs.deleted == []


def test_stale_summary_or_no_list_does_nothing(box):
    fs = FS()
    box.summary({"must_apply_jobs": [job("a")]}, NOW - datetime.timedelta(hours=37))
    box.run(fs, NOW)
    box.list_id = ""
    box.sync(fs, job("b"))
    assert fs.created == []


def test_failed_completion_is_retried_and_a_missing_task_is_forgotten(box):
    fs = FS()
    box.sync(fs, job("a"))
    fs.fail["complete"] = RuntimeError("down")
    box.sync(fs, at=later(1))
    del fs.fail["complete"]
    box.sync(fs, at=later(2))
    assert fs.completed == ["t1"]

    box.sync(fs, job("b"), at=later(3))
    gone = requests.HTTPError(response=type("R", (), {"status_code": 404})())
    fs.fail["complete"] = gone
    box.sync(fs, at=later(4))
    del fs.fail["complete"]
    box.sync(fs, at=later(5))
    assert fs.completed == ["t1"]


def test_tasks_created_before_a_failure_are_not_duplicated(box):
    fs = FS()
    fs.fail["create"] = "Job b"
    with pytest.raises(RuntimeError):
        box.sync(fs, job("a"), job("b"))
    del fs.fail["create"]
    box.sync(fs, job("a"), job("b"), at=later(1))
    assert [t["title"] for t in fs.created] == ["Job a", "Job b"]


def test_days_left_is_recomputed_and_junk_is_dropped(box):
    box.summary({"must_apply": "many", "next_deadline": {"title": "F", "days_left": 9, "closes": "2026-07-10"}})
    js = gather.job_search_input(NOW, history=box.history)
    assert js["must_apply"] == 0 and js["next_deadline"]["days_left"] == 2
    box.summary({"next_deadline": {"title": "F", "days_left": "soon"}}, NOW - datetime.timedelta(hours=1))
    assert gather.job_search_input(NOW, history=box.history)["next_deadline"] is None


def test_ingest_records_a_summary_and_ignores_junk(history, state, local_kv):
    bodies = ['jobsearch:{"must_apply": 1, "must_apply_jobs": []}', "jobsearch:not json", "jobsearch:[1]"]
    stamp = int(NOW.timestamp())
    ntfy = FakeNtfy([{"id": str(i), "time": stamp, "message": b} for i, b in enumerate(bodies)])

    class Empty:
        def list_items(self, **kw):
            return {"items": []}

    runner.ingest(Empty(), NOW, history=history, state=state, local_kv=local_kv, ntfy=ntfy,
                  social=config.load_social_settings({}))
    assert [e["meta"]["must_apply"] for e in history.events("job_search_update")] == [1]


def test_attention_names_must_apply_and_close_deadlines_only():
    facts = {"job_search": {"must_apply": 2, "next_deadline": {"title": "F", "days_left": 2, "closes": "2026-07-10"}}}
    reasons = attention.compute(facts)["reasons"]
    assert [(r["domain"], r["severity"]) for r in reasons] == [("jobsearch", "risk"), ("jobsearch", "watch")]
    assert attention.compute({"job_search": {"must_apply": 0, "next_deadline": {"days_left": 20}}})["reasons"] == []
    assert attention.compute({"job_search": None})["reasons"] == []


def test_job_search_facts_stay_out_of_the_phone_push():
    assert "job_search" not in fcm._trim_facts_for_push({"job_search": {"must_apply": 1}, "weekday": "Mon"})


def test_registered_and_runs_before_deadlines(wired_domains):
    assert wired_domains["jobsearch"].func is jobsearch.run_jobsearch
    assert "jobsearch" in runner.DOMAIN_NAMES
    daily = runner.TIERS["daily"]
    assert daily.index("jobsearch") < daily.index("deadlines")
