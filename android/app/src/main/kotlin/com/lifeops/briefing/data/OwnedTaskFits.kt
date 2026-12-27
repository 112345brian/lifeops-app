package com.lifeops.briefing.data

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
        task.deadlineEpochMillis?.let {
            Due(task.id, Duration.ofMillis(task.remainingDurationMillis), Instant.ofEpochMilli(it),
                Instant.ofEpochMilli(task.earliestStartEpochMillis), task.priority)
        }
    },
    now, hours, zone, busy,
)

fun ownedTaskOrder(fits: Map<String, Fit>): Comparator<OwnedTaskEntity> =
    taskOrder(fits, { it.id }, { it.completed }, { it.priority }, { it.deadlineEpochMillis })
