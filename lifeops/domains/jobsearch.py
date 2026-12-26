"""Job-search domain: one FlowSavvy task per must-apply job from bripe-job-search's nightly summary."""
import datetime, os
from .. import config, gather, history, state_store
from ._shared import _save_json_atomic, _logged_create, _touch


def _is_gone(error):
    return getattr(getattr(error, "response", None), "status_code", None) == 404


def _closing(value):
    return value if isinstance(value, str) else None


def run_jobsearch(fs, yn, now):
    """One-way sync, diffed against the job ids already given a task:

    - a new must-apply job gets a task, due the day before it closes;
    - a tracked job past its closing date has its task deleted (moot, not done);
    - a tracked job no longer listed has its task completed, since the sender
      already leaves out applied, dismissed and re-scored jobs.

    Does nothing without a fresh, well-formed summary: a missing list must never
    read as "everything was applied to". State is saved after each change, so a
    failure part-way cannot duplicate tasks on the next run."""
    if not config.LIST_JOBSEARCH:
        print("[jobsearch] skip (LIST_JOBSEARCH not configured)"); return
    summary = gather.job_search_input(now)
    if summary is None or summary["must_apply_jobs"] is None:
        print("[jobsearch] skip (no fresh nightly summary)"); return
    jobs = summary["must_apply_jobs"]
    listed = {str(j["id"]): j for j in jobs}

    path = os.path.join(history.ROOT, "private", "logs", "jobsearch_state.json")
    tasks = dict(state_store.load_json(path, default={}, require_type=dict).get("tasks") or {})

    def save():
        os.makedirs(os.path.dirname(path), exist_ok=True)
        _save_json_atomic(path, {"tasks": tasks})

    today = now.date().isoformat()
    created = completed = deleted = 0

    for job_id, record in list(tasks.items()):
        if job_id in listed:
            record["closing_date"] = _closing(listed[job_id].get("closing_date"))
        closing = record.get("closing_date")
        expired = bool(closing and closing < today)
        if not expired and job_id in listed:
            continue
        try:
            (fs.delete_item if expired else fs.complete_task)(record["task_id"])
        except Exception as e:
            if not _is_gone(e):
                print(f"[jobsearch] couldn't close task {record['task_id']} for job {job_id}, will retry: {e}")
                continue
        else:
            deleted += expired
            completed += not expired
            _touch()
        tasks.pop(job_id)
        save()

    for job_id, job in listed.items():
        closing = _closing(job.get("closing_date"))
        if job_id in tasks or (closing and closing < today):
            continue
        due = None
        if closing:
            try:
                day = datetime.date.fromisoformat(closing) - datetime.timedelta(days=1)
                due = f"{day.isoformat()}T20:00:00"
            except ValueError:
                pass
        notes = " — ".join(str(b) for b in (job.get("org"), job.get("url")) if b)
        r = _logged_create(fs, "jobsearch", op="must-apply job added",
                           title=job.get("title") or "Job application",
                           listId=config.LIST_JOBSEARCH, priority=config.PRIO_JOBSEARCH,
                           dueDateTime=due, isAutoIgnored=False,
                           notes=notes or "Must-apply job (bripe-job-search).")
        task_id = (r or {}).get("id") or (r or {}).get("item", {}).get("id")
        if not task_id:
            print(f"[jobsearch] task create returned no id for job {job_id}, will retry next run")
            continue
        tasks[job_id] = {"task_id": task_id, "closing_date": closing}
        created += 1
        _touch()
        save()

    save()
    print(f"[jobsearch] +{created} -{completed} (completed) -{deleted} (expired) (tracking {len(tasks)})")
