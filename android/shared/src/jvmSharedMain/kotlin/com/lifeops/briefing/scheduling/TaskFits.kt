package com.lifeops.briefing.scheduling

import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.sync.SyncTask
import java.time.Instant
import java.time.ZoneId

/** Whether each open task with a deadline fits. */
fun syncFits(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> = fits(owedTasks(tasks), now, hours, zone, busy)

/** What makes each short task short; see [shortLimits]. */
fun syncLimits(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>, verdicts: Map<String, Fit>,
): Map<String, Limit> = shortLimits(owedTasks(tasks), now, hours, zone, busy, verdicts)

/** Every open task as work to place; one without a deadline is owed at no time. */
private fun owedTasks(tasks: List<SyncTask>): List<Due> {
    val waiting = waitingOn(tasks)
    return tasks.filter { it.remainingDurationMillis > 0 }.map { task ->
        task.toDue(task.deadlineEpochMillis?.let(Instant::ofEpochMilli) ?: Instant.MAX, waiting[task.id].orEmpty())
    }
}

fun syncTaskOrder(fits: Map<String, Fit>): Comparator<SyncTask> =
    taskOrder<SyncTask>(fits, { it.id }, { it.remainingDurationMillis == 0L }, { it.priority }, { it.deadlineEpochMillis }).thenBy { it.id }
