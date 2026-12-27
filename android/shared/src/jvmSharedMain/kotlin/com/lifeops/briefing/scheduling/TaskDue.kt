package com.lifeops.briefing.scheduling

import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant

/** A task's scheduling needs, with [deadline] as the time it is owed by and
 * [after] the open tasks it waits for. */
fun SyncTask.toDue(deadline: Instant, after: List<String>) = Due(
    id, Duration.ofMillis(remainingDurationMillis), deadline, Instant.ofEpochMilli(earliestStartEpochMillis), priority,
    hoursSpec, Duration.ofMillis(minimumBlockMillis), wholeBlock, listName,
    Duration.ofMinutes(bufferBeforeMinutes.toLong()), Duration.ofMinutes(bufferAfterMinutes.toLong()), after,
)
