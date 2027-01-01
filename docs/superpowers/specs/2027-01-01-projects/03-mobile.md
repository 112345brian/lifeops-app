# Projects on the phone

Status: draft for the owner's review. Nothing here is approved or built.
Read with `00-brief.md`. Fields and rules belong to `01-model.md`; what this
spec needs from it is listed at the end.

The phone is for seeing where a project stands, capturing into it and moving
work along. Arranging a project is the desktop's job.

## 1. Where Projects sits

Today the bottom bar has Today, Tasks, Calendar, Routines and Settings
(`MainActivity.kt`), each a word with no icon. A sixth does not fit at large
font sizes. Projects goes inside Tasks.

- With no projects, Tasks looks exactly as it does now.
- Once a project exists, the Tasks title becomes a two-way switch,
  `Tasks | Projects`. Tag chips and `TaskView` stay on the Tasks side.
- Tapping the Tasks tab lands on the Tasks side, as a tab tap resets the view
  today.
- Back goes: task, project, project list, Tasks.
- The first project is made from the task form's Project field or the Tasks
  options sheet.
- A task row in Tasks, Today and search shows its project name in the second
  line, beside its tags.

```
 [Tasks] Projects        search  :
-----------------------------------
 Job search              Due Jan 15
 Next: Send Acme follow-up
 Short by 2 h            7 of 19

 Thesis                  Due Mar 2
 Next: Outline chapter 3
 On track                3 of 22

 Home                    No date
 Next: Call the plumber
                         1 of 6
 v Finished and archived (2)
                          (mic) (+)
-----------------------------------
 Today  TASKS  Calendar  Routines  Settings
```

Each row answers without a tap: next task, deadline fit, next milestone date,
done count. Projects that are short come first, then by next milestone date,
then the rest in the user's order.

## 2. The project screen

Three sections, chosen by chips. It opens on **Next**.

```
 < Job search                  :
 [Next]  Stages  Milestones
 ---------------------------------
 Short by 2 h for "Applications"
 ( ) Send Acme follow-up     30m
     Due Tue  -  Doing
 ( ) Tailor resume           1h
     To do  -  2/5 subtasks
 > Upcoming (3)
 > Completed (7)
                         (mic) (+)
```

- **Next** is the ordinary task list limited to the project: scheduler order,
  swipe right for done, undo, long-press drag, Select for bulk actions, and
  work that is blocked or not yet available listed apart.
- **Stages** is the Kanban view (section 3).
- **Milestones** is the phone's form of the timeline (section 4).
- Search inside a project searches that project.
- (+) and mic prefill the project.

### Kanban view

One stage fills the screen. Stage chips with counts switch stage. There is no
side-scrolling row of columns (each would be about 150dp) and no swipe between
pages, which would take the gesture the cards need.

```
 < Job search                  :
  Next  [Stages]  Milestones
 Backlog 8  To do 4  [DOING 2]  Done 7
 ---------------------------------
 | Send Acme follow-up       30m |
 | Due Tue  - Applications       |
 ---------------------------------
 | Portfolio page             3h |
 | Blocked: Pick screenshots     |
 ---------------------------------
   swipe right > Done
   swipe left  < To do
```

- Swipe right moves to the next stage, left to the previous one. The strip
  behind the card names the target stage before release. Undo follows.
- Swiping into a completing stage completes the task, through the same path as
  a tick (`TaskCompletion`).
- A blocked or not-yet-available task cannot be swiped into a completing stage;
  it springs back and says what it waits for. Other moves are allowed.
- Long-press gives "Move to..." with every stage, for jumps. Holding and
  dragging reorders within the stage. No drag across stages.
- TalkBack offers "Move to <stage>" as named actions.
- `SwipeRow` is shared and hard-codes Done and Skip. It needs caller-supplied
  labels; existing callers keep today's behaviour.

```
 Move "Tailor resume" to
   Backlog
   To do            (now)
   Doing
   Done
```

In Next, Tasks and Today, swipe right still means done. In Stages it means one
stage forward, which is why the strip is always labelled.

### Milestones in place of a timeline

A vertical agenda by date. No bars, zoom or horizontal scroll.

```
 < Job search                  :
  Next  Stages  [Milestones]
 ---------------------------------
 o  Fri Jan 8   Resume final
 |  3 of 4 - On track
 |
 o  Fri Jan 15  Applications
 |  1 of 9 - Short by 2 h
 |  ( ) Tailor resume        1h
 |  ( ) Acme cover letter    2h
 |  6 more
 |
 o  Mon Feb 1   Interviews
 |  0 of 2
 ---------------------------------
 No milestone (4)
```

Tapping a milestone expands its tasks. Its date is changed with the date picker.
Overdue milestones sit at the top until finished or moved.

## 3. Features

| Feature | Pri | Platform | Reason | Acceptance |
|---|---|---|---|---|
| Projects side of Tasks, project list | P1 | both (this layout mobile) | Needed to reach anything | No projects: Tasks is unchanged. One project: switch appears; each row shows next task and deadline fit |
| Next list | P1 | both | It is the glance | Same order and swipe behaviour as Tasks; only that project's tasks |
| Project, stage and milestone fields on the task form | P1 | both | Filing is basic | Hidden with no projects; changing project offers only its stages and milestones |
| Create, rename, archive, delete project (default stages) | P1 | both | Phone-only users need it | Works in airplane mode; delete says what happens to tasks before confirming |
| Kanban view, swipe and "Move to..." | P1 | both (swipe mobile) | Moving work along happens anywhere | One gesture moves one stage with undo; blocked task cannot be completed by swiping |
| Milestones agenda, add and re-date | P1 | both (agenda form mobile) | Dates are what you check away from the desk | Every milestone shows date, count and fit without scrolling sideways |
| Quick-add `+project` | P1 | both (shared parser) | One-line capture | See section 5 |
| Project on share sheet | P1 | mobile only | Android share | Sharing a link can be filed in a project in one extra tap |
| Edit stages (add, rename, reorder, delete, mark completing) | P2 | both | Rare, but no one should need a computer | Plain list with drag handles; deleting a stage asks where its tasks go |
| Bulk move to project, stage or milestone | P2 | both | Extends Select | Same undo and partial-failure message as current bulk actions |
| Subtasks: indented one level, count on parent, add from the task panel | P1 | both | Breaking down on the go | Parent shows n/m; deeper levels open from their parent |
| Open a saved view | P2 | both (editing desktop) | Filters built once should travel | Saved views appear as chips; table or timeline layouts show as a list |
| Voice commands | P2 | mobile only | Hands busy | See section 5 |
| Direct-share and launcher shortcut per project | P3 | mobile only | Saves one tap | Long-press icon or share sheet lists up to 3 recent projects |

## 4. Left to the desktop

| Desktop only | Why | Phone shows instead |
|---|---|---|
| Table view, cell editing | Many columns, keyboard | The list; edit in the task form |
| Timeline view with bars and date dragging | Needs width and a pointer | Milestones agenda |
| Dependency drawing or graph | Needs space | "Blocked: <task>" lines, Waits for on the form, Add next |
| Building saved views (filters, grouping, sort) | Long configuration | Opening them |
| All stages side by side | Width | One stage with counts for the others |
| Project import, export, templates | File work | Nothing |
| Cross-project roadmap | Width | The project list sorted by risk and date |

No data is hidden: every field a task has stays editable or visible on the
phone. A rotated or unfolded phone gets the same screens, not a hidden desktop
mode.

## 5. Capture

### Quick-add

`parseQuickAdd` gains `+name`: "email recruiter 20m @friday +job".

- P1. It matches an existing project by unambiguous prefix, ignoring case and
  spaces ("+jobsearch", "+job"). No match or two matches: the word stays in the
  title. Typing never creates a project. Quoted text is not read. Stage is not
  typed; new tasks go to the first `todo` stage.
- The parser is shared by the form, voice, desktop and MCP, so every caller is
  tested (`QuickAddCallersTest`).

```
 email recruiter 20m @friday +job
 Job search - 20 min - Due Fri Jan 8
 [Job search] [Thesis] [Home] [none]
 ...rest of the form...      [Add]
```

Chips show up to three recently used projects. The project is never filled in
by guesswork; only `+`, a chip, or adding from inside a project or its widget
sets it.

### Share sheet, tile, shortcut

All open the same form (`ShareActivity`), so they get the chips. "Attach link to
a task" lists each task's project and matches project names in its search. A
shared item with no project is an ordinary inbox task.

### Voice (P2)

| Said | Does |
|---|---|
| "add call the landlord to project home" | Adds to Home. The word "project" is required, so "add milk to shopping" stays a title |
| "move resume to doing" | Fuzzy task and stage match; several matches ask, as `done` does now |
| "what's next on job search" | Reads top three tasks and the next milestone |

Changes are undoable with "undo". Stage and project names are passed to the
recognizer as task names are now.

### Location

A task already has a `location` field. Projects add no location tracking and no
geofence reminders: the phone only takes a coarse fix every few hours
(`LocationReporter.kt`), too slow for "remind me when I arrive". What works
without new tracking is showing a project's widget block by place (section 6).
Capture never attaches a location by itself.

### Offline

Everything above runs on the local database with no server or computer. Changes
sync later under the existing rules (later edit of a field wins, delete is
final). Acceptance: in airplane mode, create a project, add three tasks, move one
to Done, add a milestone; all survive a restart and reach the desktop once
online.

## 6. Widgets

Both sizes follow `android/CLAUDE.md`: layout rules in the model, one composable
branching on `LocalSize`, fewer rows before smaller text.

**Project widget** (P1, mobile only: home screen). One project chosen at
placement.

```
 2x1                   4x2
 +-------------+       +---------------------------+
 | Job search  |       | Job search   Applications |
 | 6 days      |       |              6 days      |
 | Short 2 h   |       | Short by 2 h           (+)|
 +-------------+       | ( ) Send Acme follow-up   |
                       | ( ) Tailor resume         |
                       | +5 more                   |
                       +---------------------------+
```

- The 2x1 answers "how long, and am I short": next milestone, days left, fit.
  With no milestone it shows the next task.
- Rows tick off (`CompleteTaskAction`), (+) adds into the project, a tap opens
  the project. No stage moving: widgets have no swipe.
- States: nothing open ("All done"), overdue milestone ("2 days late"),
  project archived or deleted ("Choose a project").
- Acceptance: a change in the app or synced from desktop redraws it; text is
  legible at both sizes on a real launcher.

**Widget board blocks** (P2, mobile only). In the configurable widget board: a
`project` filter on the Tasks block, and a Milestones block. Existing
conditions then work, for example show Home's tasks only when near home.
LifeScript can read project and milestone counts (P3).

**Existing widgets** (P1). Project tasks appear in Up next as any task does. No
project label on widget rows; there is no room (P3 option).

## 7. Reminders

Task reminders are unchanged for project tasks. One switch per project,
"Milestone reminders", default on; both existing outputs (`ReminderSettings`)
apply.

| Reminder | Pri | When | Acceptance |
|---|---|---|---|
| Milestone short of time | P1 | First tight, again only if it turns short; "Tomorrow" snoozes | Posted once per milestone and date, as `DeadlineReminders` does; one notification names the milestone, not one per task |
| Milestone approaching | P1 | 3 days before and the morning of, if work is open | Nothing if all its tasks are done; re-dating replaces it |
| Milestone in the LifeOps calendar | P2 | With the calendar output on | One entry per milestone, removed with it |
| Upcoming milestones in daily briefing, weekly digest and Today | P2 | Within 7 days | One line each: name, days, fit |
| Quiet project | P3 | Opt-in: nothing finished or logged in 14 days | At most weekly per project |

All are mobile only: the phone is what is carried, and it already owns
reminders. All work with no server.

## Needed from the model

1. Project: name, colour, order, archived, reminder switch, optional end date.
   Phone "Due" on a project row is that date or the last milestone.
2. Stage: id, name, order, and whether it completes a task. New tasks take the
   first `todo` stage, not Backlog.
3. Rules tying completion to stage: completing anywhere moves to the completing
   stage; reopening returns to the previous stage; a blocked task cannot enter
   it; a repeating task's next one starts in the first `todo` stage.
4. Milestone: id, name, date (day or time?), project; how a task joins one. Does
   its date act as a deadline for its tasks in deadline fit and scheduling?
   "Short by 2 h" on a milestone depends on this.
5. A deadline-fit result per milestone and per project.
6. Manual order within a stage, and whether it is the same order as the task
   list's.
7. What deleting or archiving a project, stage or milestone does to its tasks,
   and what a sync does when the phone moves a task into a stage the desktop
   deleted.
8. Moving a task to another project: its stage and milestone.
9. Subtasks: depth limit; whether completing the last one completes the parent.
10. Saved view: readable on the phone, with a list fallback for layouts it
    cannot draw.
11. Whether a project has its own notes or links.

## Open questions (owner)

1. Projects inside Tasks (proposed), or its own bottom tab in place of Routines
   or Settings?
2. In the Kanban view, is "swipe right = next stage" acceptable when it means
   "done" everywhere else?
3. Should a project open on Next (proposed) or on Stages?
4. Is `+name` the right quick-add mark?
5. Milestone reminder lead time: 3 days, or configurable from the start?
6. Is one Project widget enough for P1, or should it be only a widget board
   block, with no new widget in the picker?
