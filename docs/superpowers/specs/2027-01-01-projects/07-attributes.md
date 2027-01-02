# One object, many attributes

Status: draft for the owner to check. Nothing is built.
Where this disagrees with files 00 to 06 or GitHub issues 22 to 41, this wins.

## The rule

There is one object, the task. Every distinction is an attribute. Adding a new
distinction adds one attribute and what it does: never a new type, table or copy
of the task screen. Any mix is allowed.

## Every task has

`id`, `title`. Everything below is optional.

## Attributes

| Attribute | Holds | What it makes happen | Today |
|---|---|---|---|
| Work | estimate (0 allowed), time spent, splittable, shortest block | Gets planned time | Task fields; estimate must be above 0 |
| Start | earliest date | Not planned before it | Task field |
| Due | deadline | Deadline fit, overdue, reminders | Task field |
| At | start, end or all day, travel, busy | Shows on the calendar and takes that time | Calendar events, a separate thing |
| Repeat | rule or "N times per M days", counted from date or last done, active or inactive, ends, completion log | Stays through completions; missed ones stay owed | Two things: copied tasks, and routines |
| Done | when | Leaves open lists; releases what waits | Task field |
| Parts | ordered list of task ids, "in order" flag | Nests under it; it cannot finish before them | New |
| Waits for | task ids | Blocked until they are done | Exists |
| Waiting on | free text, optional date to check again | Blocked by something outside the list | New |
| Priority | -1 to 2 | Order | Exists |
| Tags | names | Filtering, colour, default hours | Exists |
| Hours | when it may be done | Planning | Exists |
| Place | location | Shown; place conditions | Exists |
| Detail | notes, attachments, colour, steps and items | Shown | Exists |
| Source | outside system and id | Re-import updates, never duplicates | Exists |

## Names are only filters

| Screen says | Means a task with |
|---|---|
| Project | Parts |
| Milestone | Due and something it waits for, with no work |
| Routine | Repeat |
| Event | At |
| Blocked | an unfinished Waits for, or Waiting on |
| Backlog | Work, no Due, no At, and marked Someday (a tag) |

Nothing stores "this is a project".

## How attributes combine

These need a rule; the rest do not interact.

| Pair | Proposed rule |
|---|---|
| Parts + Work | The whole's estimate is its own extra work, on top of its parts. 0 is a pure container |
| Parts + Due | Parts without an earlier date of their own are planned to meet it |
| Parts + Done | Finishing the whole asks about open parts; it never finishes them silently |
| Parts, in order | Each part waits for the one before. No separate ordering system |
| Parts + Parts | A task may be a part of several wholes. It is planned and counted once |
| Parts + Waits for | Loops across both are refused on write and ignored if two devices make one |
| Repeat + Done | Done is not set; each completion is logged |
| Repeat + Due | The due date is the next occurrence's |
| Repeat + Waits for it | The waiter is released by the next completion after the link is made |
| Repeat + Parts | Each occurrence starts with its parts open again |
| At + Work | The work happens in that slot; no other time is planned |
| At + Done | Optional. An event that has passed needs no tick |

## Views

List, Kanban, Table, Timeline and Calendar are questions about attributes. Kanban
columns are Blocked, Ready, Doing (has time logged or a running timer) and Done,
worked out from the task, not stored.

## What this removes from the drafts

Project, Stage, Milestone and Subtask types; `projectId`, `stageId`,
`milestoneId`, `parentId`; custom per-project stages; most of `01-model.md`
sections 2 and 4. Saved views, libraries and most prior-art features still apply.

## What it costs

- Routines and repeating tasks merge into Repeat. History must move without loss,
  and owed counts must survive.
- Events from other apps' calendars are read as tasks with At, but the calendar
  still owns them. LifeOps does not write them back beyond what it does now.
- Older builds drop attributes they do not know, so both devices must update
  before either writes new ones.

## Please check

1. Parts and Waits for are kept apart, so a blocker is not shown as a child.
   Should they be one link instead?
2. A whole's estimate adds to its parts. The drafts had it include them.
3. Fixed Kanban columns, no custom ones. Enough?
4. Repeat unblocks a waiter after one completion. Right?
