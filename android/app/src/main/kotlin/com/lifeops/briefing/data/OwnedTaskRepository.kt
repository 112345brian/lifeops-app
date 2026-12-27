package com.lifeops.briefing.data

import androidx.room.withTransaction
import java.util.UUID

/** Explicit local commands only. No periodic worker, remote mutation or source
 * switch is registered by constructing this repository. */
class OwnedTaskRepository(private val database: LifeOpsDatabase) {
    suspend fun create(title: String, durationMillis: Long, earliestStartEpochMillis: Long,
                       deadlineEpochMillis: Long? = null, priority: Int = 0,
                       recurrence: Recurrence? = null): OwnedTaskEntity {
        val task = OwnedTaskEntity(
            id = "local:${UUID.randomUUID()}", title = cleanTitle(title),
            estimatedDurationMillis = durationMillis, earliestStartEpochMillis = earliestStartEpochMillis,
            deadlineEpochMillis = deadlineEpochMillis, priority = priority, recurrenceJson = recurrence?.toJson(),
        )
        database.ownedTaskDao().insert(task)
        return task
    }

    /** Positive effort is recorded transactionally so simultaneous taps cannot
     * lose progress. Reaching the estimate completes the task. */
    suspend fun recordProgress(id: String, elapsedMillis: Long): OwnedTaskEntity = database.withTransaction {
        require(elapsedMillis > 0) { "Progress must be positive" }
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        require(!task.completed) { "Task is already complete" }
        val remaining = task.estimatedDurationMillis - task.completedDurationMillis
        val progress = task.completedDurationMillis + minOf(elapsedMillis, remaining)
        task.copy(completedDurationMillis = progress, completed = progress == task.estimatedDurationMillis)
            .also { database.ownedTaskDao().update(it) }
            .also { if (it.completed) repeat(it) }
    }

    /** What the edit form saves. Progress is kept, so the estimate cannot drop below it. */
    suspend fun edit(id: String, title: String, durationMillis: Long, deadlineEpochMillis: Long?,
                     priority: Int, recurrence: Recurrence?): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        require(task.completed || durationMillis > task.completedDurationMillis) {
            "${task.completedDurationMillis / 60_000} min already logged"
        }
        task.copy(
            title = cleanTitle(title), estimatedDurationMillis = durationMillis,
            completedDurationMillis = minOf(task.completedDurationMillis, durationMillis),
            deadlineEpochMillis = deadlineEpochMillis, priority = priority,
            // A rule this form cannot show is left alone.
            recurrenceJson = recurrence?.toJson() ?: task.recurrenceJson.takeIf { Recurrence.parse(it) == null },
        ).also { database.ownedTaskDao().update(it) }
    }

    /** Mark done without fabricating elapsed effort. Undo reopens the task and
     * clears full progress only when it otherwise has no remaining effort. */
    suspend fun setCompleted(id: String, completed: Boolean): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        task.copy(completed = completed, completedDurationMillis =
            if (!completed && task.completedDurationMillis == task.estimatedDurationMillis) 0 else task.completedDurationMillis)
            .also { database.ownedTaskDao().update(it) }
            .also {
                if (completed && !task.completed) repeat(it)
                if (!completed && task.completed) unrepeat(it)
            }
    }

    private suspend fun repeat(done: OwnedTaskEntity) {
        nextInstance(done, System.currentTimeMillis())?.let { database.ownedTaskDao().insertIfAbsent(listOf(it)) }
    }

    private suspend fun unrepeat(reopened: OwnedTaskEntity) {
        val next = database.ownedTaskDao().getById(nextInstanceId(reopened.id)) ?: return
        if (isUntouchedSuccessor(reopened, next)) database.ownedTaskDao().deleteById(next.id)
    }

    private fun cleanTitle(title: String) = title.replace("\u0000", "").trim().take(500)

    /** Caller previews and confirms each estimate/earliest start. Cache does
     * not expose a reliable typed estimate, so no duration is silently guessed.
     * A malformed or missing candidate rolls back the entire batch. */
    suspend fun importReviewedCache(candidates: List<ReviewedCacheTask>): ImportResult = database.withTransaction {
        require(candidates.map { it.cacheId }.distinct().size == candidates.size) { "Duplicate import candidates" }
        val imported = candidates.map { candidate ->
            val cached = requireNotNull(database.taskCacheDao().getById(candidate.cacheId)) { "Cached task missing: ${candidate.cacheId}" }
            OwnedTaskEntity(
                id = "flowsavvy:${cached.id}", title = cached.title,
                estimatedDurationMillis = candidate.durationMillis,
                earliestStartEpochMillis = candidate.earliestStartEpochMillis,
                deadlineEpochMillis = cached.dueAtEpochMillis,
                completed = cached.completed, priority = candidate.priority,
                sourceProvider = "flowsavvy", sourceId = cached.id, sourceJson = cached.sourceJson,
            )
        }
        val ids = database.ownedTaskDao().insertIfAbsent(imported)
        ImportResult(inserted = ids.count { it != -1L }, alreadyPresent = ids.count { it == -1L })
    }
}

data class ReviewedCacheTask(val cacheId: String, val durationMillis: Long,
                             val earliestStartEpochMillis: Long, val priority: Int = 0)
data class ImportResult(val inserted: Int, val alreadyPresent: Int)
