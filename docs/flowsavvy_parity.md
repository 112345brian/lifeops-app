# FlowSavvy parity (2026-12-31)

Goal: LifeOps works and lays out like FlowSavvy. Copy behaviour and layout. Do not copy its name, logo, illustrations, help text or code. Sources are FlowSavvy's help centre and screenshots; the signed-in app was not viewed. Also read `android/CALENDAR.md` (what is built) and `docs/scheduler_design_review.md` (defects).

The one deliberate difference: the user can choose "Priority" (FlowSavvy's rule, default) or "Deadlines" (`HourSets.prefer`, built).

## Superset, not clone

LifeOps is the open-source, self-hosted alternative. Never remove a LifeOps capability to match FlowSavvy: rule scripts, routines, stronger widgets, habits.

Habits: a repeat can count from completion ("2 days after I finish", the "After done" choice, `Recurrence.afterDone`). A missed one stays owed. It is not auto-ignored, not previewed on guessed dates, and a miss never counts as done.

## Behaviour
- Tasks: Auto-schedule on/off. Off means a fixed start and end (LifeOps: a pinned block); due date, priority and progress become reference only. Turning it off keeps the scheduled time.
- Task fields: list, duration, splittable + minimum block, scheduling hours, priority ASAP/High/Normal/Low, due date, can be started ("Now" or a date and time; repeating: the due day at a time, or N days before), repeat, buffers, dependencies, progress "done X of Y", colour, notes, auto-ignore.
- Inbox tasks are never scheduled.
- Order: priority, then due date, undated last within a level. Earliest possible placement.
- Auto-ignore: on by default for repeating tasks, off for one-off. An ignored task is not scheduled, shows as "n ignored" on its due day (actions: edit, turn auto-ignore off) and goes away after the deadline.
- Recalculate on add/edit/delete, sync, completing a future task, uncompleting, hours or settings changes, and the button. Never only because time passed. A setting "Lock started time blocks" (default off) keeps past and running blocks until a manual recalculate.
- Completing a future block moves it to now.
- Colours: green finishes before the buffer days (setting, default 1); orange within them; red cannot make the deadline. A custom item colour wins.
- Late: red triangle with a count in the header, opening "could not be scheduled on time": title, red due date, duration, actions complete / postpone / ignore / delete, with multi-select.
- Repeat edits and deletes: this occurrence, or this and future.
- Dragging an auto task: later today = postpone to that time; later day = postpone to that day; earlier day = try to fit by then (say if it cannot); or lock there. Into the past: lock only.
- Lists: name, colour, default scheduling hours.

## UI
- Navigation: Inbox, All tasks, Completed, Schedule, each list, Settings. Desktop: a collapsible sidebar about 240 px with list colour dots. Phone: a drawer, round + button bottom right.
- Schedule header: month (opens date picker), previous/Today/next, late triangle, search, view (Day, 4 days, 7 days, Week), Recalculate. Red now line, today in a filled circle.
- Blocks: rounded, pale fill, 3 px darker left bar, title then time; tasks have a circle checkbox, completed ones grey and struck through.
- Item panel: desktop a floating draggable panel about 380 px (340 in FlowSavvy; ours keeps the notes buttons on one line) that does not resize the calendar; phone a bottom drawer. Order: status pill and overflow menu; checkbox + title; Event/Task; list; Auto-schedule; "I need <duration> / during <hours> / <priority> / Due by <date time>"; More options (can be started, repeat, splitting, buffers, progress, dependencies); colour; notes. Overflow: show in list, duplicate, auto-ignore, convert to event, delete.
- Item panel look (their November 2026 redesign): each group of settings is its own rounded card behind an icon; close top left, filled Add/Save top right; values in the accent colour. A new task folds the rest under "More options"; a saved one shows every card. Notes buttons write Markdown; underline has no Markdown and is left out.
- Task views: rows with circle, title, coloured due line (grey if unscheduled) and duration. Drag to reorder; crossing a due date asks before changing it. Multi-select bar: select all, complete, move, priority, due date, can be started, delete.
- Search (Ctrl+K) over titles, notes and location. `c` new, Esc close, Del delete, arrows move, right-click delete.
- Settings pages: General, Calendars, Lists, Events and tasks (default buffers, splittable, task colour), Scheduling hours (weekday ranges, copy to days, date overrides), Appearance.
