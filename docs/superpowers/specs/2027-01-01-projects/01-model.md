# Projects: data model and rules

Status: draft for the owner's review. Nothing here is approved or built.
Authority on fields and rules; see `00-brief.md`.

Paths below are under `android/`. `S/` is `shared/src/jvmSharedMain/kotlin/com/lifeops/briefing/`,
`A/` is `app/src/main/kotlin/com/lifeops/briefing/`, `D/` is `desktop/src/main/kotlin/com/lifeops/desktop/`.

## 1. What the code does today, and what follows from it

- A task is synced as one operation per change, each field taking the value with the highest
  (time, device, value); a delete is final (`S/sync/TaskOps.kt`, `materialize`, `changes`).
- `TaskOp.checked` **drops any key it does not know**. A new task field is therefore invisible to an
  older device, which never overwrites it (it only says fields it changed). See section 7 for the cost.
- Scheduling hours and tag settings are plain text keys in the same log, under the id `hours` with the
  prefix `h:` (`S/sync/HourOps.kt`, `S/tags/Tags.kt`), held on the phone in `hour_settings`.
  **Older devices keep and relay any `h:` key, including ones they do not understand**, and
  `hourSets()` (`S/scheduling/HourSets.kt`) ignores unknown prefixes.
- Every planner call already receives the parsed settings (`WorkHours.sets`).

So: **per-task links are new task fields; Projects, Stages, Milestones and Saved views are settings
keys.** No new table, no new op kind, no new Firestore rule.

## 2. Entities

### 2.1 Project

Keys `proj:<pid>:<field>`. `pid` is 12 random characters, no `:`.

| Field | Value | Rule |
|---|---|---|
| `name` | text | Required, trimmed, at most 60. A project with no name does not exist. Unique among live projects, ignoring case, checked on write only. |
| `colour` | `#RRGGBB` | Default `nextColour` (`S/tags/Tags.kt`). |
| `notes` | text | Optional, at most 10 000. |
| `status` | `active`, `paused`, `done`, `archived` | Default `active`. Anything unknown reads as `active`. |
| `target` | `2027-03-01` | Optional. Shown and reported only; no effect on scheduling (use a Milestone for that). |
| `order` | integer | Order in project lists; ties by `pid`. |
| `remind` | `0` or empty | Milestone reminders, on unless `0`. |
| `gone` | `1` or empty | Deleted. |

Rules: a task is in at most one project. A project has no priority, hours or estimate of its own (P3,
see open questions). Archive is offered first; delete is the second choice.

### 2.2 Stage

Keys `proj:<pid>:stage:<sid>:<field>`: `name`, `kind`, `order`, `limit` (optional soft card limit), `gone`.

`kind` is one of:

- `backlog`: parked, not planned (section 5).
- `todo`: open, not started.
- `doing`: open, in progress.
- `done`: completed.

A new project gets Backlog, To do, Doing, Done with `sid` = its kind. Stages can be added, renamed,
reordered and removed. A project always keeps at least one `todo` stage and one `done` stage; if a
merge of concurrent removals breaks this, readers add the default of that kind back.

### 2.3 Milestone

Keys `proj:<pid>:mile:<mid>:<field>`: `name` (required), `due` (`2027-02-14` means end of day, or
`2027-02-14 17:00`, parsed by `parseDueAt`), `order`, `done` (`1`, set by the user), `notes` (optional), `gone`.

A milestone is not a task: no estimate, no time, no stage. Its progress is computed from its tasks. A
task has at most one, and only from its own project.

### 2.4 New task fields

All optional, in `SyncTask`, `OwnedTaskEntity`, `fields()`, `checked()` and `materialize`.

| Field | Type | Meaning |
|---|---|---|
| `projectId` | String? | Null is no project. |
| `stageId` | String? | Stored choice; read through `effectiveStage`. |
| `milestoneId` | String? | |
| `parentId` | String? | Makes it a Subtask. |
| `completedAtEpochMillis` | Long? | When it was finished. |
| `createdAtEpochMillis` | Long? | Set on create; null for older tasks. |

Reads never trust a link: an id that names nothing live reads as null, and the stored value is kept
(so undoing a delete restores everything).

### 2.5 Subtask

A Subtask is a full task with `parentId`.

- Depth: writes refuse more than 3 levels below a top task; reads accept any depth.
- Loops: a write that would make one is refused. Two devices can still make one together; as with
  dependencies (`S/availability/Dependencies.kt`), **every parent link that is part of a loop is
  ignored**.
- Project: a subtask's effective project is its top ancestor's. Writes also copy `projectId` down the
  subtree, so that a deleted parent leaves its children in the project.
- A subtask has its own stage, milestone, deadline, priority, tags. Creating one copies the parent's
  tags once. A Kanban view may show it as its own card.
- Deleting a parent: the UI asks "keep subtasks" (move them to the grandparent) or "delete all".
  A parent deleted by an older device leaves children with a dead link, so they read as top level.
- Finishing a parent never finishes its children. The UI asks; a widget tick finishes the parent only.
  Open children stay open and listed.
- A child cannot wait for its ancestor (refused on write; the scheduler already orders it first).

**Steps and item sets** (`S/Shapes.kt`, `itemsJson`) stay lightweight, inside one task. New writes keep
a task either broken down or a parent, not both. "Make this step a subtask" (P2) creates the subtask
and marks the step removed.

### 2.6 Saved view

Keys `view:<vid>:name`, `view:<vid>:spec`, `view:<vid>:order`, `view:<vid>:pinned`, `view:<vid>:gone`. `spec` is one JSON string:

```json
{"layout":"kanban|table|timeline|list",
 "filter":{"projects":[],"stageKinds":[],"tags":[],"priorities":[],"milestones":[],
           "due":"overdue|week|month|none|any","blocked":false,"fit":"any|short|tight","done":false,"text":""},
 "group":"stage|project|milestone|priority|tag|parent|none",
 "sort":[["deadline","asc"]],
 "columns":["title","stage","deadline","estimate","spent"]}
```

The whole spec is one value (later edit wins). Editors keep keys and layouts they do not know. An
unknown layout opens as a list.

### 2.7 Order in a column

There is one task order. A column is the project's task list filtered to one stage, in `inTaskOrder`,
and dragging a card up or down does what dragging it in the list does (`placedAfter`, "Change the due
date?"). No Kanban-only order or field. Done columns sort by `completedAtEpochMillis`, newest first.

## 3. How it relates to what exists

| Existing | Relation |
|---|---|
| Tags | Unchanged, many per task. A project is not a tag. "Make a project from this tag" (P2) sets `projectId` on its tasks and leaves the tag. |
| Waits for | Unchanged, may cross projects. Being blocked is not a stage; cards show it from `waitingOn`. |
| Steps, item sets | Section 2.5. |
| Recurrence | The next instance (`nextInstance`, `S/data/Recurrence.kt`) keeps project and parent; clears stage, milestone, `completedAt`; sets a new `createdAt`. Subtasks are not copied (P3). `isUntouchedSuccessor` also requires `stageId == null`. `rollMissed` (`A/data/OwnedTaskRepository.kt`) moves children to the replacement as it already moves waiters. |
| Priority, `prioritySource` | Unchanged. Do not add a "from project" source: older devices reject out of range values. |
| Duplicate (`S/tasks/Duplicate.kt`) | Keeps project, parent, milestone; clears stage, `completedAt`. |
| Completion | Section 4. |
| "Board" | Means the widget board. Code and UI say Stage and Kanban view. |

## 4. Stage and completed

`completed` is the truth. Stage is a view of open work plus a preference.

```
effectiveStage(task, project):
  s = the live stage named by task.stageId, if any
  if task.completed: s if s.kind == done, else the first done stage
  else:              s if s.kind != done, else the first todo stage
```

Consequences, none of which need a write:

- A widget tick, notification, voice command, rule, FlowSavvy import or **older device** that finishes a
  task moves its card to Done.
- Reopening returns the card to the stage it was in.
- A merge can never leave an open card in Done or a finished one elsewhere.

Writes:

- Drag to a done stage: finish through `completedWithRepeat` (so `requireCanFinish` applies and the
  next repeat is made), then set `stageId`. Refused: the card stays and shows the reason. A running
  timer is stopped first, as `TaskCompletion.set` and `TaskStore.setCompleted` do now.
- Drag from done to open: reopen through the same path, then set `stageId`.
- Between open stages: set `stageId` only.
- Move to another project: clear `stageId`, `milestoneId`.
- Remove a stage: the UI asks where its cards go and writes them. Anything it misses (offline device)
  falls to the first todo stage.

`completedAtEpochMillis`: `completedAs` (`S/availability/Availability.kt`) sets it to `now`, and null on
reopen. `materialize` fills it from the time of the winning `completed=true` operation whenever the field
was not said at or after that operation (older devices). This also backfills history for tasks already
finished and synced. Stamps under 1000 (repeat seeds) give null.

## 5. Scheduler and deadline fit

A task in a project is an ordinary task. Four additions, all inside `S/scheduling` and
`S/calendar/CalendarPlan.kt`, driven by a `projects` catalogue parsed by `hourSets()` into `HourSets`.
That way no public planner signature changes and every caller of `syncFits` gets them.

**Effective deadline** (for ordering within the planner and for fit): the earliest of the task's own,
any ancestor's, and its milestone's. A done or deleted milestone gives none; recurring tasks take none
from a milestone. Reminders, "overdue", `missedTasks`, auto-ignore and `released` keep using the task's
**own** deadline only, so nothing is dropped or released because of an inherited date. The milestone has
its own reminder.

**Parked** (planned like Inbox, no time): the effective stage is `backlog`, or the project is `paused`
or `archived`, **and** the task has no deadline of its own or an ancestor's, **and** no planned task
waits for it (directly or down a chain). Parked tasks are also left out of "up next" (`todayTasks`,
widgets). They remain in the task list, search, and views. A task with no project is never parked.

**Parents.** A parent's estimate is the budget for the whole, its subtasks included:

```
parent's own work = max(0, parent estimate - sum of subtask estimates) - parent time spent, floor 0
```

An app-guessed parent estimate (`estimateGuessed`) counts as 0 once it has a subtask. A parent with no
own work takes no time and shows the worst fit of its subtasks. Its own work is planned after its open
subtasks (an edge in `Due.after`, loop-filtered with the dependency links). Do not change
`remainingDurationMillis`: ordering treats zero as done. Apply the formula only when building `Due`
(`owedTasks`, `layOut`).

**Milestones** take no time. **Subtasks** are scheduled like any task.

Older devices know none of this: an older phone plans backlog work and counts a parent and its
subtasks both.

## 6. Room migration 14 to 15

`A/data/LifeOpsDatabase.kt`: `version = 15`, add `MIGRATION_14_15` to `MIGRATIONS`. Six
`ALTER TABLE owned_tasks ADD COLUMN` (TEXT or INTEGER, all nullable, no default). No table rebuild, no
new table. Nothing is filled in by the migration itself. `OwnedTaskEntity.toSync()` and
`SyncTask.toEntity()` (`A/TaskSync.kt`) must carry all six: a field one of them omits is read as a
local change to null and **erases it on every device**.

## 7. Sync compatibility and conflicts

### Older devices

| Case | Result |
|---|---|
| New task fields arrive | Ignored, not overwritten, not removed from Firestore. |
| New settings keys arrive | Stored and relayed unchanged. |
| Old device edits, finishes, reorders a task | Merges field by field; new fields survive. |
| Old device finishes a repeat | Its successor never says the new fields. `materialize` copies `projectId` and `parentId` from the previous instance's operations when the successor never said them (an explicit null is respected). |
| Old device duplicates a task | The copy has no project. Accepted. |
| Old device deletes a task | Final, as now. |
| Old device re-uploads | Its stripped copy of an operation has a different `opId`, so it is sent once as an extra, harmless document (same time, device and values, or an empty `set`). |

### The upgrade backfill (required)

An old device's saved log has **already lost** the new fields, and its cursor is past those documents.
After updating, each device must read the operations once more from the start (a flag in
`TaskSyncState`, `S/sync/TaskSyncState.kt`), taking **only** `Fetched.ops` and `ids`. Do not just bump
`FORMAT`: a null cursor also redelivers asks, routine edits, event requests and other lines that must
not be applied twice. Cost: one read per stored document, against 50 000 a day.

### Concurrent changes

| Case | Result |
|---|---|
| Two cards reordered | As the task list does now (`placedAfter`). |
| Same card moved to two stages | Later wins. |
| One finishes, one moves to Doing | Finished wins the display (section 4); the stage is kept for reopening. |
| One moves project, one changes stage | A stage not in the project falls to first todo. |
| Both edit one project field | Later wins, per key. |
| Project deleted while another device adds tasks | Tasks keep the dead `projectId`, read as no project, never disappear. Undo restores them all. "Delete its tasks too" deletes only those the deleting device sees. |
| Parent cycle | Links in the loop ignored (2.5). |
| Parent deleted while a child is added | Child reads as top level, in its copied project. |
| Milestone or stage deleted | Reads as none or first todo. |
| Two projects named alike | Both kept; UI marks them and offers a merge (P2). |

## 8. Shared types and their callers

Per the repository rule, before editing any of these, re-grep and write a test for each caller.

| Change | Callers and stand-ins |
|---|---|
| `SyncTask` new fields | Constructed in `materialize`, `A/TaskSync.kt` (`toSync`), `A/data/LocalTaskFacts.kt`, `D/TaskStore.add`. Copied by `duplicated`, `nextInstance`, `withChanges`, `encode`/`decodeTask`, `TaskSyncState` base lines. |
| `OwnedTaskEntity` new columns | Constructed in `A/TaskSync.kt`, `A/RoutineOnDue.kt`, `A/rules/RuleActions.kt`, `A/data/FlowSavvyImport.kt`, `A/data/OwnedTaskRepository.kt`. |
| `completedAs` sets a time | Only `completedWithRepeat`, which is called by `OwnedTaskRepository.setCompleted` and `D/TaskStore.setCompleted`. Direct writers: `FlowSavvyImport`. Guard: `desktop/.../AvailabilityCallersTest.kt`. |
| `materialize` derives fields | `TaskSyncState.load`, `changes`, `withChanges`, `decodeTask`, `A/TaskSync.sync`, `D/TaskStore`. |
| `HourSets.projects` | `hourSets()` callers: `TaskStore`, `McpServer`, `A/LocalTasksRefresh.kt`, `db.hourSets()` users, `PhoneTags.kt`. `S/calendar/StandingPlan.kt` compares with `HourSets()`: a project edit must count as a change. |
| `owedTasks`, `layOut` | `syncFits`, `syncLimits`, `syncDayLoads`, `hoursOutcome` (`WaysOut.kt`); `planDays` from `CalendarPlan.kt`, `TaskFits.kt`, `S/ai/OrderProposal.kt`. |
| `todayTasks` hides parked | `A/TodayRepository.kt`, `D/DesktopApp.kt`. |

Add a scanning test, like `AvailabilityCallersTest`, that fails when a planner is given a `WorkHours`
without `.including(sets)`.

## 9. MCP, LifeScript, feeds

**MCP** (`D/McpServer.kt`; add to `TOOL_NAMES`). Names are accepted and matched ignoring case.

- `list_projects` (stages, milestones, progress), `set_project` (create, change, stages, milestones,
  archive; no hard delete of tasks), `project_report`.
- `add_task`, `edit_task`: `project`, `stage`, `milestone`, `parent` (id).
- `list_tasks`: filters `project`, `stage`, `view`; output adds those names and `blocked`.
- A `stage` of kind done goes through `complete_task`'s path.

**LifeScript** (`S/rules/RuleEngine.kt`, facts built in `A/rules/RoutineRules.kt`, actions in
`A/rules/RuleActions.kt`): task facts add `project`, `stage`, `stageKind`, `milestone`, `parent`; new
fact `projects` (id, name, status, stages, milestones with due and progress, open and done counts, last
activity). `create_task` and `update_task` accept the same names as MCP. No new action type, so a
script on an older app runs and ignores the new arguments. `set_project` from scripts is P3.

**feed_upsert** (`D/Feeds.kt`): task items add `project` (name, created if missing), `milestone` (name),
`stage` (name, applied only when the task is added), `parent` (another item's `id` from the same source,
order within the call does not matter). Same "what stays the user's" rule as other fields; the feed's
state file remembers the project **id** it created, so renaming it does not make a second one. A missing
parent fails the whole call, as other bad input does. Older servers ignore the new fields. Update
`docs/intake.md` when built.

## 10. Reports the data supports

All computed in `shared`, offline, from tasks and the catalogue.

| Report | From | Limits |
|---|---|---|
| Progress per project, milestone, parent: tasks done/total, and by estimated minutes | `completed`, estimates | Recurring tasks counted separately. Parents use the formula in section 5 so time is not counted twice. |
| Estimated vs spent | `estimatedDurationMillis`, `spentDurationMillis` | Only estimates the user gave (`!estimateGuessed`). |
| Time per project per week | session ids in `spentJson` carry their start time (`log:<ms>`, `timer:<ms>`) | `completedDurationMillis` is undated: shown as "earlier". Time follows a task that changes project. |
| Throughput per week | `completedAtEpochMillis` | Repeats included, flagged. |
| Burn-up | `createdAt`, `completedAt` | Old tasks have no `createdAt` and count from the start. |
| Forecast finish vs target | remaining effort, planner | Estimate, labelled as such. |
| At risk | `syncFits` short | |
| Stalled | no completion or session for 14 days, or no open unparked task | |

Deleted tasks leave reports. There is no stage history, so no cycle time per stage (open question).

## 11. Features, priorities, platforms

Data is the same everywhere; the platform column says where the interaction or the automatic action is.

| # | Feature | P | Platform and reason | Accepted when |
|---|---|---|---|---|
| M1 | Projects, stages, task link | P1 | Both: core data. | Created offline on either device, appears on the other; an older build syncing in between removes nothing. |
| M2 | Stage follows completion | P1 | Both. | A widget tick shows the card in Done; reopening restores its stage; an old device's tick does the same. |
| M3 | Column order is the task order | P1 | Both (drag UI differs). | A card dragged up in a column is also higher in the task list. |
| M4 | Subtasks | P1 | Both. | A 4 h parent with subtasks of 1 h and 1 h plans 4 h in total; a loop made on two devices shows both as top level. |
| M5 | Milestones | P1 | Both. | An undated task in a milestone due Friday shows as short when it cannot fit by Friday; it gets no task reminder. |
| M6 | Backlog and paused are not planned | P1 | Both. | An undated backlog task is in no day plan or widget; giving it a deadline, or making a dated task wait for it, plans it. |
| M7 | Table and list filtering, saved views | P1 | Both read and use; editing columns and grouping desktop only (needs width). | A view made on desktop opens on the phone with the same tasks; unknown keys survive a re-save. |
| M8 | MCP tools, feed fields | P1 | Desktop only: both live in the desktop process. | `add_task` with project and stage appears on the phone; a repeated feed call is `unchanged`. |
| M9 | LifeScript facts and arguments | P2 | Mobile only: scripts run on the phone. | A script can create a task in a named project's stage. |
| M10 | Reports | P2 (progress and spent P1) | Desktop for charts; phone shows progress and spent only. | Numbers equal on both for the same data. |
| M11 | Timeline | P2 | Desktop only: dragging bars needs a pointer and width. Dates it writes are ordinary deadlines. | Bars run from earliest start to effective deadline; undated tasks are listed beside, not invented. |
| M12 | Make project from tag, merge projects, step to subtask | P2 | Desktop only. | Each is one undoable action. |
| M14 | Bulk move to project, stage, milestone | P1 desktop, P2 phone | Both: bulk edit already exists on both. | One save, one undo. |
| M13 | Project templates, copy subtasks on repeat, project default hours, stage history | P3 | Both. | To be specified. |

### Automations

Device-run ones are phone only (the phone is the only automatic writer). Each has an off switch in the
synced settings (`auto:<name>`).

| Automation | P | Default | Rule |
|---|---|---|---|
| Starting a timer or logging time moves a backlog or todo card to the first doing stage | P1 | On | Written by whichever device the user acted on; not a background action. |
| All subtasks done: offer to finish the parent | P1 | On | Offer only, never automatic. |
| Last blocker finished: notify "unblocked" | P2 | Off | Phone. |
| Milestone reminder (short of time; 3 days before and the morning of) | P1 | On | Phone. Per project, `remind`. |
| "All of a milestone's tasks are done" | P2 | On | Phone. |
| Weekly review: stalled projects, projects with no next action, over-limit columns | P2 | Off | Phone; joins `WeeklyDigest.kt`. |
| Hide done cards older than 14 days | P1 | On | A view filter; nothing is changed or deleted. |
| Custom ("when a card enters X, do Y") | P2 | n/a | Through LifeScript, not a second rule builder. |

## 12. Build order and tests

Each phase ships alone and passes the existing tests.

**Phase 0: sync groundwork** (ship before any UI, so other devices update first).
Fields, `checked`, `materialize`, Room 15, backfill.
Tests: round trip of **every** `fields()` key through `encode`/`decodeTask` and through
`toSync`/`toEntity` (reflective, so a new field cannot be forgotten); migration 14 to 15 from real rows
(pattern: `app/src/test/.../data/TagsMigrationTest.kt`); simulated old device (parser without the keys)
edits, finishes, reorders, finishes a repeat, and nothing new is lost; backfill recovers fields and
applies no non-task line twice; successor inheritance including explicit null; `completedAt` derivation.

**Phase 1: catalogue and rules** (`shared`). Parse `proj:`/`view:` keys, `effectiveStage`, effective
project, parent loops, moves, deletes.
Tests: table tests for section 4; every row of "Concurrent changes", run in both merge orders; damaged,
blank and half-written keys; unknown status and kind; old `hourSets` behaviour unchanged with new keys
present.

**Phase 2: planner.** Effective deadline, parked, parent budget.
Tests first for each caller in section 8 with no projects (output identical to today); then parked and
pulled-in-by-a-wait, parent formula edges (subtasks exceed budget, guessed estimate, all done, 500
subtasks timed), milestone with auto-ignore and `released`, combined parent and wait loop.

**Phase 3: P1 surfaces** (UI specs, MCP, feeds). Tests: MCP and feed cases above, refused drag to done,
`AvailabilityCallersTest` still passes, saved view unknown keys.

**Phase 4: P2.** LifeScript, reports, notifications, Timeline. Tests: rules run with and without new
arguments; report fixtures with undated time, repeats, deleted tasks.

## Open questions (owner)

1. Should backlog and paused work really get no time when undated (recommended), or be planned last?
2. Should a milestone date make its tasks short (recommended), or be a marker only?
3. Is a parent's estimate the total including subtasks (recommended), or extra work on top?
4. Should finishing a parent ever finish its subtasks (recommended: ask, default no)?
5. Is per-stage history (cycle time) worth a growing log on every task? Recommended no for now.
6. Should projects carry default scheduling hours, or do tags already cover that?
