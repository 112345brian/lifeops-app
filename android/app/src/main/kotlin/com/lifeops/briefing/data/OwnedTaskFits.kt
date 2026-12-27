package com.lifeops.briefing.data

import com.lifeops.briefing.availability.isAvailable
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
): Map<String, Fit> = fits(
    tasks.filter { it.remainingDurationMillis > 0 }.mapNotNull { task ->
        task.deadlineEpochMillis?.let { task.toDue(Instant.ofEpochMilli(it)) }
    },
    now, hours, zone, busy,
)

fun OwnedTaskEntity.toDue(deadline: Instant) = Due(
    id, Duration.ofMillis(remainingDurationMillis), deadline, Instant.ofEpochMilli(earliestStartEpochMillis), priority,
    hoursSpec, Duration.ofMillis(minimumBlockMillis), wholeBlock, listName,
    Duration.ofMinutes(bufferBeforeMinutes.toLong()), Duration.ofMinutes(bufferAfterMinutes.toLong()),
)

fun OwnedTaskEntity.isAvailable(now: Long): Boolean = isAvailable(earliestStartEpochMillis, now)

fun ownedTaskOrder(fits: Map<String, Fit>): Comparator<OwnedTaskEntity> =
    taskOrder(fits, { it.id }, { it.completed }, { it.priority }, { it.deadlineEpochMillis })
