# Projects: overview

Status: drafts for the owner's review. Nothing here is approved or built.

Trello/Jira/GitHub Projects depth for one person: Projects with Stages,
Milestones, Subtasks, Saved views, and Kanban, Table and Timeline views. A task
in a project stays an ordinary task, scheduled and shown in widgets as now.

| File | Holds |
|---|---|
| `00-brief.md` | The request, principles, vocabulary |
| `01-model.md` | Data, rules, sync, build order. Wins over the others |
| `02-desktop.md` | Desktop features |
| `03-mobile.md` | Phone features |
| `04-research.md` | What other tools do, with sources and how well each was checked |

## Desktop and phone

Data is identical on both. Only where you can do something differs.

| Both | Desktop only | Phone only |
|---|---|---|
| Projects, stages, milestones, subtasks | Table view | Project home-screen widget |
| Kanban view (desktop: all columns, drag; phone: one stage, swipe) | Timeline view | Milestone reminders |
| Opening saved views | Editing saved views | Share sheet and voice capture |
| Bulk moves, quick add `+project` | Keyboard control, drag onto sidebar | Automations and LifeScript (the phone is the one automatic writer) |
| Progress and time spent | Report charts, import, templates, MCP and feeds | |

## Order of work

0. **Sync groundwork, shipped to both devices before any UI.** Older builds drop
   task fields they do not know, so each device must update and re-read once.
1. Projects, stages and rules in `shared`.
2. Scheduler: milestone dates, unplanned Backlog, parent estimates.
3. First release: Kanban, subtasks, milestones and reminders, filters and saved
   views, desktop Table, phone Project widget, MCP and feeds.
4. Later: Timeline, reports, templates, import, LifeScript.

## Calls made where the drafts disagreed

- One task order for list and Kanban. A draft had a second, column-only order.
- New tasks go to To do, never Backlog, which is not scheduled.
- Quick add takes `+project` only, no `/stage`.
- Subtasks and milestone reminders are in the first release.

The model file's phases 3 and 4 say what each ships in tests; where a priority
there differs from its feature table, the table wins.

## Questions for the owner

These change what gets built. Each spec lists smaller ones at its end.

1. Should an undated Backlog task get no scheduled time? Recommended: yes; a
   deadline, or a dated task waiting on it, pulls it back in.
2. Should a milestone date make its tasks count as short on time? Recommended:
   yes, without making them overdue.
3. Is a parent's estimate the total including its subtasks? Recommended: yes.
4. On the phone, should Projects sit inside Tasks (recommended) or get its own
   tab in place of another?
5. Which imports matter: Trello, GitHub, Jira, plain CSV?
