"""The Recurring page's list: open FlowSavvy tasks that carry a cycle tag."""
from ..engines import cycle_tag


def cycle_tasks(fs):
    out = []
    for t in fs.list_items(itemType="task", completed=False).get("items", []):
        days = cycle_tag.parse(t.get("notes"))
        if days is not None:
            out.append({"id": t["id"], "title": t.get("title") or "",
                        "days": days, "due": (t.get("dueDateTime") or "")[:10],
                        "dur": t.get("durationMinutes"), "list": t.get("listId"),
                        "sh": t.get("schedulingHoursId")})
    return sorted(out, key=lambda x: x["title"].lower())
