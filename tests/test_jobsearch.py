"""Job-search domain: the nightly summary from bripe-job-search -> history -> FlowSavvy tasks."""
import datetime, json

import pytest
import requests

from lifeops import attention, config, fcm, gather, history, ntfy, runner
from lifeops.domains import _shared, jobsearch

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


@pytest.fixture(autouse=True)
def sandbox(tmp_path, monkeypatch):
    monkeypatch.setattr(history, "ROOT", str(tmp_path))
    monkeypatch.setattr(config, "LIST_JOBSEARCH", "jobs-list")
    (tmp_path / "private" / "logs").mkdir(parents=True)
    _shared._DIRTY[0] = False


def summary(payload, at=NOW - datetime.timedelta(hours=8)):
    history.append("job_search_update", ts=at.isoformat(timespec="seconds"), source="ntfy", meta=payload)


def job(i, closing=None):
    return {"id": i, "title": f"Job {i}", "org": "Org", "url": "https://x", "closing_date": closing}


def sync(fs, *jobs, at=NOW):
    summary({"must_apply": len(jobs), "must_apply_jobs": list(jobs)}, at - datetime.timedelta(hours=1))
    jobsearch.run_jobsearch(fs, None, at)


def later(days):
    return NOW + datetime.timedelta(days=days)


def test_creates_once_due_the_day_before_closing():
    fs = FS()
    sync(fs, job("a", "2026-07-20"))
    sync(fs, job("a", "2026-07-20"), at=later(1))
    assert [t["title"] for t in fs.created] == ["Job a"]
    assert fs.created[0]["dueDateTime"] == "2026-07-19T20:00:00"
    assert fs.created[0]["listId"] == "jobs-list"
    assert _shared._DIRTY[0]


def test_dropped_job_is_completed_and_expired_job_deleted():
    fs = FS()
    sync(fs, job("a"), job("b", "2026-07-08"))
    sync(fs, job("b", "2026-07-08"), at=later(1))
    assert fs.completed == ["t1"] and fs.deleted == ["t2"]
    assert len(fs.created) == 2


def test_extended_deadline_keeps_the_task():
    fs = FS()
    sync(fs, job("a", "2026-07-08"))
    sync(fs, job("a", "2026-07-30"), at=later(1))
    assert fs.deleted == [] and len(fs.created) == 1


@pytest.mark.parametrize("payload", [
    {}, {"must_apply": 0}, {"must_apply_jobs": None}, {"must_apply_jobs": "x"},
    {"must_apply_jobs": ["x"]}, {"must_apply_jobs": [{"title": "no id"}]}, [1],
])
def test_unusable_summary_never_touches_tracked_tasks(payload):
    fs = FS()
    sync(fs, job("a"))
    summary(payload, later(1) - datetime.timedelta(hours=1))
    jobsearch.run_jobsearch(fs, None, later(1))
    assert fs.completed == [] and fs.deleted == []


def test_stale_summary_or_no_list_does_nothing(monkeypatch):
    fs = FS()
    summary({"must_apply_jobs": [job("a")]}, NOW - datetime.timedelta(hours=37))
    jobsearch.run_jobsearch(fs, None, NOW)
    monkeypatch.setattr(config, "LIST_JOBSEARCH", "")
    sync(fs, job("b"))
    assert fs.created == []


def test_failed_completion_is_retried_and_a_missing_task_is_forgotten():
    fs = FS()
    sync(fs, job("a"))
    fs.fail["complete"] = RuntimeError("down")
    sync(fs, at=later(1))
    del fs.fail["complete"]
    sync(fs, at=later(2))
    assert fs.completed == ["t1"]

    sync(fs, job("b"), at=later(3))
    gone = requests.HTTPError(response=type("R", (), {"status_code": 404})())
    fs.fail["complete"] = gone
    sync(fs, at=later(4))
    del fs.fail["complete"]
    sync(fs, at=later(5))
    assert fs.completed == ["t1"]


def test_tasks_created_before_a_failure_are_not_duplicated():
    fs = FS()
    fs.fail["create"] = "Job b"
    with pytest.raises(RuntimeError):
        sync(fs, job("a"), job("b"))
    del fs.fail["create"]
    sync(fs, job("a"), job("b"), at=later(1))
    assert [t["title"] for t in fs.created] == ["Job a", "Job b"]


def test_days_left_is_recomputed_and_junk_is_dropped():
    summary({"must_apply": "many", "next_deadline": {"title": "F", "days_left": 9, "closes": "2026-07-10"}})
    js = gather.job_search_input(NOW)
    assert js["must_apply"] == 0 and js["next_deadline"]["days_left"] == 2
    summary({"next_deadline": {"title": "F", "days_left": "soon"}}, NOW - datetime.timedelta(hours=1))
    assert gather.job_search_input(NOW)["next_deadline"] is None


def test_ingest_records_a_summary_and_ignores_junk(monkeypatch):
    bodies = ['jobsearch:{"must_apply": 1, "must_apply_jobs": []}', "jobsearch:not json", "jobsearch:[1]"]
    stamp = int(NOW.timestamp())
    monkeypatch.setattr(ntfy, "poll", lambda since=0: [
        {"id": str(i), "time": stamp, "message": b} for i, b in enumerate(bodies)])
    monkeypatch.setattr(runner.fcm, "register_token", lambda t: True)

    class Empty:
        def list_items(self, **kw):
            return {"items": []}

    runner.ingest(Empty(), NOW)
    assert [e["meta"]["must_apply"] for e in history.events("job_search_update")] == [1]


def test_attention_names_must_apply_and_close_deadlines_only():
    facts = {"job_search": {"must_apply": 2, "next_deadline": {"title": "F", "days_left": 2, "closes": "2026-07-10"}}}
    reasons = attention.compute(facts)["reasons"]
    assert [(r["domain"], r["severity"]) for r in reasons] == [("jobsearch", "risk"), ("jobsearch", "watch")]
    assert attention.compute({"job_search": {"must_apply": 0, "next_deadline": {"days_left": 20}}})["reasons"] == []
    assert attention.compute({"job_search": None})["reasons"] == []


def test_job_search_facts_stay_out_of_the_phone_push():
    assert "job_search" not in fcm._trim_facts_for_push({"job_search": {"must_apply": 1}, "weekday": "Mon"})


def test_registered_and_runs_before_deadlines():
    assert runner.DOMAINS["jobsearch"] is jobsearch.run_jobsearch
    daily = runner.TIERS["daily"]
    assert daily.index("jobsearch") < daily.index("deadlines")
