"""The FlowSavvy wire shape for Canvas tasks. The only place it is spelled.

The Canvas engine plans in domain terms (``PlannedTask``: dates, minutes,
named bookkeeping fields). This adapter turns those into the keyword arguments
FlowSavvy's REST client takes: its field names, its ``YYYY-MM-DDTHH:MM:SS``
timestamps (due at end of day, start at 08:00), and the omission of a due date
the planner did not have.
"""

DUE_TIME = "23:59:00"
START_TIME = "08:00:00"


def _day(day):
    return day if isinstance(day, str) else day.isoformat()


def due_date_time(day):
    """FlowSavvy ``dueDateTime`` for a date (or ``YYYY-MM-DD`` string): end of that day."""
    return f"{_day(day)}T{DUE_TIME}"


def start_date_time(day):
    """FlowSavvy ``canBeStartedAt`` for a date: 08:00 that day."""
    return f"{_day(day)}T{START_TIME}"


def create_kwargs(task, *, notes, list_id, scheduling_hours_id, blocked_by_id=None):
    """``fs.create_task(**kwargs)`` for a PlannedTask. `notes` is the final text
    (the planner's notes plus whatever the domain stamped on); `blocked_by_id`
    is the FlowSavvy id of the task `task.dep_title` named, once created."""
    kwargs = {
        "listId":            list_id,
        "schedulingHoursId": scheduling_hours_id,
        "isAutoScheduled":   True,
        "title":             task.title,
        "durationMinutes":   task.duration_minutes,
        "minLengthMinutes":  task.min_length_minutes,
    }
    if task.due is not None:
        kwargs["dueDateTime"] = due_date_time(task.due)
    kwargs["canBeStartedAt"] = start_date_time(task.can_start)
    kwargs["priority"] = task.priority
    kwargs["notes"] = notes
    if blocked_by_id:
        kwargs["blockedByIds"] = [blocked_by_id]
    return kwargs


def phase_update_kwargs(task, *, notes):
    """``fs.update_task(id, **kwargs)`` that re-states an already-created phase
    from its re-planned PlannedTask: title, durations and notes (not dates or
    dependencies, which the existing task keeps)."""
    return {"title": task.title, "durationMinutes": task.duration_minutes,
            "minLengthMinutes": task.min_length_minutes, "notes": notes}


def due_update_kwargs(day):
    """``fs.update_task(id, **kwargs)`` that moves a task's due date."""
    return {"dueDateTime": due_date_time(day)}
