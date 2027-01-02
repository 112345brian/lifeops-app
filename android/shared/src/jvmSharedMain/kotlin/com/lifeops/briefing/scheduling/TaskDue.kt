package com.lifeops.briefing.scheduling

import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant

/** A task's scheduling needs, with [deadline] as the time it is owed by and
 * [after] the open tasks it waits for. */
fun SyncTask.toDue(deadline: Instant, after: List<String>) = Due(
    id, Duration.ofMillis(plannedMillis), deadline, Instant.ofEpochMilli(earliestStartEpochMillis), priority,
    hoursSpec, Duration.ofMillis(minimumBlockMillis), wholeBlock, tags,
    // With no work there is nothing to keep time free around.
    Duration.ofMinutes(if (noOwnWork) 0L else bufferBeforeMinutes.toLong()),
    Duration.ofMinutes(if (noOwnWork) 0L else bufferAfterMinutes.toLong()), after,
)

/** The work still to find time for; a task with none of its own has its parts' only. */
internal val SyncTask.plannedMillis: Long get() =
    if (noOwnWork || routine?.off == true) 0L else remainingDurationMillis
