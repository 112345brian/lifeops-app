# Scheduler reuse evaluation — 2026-12-31

## Decision

**Port neither: LifeOps already has its own scheduler**, in `android/shared/src/jvmSharedMain/kotlin/com/lifeops/briefing/scheduling/` and `calendar/CalendarPlan.kt`, designed in `docs/superpowers/specs/2026-12-26-owned-scheduling-design.md`. The first version of this report missed it and wrongly said LifeOps would have to write these.

| Behavior | LifeOps today | Horolog | AutoPlan |
|---|---|---|---|
| Task dependencies | Yes | No | No |
| Buffers | Yes | No | No |
| Splits a task to fit free gaps | Yes (tested) | No | Not tested |
| A task due today still lands today when a higher-priority later task wants the slot | **No** (tested) | No | Not tested |

The open defect: with one free hour a day, `planDays` gives today's hour to a higher-priority task due later and places the task due today tomorrow. `planDays` follows the order the app lists tasks (`scheduling/TaskOrder.kt`), which puts priority before deadline.

Not checked: whether everything the design doc requires before removing FlowSavvy is done. Both apps still construct a `FlowSavvyClient`.

Of the two outside engines, Horolog would be less work to port. A translation of it stays under AGPL-3.0, and AutoPlan is GPL-3.0. (Not legal advice.)

This is a feasibility evaluation, not an Android implementation or production migration.

## Gaps found in a second pass

The tests further down passed Horolog on a fixture that did not exercise these. Each was reproduced with `lifeops-gaps.py`.

| Case | Horolog result |
|---|---|
| One free hour per day. A P3 task due today and a P1 task due next week | P1 takes today. P3 lands a day late, and `unmet` is empty, although both could have been on time |
| 180-minute task (chunks 30 to 90) with three separate free hours | **Nothing scheduled.** It fixes the chunks at 90 + 90 before looking at the gaps |
| 200 tasks over 14 days | 19 ms on this PC (not measured on a phone) |

What the open FlowSavvy tasks use (read-only count on 2026-12-31, 11 tasks and 369 events):

| Feature | Open tasks using it | Horolog | AutoPlan |
|---|---:|---|---|
| Blocked by another task | 7 | No support | No support |
| Buffers before and after | 11 | No support | No support |
| Scheduling-hours profile | 11 | Adapter, as tested | Double-books |
| Earliest start | 3 | Yes | No |

Events also rely on recurrence (31) and buffers (30). These tasks were counted, not scheduled: no run compared either engine with FlowSavvy's own plan for them.

AutoPlan's double booking is not a test-harness artifact. `AutoPlanner.schedule` tracks used minutes separately per time map, so two profiles covering the same hour do not see each other.

## What was tested

- AutoPlan (GPL-3.0), Codeberg commit `c83a7c09e9a297edd10b9c8e33021a18706b2e6b`, version 1.8.0. Executed upstream `TaskSplitter` and `AutoPlanner.schedule` directly on Node 24.22.3.
- Horolog (AGPL-3.0), GitHub commit `91a5cbfff4c4b8bd2ce9d4b24e43f9cfce40d09a`, version 0.2.0. Executed upstream `Intent` and `solve` directly under Python 3.14.11 with installed Pydantic. The upstream application declares Python <3.14, but the pure solver tests ran successfully here.
- Actual scheduling requirements were taken from `FlowSavvyClient.kt`, `LifeOpsComputeWorker.kt`, `GymPlanCycle.kt`, `ChoreCycle.kt`, `MealSchedule.kt`, the Python domains, and the read-only FlowSavvy scheduling-hours API. Six live named profiles are configured, several with different windows on different weekdays, split days, quarter-hour boundaries and overlapping permitted hours. We used those real profiles with **synthetic tasks and fixed events**. No production schedule was changed.

### Real-profile seven-day test

Eight tasks, 825 remaining minutes, six synthetic busy intervals, including the existing precise gym-buffer pattern. The same task estimates, deadlines, progress and availability constraints were mapped into each engine's native representation.

| Measure | AutoPlan | Horolog |
|---|---:|---:|
| Total task minutes requested | 825 | 825 |
| Scheduled blocks | 15 | 10 |
| Pairwise overlapping task blocks | 19 | 0 |
| Earliest-start violations | 1 | 0 |
| Minimum/maximum chunk violations | 2 | 0 |
| Profile, fixed-event or deadline violations | 0 | 0 |
| Incomplete allocated task durations | 0 | 0 |
| Total observed constraint violations | 22 | 0 |

Horolog's existing per-intent `blocked_slots` model encoded the complement of each task's day-by-day availability over the horizon; no upstream algorithm changes were needed. AutoPlan used multiple tag/time-map assignments to encode separate windows. It placed work and homework simultaneously, and scheduled meal prep before its date of eligibility. It also split a 60-minute indivisible chore into 15 and 45 minutes.

### Isolated requirements matrix

| Requirement | AutoPlan | Horolog |
|---|---|---|
| Distinct work/home/course/gym profiles | Pass | Pass |
| Multiple windows/day | Pass via multiple maps | Pass |
| Skip specified weekdays | Pass | Pass through per-intent blocked slots |
| Overlapping profiles must share one calendar | Fail (double booking) | Pass |
| Fixed events / locked blocks | Pass on tested isolated case | Pass |
| Exact 05:10–06:10 flexible task | Fail (fractional window) | Fail (15-min grid); unrounded inputs start at 05:00 |
| Fixed gym and wind-down tasks | Can block precise fixed interval | Can conservatively round busy interval outward, keep exact fixed task in store/UI |
| Priority / deadline in shared profile | Pass isolated priority and deadline cases | Fail when priority and deadline disagree (second pass) |
| Remaining effort after progress | Pass total; violated 60-min chunk minimum | Pass with remaining duration supplied |
| Task-specific minimum and maximum chunk | Fail minimum in tested case | Pass feasible tested splits |
| Earliest start (`canBeStartedAt`) | Fail; no native input | Pass |
| Catch-up for overdue tasks | Pass isolated; reports late | Pass if elapsed time is global busy, not pushed into `earliest_slot` past deadline; caller derives late flag |
| Overcapacity without deadline | No explicit shortfall | Reports shortfall in tested case |
| Preserve unaffected placements after conflict | Fail tested case, double booking | Pass previous-plan mechanism |
| Completed tasks | Caller filters completed tasks | Native one-shot completion flag |
| Weekly four one-hour sessions, max one per day | Four chunks clustered on two days | Pass four separate days with cap |
| Maximum two consecutive gym days | Not a native constraint | Not a native constraint; retain existing Kotlin gym policy |
| 20-minute task | Rounded to 15; loses five minutes | Adapter rounds up to 30; over-reserves |
| Entire first 14 days unavailable, later deadline | No equivalent safe eligibility behavior tested | Fail because `SCHEDULING_RANGE_DAYS=14` bounds each demand |
| Per-occurrence history, durable CRUD, persistence, calendar sync | Host/app-specific | Separate application functionality, not included in solver core |

The comparisons used synthetic scenario data and did not try to obtain a black-box FlowSavvy optimal plan for the same fixture. Deadline behavior is soft in Horolog, which can place work later rather than discard it. The existing LifeOps deadline engine can identify late placements. Actual device runtime, daylight-saving transitions, rate of change under realistic imported calendar workloads and Android APK sizes have not been measured.

### Existing upstream tests

- AutoPlan: 305/305 passed with `TZ=UTC`; 290/305 passed in the local timezone. The 15 failures include date-only deadline and recurrence handling. The UTC green suite does not cover the overlapping-profile regression discovered here.
- Horolog: 17/17 engine tests passed. A separate custom scenario showed that representing an overdue deadline with elapsed time marked busy works, and that absolute per-intent blocked spans enforce weekday constraints. 14-day search ceiling was verified with all of the first 14 days blocked. A direct 05:10–06:10 flexible window was floored to 05:00, demonstrating the need for precise interval semantics.

## Android reuse approach (superseded)

Written before the existing LifeOps scheduler was found. Kept for the size figures; the plan below should not be followed.

The seven Horolog files in the domain and placement dependency path have about 665 nonblank lines: `solver/expand.py`, `solver/greedy.py`, `solver/solve.py`, `domain/intent.py`, `domain/plan.py`, `domain/events.py` and `domain/time.py`. The additional scoring module is diagnostic. The solver takes only request data, busy intervals, horizon and an optional previous plan, and does not import networking, database, calendar SDK or an LLM. AutoPlan's `core.js` has about 2,170 nonblank lines and includes Super Productivity task splitting, priorities, recurrence/date helpers and scheduling. Neither is already a Kotlin or Rust library.

Lowest maintenance choice: port Horolog's pure solver to Kotlin (preserve attribution, license and upstream test fixtures). Kotlin is already the language of LifeOps' Room persistence, WorkManager and domain policies. No JavaScript or Python runtime, NDK, JNI or native library packaging is needed for a Kotlin implementation. Rust with UniFFI would also be viable, but adds build targets and a binding boundary with no demonstrated performance benefit for this workload. Embedding AutoPlan's JavaScript could avoid an initial manual translation, using QuickJS via quickjs-kt, but would still require substantial scheduler corrections.

Implementation work remaining:

1. Establish a standalone `Scheduler`/`ScheduleRequest` boundary and port existing Horolog placement behavior with upstream and differential tests.
2. Use five-minute or one-minute slots and revise the horizon/chunk caps, rounding, day boundaries, and time-zone conversion tests. Preserve exact fixed event times and buffers in the authoritative model; do not change them when deriving busy slots. Current solver has a 14-day placement horizon per demand and 16-chunk cap. A 30-day personal schedule needs explicit coverage.
3. Resolve recurring weekly/day-specific profiles plus date overrides into absolute allowed/blocked intervals. Pass task min/max, progress, earliest start, priority, deadline, and previous placements. Keep locked blocks globally busy. Reject/flag invalid input; report unfinished/late demand explicitly.
4. Replace the network client as source of truth with durable Room task, event, profile, scheduled block and completion records. Keep current Kotlin rules for actual gym attendance, maximum consecutive days, meal windows, cycle-after-completion, social cadence and YNAB.
5. Integrate calendar reading and optional write-back using the Android Calendar Provider and/or appropriate Google Calendar/CalDAV integrations. FlowSavvy currently provides the merged external calendar feed. Update direct task completion, widget, history, recurrence, and WorkManager paths to use the new local repository. Run one transactional scheduling cycle so a retry/restart cannot duplicate tasks or corrupt the plan.
6. Verify Android worker execution with no PC connection, offline local scheduling, process death/restart, calendar refresh, DST, recurrence, and actual notification/device behavior before migration.

The port itself is small. The larger work is the missing behavior above, plus calendar sync, persistence and UI. No Android build or native binding was attempted, and no duration was measured. Rust would add binding and packaging work.

## Reproduction

The isolated checkouts and probes live under gitignored `.codex/scheduler-research`, and the live profile snapshot is kept there locally as it contains personal availability details. No third-party code or personal calendar configuration was added to tracked production sources.

- `lifeops-matrix.py` and `lifeops-autoplan-matrix.mjs` — isolated scenarios, confirmed at the revisions above.
- `lifeops-real-profiles.py` — read-only FlowSavvy scheduling-hours fetch and both solver runs with synthetic tasks.
- `lifeops-gaps.py` — the second-pass cases.
- `lifeops-matrix-results.json`, `real-profile-results.json` — complete machine-readable results.

The matrix and real-profile scripts were rerun on 2026-12-31 and gave the same results.

From the repository root, run `python .codex/scheduler-research/lifeops-matrix.py`. To rerun the real profiles test, run with the workspace root on `PYTHONPATH` and invoke `python .codex/scheduler-research/lifeops-real-profiles.py`. The Node harness sets `TZ=UTC` for deterministic fixture results. The tests treat the live profiles as availability and do not create, update or delete any FlowSavvy items.

Sources: [AutoPlan](https://codeberg.org/00sapo/sp-autoplan), [Horolog](https://github.com/ujjwalredd/horolog), [Horolog architecture](https://github.com/ujjwalredd/horolog/blob/main/docs/ARCHITECTURE.md), [quickjs-kt](https://github.com/dokar3/quickjs-kt), [UniFFI](https://github.com/mozilla/uniffi-rs).
