package com.lifeops.briefing.data

import com.lifeops.briefing.scheduling.shortLimits
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.taskOrder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Whether each open task with a deadline fits. */
fun ownedFits(
    tasks: List<OwnedTaskEntity>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> = fits(owed(tasks), now, hours, zone, busy)

/** What makes each short task short; see [shortLimits]. */
fun ownedLimits(
    tasks: List<OwnedTaskEntity>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>,
    verdicts: Map<String, Fit>,
): Map<String, Limit> = shortLimits(owed(tasks), now, hours, zone, busy, verdicts)

private fun owed(tasks: List<OwnedTaskEntity>): List<Due> {
    val waiting = ownedWaiting(tasks)
    return tasks.filter { it.remainingDurationMillis > 0 }.map { task ->
        task.toDue(task.deadlineEpochMillis?.let(Instant::ofEpochMilli) ?: Instant.MAX, waiting[task.id].orEmpty())
    }
}

/** For each task on this phone that waits, the open tasks it waits for. */
fun ownedWaiting(tasks: List<OwnedTaskEntity>): Map<String, List<String>> =
    waitingOn(tasks, { it.id }, { it.completed }, { it.dependenciesJson })

fun OwnedTaskEntity.toDue(deadline: Instant, after: List<String>) = Due(
    id, Duration.ofMillis(remainingDurationMillis), deadline, Instant.ofEpochMilli(earliestStartEpochMillis), priority,
    hoursSpec, Duration.ofMillis(minimumBlockMillis), wholeBlock, listName,
    Duration.ofMinutes(bufferBeforeMinutes.toLong()), Duration.ofMinutes(bufferAfterMinutes.toLong()), after,
)

/** [waiting] is [ownedWaiting] over every task. */
fun OwnedTaskEntity.isAvailable(now: Long, waiting: Map<String, List<String>>): Boolean =
    isAvailable(earliestStartEpochMillis, now) && id !in waiting

fun ownedTaskOrder(fits: Map<String, Fit>): Comparator<OwnedTaskEntity> =
    taskOrder(fits, { it.id }, { it.completed }, { it.priority }, { it.deadlineEpochMillis })
