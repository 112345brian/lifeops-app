package com.lifeops.briefing.ui

import com.lifeops.briefing.calendar.CalendarPlan
import com.lifeops.briefing.calendar.Urgency
import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.data.dueAt
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.scheduling.inTaskOrder
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Open tasks that cannot be done by their due time, or found no time at all: soonest due first. */
fun lateTasks(plan: CalendarPlan): List<SyncTask> = (
    // A later occurrence's lateness is not this task's.
    plan.items.filter { !it.done && !it.preview && it.urgency == Urgency.LATE }.mapNotNull { it.task } + plan.unplaced
    ).distinctBy { it.id }
    .sortedWith(compareBy<SyncTask, Long?>(nullsLast()) { it.deadlineEpochMillis }.thenBy { it.title })

/** A plan, and the auto-ignored tasks it left out. */
data class SettledPlan(val plan: CalendarPlan, val ignored: List<SyncTask>)

/**
 * [plan], leaving out tasks with auto-ignore on that cannot be on time. One at a
 * time, the last in planning order first, so that no more go than have to. A
 * locked task and one without a due date stay. Later occurrences of an ignored
 * repeat stay on the calendar.
 */
fun planIgnoring(tasks: List<SyncTask>, prefer: Prefer, plan: (List<SyncTask>) -> CalendarPlan): SettledPlan {
    val first = plan(tasks)
    val ignored = mutableListOf<SyncTask>()
    var result = first
    while (true) {
        val late = lateTasks(result).filter { it.dropIfMissed && it.deadlineEpochMillis != null && it.pinned.isEmpty() }
        if (late.isEmpty()) break
        val last = inTaskOrder(late, prefer).last()
        ignored += last
        result = plan(tasks - ignored.toSet())
    }
    if (ignored.isEmpty()) return SettledPlan(first, emptyList())
    val gone = ignored.mapTo(mutableSetOf()) { it.id }
    val later = first.items.filter { it.preview && it.task?.id in gone }
    return SettledPlan(
        result.copy(items = (result.items + later).sortedWith(compareBy({ it.span.start }, { it.key }))),
        ignored,
    )
}

/** The "n ignored" marks: each on its due day, and gone once the due time has passed. */
fun ignoredByDay(ignored: List<SyncTask>, now: Instant, zone: ZoneId): Map<LocalDate, List<SyncTask>> = ignored
    .filter { (it.deadlineEpochMillis ?: 0) >= now.toEpochMilli() }
    .groupBy { Instant.ofEpochMilli(it.deadlineEpochMillis!!).atZone(zone).toLocalDate() }

/** [task] put off to [day]: its due date moves, keeping the time; without one, when it can start does. */
fun postponed(task: SyncTask, day: LocalDate, zone: ZoneId): SyncTask {
    val due = task.deadlineEpochMillis
        ?: return task.copy(earliestStartEpochMillis = day.atStartOfDay(zone).toInstant().toEpochMilli())
    val time: LocalTime = Instant.ofEpochMilli(due).atZone(zone).toLocalTime()
    return task.dueAt(day.atTime(time).atZone(zone).toInstant().toEpochMilli(), zone)
}

/** Whether [changed], in place of the task it came from, would be late or find no time. */
fun missesDeadline(tasks: List<SyncTask>, changed: SyncTask, plan: (List<SyncTask>) -> CalendarPlan): Boolean =
    lateTasks(plan(tasks.map { if (it.id == changed.id) changed else it })).any { it.id == changed.id }
