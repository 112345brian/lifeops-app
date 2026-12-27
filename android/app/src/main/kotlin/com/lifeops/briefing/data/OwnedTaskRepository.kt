package com.lifeops.briefing.data

import androidx.room.withTransaction
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.availability.completedAs
import com.lifeops.briefing.addLogEntry
import com.lifeops.briefing.cleanKind
import com.lifeops.briefing.cleanPart
import com.lifeops.briefing.Learning
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.toEntity
import com.lifeops.briefing.toSync
import com.lifeops.briefing.logEntries
import com.lifeops.briefing.logJson
import com.lifeops.briefing.partMarks
import com.lifeops.briefing.partsJson
import java.util.UUID

/** Explicit local commands only. No periodic worker, remote mutation or source
 * switch is registered by constructing this repository. */
class OwnedTaskRepository(private val database: LifeOpsDatabase) {
    suspend fun create(title: String, durationMillis: Long, earliestStartEpochMillis: Long,
                       deadlineEpochMillis: Long? = null, priority: Int = 0,
                       recurrence: Recurrence? = null, kind: String? = null,
                       estimateGuessed: Boolean = false, options: TaskOptions? = null): OwnedTaskEntity {
        var task = OwnedTaskEntity(
            id = "local:${UUID.randomUUID()}", title = cleanTitle(title),
            estimatedDurationMillis = durationMillis, earliestStartEpochMillis = earliestStartEpochMillis,
            deadlineEpochMillis = deadlineEpochMillis, priority = priority, recurrenceJson = recurrence?.toJson(),
            kind = cleanKind(kind), estimateGuessed = estimateGuessed,
        )
        if (options != null) task = task.with(options, System.currentTimeMillis())
        database.ownedTaskDao().insert(task)
        applyLearned()
        return database.ownedTaskDao().getById(task.id) ?: task
    }

    /** Real time is added as its own session, past the estimate too. Only the user
     * says when a task is done. */
    suspend fun recordProgress(id: String, elapsedMillis: Long): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        require(!task.completed) { "Task is already complete" }
        add(task, "log:${System.currentTimeMillis()}:${UUID.randomUUID().toString().take(8)}", elapsedMillis, null)
    }

    /** A timer's session, recorded even if the task has since been finished. The same
     * [entryId] counts once. A [part], named or "", marks a portion done. Null when
     * the task no longer exists. */
    suspend fun addSession(id: String, entryId: String, elapsedMillis: Long, part: String? = null): OwnedTaskEntity? =
        database.withTransaction {
            database.ownedTaskDao().getById(id)?.let { add(it, entryId, elapsedMillis, part) }
        }

    private suspend fun add(task: OwnedTaskEntity, entryId: String, elapsedMillis: Long, part: String?): OwnedTaskEntity {
        var next = task.copy(spentJson = addLogEntry(task.spentJson, entryId, elapsedMillis))
        if (part != null) next = next.copy(partsJson = partsJson(partMarks(next.partsJson) + (entryId to cleanPart(part))))
        database.ownedTaskDao().update(next)
        applyLearned()
        return database.ownedTaskDao().getById(next.id) ?: next
    }

    /** Corrects one session, for a timer that was left running; 0 takes it back. */
    suspend fun fixSession(id: String, entryId: String, millis: Long): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        val entries = logEntries(task.spentJson)
        require(entryId in entries) { "No such session" }
        require(millis in 0..MAX_LOG_MILLIS) { "Minutes must be 0 to ${MAX_LOG_MILLIS / 60_000}" }
        database.ownedTaskDao().update(task.copy(spentJson = logJson(entries + (entryId to millis))))
        applyLearned()
        requireNotNull(database.ownedTaskDao().getById(id))
    }

    /** Puts what has been learned into open tasks: those whose estimate the user never
     * gave, and those broken into steps or items. */
    suspend fun applyLearned() = database.withTransaction {
        val all = database.ownedTaskDao().getAll()
        val estimates = Learning(all.map { it.toSync() }).replan()
        all.forEach { task ->
            val estimate = estimates[task.id] ?: return@forEach
            if (estimate != task.estimatedDurationMillis) {
                database.ownedTaskDao().update(task.copy(estimatedDurationMillis = estimate))
            }
        }
    }

    /** A change to the steps, items or whose estimate counts, then the figures again. */
    suspend fun change(id: String, edit: (SyncTask) -> SyncTask): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        database.ownedTaskDao().update(edit(task.toSync()).toEntity())
        applyLearned()
        requireNotNull(database.ownedTaskDao().getById(id))
    }

    /** What the edit form saves. Time spent is kept whatever the new estimate. */
    suspend fun edit(id: String, title: String, durationMillis: Long, deadlineEpochMillis: Long?,
                     priority: Int, recurrence: Recurrence?, kind: String? = null,
                     estimateGuessed: Boolean? = null,
                     /** Null leaves what [TaskOptions] covers. */
                     options: TaskOptions? = null): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        task.copy(
            title = cleanTitle(title), estimatedDurationMillis = durationMillis,
            deadlineEpochMillis = deadlineEpochMillis, priority = priority,
            // Null leaves the kind; blank removes it.
            kind = if (kind == null) task.kind else cleanKind(kind),
            estimateGuessed = estimateGuessed ?: (task.estimateGuessed && durationMillis == task.estimatedDurationMillis),
            // A rule this form cannot show is left alone.
            recurrenceJson = recurrence?.toJson() ?: task.recurrenceJson.takeIf { Recurrence.parse(it) == null },
        ).let { if (options == null) it else it.with(options, System.currentTimeMillis()) }
            .also { database.ownedTaskDao().update(it) }
    }

    private fun OwnedTaskEntity.with(options: TaskOptions, now: Long): OwnedTaskEntity {
        val from = options.availableFrom
        return copy(
            earliestStartEpochMillis = from ?: minOf(earliestStartEpochMillis, now),
            recurrenceJson = withLead(recurrenceJson, from, deadlineEpochMillis),
            listName = options.listName?.trim()?.take(60)?.takeIf { it.isNotEmpty() },
            hoursSpec = WeeklyWindows.parse(options.hours)?.text(),
            wholeBlock = options.wholeBlock,
            dropIfMissed = options.dropIfMissed,
            minimumBlockMillis = options.minimumBlockMillis,
        )
    }

    /** Repeats that drop when missed move on to the next one. Returns how many did. */
    suspend fun rollMissed(now: Long, running: Set<String> = emptySet()): Int = database.withTransaction {
        var rolled = 0
        for (task in database.ownedTaskDao().getAll()) {
            val deadline = task.deadlineEpochMillis ?: continue
            if (!task.dropIfMissed || task.completed || deadline >= now || task.id in running) continue
            val next = nextInstance(task, now) ?: continue
            database.ownedTaskDao().deleteById(task.id)
            database.ownedTaskDao().insertIfAbsent(listOf(next))
            rolled++
        }
        rolled
    }

    /** Mark done without fabricating elapsed effort; undo keeps what was spent. */
    suspend fun setCompleted(id: String, completed: Boolean, now: Long = System.currentTimeMillis()): OwnedTaskEntity =
        database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        task.toSync().completedAs(completed, now).toEntity()
            .also { database.ownedTaskDao().update(it) }
            .also {
                if (completed && !task.completed) repeat(it)
                if (!completed && task.completed) unrepeat(it)
                applyLearned()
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

/** The scheduling choices the edit form holds beyond title, time and repeat. */
data class TaskOptions(
    /** Null means available now. */
    val availableFrom: Long? = null,
    val listName: String? = null,
    val hours: String? = null,
    val wholeBlock: Boolean = false,
    val dropIfMissed: Boolean = false,
    val minimumBlockMillis: Long = 15 * 60_000L,
)

data class ReviewedCacheTask(val cacheId: String, val durationMillis: Long,
                             val earliestStartEpochMillis: Long, val priority: Int = 0)
data class ImportResult(val inserted: Int, val alreadyPresent: Int)
