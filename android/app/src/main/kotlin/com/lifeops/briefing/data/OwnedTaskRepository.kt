package com.lifeops.briefing.data

import com.lifeops.briefing.tasks.stamped
import com.lifeops.briefing.tasks.freshSubtasks
import com.lifeops.briefing.tasks.splitSteps
import com.lifeops.briefing.withTotal
import com.lifeops.briefing.defaultEstimateMillis
import com.lifeops.briefing.tasks.cleanTitle
import com.lifeops.briefing.tasks.completedWithRepeat
import androidx.room.withTransaction
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.withDependencies
import com.lifeops.briefing.addLogEntry
import com.lifeops.briefing.cleanKind
import com.lifeops.briefing.cleanPart
import com.lifeops.briefing.Learning
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.withChanges
import com.lifeops.briefing.tasks.REMOVED_PART
import com.lifeops.briefing.tasks.partOrder
import com.lifeops.briefing.tasks.partOrderJson
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.tasks.settled
import com.lifeops.briefing.tasks.newSubtask
import com.lifeops.briefing.tasks.withSubtask
import com.lifeops.briefing.tasks.madeSubtask
import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.toEntity
import com.lifeops.briefing.toSync
import com.lifeops.briefing.tasks.duplicated
import com.lifeops.briefing.logEntries
import com.lifeops.briefing.logJson
import com.lifeops.briefing.partMarks
import com.lifeops.briefing.partsJson
import com.lifeops.briefing.unbreak
import com.lifeops.briefing.tags.PRIORITY_PICKED
import com.lifeops.briefing.tags.cleanTags
import com.lifeops.briefing.tags.ownPriority
import com.lifeops.briefing.tags.withTagDefaults
import java.util.UUID
import org.json.JSONArray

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
        // A form sends the buffers it showed; everything else gets the default.
        if (options?.details == null) {
            task = withDefaultBuffer(task)
        }
        // Normal picked outright is not for a tag to replace.
        if (options?.priorityPicked == true) task = task.copy(prioritySource = PRIORITY_PICKED)
        task = task.copy(createdAtEpochMillis = System.currentTimeMillis())
        database.ownedTaskDao().insert(task)
        applyLearned()
        return database.ownedTaskDao().getById(task.id) ?: task
    }

    /** For tasks made without [create]: a routine's or a rule's. */
    suspend fun withDefaultBuffer(task: OwnedTaskEntity): OwnedTaskEntity {
        val buffer = database.hourSets().bufferMinutes
        return task.copy(bufferBeforeMinutes = buffer, bufferAfterMinutes = buffer)
    }

    /** A copy of [id] as new work; attachments stay with the original. */
    suspend fun duplicate(id: String): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        val copy = duplicated(task.toSync(), "local:${UUID.randomUUID()}").toEntity()
            .copy(createdAtEpochMillis = System.currentTimeMillis())
        database.ownedTaskDao().insert(copy)
        applyLearned()
        requireNotNull(database.ownedTaskDao().getById(copy.id))
    }

    /** Makes a task just made a subtask of [wholeId], as [madeSubtask] does; nothing if that
     * one is gone. A new task can make no loop, so no rule is asked. */
    suspend fun addPart(wholeId: String, partId: String) = changeTree { madeSubtask(it, wholeId, partId) }

    /** A new task titled [title] as the last subtask of [parentId]; nothing if that one is gone. */
    suspend fun addSubtask(parentId: String, title: String) {
        val estimate = database.hourSets().defaultEstimate
        val now = System.currentTimeMillis()
        changeTree { tasks ->
            val parent = tasks.find { it.id == parentId } ?: return@changeTree tasks
            val child = newSubtask(parent, "local:${UUID.randomUUID()}", title, estimate, now)
            withSubtask(tasks, parentId, child)
        }
    }

    /** What an edit of the subtask tree does, as [edit] makes it of every task. */
    suspend fun changeTree(edit: (List<SyncTask>) -> List<SyncTask>) = database.withTransaction {
        val before = database.ownedTaskDao().getAll().map { it.toSync() }
        val after = stamped(before, settled(edit(before)), System.currentTimeMillis())
        write(before, after)
        applyLearned()
    }

    suspend fun exists(id: String): Boolean = database.ownedTaskDao().getById(id) != null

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
     * gave, and those broken into steps or items. Then what their tags give them. */
    suspend fun applyLearned() = database.withTransaction {
        defaultEstimateMillis = database.hourSets().defaultEstimate
        var all = database.ownedTaskDao().getAll()
        // Lists become subtasks before anything is worked out.
        val held = all.map { it.toSync() }
        val split = splitSteps(held)
        if (split != held) {
            val before = held.associateBy { it.id }
            stamped(held, split, System.currentTimeMillis()).forEach { task ->
                if (before[task.id] == null) database.ownedTaskDao().insert(task.toEntity())
                else if (before[task.id] != task) database.ownedTaskDao().update(task.toEntity())
            }
            all = database.ownedTaskDao().getAll()
        }
        val estimates = Learning(all.map { it.toSync() }).replan()
        val stored = database.tasteSettings()
        all.forEach { task ->
            val learned = estimates[task.id]?.let { task.copy(estimatedDurationMillis = it) } ?: task
            val given = learned.toSync().withTagDefaults(stored)
            val next = learned.copy(
                estimatedDurationMillis = given.estimatedDurationMillis,
                priority = given.priority, prioritySource = given.prioritySource,
            )
            if (next != task) database.ownedTaskDao().update(next)
        }
    }

    /** A change to the steps, items or whose estimate counts, then the figures again. */
    suspend fun change(id: String, edit: (SyncTask) -> SyncTask): OwnedTaskEntity = database.withTransaction {
        val task = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        val before = task.toSync()
        database.ownedTaskDao().update(ownPriority(before, edit(before)).toEntity())
        applyLearned()
        requireNotNull(database.ownedTaskDao().getById(id))
    }

    /** Back to the one plain task [id] was before it was broken down; see [com.lifeops.briefing.unbreak]. */
    suspend fun unbreak(id: String, recovered: Long? = null): OwnedTaskEntity = database.withTransaction {
        val all = database.ownedTaskDao().getAll().map { it.toSync() }
        val task = requireNotNull(all.find { it.id == id }) { "Unknown task: $id" }
        database.ownedTaskDao().update(unbreak(task, Learning(all).plan(task), recovered).toEntity())
        applyLearned()
        requireNotNull(database.ownedTaskDao().getById(id))
    }

    /** What [id] waits for. Rejects a missing id or a loop. */
    suspend fun setDependencies(id: String, wanted: List<String>): OwnedTaskEntity = database.withTransaction {
        val all = database.ownedTaskDao().getAll().map { it.toSync() }
        val task = requireNotNull(all.find { it.id == id }) { "Unknown task: $id" }
        task.withDependencies(wanted, all).toEntity().also { database.ownedTaskDao().update(it) }
    }

    /** What the edit form saves. Time spent is kept whatever the new estimate. */
    suspend fun edit(id: String, title: String, durationMillis: Long, deadlineEpochMillis: Long?,
                     priority: Int, recurrence: Recurrence?, kind: String? = null,
                     estimateGuessed: Boolean? = null,
                     /** Null leaves what [TaskOptions] covers. */
                     options: TaskOptions? = null,
                     /** What the form held when it opened. Only what differs from it is written,
                      * so what arrived while the form was open stays. */
                     opened: OpenedForm? = null): OwnedTaskEntity = database.withTransaction {
        val current = requireNotNull(database.ownedTaskDao().getById(id)) { "Unknown task: $id" }
        val now = System.currentTimeMillis()
        suspend fun OwnedTaskEntity.saving(title: String, durationMillis: Long, deadlineEpochMillis: Long?,
                                           priority: Int, recurrence: Recurrence?, kind: String?,
                                           estimateGuessed: Boolean?, options: TaskOptions?) = let { task -> task.copy(
            title = cleanTitle(title), estimatedDurationMillis = durationMillis,
            deadlineEpochMillis = deadlineEpochMillis, priority = priority,
            placedAfter = task.placedAfter.takeIf { priority == task.priority },
            // Null leaves the kind; blank removes it.
            kind = if (kind == null) task.kind else cleanKind(kind),
            estimateGuessed = estimateGuessed ?: (task.estimateGuessed && durationMillis == task.estimatedDurationMillis),
            // A rule this form cannot show is left alone.
            recurrenceJson = recurrence?.toJson() ?: task.recurrenceJson.takeIf { Recurrence.parse(it) == null },
        ).let { if (options == null) it else it.with(options, now) } }

        val saved = if (opened == null) {
            current.saving(title, durationMillis, deadlineEpochMillis, priority, recurrence, kind, estimateGuessed, options)
        } else {
            val was = opened.task
            val untouched = was.saving(
                opened.title, opened.durationMillis, opened.deadlineEpochMillis, opened.priority, opened.recurrence,
                opened.kind, opened.estimateGuessed, opened.options,
            )
            val mine = was.saving(title, durationMillis, deadlineEpochMillis, priority, recurrence, kind, estimateGuessed, options)
            current.toSync().withChanges(untouched.toSync(), mine.toSync()).toEntity()
        }
        val owned = ownPriority(current.toSync(), saved.toSync()).toEntity()
        database.ownedTaskDao().update(owned)
        // A total typed for a broken down task is shared out among its open items.
        if (saved.shape == null || saved.estimatedDurationMillis == current.estimatedDurationMillis) {
            applyLearned()
            return@withTransaction requireNotNull(database.ownedTaskDao().getById(id))
        }
        val all = database.ownedTaskDao().getAll().map { it.toSync() }
        val before = current.toSync()
        val shared = withTotal(owned.toSync(), owned.estimatedDurationMillis, Learning(all).plan(before))
        database.ownedTaskDao().update(shared.toEntity())
        applyLearned()
        requireNotNull(database.ownedTaskDao().getById(id))
    }

    private suspend fun OwnedTaskEntity.with(options: TaskOptions, now: Long): OwnedTaskEntity {
        val from = options.availableFrom
        return copy(
            earliestStartEpochMillis = from ?: minOf(earliestStartEpochMillis, now),
            recurrenceJson = withLead(recurrenceJson, from, deadlineEpochMillis),
            tags = cleanTags(options.tags),
            hoursSpec = database.hourSets().spec(options.hours),
            wholeBlock = options.wholeBlock,
            dropIfMissed = options.dropIfMissed,
            minimumBlockMillis = options.minimumBlockMillis,
            pinnedBlocksJson = options.pins ?: pinnedBlocksJson,
        ).let { task -> options.details?.cleaned()?.let {
            task.copy(
                notes = it.notes, location = it.location, colour = it.colour,
                bufferBeforeMinutes = it.bufferBeforeMinutes, bufferAfterMinutes = it.bufferAfterMinutes,
            )
        } ?: task }
    }

    /** Repeats that drop when missed move on to the next one. Returns how many did. */
    suspend fun rollMissed(now: Long, running: Set<String> = emptySet()): Int = database.withTransaction {
        var rolled = 0
        for (id in database.ownedTaskDao().getAll().map { it.id }) {
            // As it is now: rolling another may have moved or replaced it.
            val task = database.ownedTaskDao().getById(id) ?: continue
            val deadline = task.deadlineEpochMillis ?: continue
            if (!task.dropIfMissed || task.completed || deadline >= now || task.id in running) continue
            val made = nextInstance(task, now) ?: continue
            val renewed = freshSubtasks(
                database.ownedTaskDao().getAll().map { it.toSync() }, task.toSync(), made.toSync())
            val next = renewed.next.toEntity().copy(createdAtEpochMillis = now)
            // Subtasks that are the same task in each repeat go on to the next one.
            val all = database.ownedTaskDao().getAll().map { it.toSync() }
            val kept = TaskTree(all).children(task.id).filter { it !in renewed.old }
            val places = partOrder(task.partOrderJson)
            database.ownedTaskDao().deleteById(task.id)
            // The missed one's subtasks go with it.
            renewed.old.forEach { database.ownedTaskDao().deleteById(it) }
            database.ownedTaskDao().insertIfAbsent(
                listOf(next) + renewed.made.map { it.toEntity().copy(createdAtEpochMillis = now) })
            for (id in kept) {
                change(id) { it.copy(parentId = next.id) }
                change(next.id) { it.withPart(id, places[id]?.takeIf { place -> place >= 0 }) }
            }
            // What waited for the missed one now waits for the one that replaced it.
            for (waiter in database.ownedTaskDao().getAll()) {
                val before = dependencyIds(waiter.dependenciesJson)
                val order = partOrder(waiter.partOrderJson)
                val place = order[task.id]?.takeIf { it >= 0 }
                if (task.id !in before && place == null) continue
                var moved = waiter
                if (task.id in before) {
                    moved = moved.copy(
                        dependenciesJson = JSONArray(before.map { if (it == task.id) next.id else it }).toString())
                }
                if (place != null) {
                    moved = moved.copy(
                        partOrderJson = partOrderJson(order + (task.id to REMOVED_PART) + (next.id to place)))
                }
                database.ownedTaskDao().update(moved)
            }
            rolled++
        }
        rolled
    }

    /** Mark done without fabricating elapsed effort; undo keeps what was spent. */
    suspend fun setCompleted(id: String, completed: Boolean, now: Long = System.currentTimeMillis()): OwnedTaskEntity =
        database.withTransaction {
            val before = database.ownedTaskDao().getAll().map { it.toSync() }
            require(before.any { it.id == id }) { "Unknown task: $id" }
            val after = completedWithRepeat(before, id, completed, now)
            write(before, stamped(before, after, now))
            applyLearned()
            requireNotNull(database.ownedTaskDao().getById(id))
        }

    /** Writes the difference between [before], as read in this transaction, and [after]. */
    private suspend fun write(before: List<SyncTask>, after: List<SyncTask>) {
        val old = before.associateBy { it.id }
        for (task in after) {
            val was = old[task.id]
            if (was == null) database.ownedTaskDao().insert(task.toEntity())
            else if (was != task) database.ownedTaskDao().update(task.toEntity())
        }
        val kept = after.mapTo(mutableSetOf()) { it.id }
        before.filter { it.id !in kept }.forEach { database.ownedTaskDao().deleteById(it.id) }
    }

    /* Whole rows, for what arrives made: a sync, an import, a routine or a rule. */

    suspend fun insert(task: OwnedTaskEntity) = database.ownedTaskDao().insert(task)

    /** Leaves a task that is already there alone; -1 for each such one. */
    suspend fun insertIfAbsent(tasks: List<OwnedTaskEntity>): List<Long> = database.ownedTaskDao().insertIfAbsent(tasks)

    suspend fun save(task: OwnedTaskEntity) {
        database.ownedTaskDao().update(task)
    }

    suspend fun delete(id: String) {
        database.ownedTaskDao().deleteById(id)
    }
}

/** The task an edit form opened with, and what it would have saved untouched. */
data class OpenedForm(
    val task: OwnedTaskEntity, val title: String, val durationMillis: Long, val deadlineEpochMillis: Long?,
    val priority: Int, val recurrence: Recurrence?, val kind: String?, val estimateGuessed: Boolean?,
    val options: TaskOptions?,
)

/** The scheduling choices the edit form holds beyond title, time and repeat. */
data class TaskOptions(
    /** Null means available now. */
    val availableFrom: Long? = null,
    val tags: List<String> = emptyList(),
    val hours: String? = null,
    val wholeBlock: Boolean = false,
    val dropIfMissed: Boolean = false,
    val minimumBlockMillis: Long = 15 * 60_000L,
    /** Null leaves them. */
    val details: TaskDetails? = null,
    /** Locked times, as SyncTask.pinnedBlocksJson; null leaves them. */
    val pins: String? = null,
    /** The priority was chosen in the form, so no tag replaces it even when it is Normal. */
    val priorityPicked: Boolean = false,
)
