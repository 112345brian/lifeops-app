# LifeOps owns the plan

The approved direction is to replace FlowSavvy, retain the Signboard visual direction, and keep AI optional. Scheduling is mechanical; AI can make bounded judgments about what matters to this person.

## Approaches

- Keep FlowSavvy underneath: quickest visual upgrade, but cannot meet the replacement goal.
- Give an LLM control of the calendar: flexible, but cannot guarantee constraints or repeatability.
- Chosen: a deterministic shared Kotlin scheduler with optional, explainable priority advice. Existing phone/desktop code already shares Kotlin rules.

## First implementation: independent scheduling core

Pure JVM code in android/shared; no new dependencies, network calls, account writes, or schema migrations. Use explicit Instant intervals, half-open [start,end), supplied by a future timezone-aware availability adapter. Tasks have remaining duration, an earliest start, optional deadline, explicit priority, dependency IDs, splitting rules and optional user-pinned blocks. All tasks must fit within supplied availability and avoid busy time. Dependencies finish before dependent work starts. Pinned blocks are reserved first and never moved; invalid pins and impossible tasks produce issues. Scheduling is a deterministic greedy heuristic, not proof that no feasible arrangement exists.

Preserve a valid prior placement if it fits after higher-ranked work and prerequisites. Reject a whole task's tentative allocation if its full remaining duration cannot fit. No partial silent scheduling. Inputs are validated; cycles and missing prerequisites produce dependency issues. Stable tie break is task ID. Results include reasons for unscheduled tasks and all accepted priority advice.

AI advice contains a task ID, a bounded adjustment (-1..1), a rationale, and IDs of explicitly saved preferences that support it. Only existing, enabled preferences may support advice. Unknown tasks, blank explanations, unsupported advice, and duplicate advice for one task are ignored. Advice only changes order within an explicit priority tier; it cannot override deadlines, availability, pins or dependencies. Disabled AI uses explicit priorities alone. No AI key is required.

## Product destination and subsequent integration

Signboard gains Tasks and Plan alongside Today and Routines: task capture/edit, day/week schedule, pin/unpin, progress, recurrence, conflict resolution and undo. Explain why a task moved and offer a preview of priority changes. Settings exposes editable priorities/preferences, AI enablement and forgotten preferences. Behavioral observations are suggestions requiring confirmation, never automatic personality labels; skipping alone does not imply disinterest. AI failure falls back to saved settings.

After the core: durable task/event/occurrence storage and transactional updates; timezone-aware scheduling hours, recurrence expansion and calendar adapters; import preview preserving source IDs and deduplicating; offline task editing and a conflict-safe cross-device command path; wire the scheduler and advice preview into Signboard; add optional model calls and preference management. Existing snapshot-only desktop must not become a second automatic writer accidentally. Calendar access previously provided by FlowSavvy must be replaced explicitly, including Canvas feeds. Calendar credentials remain in platform secret storage.

FlowSavvy is removable only after task import, independent busy-time ingestion, recurrence, progress, pinning, reminders, scheduling-hours profiles and replanning are implemented and verified end to end. No claim of parity or a working replacement at the core-only stage.

## Priorities, not a timetable (2026-12-26)

The user does not want to be told what to do at each moment. The headline is priority order and whether each deadline still has enough time for the work due by it. `scheduling/Feasibility.kt` answers that; a "Schedule for the day" switch, off by default, adds clock times for today (`scheduling/DayPlan.kt`).
