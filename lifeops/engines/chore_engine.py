#!/usr/bin/env python3
"""Deterministic chore-recurrence engine.

Given chores the user just completed (each tagged [cycle:Nd] in its notes), compute
the next occurrence: due = completion date + N days. Pure date math — no
judgment, no API. The LLM only gathers the completed tasks and creates whatever
this returns.

A [cycle:Nd] tag IS a routine definition (frequency = 1 per N days, anchored
to last completion) -- same object type as gym/social/meal's cadence (see
lifeops/routine.py's module docstring), just currently discovered from a
FlowSavvy task's note text instead of being a stored record. The due-DATE
math (v1 consolidation, 2026-07-30) goes through that shared primitive; the
per-task discovery loop below (parsing the tag, tracking `processed`) stays
chore-specific -- that's the "discovery mechanism," not the recurrence math.

Pure: `plan(inp)` takes and returns plain dicts; no CLI, no I/O.
Input: {"completed":[{"id","title","notes","completed_date","durationMinutes",
         "minLengthMinutes","listId","priority","schedulingHoursId","dueTime"}],
        "processed":[ids already handled]}
Output:{"creates":[{title,listId,durationMinutes,minLengthMinutes,priority,
         schedulingHoursId,notes,dueDateTime,canBeStartedAt}], "processed":[...]}
"""
import datetime

from . import cycle_tag
from ..routine import Routine, next_due_date

DAY = datetime.timedelta(days=1)

def plan(inp):
    processed = list(inp.get("processed", []))
    seen = set(processed)
    creates = []
    for c in inp.get("completed", []):
        cid = c.get("id")
        if not cid or cid in seen:
            continue
        n = cycle_tag.parse(c.get("notes"))
        if n is None:
            continue                                   # not a managed chore
        try:
            comp = datetime.date.fromisoformat(c.get("completed_date") or "")
        except (ValueError, TypeError):
            continue           # malformed record: skip it, don't abort the batch
        if not c.get("title"):
            # Malformed forever, not transiently — mark processed so this
            # exact record isn't refetched and re-skipped on every future run.
            processed.append(cid); seen.add(cid)
            continue
        routine = Routine(id=cid, times=1, per_days=n, anchor="since_last")
        nextd = next_due_date(routine, comp)
        t = c.get("dueTime") or "20:00"
        lead = min(3, max(0, n - 1))
        creates.append({
            "title": c["title"], "listId": c.get("listId"),
            "durationMinutes": c.get("durationMinutes"),
            "minLengthMinutes": c.get("minLengthMinutes"),
            "priority": c.get("priority", "low"),
            "schedulingHoursId": c.get("schedulingHoursId"),
            "notes": c.get("notes"),
            "dueDateTime": f"{nextd.isoformat()}T{t}:00",
            "canBeStartedAt": f"{(nextd - lead*DAY).isoformat()}T{t}:00",
        })
        processed.append(cid); seen.add(cid)
    return {"creates": creates, "processed": processed[-300:]}
