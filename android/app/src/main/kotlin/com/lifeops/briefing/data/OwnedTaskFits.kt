package com.lifeops.briefing.data

import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.scheduling.Limit
import com.lifeops.briefing.availability.isAvailable
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.Prefer
import com.lifeops.briefing.scheduling.inTaskOrder
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.scheduling.syncLimits
import com.lifeops.briefing.toSync
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/** Whether each open task with a deadline fits. */
fun ownedFits(
    tasks: List<OwnedTaskEntity>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> = syncFits(tasks.map { it.toSync() }, hours, now, zone, busy)

/** What makes each short task short; see [com.lifeops.briefing.scheduling.shortLimits]. */
fun ownedLimits(
    tasks: List<OwnedTaskEntity>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan>,
    verdicts: Map<String, Fit>,
): Map<String, Limit> = syncLimits(tasks.map { it.toSync() }, hours, now, zone, busy, verdicts)

/** For each task on this phone that waits, the open tasks it waits for. */
fun ownedWaiting(tasks: List<OwnedTaskEntity>): Map<String, List<String>> =
    waitingOn(tasks, { it.id }, { it.completed }, { it.dependenciesJson }, { it.toSync().partIds })

fun OwnedTaskEntity.toDue(deadline: Instant, after: List<String>) = Due(
    id, Duration.ofMillis(remainingDurationMillis), deadline, Instant.ofEpochMilli(earliestStartEpochMillis), priority,
    hoursSpec, Duration.ofMillis(minimumBlockMillis), wholeBlock, tags,
    Duration.ofMinutes(bufferBeforeMinutes.toLong()), Duration.ofMinutes(bufferAfterMinutes.toLong()), after,
)

/** [waiting] is [ownedWaiting] over every task. */
fun OwnedTaskEntity.isAvailable(now: Long, waiting: Map<String, List<String>>): Boolean =
    isAvailable(earliestStartEpochMillis, now) && id !in waiting

/** [tasks] in [inTaskOrder]. */
fun ownedInOrder(tasks: List<OwnedTaskEntity>, prefer: Prefer): List<OwnedTaskEntity> {
    val byId = tasks.associateBy { it.id }
    return inTaskOrder(tasks.map { it.toSync() }, prefer).map { byId.getValue(it.id) }
}
