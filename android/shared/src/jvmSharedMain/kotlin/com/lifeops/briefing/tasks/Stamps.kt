package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask

/**
 * [after], a write made here at [now], with the times it was made and finished noted.
 * Only what this write made or finished is stamped: an old task keeps what it has,
 * which may be nothing.
 */
fun stamped(before: List<SyncTask>, after: List<SyncTask>, now: Long): List<SyncTask> {
    val was = before.associateBy { it.id }
    return after.map { task ->
        val old = was[task.id]
        val made = if (old == null) task.createdAtEpochMillis ?: now else task.createdAtEpochMillis
        val done = when {
            old == null -> task.completedAtEpochMillis
            old.completed == task.completed -> task.completedAtEpochMillis
            task.completed -> task.completedAtEpochMillis ?: now
            else -> null
        }
        if (made == task.createdAtEpochMillis && done == task.completedAtEpochMillis) task
        else task.copy(createdAtEpochMillis = made, completedAtEpochMillis = done)
    }
}
