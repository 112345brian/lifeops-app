# Adversarial review of the scheduler design (2026-12-31)

A separate agent reviewed the design against FlowSavvy's help pages. Nothing here is fixed yet.
Two claims were rechecked by hand: FlowSavvy's priority rule and the fixed-time import bug.
"Tested" means the reviewer reproduced it with a temporary test.

Paths are under `android/shared/src/jvmSharedMain/kotlin/com/lifeops/briefing/` unless noted.

## Findings, worst first

| # | Problem | Evidence | Where |
|---|---|---|---|
| 1 | Import ignores `isAutoScheduled`, so a fixed-time FlowSavvy task becomes movable and splittable | Read, rechecked | `android/app/src/main/kotlin/com/lifeops/briefing/data/FlowSavvyImport.kt` |
| 2 | The deadline protection moves a task ahead of overdue, undated ASAP and hand-placed tasks, which can slip | Tested | `calendar/CalendarPlan.kt`, `protectDeadlines` |
| 3 | The protection often fails when every deadline could be met, because it moves one task at a time (133 of 1500 random feasible sets still had a miss) | Tested | same |
| 4 | The plan is rebuilt from `now`, so blocks slide as time passes and missed ones disappear | Slide tested | `scheduling/DayPlan.kt` |
| 5 | Missed repeats pile up: a daily task five days overdue gets six blocks today | Tested | `calendar/CalendarPlan.kt`, `previews` |
| 6 | An undated task older than 30 days is in neither the calendar nor `unplaced` | Tested | `calendar/CalendarPlan.kt`, `planDays` |
| 7 | In the evening the verdict says there is enough time while the plan finishes the task tomorrow | Tested | `scheduling/Feasibility.kt` |
| 8 | A Normal task that cannot fit outranks a High task | Tested | `scheduling/TaskOrder.kt` |
| 9 | Today's schedule and the calendar can disagree when a task repeats | Tested | `calendar/CalendarPlan.kt` |
| 10 | Low priority becomes Normal; Inbox tasks are scheduled; date-specific hours are dropped; events have no buffers; the spec says placements are preserved and they are not | Read | various |

## What FlowSavvy documents

- Priority first (Pro: ASAP, High, Normal, Low), then due date, "even if this causes a lower-priority task with an earlier due date to miss its deadline" ([prioritizing](https://help.flowsavvy.app/en/articles/8932012-how-to-prioritize-auto-scheduled-tasks)).
- Auto-schedule off pins a task to a time ([editing](https://help.flowsavvy.app/en/articles/8054847-creating-or-editing-an-event-or-task)).
- The schedule is not recalculated because time passed ([recalculation](https://help.flowsavvy.app/en/articles/19075145-when-does-flowsavvy-recalculate-the-schedule)).
- Auto-ignore is on by default for repeating tasks ([missed tasks](https://help.flowsavvy.app/en/articles/9381298-ignored-tasks-and-tasks-missing-their-deadlines)).

Not established: how blocks are sized beyond the minimum length, how "Balanced" workload works, how dependencies interact with deadlines.

## Recommendation

Copy FlowSavvy's scheduling behaviour: its ordering, fixed-time tasks, auto-ignore for repeats, replanning only on changes with started blocks kept, late warnings, event buffers and date overrides. Keep the priority list and deadline verdicts as the headline with clock times optional, hand ordering, the daily maximum, and AI as advice only.

Open decision: copying the ordering means removing `protectDeadlines` and warning instead. The alternative is to keep it and rebuild it to fix findings 2 and 3.
