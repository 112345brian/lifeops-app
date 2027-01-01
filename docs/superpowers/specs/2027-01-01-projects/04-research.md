# Research: project tools, seen from one person

Status: draft for the owner's review. Researched 2027-01-01. No app was installed
or tried. `01-model.md` is the authority on fields; this is input to it.

Source tags (as in `docs/similar_apps.md`):

- **[help]** vendor help or developer docs (read through a page summariser)
- **[store]** vendor marketing page
- **[review]** user comment or third-party article
- **[search]** seen only in a search result summary, page not checked

Claims about LifeOps come from reading and grepping the code on `master`.

## The tools, briefly

- **Trello**: cards in lists; calendar, table, timeline, dashboard and map views
  ([help](https://support.atlassian.com/trello/docs/trello-views/)); rules, card
  buttons and date-driven automation, recurring due dates, mirrored cards
  ([search](https://support.atlassian.com/trello/docs/create-and-manage-automations/),
  [search](https://support.atlassian.com/trello/docs/repeating-an-action-in-trello/),
  [search](https://www.atlassian.com/blog/trello/card-mirroring-and-jira-lists)).
- **Jira**: a backlog that feeds the board or sprint
  ([help](https://support.atlassian.com/jira-software-cloud/docs/enable-the-backlog/));
  timeline with epics, dependencies, sprints and releases
  ([search](https://confluence.atlassian.com/jirasoftwarecloud/manage-epics-on-the-roadmap-976172306.html));
  burndown, velocity, query-language saved filters
  ([search](https://www.atlassian.com/software/jira/guides/reports-dashboards/resources)).
- **GitHub Projects**: table, board, roadmap; custom fields, iterations,
  sub-issue progress
  ([help](https://docs.github.com/en/issues/planning-and-tracking-with-projects/understanding-fields));
  auto-status, auto-add, auto-archive
  ([help](https://docs.github.com/en/issues/planning-and-tracking-with-projects/automating-your-project/using-the-built-in-automations));
  blocked-by links with a Blocked mark on cards
  ([help](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/creating-issue-dependencies));
  roadmap zoom and milestone markers
  ([search](https://docs.github.com/en/issues/planning-and-tracking-with-projects/customizing-views-in-your-project/customizing-the-roadmap-layout)).
- **Linear**: projects with milestones, initiatives above them, cycles, triage,
  saved views ([help](https://linear.app/docs/conceptual-model)). Unfinished
  work rolls into the next cycle
  ([help](https://linear.app/docs/use-cycles)). Triage: accept, decline,
  duplicate, snooze ([help](https://linear.app/docs/triage)).
- **Todoist**: sections as board columns, sub-tasks
  ([help](https://www.todoist.com/help/articles/use-the-board-layout-in-todoist-AiAVsyEI));
  filter queries
  ([help](https://www.todoist.com/help/articles/introduction-to-filters-V98wIH));
  one-line natural-language add
  ([search](https://www.todoist.com/help/articles/use-task-quick-add-in-todoist-va4Lhpzz));
  separate start date and deadline
  ([help](https://www.todoist.com/help/articles/introduction-to-deadlines-uMqbSLM6U));
  streaks and goals
  ([search](https://todoist.com/help/articles/introduction-to-karma-OgWkWy)).
- **TickTick** (solo favourite): list, kanban, a light timeline, filters, task
  templates, habits, Pomodoro, Eisenhower matrix
  ([search](https://help.ticktick.com/articles/7055782331050622976),
  [search](https://help.ticktick.com/articles/7055782240994721792),
  [search](https://zapier.com/blog/ticktick-vs-todoist)).
- **Things 3** (solo favourite): headings inside a project
  ([search](https://culturedcode.com/things/support/articles/2803577/)), a This
  Evening section and a Logbook of everything finished
  ([search](https://culturedcode.com/things/features/)). No kanban
  ([search](https://thedigitalprojectmanager.com/tools/things-3-review/)).

## Capability inventory

"Has" is LifeOps today. Call: keep (as they do it), adapt, skip.

| Capability (where) | Call | Why | LifeOps has |
|---|---|---|---|
| Projects (all) | keep | Coursework and a job search need a container | No. Tags only (`TaskView.Named`) |
| Stages / columns (Trello, GH, Todoist) | adapt | Per project, a few fixed defaults, no workflow admin | No |
| Kanban view (all but Things) | keep | The most asked-for picture of a project | No. "Board" means widgets |
| Table view, inline edit (GH, Trello) | keep | Fastest way to fix dates and estimates in bulk | List with sheet editing; no table |
| Timeline view (Jira, GH, Linear, TickTick) | adapt | Read and drag dates; draw bars from planned blocks too | Calendar view with drag; no timeline |
| Calendar view (Trello, Todoist) | keep | Done; add a project filter | Yes (`CalendarBoard`) |
| Dashboard / map views (Trello, Jira) | skip | One progress line covers it; location is rare | Location text field |
| Milestones (Linear, GH) | keep | A dated checkpoint is what a course or release needs | Deadlines only |
| Initiatives / portfolio (Linear, Jira) | skip | One level of project is enough for one person | No |
| Subtasks / epics (all) | adapt | One level first; steps stay for the small stuff | Steps and item sets, no child tasks |
| Checklists (Trello) | keep | Done | Steps, items |
| Dependencies (Jira, GH) | keep | Show a Blocked mark and the chain | "Waits for", used by scheduler; on the form |
| Sprints / cycles / iterations | adapt | At most an optional "this week" commitment; no points | Scheduler already fills the week |
| Auto-rollover (Linear) | skip | Rescheduling already moves unfinished work | Scheduler, missed habits stay owed |
| Backlog (Jira) | adapt | A stage the scheduler ignores, so ideas do not crowd today | No. Every open task is schedulable |
| Triage / inbox (Linear) | adapt | File, snooze or drop what was captured fast | Inbox = untagged tasks; earliest start snoozes |
| Story points, velocity, capacity | skip | Estimates in time already exist | Estimates, learned durations (`task_stats`) |
| Burndown / insights (Jira, GH) | adapt | Remaining time against each milestone, "will it fit" | Deadline fit, time logs; no chart |
| Custom fields (GH, Jira, Trello) | skip first | Priority, dates, estimate, tags cover most | Those, plus colour, location, kind |
| Saved views / filters (all) | keep | One-person dashboards without a query language | Search and tag views; nothing saved |
| Filter query language (JQL, Todoist) | skip | Chips are enough; LifeScript exists for power use | LifeScript rules |
| Quick add in one line (Todoist) | keep | Extend with a project token | Yes. `#` already means tag |
| Task and project templates (TickTick, GH) | keep | A class assignment or release repeats | No |
| Recurrence (all) | keep | Done | Yes, including after-done |
| Automation rules, buttons (Trello, GH) | adapt | Only: done moves to Done stage; auto-archive; feed to project | LifeScript rules, feeds |
| Bulk edit (all) | keep | Add move-to-project and move-to-stage | Yes, phone and desktop (`Bulk`) |
| Archive / Logbook (Things, GH) | keep | Finished projects must leave view without deletion | Completed view; no archive |
| Keyboard shortcuts, command palette (Linear) | keep | Desktop speed is why people like these | N, C, /, Ctrl+K search |
| Time tracking, Pomodoro (TickTick) | keep | Done; add totals per project | Yes |
| Habits (TickTick) | keep | Done | Routines |
| Eisenhower matrix (TickTick) | skip | Priority plus deadline already orders work | Priority -1..2 |
| Karma, streak scores (Todoist) | skip | Invites the guilt solo users describe | Routine history |
| Attachments, notes (all) | keep | Add project-level notes | Task notes, attachments |
| Issue and PR links (GH, Linear) | adapt | Bring in through a feed, link out | `feed_upsert` via MCP |
| Mirrored cards (Trello) | skip | A task is in at most one project; saved views cross-cut | n/a |
| Assignees, comments, permissions, SLAs | skip | Nobody else is there (brief) | n/a |
| Undo | keep | Dragging cards makes mistakes | Phone only, mostly on completing |
| Data export | keep | Self-hosted users expect it | No user-facing task export found |

## What solo users complain about

- Team ceremony with no team: points, sprints, assignees, and status columns that
  only the author reads; stale boards become a source of guilt. One essay
  ([review](https://dev.to/simple_memo/the-issue-tracker-was-built-for-a-team-i-dont-have-4pli)).
- Boards go stale; Trello handles nested sub-tasks poorly; hosted Jira is slow
  and packed with features; a tracker away from the code makes updating tedious
  ([review, one HN thread](https://news.ycombinator.com/item?id=21905423)).
- Configuring Jira can take more time than the work
  ([search](https://ones.com/blog/the-solo-developers-guide-to-project-management-tools-that-actually-work/));
  Linear assumes a team
  ([search](https://dev.to/devtoolpicks/best-linear-alternatives-for-indie-hackers-in-2026-honest-picks-2h34)).
- Things 3: no kanban
  ([search](https://thedigitalprojectmanager.com/tools/things-3-review/)).
- Praise, for contrast: GitHub users like tasks kept next to the work (HN thread
  above).

Evidence is thin: no Reddit threads surfaced, and many search hits were
affiliate or vendor blogs.

Design consequences: nothing may require grooming; a card moves to Done by being
completed anywhere; no red wall of overdue cards; Stages are optional.

## Desktop and mobile elsewhere

| Tool | Phone gets | Phone lacks or does worse |
|---|---|---|
| Trello | Board, calendar, map; offline in app only ([search](https://community.atlassian.com/forums/Trello-questions/Offline-Use/qaa-p/3259532)) | Table, timeline, dashboard, per an old request ([search](https://jira.atlassian.com/browse/TRELLO-559)) |
| Jira | Board | Timeline view being removed from mobile ([search](https://community.atlassian.com/forums/Jira-articles/Changes-coming-to-Timeline-views-in-Jira-s-mobile-app/ba-p/3215457)); no list view for some projects ([search](https://jira.atlassian.com/browse/JRACLOUD-78249)) |
| GitHub | Issues, notifications ([help](https://docs.github.com/en/get-started/using-github/github-mobile)); project views since a 2022 beta ([search](https://github.blog/2022-10-11-on-the-go-with-github-projects-on-github-mobile-public-beta/)) | Beta users reported slow large projects and weak editing ([search](https://github.com/orgs/community/discussions/35791)); may be fixed |
| Linear | Inbox, snooze, quick create, share a screenshot, push, status updates ([store](https://linear.app/mobile)) | Pitched as a companion to desktop |
| Todoist | Board, calendar, widget capture | No table layout, no collapsing columns, no board in Upcoming, no sub-task expand in filters ([help](https://www.todoist.com/help/articles/use-the-board-layout-in-todoist-AiAVsyEI), [help](https://www.todoist.com/help/articles/introduction-to-filters-V98wIH)); global quick-add is desktop only ([search](https://www.todoist.com/help/articles/use-task-quick-add-in-todoist-va4Lhpzz)) |
| Things | Drag-in Magic Plus button, share-to-inbox | Global Quick Entry is Mac only ([search](https://wikipedia.com/wiki/Things_(software))) |

Pattern: phone does capture, triage, check-off, notify, glance. Desktop does
restructuring: table, timeline, bulk changes, keyboard.

Suggested for LifeOps (data identical everywhere):

- **Both**: projects, stages, subtasks, milestones, project list and detail,
  Kanban view (phone: one column at a time, move by swipe or menu, not only
  drag), saved views (open and use).
- **Desktop only**: Table view, Timeline editing, building complex saved views,
  template editing, command palette. They need width, hover or keys.
- **Mobile only**: widgets, notification actions, share sheet, tile, voice,
  one-swipe triage. These are Android surfaces, and largely exist.

## Ranked shortlist

1. Projects with a project list, progress, archive; tasks unchanged otherwise
   (P1, both).
2. Stages and the Kanban view, completion moves to Done (P1, both).
3. Milestones, with remaining time against each through the existing deadline
   fit (P1, both). This is the part the others do poorly for one person.
4. A Backlog stage the scheduler leaves alone, with a fast triage pass (P1,
   both).
5. Subtasks, one level, with parent progress and a Blocked mark for "waits for"
   (P1, both).
6. Quick add, widgets and MCP understand projects and stages (P1, both).
7. Saved views with filter, group, sort, layout (P2, both; building is richer on
   desktop).
8. Table view with inline and bulk edit (P2, desktop only).
9. Project and task templates (P2, both to use, desktop to edit).
10. Timeline view with milestones and dependencies (P2/P3, desktop only).
11. Task export, undo on desktop, keyboard palette (P3).

Skip: story points, velocity, sprints with ceremony, initiatives, custom fields
at first, query language, karma, anything multi-user.

## Open questions

- Does a Backlog task with a deadline stay unscheduled, or does the deadline
  pull it out? (Recommended: the deadline wins, visibly.)
- Which quick-add token names a project, given `#` is taken by tags?
- Is a weekly commitment wanted at all, or is the scheduler's week enough?

## Not checked

Vendor pages for Trello mobile, current GitHub Mobile project support, Jira
automation, GitHub Insights charts and TickTick's platform split were not
readable or not found. Re-check before relying on those rows.
