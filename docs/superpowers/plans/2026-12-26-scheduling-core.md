# Scheduling Core Implementation Plan

> **For agentic workers:** Use executing-plans to implement this plan task-by-task.

**Goal:** Add an independently testable scheduling core and bounded optional priority advice.

**Architecture:** Pure Kotlin rules in the existing shared JVM source set. Adapters supply availability and tasks; scheduling returns allocations/issues without performing writes.

**Tech Stack:** Kotlin/JVM 17, java.time, JUnit 4, existing Gradle build.

**Spec:** ../specs/2026-12-26-owned-scheduling-design.md

## Global Constraints

No new dependencies, network calls, account writes, or schema migrations. AI is optional. Explicit priority tiers and hard constraints are authoritative.

## Review Focus

Overlapping busy intervals must not permit double booking. Failed allocations must release tentative slots. Dependency cycles must terminate. Previous blocks cannot override busy time. Unsupported AI rationale must have no effect.

### Task 1: Scheduler and priority boundary

**Files:** Create scheduling/SchedulingModel.kt, scheduling/PriorityAdvice.kt, scheduling/TaskScheduler.kt under android/shared/src/jvmSharedMain/kotlin/com/lifeops/briefing; create scheduling/TaskSchedulerTest.kt under the corresponding jvmSharedTest directory.

**Interfaces:** scheduleTasks(tasks, availability, busy, previous, advice, preferences, aiEnabled): ScheduleResult. Pure value inputs/outputs; Instant intervals and Duration estimates.

- [ ] Write tests for collision avoidance, splitting, atomic allocation failure, dependency order/cycles, pins, previous placements, deterministic ties and advice validation/fallback.
- [ ] Run :shared:desktopTest and observe missing interfaces fail compilation.
- [ ] Implement validated models, bounded advice filter and deterministic greedy scheduling with rollback.
- [ ] Run :shared:desktopTest and fix failures; verify both shared targets compile.
- [ ] Review constraints against the implementation and record integration limitations.

## Execution record

User authorized proceeding with the deterministic scheduler and optional personal-priority judgments. Implement inline in isolated branch codex/lifeops-scheduler. This plan covers the core only; the design records remaining product work explicitly.
