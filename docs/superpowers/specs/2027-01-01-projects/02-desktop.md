# Projects: desktop spec

Status: draft for the owner's review. Nothing here is approved or built.
Read `00-brief.md` first. `01-model.md` is the authority on fields and rules;
what this file needs from it is listed at the end.

The desktop is where projects are planned and reshaped: wide window, mouse,
keyboard, files. Data is identical everywhere; "desktop only" below means only
the desktop offers that interaction.

## Where it sits

Today (`DesktopApp.kt`): a sidebar (Search, Today, Daily briefing, Inbox, All
tasks, Completed, Calendar, Tags, Routines, Settings) and one page. `TasksPage`
shows one `TaskView`, grouped by priority, with drag ordering, selection and a
floating task form.

### D1. Projects in the sidebar and a Projects page (P1, both)

- A "Projects" heading under Completed/Calendar with one row per active project
  (colour dot, name). Nothing shows until a project exists.
- First project: Ctrl+K "New project", or "Move to project > New project" in the
  selection bar and task form.
- A new `Page.PROJECTS` holds the selected project. It does not become a
  `TaskView`: that type is shared with the phone and matches on tags only.
- The page takes the full window width, like Calendar and Today (others stop at
  1100 dp).
- "All projects" row (the heading itself): list of projects with open count,
  next milestone, and deadline fit. Archived projects are listed here only.
- Platform: both, since the phone needs a way in; its form is the mobile spec's.

Acceptance: with no projects the sidebar is identical to today; creating one
adds the heading without restart; Ctrl+K finds projects by name; a project task
still appears in All tasks, Today, Calendar and the widgets.

```
+------------+------------------------------------------------------------+
| LifeOps    | CS 340            [Kanban] [Table] [Timeline] [Reports]    |
| Search     | View: All open v  Filter  Group: none v  Sort  [+ Task]    |
| Today      | Next: Midterm, Feb 12  |  2 tasks short                    |
| ...        |------------------------------------------------------------|
| PROJECTS   |                                                            |
| o CS 340   |                    (current view)                          |
| o Job hunt |                                                            |
| Tags ...   |                                                            |
| Settings   |                                                            |
+------------+------------------------------------------------------------+
```

The last view used per project is remembered on that computer (not synced).
Below 900 dp the sidebar collapses as now and the Projects rows are reached
through Ctrl+K.

## Views

All views read one filtered, grouped, sorted list built in `shared`, so the
phone and MCP can give the same answer.

### D2. Kanban view (P1, both)

Platform: both; desktop gets all columns side by side with mouse drag, the
phone's layout is its own spec.

```
| Backlog  12      | Doing  3 / 3     | Done  8          |  + Stage
|------------------|------------------|------------------|
| (o) Read ch. 7   | (o) Lab 2        | (v) Syllabus     |
|     Due Fri  2h  |     Short 1h     |                  |
|     #reading     |     3/5 steps    |  show all (8)    |
| (o) Proposal     |                  |                  |
|     blocked      |                  |                  |
| + Add            | + Add            |                  |
```

- Card: done circle, title, due (same tone colours as the list), duration,
  verdict, tags, marks for blocked / milestone / subtasks (`2/4`) / attachments.
- Card order inside a column is the app's existing task order (priority, then
  hand order). Dragging up or down uses the same rules as the list, including
  "Change the due date?". There is no second, Kanban-only order.
- Drag across columns changes stage; dropping in a Done stage completes the
  task, dragging out reopens it. Both offer Undo.
- Swimlanes: group by milestone, priority, tag or parent task (P2).
- Column headers: count; optional limit shown as `3 / 3`, turning red when
  exceeded, never blocking (P3).
- Done column shows the most recent 10 with "show all".
- Stages are added, renamed, reordered and removed from the header menu.
  Removing one asks where its tasks go.

Acceptance: a dragged card's stage survives restart and reaches the phone after
sync; completing from Today moves the card to Done; Esc during a drag cancels
with no write; a sync reload mid-drag does not drop or move the card.

### D3. Table view (P1, desktop only)

Desktop only: many editable columns and cell-to-cell keyboard movement need
width and a keyboard. The phone keeps its list.

```
[ ] Title              Stage    Priority  Start   Due     Est   Spent  Milestone
[ ] Lab 2              Doing    High      -       Jan 15  3h    1h     Midterm
[x] > Proposal (1/3)   Backlog  Normal    Jan 10  -       5h    -      -
[ ]     Outline        Done     Normal    -       -       1h    1h     -
+ Add task
```

- Inline edit: title, stage, priority, start, due, estimate, milestone, project,
  tags, waits for. Date cells take the typed syntax quick add already reads.
- Click a header to sort; drag headers to reorder, drag edges to resize, menu to
  hide columns (all stored in the saved view).
- Subtasks nest under their parent and collapse.
- Footer: count, total estimate left, total spent.
- Copy selected rows as tab-separated text (P2); paste lines to create one task
  per line (P2).
- Sorting by a column turns off row dragging until sort returns to "task order".

Acceptance: every listed field can be edited without opening the form; Enter
commits, Esc reverts; a sync reload does not overwrite a cell being typed in;
2,000 rows scroll without visible stutter.

### D4. Timeline view (P2, desktop only)

Desktop only: dragging bar ends over weeks needs width and a precise pointer. A
read-only agenda on the phone is the mobile spec's choice.

```
                 Jan 4     Jan 11    Jan 18    Jan 25
Midterm prep     .         [=========|====]    <> Feb 12
  Read ch. 7     [======]
  Practice set             [=##==##===]        waits for Read ch. 7
Proposal                        [------! due   (short)
No dates (4) v
```

- `[ ]` is the window from earliest start to due date; `##` marks the times the
  scheduler actually planned; `<>` a milestone; vertical line is today.
- Drag a bar to move both dates, an end to change one. Earliest start is never
  left after the due date.
- A task with no due date draws as an open-ended bar only if it has planned
  time; otherwise it sits in "No dates", from which it can be dragged on.
- Dependency lines between visible bars; a line running backwards is red. Moving
  a task never moves the others automatically.
- Zoom: day, week, month. Group: milestone (default), stage, none.

Acceptance: each drag changes only the dates it shows, with Undo; bars match the
task form after the edit; planned marks match the Calendar page.

## Finding and arranging

### D5. Filter, group, sort (P1, both)

- Filter on: stage, milestone, priority, tag, due (overdue, next 7 days, none),
  blocked, short or tight, completed, text (same matching as Ctrl+K).
  Values of one field combine with OR, fields with AND.
- Group: none, stage, milestone, priority, tag (a task shows under each of its
  tags), parent, project (cross-project views).
- Sort: task order (default), due, start, estimate left, title, changed.
- Platform: both; one shared function. The desktop offers the full chip bar.

Acceptance: filtered counts match the rows shown; clearing filters restores the
previous list; editing a task so it no longer matches keeps it visible until the
view is reloaded, marked "no longer matches".

### D6. Saved views (P1 use, both; editing desktop only)

- A saved view stores filter, grouping, sort, layout and columns, for one
  project or across all tasks.
- "Save view" appears when the current view differs from the stored one; menu
  has rename, duplicate, pin to sidebar, delete (with Undo).
- Built in, not deletable: All open, Due soon, Blocked.
- Editing is desktop only (long form of filters and columns); the phone opens
  them.

Acceptance: a view saved here appears on the phone with the same tasks; an
unknown filter from a newer version is ignored with a visible note, and saving
on the older device does not delete it.

## Working fast

### D7. Selection and bulk edit (P1, both)

Reuses `SelectionBar` and its Ctrl/Shift click, in every view (cards and rows;
rectangle drag on Kanban and Timeline is P3). New actions: Project, Stage,
Milestone, Remove tag, Estimate, Make subtasks of. Platform: both already have
bulk edit; the new actions should be in the shared bar.

Every bulk action is one save, one sync and one Undo (today only delete offers
Undo). Partial failure says how many failed, as `eachOf` does now.

Acceptance: changing 100 tasks' stage writes once and Undo restores each task's
own previous value.

### D8. Keyboard (P1, desktop only)

Desktop only: hardware keyboard. Existing keys keep their meaning (C and N new
task, `/` and Ctrl+K search, Esc closes, Ctrl/Shift click). Letters do nothing
while typing in a field.

| Key | Action |
|---|---|
| arrows / J K | move focus between rows or cards |
| Enter / Space | open task / select |
| Shift+arrows, Ctrl+A | extend selection, select all shown |
| Ctrl+arrows | move card to next stage or up and down |
| X | done / not done |
| M, S, P, D, T | milestone, stage, priority, due, tags menu for focus or selection |
| 1 2 3 4 | Kanban, Table, Timeline, Reports |
| F | filter |
| Ctrl+Z | undo the last change made in this window (P2) |
| ? | key list |

On the Projects page, C and N add a task to the project and stay on the page
(today they jump to Tasks), so `Shortcuts` must know about the new page.

Acceptance: create, move to Done and re-date a task without the mouse; focus is
always visible and stays on the moved card.

### D9. Drag and drop (P1, desktop only for the gestures below)

- Card between and within columns; rows to reorder (existing long-press).
- Rows or cards onto a sidebar project: moves them there (P1). Onto a milestone
  header: assigns it. Onto another task with a held modifier: makes subtask (P2).
- Files onto a card or row attach, as list rows do now (`attachmentDrop`).
- The phone has its own touch gestures (mobile spec).

The existing reorder library handles one lazy list, so cross-column and sidebar
drops need new code.

Acceptance: every drag has a menu or key equivalent and an Undo.

### D10. Quick capture (P1 in-window, both; P3 global hotkey, desktop only)

- "+ Add" at the foot of a column or table: type, Enter, stays open for the
  next. The task takes the project, the column's stage and the view's single-
  valued filters.
- The existing typed line gains `+project`, matched by unambiguous prefix
  against existing names (`03-mobile.md` section 5), otherwise left in the title.
  Stage is not typed; a column's "+ Add" sets it. This is in the shared
  parser, so it also reaches phone quick add and MCP `add_task`; every caller of
  `parseQuickAdd` needs a test before it changes.
- Tray menu "Add task" (P2) and a system-wide hotkey opening a one-line box (P3,
  desktop only: needs Windows-level key registration).

Acceptance: `essay 2h friday +cs340` creates it there; `C++ +1 review`
keeps its title.

## Structure inside a project

### D11. Milestones (P1, both)

- Name, date, optional note. Managed in a strip above the views: progress
  (done/total, time left), "due in N days", and fit: whether its open tasks can
  be finished by its date.
- Assign by menu, drag or table cell. Deleting one keeps its tasks.
- Platform: both; creating and re-dating is cheap on a phone too.

Acceptance: progress updates on completion; moving a milestone's date changes
task due dates only if the model says they inherit it, and then says which.

### D12. Dependencies (P1 in form and marks, both; graph editing P2, desktop only)

- Existing "Waits for" field and its loop prevention are used unchanged.
- Cards and rows show "blocked by X"; click goes to X.
- Timeline: draw a line by dragging from one bar's end to another (desktop only:
  precise pointer). Loops are refused with the loop named.
- A separate node-graph view is not proposed.

Acceptance: a dependency made on the Timeline appears in the form and on the
phone.

### D13. Subtasks (P1, both)

"Add subtask" in the form and table; "Make subtask of" in bulk and drag. Steps
and items inside a task are unchanged. A parent shows `done/total` and expands
in Table and Timeline. "Promote step to subtask" (P2).

Acceptance: a subtask is scheduled and reminded like any task; completing a
parent with open subtasks follows the model's rule and says so.

## Looking back and starting over

### D14. Reports (P2, desktop only page)

Desktop only: charts compared side by side; the phone gets at most a milestone
summary (mobile spec).

- Per project and date range: tasks finished per week; open vs done over time
  (burn-up toward a milestone); time spent per week; estimate vs actual by kind;
  overdue and short-on-time now.
- Every number clicks through to its tasks. No story points, velocity or
  per-person anything.
- Copy as CSV (P3).

Acceptance: totals equal the sum of the listed tasks; tasks with no recorded
completion date are counted as "date unknown", not guessed.

### D15. Templates (P2; manage desktop only, use both)

- "Save as template" from a project: stages, milestones, tasks, subtasks,
  steps, dependencies, tags, estimates; no completion, time log or attachments.
- Creating from one asks name and anchor date; dates shift by their offset.
- Built in: none beyond a default set of stages.
- Managing is desktop only (bulk authoring); the phone can start from one.

Acceptance: a new copy has new ids, dependencies pointing within the copy, and
nothing completed.

### D16. Import (P2, desktop only)

Desktop only: starts from export files and needs a wide mapping preview.

| Source | Input | Maps |
|---|---|---|
| Trello | board JSON export | lists to stages, cards to tasks, checklists to steps, labels to tags, due |
| GitHub | Issues via the user's own `gh` login or a JSON file; Projects table export (TSV, to verify) | status to stage, milestones, labels to tags, closed to done |
| Jira | CSV export (P3) | status, epic to parent, fix version to milestone |
| Any | CSV with column mapping | as chosen |

- Preview first: counts, stage mapping, what is dropped (assignees, comments;
  comments may be appended to notes by choice). Nothing is written before
  Import.
- Source ids are kept (`sourceProvider`, `sourceId`) so a second import updates
  rather than duplicates, and never overwrites a field edited here.
- One-time import, no two-way sync. Attachments are linked, not downloaded.
- One Undo removes the whole import.
- File formats must be checked against real exports before building.

Acceptance: importing the same file twice adds nothing the second time.

## What is reused

From `android/shared/.../ui` and friends: `TaskEditorHost`/`TaskForm` in
`FloatingPanel`, `SelectionBar`, `CrossDueDialog`, `SearchDialog`, `TaskSearch`
matching, `TaskLine` (project list and Completed), `RoundCheck`, `dueTone`,
`TagChips`, `DependencyField`, `rememberMovableRows` (stage and milestone
reordering), `TaskBreakdown`, `DeleteOffer`, `syncFits`, `crossing`,
`moveChanges`, `parseQuickAdd`, `duplicated`.

New: filter/group/sort and saved-view logic (shared); task card (shared, if the
mobile spec wants it); Table, Timeline, reports, import (desktop). The
calendar's `HourGrid` is hour-based and not a base for the Timeline.

`SelectionBar`'s `Bulk` type and `parseQuickAdd` are shared with the phone:
follow the caller-first rule before changing them.

## Order of work

P1: D1, D2, D3, D5, D6, D7, D8, D9 (basic), D10 (in window), D11, D12 (marks),
D13. P2: D4, D14, D15, D16 (Trello, GitHub, CSV). P3: global hotkey, stage
limits, Jira import.

## Needed from the model (`01-model.md`)

- Project: id, name, colour, notes, archived, order; optional default tags or
  scheduling hours.
- Task: project id, stage id, milestone id, parent id.
- Stage: per project, name, order, "counts as done", optional limit. Rules
  linking `completed` and stage, including recurrence, reopening, and completion
  by a device too old to know stages.
- Whether a project task must have a stage, and whether any stage (Backlog)
  holds work back from the scheduler.
- Milestone: id, project, name, date, note; whether its date acts as a deadline
  for its tasks.
- Saved view: id, optional project, name, filter, group, sort, layout, columns,
  pinned; unknown parts preserved.
- Template storage.
- `completedAt` and `createdAt` (neither exists now; reports need them).
- Subtask rules: depth, parent completion, parent estimate, delete, moving a
  parent between projects.
- One task order shared by list and Kanban (`priority` plus `placedAfter`).
- Merge behaviour for two devices deleting a stage and moving tasks into it.
- Older versions: new fields must survive their edits; note that unknown field
  names are currently discarded on reading an op (`TaskOp.checked`).
- Whether a project task with no tags still counts as Inbox.

## Open questions (owner)

1. Should Backlog tasks be scheduled and warned about like any task? (Principle
   1 says yes; a parked idea pile suggests no.)
2. Is hiding Projects until one exists right, given it is then found only by
   search and the selection bar?
3. Should dragging a milestone offer to shift its tasks' dates with it?
4. Which imports matter: Trello, GitHub, Jira, plain CSV?
5. Is a system-wide capture hotkey wanted enough to justify Windows-specific
   code?
