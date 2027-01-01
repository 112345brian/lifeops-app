# Projects: open-source prior art

Status: draft for the owner's review. Nothing here is approved or built.
Checked 2027-01-01; recheck by 2027-07-01. Hosted tools are in `04-research.md`.

Owner's rule: prior art is adopted by default. We copy behaviour only, never code,
text or branding (this matters most for the GPL, AGPL and fair-use projects).
Nothing was installed or tried. Tags: **[doc]** project page or docs read through a
summarising fetch; **[src]** repository file or metadata read directly; **[search]**
search summary only, page not checked. "Not found" does not prove absence.

## 1. The tools

Licence and activity are from the GitHub API **[src]**; `NOASSERTION` was read further.

| Tool | Licence | State (latest release) | Has, and our specs lack |
|---|---|---|---|
| [Vikunja](https://vikunja.io/features/) | AGPL-3.0 (paid Pro add-on) | Active, 2.9.1, Dec 2026 | Related / duplicate links; relative and absolute reminders; collapsible columns; hard WIP limit; indented multi-line add makes subtasks; nested projects; CalDAV; Todoist import |
| [Super Productivity](https://github.com/super-productivity/super-productivity) | MIT | Very active, 21.0.0, Dec 2026 | Idle-time prompt; worklog and timesheet; day-capacity planner; project folders; project notes; custom and Eisenhower boards; miss policy for repeats; local API and URL actions; end-of-day reflection |
| [Tasks.org](https://tasks.org/) | GPL-3.0 | Very active, 15.16.1, Jan 2027 | Snooze choices; quiet hours; reminders that survive swiping; arrive/leave reminders; random reminders; Tasker actions; CalDAV |
| [Taskwarrior](https://taskwarrior.org/docs/commands/) | MIT | Active, 3.6.0, Nov 2026 | Contexts (a sticky global filter); undo; "ready" report; boost for tasks that block others; annotations; JSON export |
| [Taskcheck](https://github.com/00sapo/taskcheck) (Taskwarrior scheduler) | AGPL-3.0 | Small, active, 1.7.0, Nov 2026 | Dry-run preview of a plan and undo of it; project timelines; iCal output |
| [Org mode](https://orgmode.org/manual/Effort-Estimates.html) | GPL (part of Emacs; not re-checked) | Active (not re-checked) | Estimate totals per column and day; filter to work that fits a time slot; ordered subtasks |
| [Obsidian Tasks](https://publish.obsidian.md/tasks/Getting+Started/Task+Dependencies) | MIT | Very active, 8.8.1, Dec 2026 | Cancelled status; "is blocking" filter; postpone menu; delete-on-completion |
| [Obsidian Kanban](https://github.com/community-archive/obsidian-kanban) | GPL-3.0 | Unmaintained; last release May 2024 | Markdown-backed boards |
| [Logseq](https://github.com/logseq/logseq) | AGPL-3.0 | Active, 2.0.4; DB version still testing | Nothing confirmed for projects |
| [Kanboard](https://docs.kanboard.org/v1/user/) | MIT | Maintenance mode, 1.2.60, Dec 2026 | Per-column automatic actions; cumulative flow, lead and cycle time; typed search; per-subtask timers |
| [Planka](https://github.com/plankanban/planka) | Fair Use licence (not open source); Pro separate | Active, 2.3.1, Nov 2026 | Custom fields; Markdown card notes; webhooks |
| [Plane](https://github.com/makeplane/plane) | AGPL-3.0 | Very active, 1.5.3, Dec 2026 | Cancelled state; auto-archive; drafts; four dependency types; shifting dependents (Pro) |
| [OpenProject](https://www.openproject.org/docs/user-guide/gantt-chart/scheduling/) | GPL-3.0 (Enterprise add-ons) | Very active, 18.0.3, Dec 2026 | Lag; working-day scheduling; per-item manual or automatic dates; [baseline comparison](https://www.openproject.org/docs/user-guide/work-packages/baseline-comparison/) (Community: since yesterday only) |
| [Leantime](https://github.com/Leantime/leantime) | AGPL-3.0 | Very active, 3.19.1, Dec 2026 | Goals and metrics; project dashboards and status updates; docs; retros; CSV and many imports |
| [Focalboard](https://github.com/mattermost-community/focalboard) | Mixed (`NOASSERTION`) | Standalone repo says unmaintained; 8.0.0, Jun 2024 | Nothing further found |
| [AppFlowy](https://github.com/AppFlowy-IO/AppFlowy) | AGPL-3.0 | Very active, 0.16.0, Dec 2026 | Freeform database fields; nothing else confirmed |
| [FluidCalendar](https://github.com/dotnetfactory/fluid-calendar) | MIT | Active, 1.5.0, Sep 2026 | Nothing: auto-scheduling and buffers exist here already |

Already in LifeOps, so not adopted again (seen in code **[src]**): repeats from
completion with end date, count and skipped dates; Pomodoro; pinned blocks;
splitting and minimum block; buffers; a "Tomorrow" snooze on deadline reminders.

## 2. Dependencies

| Tool | How | Loops |
|---|---|---|
| **LifeOps today** | Finish-to-start "waits for". A blocker is also owed by its waiters' deadlines (`Feasibility.kt`) **[src]** | Refused on write; ignored if a merge makes one |
| Vikunja | `Blocking` and `Precedes` relations among others; enforcement not stated **[doc]** | Not found |
| Super Productivity | None found (request #2173 is closed; no dependency field found by code search) **[src]** | n/a |
| Taskwarrior | `depends`; blocked tasks leave "ready", lose urgency, blockers gain it **[doc]** | Detected **[search]** |
| Taskcheck | Says scheduling respects them; method not described **[doc]** | Not found |
| Org mode | Open children block a parent; `ORDERED` makes siblings sequential; can be overridden **[doc]** | Tree order, so none |
| Obsidian Tasks | `id` / `dependsOn`; "blocked" and "blocking" look one link deep **[doc]** | Only a warning to users |
| Plane | Finish-start, start-start, finish-finish; red line when broken; dragging shifts linked bars (Pro) **[doc]** | Not stated |
| OpenProject | Follows with lag; automatic mode moves successors by working days, manual mode ignores **[doc]** | Not checked |
| Leantime | "Dependencies" listed, no detail **[doc]** | Not found |
| Tasks.org, Planka, Kanboard, Logseq, AppFlowy, Focalboard | Not confirmed either way | n/a |

We already lead on scheduling. Take the display ideas (blocking filter, sequential
subtasks, optional shift, lag); keep one stored link type.

## 3. Adopt

P1 first release, P2 next, P3 later. Items needing new task fields or settings keys
go into phase 0 of `01-model.md`.

| # | Feature | From | P | Platform | Accepted when |
|---|---|---|---|---|---|
| A1 | "Blocking N" mark and filter | Obsidian Tasks, Taskwarrior | P1 | Both | A task with two open waiters shows 2; finishing it clears the mark |
| A2 | Estimate left totalled per column, group and milestone | Org | P1 | Both | Header equals the sum of the cards' remaining time, parents not counted twice |
| A3 | "Fits in" filter (estimate at most 15, 30, 60 min), hiding blocked | Org | P2 | Both | At 30 min only unblocked tasks with 30 min or less left show |
| A4 | "Do subtasks in order" on a parent | Org | P2 | Both | Only the first open child is ready; older builds see ordinary waits |
| A5 | Dropped (won't do) outcome, distinct from done | Plane, Obsidian Tasks | P2 | Both | A dropped task takes no time, releases waiters, and counts in no throughput |
| A6 | Related and duplicate links | Vikunja, Plane | P3 | Both | Adding on one task shows on the other; scheduling is unchanged |
| A7 | Lag on a wait ("2 days after") | OpenProject | P3 | Both (set on desktop or phone form) | The waiter is not planned until the lag has passed after completion |
| A8 | Dragging a bar offers "move dependents too" | Plane, OpenProject | P2 | Desktop only | Declined: only that bar moves. Accepted: dependents move, one Undo |
| A9 | Preview before re-dating a milestone or bulk change | Taskcheck | P2 | Desktop only | Lists tasks that would become or stop being short; cancel writes nothing |
| A10 | Daily load strip against available hours | Super Productivity | P2 | Desktop only | Each day equals the planner's load for that day |
| A11 | Milestone slip: first date kept and shown | OpenProject baseline | P3 | Both | Moving Feb 12 to 19 shows "+7 days"; moving back removes it |
| A12 | "Changed since" list per project | OpenProject baseline | P3 | Desktop only | Lists tasks added, finished, re-dated or removed from the project since the date |
| A13 | Lead time per finished task (created to done) | Kanboard | P2 | Desktop only | Tasks without a created time are counted as unknown |
| A14 | Stage history, then cumulative flow and cycle time | Kanboard | P3 | Desktop only | Two stage moves produce two dated entries and the chart matches them |
| A15 | Worklog: sessions by day and project, editable, CSV | Super Productivity, Kanboard | P2 | Desktop only | Day totals equal `spentJson` sessions; an edit changes the task's spent time |
| A16 | Idle prompt while a desktop timer runs | Super Productivity | P2 | Desktop only | After N idle minutes, keep or discard; discard removes exactly that span |
| A17 | Export a project or everything, JSON and CSV | Taskwarrior | P2 | Desktop only | Export then CSV import gives the same titles, stages, dates and parents |
| A18 | Todoist and Vikunja import | Vikunja, Super Productivity | P3 | Desktop only | As D16: preview, no duplicates on a second run |
| A19 | Indented pasted lines become subtasks | Vikunja | P2 | Desktop only | A parent line and two indented lines make one parent, two children, one Undo |
| A20 | Project links and attachments | Super Productivity, Leantime | P2 | Both | A link added on the phone opens on desktop |
| A21 | Project status update: dated note, on track or not | Leantime | P3 | Both | Latest update shows on the project list; older ones stay |
| A22 | Project goal with a number (3 of 10 applications) | Leantime | P3 | Both | Updating the number changes the project header |
| A23 | End-of-week note beside the weekly review | Super Productivity | P3 | Both | The note is stored by week and readable later |
| A24 | Project folders | Vikunja, Super Productivity | P3 | Both | Moving a project into a folder changes no task |
| A25 | Sticky "focus on project" across Today and lists | Taskwarrior | P3 | Both | Set and clear in one action; the schedule itself is unchanged |
| A26 | Collapse a Kanban column | Vikunja | P2 | Desktop only | Collapsed state survives restart; count stays visible |
| A27 | Typed filters in search (`due:week stage:doing`) | Kanboard | P3 | Desktop only | Same rows as the equivalent filter chips; unknown words match as text |
| A28 | Optional custom fields (text, number, date, choice) | Planka, AppFlowy | P3 | Both (define on desktop) | A value survives an edit from a build without the field |
| A29 | Markdown in notes, shown formatted | Planka | P3 | Both | Stored text is unchanged; older builds show it as plain text |
| A30 | Per-task and milestone reminders: at a time, or before a date | Vikunja | P2 | Mobile only | "1 day before due" moves when the due date moves |
| A31 | Snooze choices on reminders | Tasks.org | P2 | Mobile only | 1 hour, tonight, tomorrow; no task date changes |
| A32 | Quiet hours | Tasks.org | P2 | Mobile only | Nothing posts inside them; held reminders post after |
| A33 | Keep-until-handled reminder, per project | Tasks.org | P3 | Mobile only | Swiping it away brings it back until done or snoozed |
| A34 | Arrive or leave reminders | Tasks.org | P3 | Mobile only | Off by default; permission asked only on first use (see conflict 3) |
| A35 | Intents for automation apps (add to project, complete) | Tasks.org, Super Productivity | P3 | Mobile only | An intent with a project name files the task there |
| A36 | Read-only `.ics` of milestones and due dates | Taskcheck, Vikunja | P3 | Desktop only | A calendar app shows each milestone on its date |

## 4. Not adopted

| Feature | Reason |
|---|---|
| Assignees, sharing, roles, guests, comments, subscriptions, SSO, intake | Multi-user only |
| Cycles, sprints, story points, burn-down by points, retros | Team ceremony; brief excludes it |
| Two-way CalDAV sync | A second sync engine beside the operation log; conflicts would lose fields |
| Webhooks and a separate automatic-actions builder | LifeScript, MCP and feeds cover it; `01-model.md` rejects a second rule builder |
| Two-way issue-tracker sync | `feed_upsert` already brings outside work in |
| Markdown files as the store; delete on completion | Breaks sync, history and reports |
| Urgency score, random reminders | A second ordering beside priority and deadlines; random nags add noise |
| Wikis, idea boards, strategy canvases, screen recording | Not task management |
| New dependency types (start-start, finish-finish) | The planner orders work by finish-to-start only; revisit if asked |

## 5. Conflicts with the current specs

1. **A5** needs a new field. An older build would see the task only as done, and
   `01-model.md` section 4 has no dropped case.
2. **A8** relaxes D4's "moving a task never moves the others automatically": it stays
   true unless the user accepts the offer.
3. **A34** contradicts `03-mobile.md` section 5 (no geofence reminders). It needs
   Android geofencing and background location, not the coarse fix used now.
4. **A14** reverses the recommendation on open question 5 (no stage history).
5. **A27, A28** go against `04-research.md`'s "skip query language, custom fields at
   first"; they are P3 for that reason.
6. **A4** stores real waits-for links, so reordering children must rewrite them, and
   `checkedDependencies` must keep refusing loops. **A7** must not change the format
   of `dependenciesJson`: older builds read only a list of ids.
7. Vikunja blocks drops at the WIP limit; our soft limit (D2) is kept.
