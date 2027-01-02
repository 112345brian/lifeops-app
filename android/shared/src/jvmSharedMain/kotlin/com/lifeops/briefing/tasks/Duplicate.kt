package com.lifeops.briefing.tasks

import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.freshItems
import com.lifeops.briefing.sync.SyncTask

/** A copy of [task] as new work: nothing done, and tied to no import. */
fun duplicated(task: SyncTask, id: String): SyncTask = task.copy(
    id = id, completed = false, completedDurationMillis = 0, spentJson = "{}", partsJson = "{}",
    itemsJson = freshItems(task.itemsJson), claudeMillis = 0, claudeWhy = null, sheet = null, assessment = null,
    sourceProvider = null, sourceId = null, sourceJson = null, placedAfter = null,
    partOrderJson = "{}", noOwnWork = false,
    waitingOn = null, checkAgainEpochMillis = null, createdAtEpochMillis = null, completedAtEpochMillis = null,
    // The days counted towards "times in N days" are the original's work.
    recurrenceJson = Recurrence.parse(task.recurrenceJson)?.takeIf { it.doneOn.isNotEmpty() }
        ?.copy(doneOn = emptySet())?.toJson() ?: task.recurrenceJson,
)
