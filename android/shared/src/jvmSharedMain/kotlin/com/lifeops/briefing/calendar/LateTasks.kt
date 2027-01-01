package com.lifeops.briefing.calendar

import com.lifeops.briefing.data.dueAt
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** Whether auto-ignore may ever leave this task out: it is on, and the task has a
 * due date, no locked time, and is not a habit (see [Recurrence.afterDone]). */
fun SyncTask.canBeAutoIgnored(): Boolean = dropIfMissed && !completed && deadlineEpochMillis != null &&
    pinned.isEmpty() && Recurrence.parse(recurrenceJson)?.afterDone != true

/** Open tasks that cannot be done by their due time, or found no time at all: soonest due first. */
fun lateTasks(plan: CalendarPlan): List<SyncTask> = (
    // A later occurrence's lateness is not this task's.
    plan.items.filter { !it.done && !it.preview && it.urgency == Urgency.LATE }.mapNotNull { it.task } + plan.unplaced
    ).distinctBy { it.id }
    .sortedWith(compareBy<SyncTask, Long?>(nullsLast()) { it.deadlineEpochMillis }.thenBy { it.title })

/** The "n ignored" marks: each on its due day, or on today once that has passed, so
 * that it can still be reached. */
fun ignoredByDay(ignored: List<SyncTask>, now: Instant, zone: ZoneId): Map<LocalDate, List<SyncTask>> {
    val today = now.atZone(zone).toLocalDate()
    return ignored.filter { it.deadlineEpochMillis != null }
        .groupBy { maxOf(today, Instant.ofEpochMilli(it.deadlineEpochMillis!!).atZone(zone).toLocalDate()) }
}

/** [task] put off to [day]: its due date moves, keeping the time; without one, when it can start does. */
fun postponed(task: SyncTask, day: LocalDate, zone: ZoneId): SyncTask {
    val due = task.deadlineEpochMillis
        ?: return task.copy(earliestStartEpochMillis = day.atStartOfDay(zone).toInstant().toEpochMilli())
    val time: LocalTime = Instant.ofEpochMilli(due).atZone(zone).toLocalTime()
    return task.dueAt(day.atTime(time).atZone(zone).toInstant().toEpochMilli(), zone)
}

/** Whether [changed], in place of the task it came from, would be late, find no time, or be ignored. */
fun missesDeadline(tasks: List<SyncTask>, changed: SyncTask, plan: (List<SyncTask>) -> CalendarPlan): Boolean {
    val result = plan(tasks.map { if (it.id == changed.id) changed else it })
    return (lateTasks(result) + result.ignored).any { it.id == changed.id }
}
