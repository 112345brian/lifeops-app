package com.lifeops.briefing.tasks

import com.lifeops.briefing.partDurations
import com.lifeops.briefing.Learning
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.itemLabel
import com.lifeops.briefing.itemMap
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.withItem
import org.json.JSONArray

/** What is left of a task once all its work is in its subtasks: wrapping it up. */
internal const val WRAP_UP = 5 * 60_000L

/** The same on every device, so two that split one task make one set of subtasks. */
internal fun subtaskId(parent: String, item: String) = subtasksOf(parent) + item

internal fun subtasksOf(parent: String) = "local:sub-${parent.removePrefix("local:")}-"

internal fun isSubtask(id: String) = id.startsWith("local:sub-")

/** A subtask of a repeat, which comes back when that repeat is made again. */
internal fun isRepeatSubtask(id: String) = isSubtask(id) && '~' in id

/** Whether [task] is one whose list was just made into subtasks. */
internal fun wasSplit(task: SyncTask) =
    task.shape == null && partOrder(task.partOrderJson).keys.any { it.startsWith(subtasksOf(task.id)) }

/**
 * A subtask is a task of its own under the bigger one, so each step of a
 * list becomes one. [tasks] with every open list split that way; the new tasks
 * come last. A set of similar items stays a count.
 */
fun splitSteps(tasks: List<SyncTask>): List<SyncTask> {
    val splitting = tasks.filter { it.shape == STEPS && !it.completed }
    if (splitting.isEmpty()) return tasks
    val learning = Learning(tasks)
    val there = tasks.associateBy { it.id }
    val made = mutableListOf<SyncTask>()
    val parents = splitting.associate { parent ->
        // A list given again adds only what is not already a subtask.
        val held = taskTree(tasks).children(parent.id).mapNotNull { there[it]?.title?.lowercase() }.toSet()
        val rows = learning.plan(parent).items.filter { itemLabel(parent.shape, it.item).lowercase() !in held }
        // Time already tracked on a step goes with it.
        val timed = partDurations(parent.spentJson, parent.partsJson)
            .groupBy({ it.first.lowercase() }, { it.second }).mapValues { it.value.sum() }
        fun tracked(id: String) = timed["#${id.removePrefix(subtasksOf(parent.id)).lowercase()}"] ?: 0
        val children = rows.map { row ->
            val item = row.item
            val given = item.userMillis.takeIf { it > 0 } ?: item.claudeMillis
            SyncTask(
                id = subtaskId(parent.id, item.id), title = itemLabel(parent.shape, item),
                estimatedDurationMillis = given.takeIf { it > 0 } ?: row.estimate.typical.coerceAtLeast(60_000),
                estimateGuessed = given <= 0, claudeMillis = item.claudeMillis,
                claudeWhy = item.why.ifBlank { null }, completed = row.done,
                completedDurationMillis = tracked(subtaskId(parent.id, item.id)),
                earliestStartEpochMillis = parent.earliestStartEpochMillis,
                deadlineEpochMillis = parent.deadlineEpochMillis,
                priority = parent.priority, prioritySource = parent.prioritySource,
                dependenciesJson = parent.dependenciesJson, kind = parent.kind, tags = parent.tags,
                hoursSpec = parent.hoursSpec, location = parent.location, freshEachRepeat = true,
                syncCalendar = parent.syncCalendar, parentId = parent.id,
            )
        }
        made += children.filter { it.id !in there }
        // Tracked time is already in the task's spent; the rest of a subtask is not.
        val inSubtasks = children.sumOf {
            if (it.completed && tracked(it.id) > 0) 0 else (it.estimatedDurationMillis - tracked(it.id)).coerceAtLeast(0)
        }
        val own = (parent.estimatedDurationMillis - parent.spentDurationMillis - inSubtasks).coerceAtLeast(WRAP_UP)
        var out = parent.copy(
            shape = null, estimatedDurationMillis = parent.spentDurationMillis + own, estimateGuessed = false,
        )
        children.forEach { out = out.withPart(it.id) }
        itemMap(parent.itemsJson).keys.filter { !it.startsWith("_") }.forEach { out = out.withItem(it, "gone" to true) }
        parent.id to out
    }
    return tasks.map { parents[it.id] ?: it } + made
}

/** A repeat with subtasks of its own: [next] waiting for them, the new ones, and
 * the ids of those of the instance before. */
data class Renewed(val next: SyncTask, val made: List<SyncTask>, val old: Set<String>)

/** Whether "fresh each repeat" means anything for [id]: a repeating task is above it or waits
 * for it, directly or through others, and it does not repeat by itself. */
fun repeatsWaitFor(id: String, tasks: List<SyncTask>): Boolean {
    if (tasks.any { it.id == id && it.recurrenceJson != null }) return false
    val tree = taskTree(tasks)
    val seen = mutableSetOf(id)
    var under = setOf(id)
    while (under.isNotEmpty()) {
        val waiters = tasks.filter { task -> !task.completed && tree.links(task.id).any { it in under } }
        if (waiters.any { it.recurrenceJson != null }) return true
        under = waiters.map { it.id }.filterTo(mutableSetOf()) { seen.add(it) }
    }
    return false
}

/**
 * [next], the repeat of [previous], with new open copies of the subtasks below it and of what it
 * waits for, each where it is [SyncTask.freshEachRepeat], and so on down. One that repeats by
 * itself comes round on its own and is left alone.
 */
fun freshSubtasks(all: List<SyncTask>, previous: SyncTask, next: SyncTask): Renewed {
    val tree = TaskTree(all)
    val byId = tree.byId
    val made = mutableListOf<SyncTask>()
    val old = mutableSetOf<String>()
    // Each is copied once, however many wait for it.
    val copies = mutableMapOf<String, String>()
    fun renew(from: SyncTask, to: SyncTask): SyncTask {
        val prefix = subtasksOf(from.id)
        // The id of the new copy of [sub], made along with all it needs.
        fun copy(sub: SyncTask, parent: String?): String {
            old += sub.id
            // The same on every device that makes it.
            val copyId = copyId(sub.id, from.id, to.id)
            copies[sub.id] = copyId
            made += renew(sub, sub.copy(
                id = copyId, parentId = parent, completed = false, completedDurationMillis = 0,
                spentJson = "{}", partsJson = "{}", pinnedBlocksJson = "[]", placedAfter = null,
                waitingOn = null, checkAgainEpochMillis = null, createdAtEpochMillis = null, completedAtEpochMillis = null,
                earliestStartEpochMillis = next.earliestStartEpochMillis, deadlineEpochMillis = next.deadlineEpochMillis,
            ))
            return copyId
        }
        fun isFresh(task: SyncTask) = task.freshEachRepeat && task.recurrenceJson == null
        val children = tree.children(from.id)
        children.mapNotNull(byId::get).filter(::isFresh).forEach { if (it.id !in copies) copy(it, to.id) }
        // What [to] is to wait for in place of [id]; null for nothing.
        fun renewed(id: String): String? {
            copies[id]?.let { return it }
            val sub = byId[id]
            // One of its own that was deleted since is not brought back.
            if (sub == null) return id.takeUnless { it.startsWith(prefix) }
            if (!isFresh(sub)) return id
            return copy(sub, tree.parent(id)?.let { copies[it] ?: it })
        }
        val waits = dependencyIds(to.dependenciesJson).filter { it !in children }.mapNotNull(::renewed)
        // Only the order of what came along: the rest stays with the one before.
        val had = partOrder(to.partOrderJson)
        val order = buildMap {
            had.forEach { (id, place) ->
                val now = copies[id]
                if (now != null) put(now, place) else if (id !in children) put(id, place)
            }
        }
        return to.copy(
            dependenciesJson = JSONArray(waits).toString(),
            partOrderJson = if (order == had) to.partOrderJson else partOrderJson(order),
        )
    }
    return Renewed(renew(previous, next), made, old)
}

/** The id of the copy of subtask or part [id] that the repeat [to] of [from] gets. */
private fun copyId(id: String, from: String, to: String): String {
    val prefix = subtasksOf(from)
    return subtasksOf(to) + (if (id.startsWith(prefix)) id.removePrefix(prefix) else id.removePrefix("local:"))
}

/** Whether [successor] has no order in it that did not come from [previous]. */
internal fun partsKept(previous: SyncTask, successor: SyncTask): Boolean {
    val before = partOrder(previous.partOrderJson)
    val copied = before.mapKeys { copyId(it.key, previous.id, successor.id) }
    return partOrder(successor.partOrderJson).all { (id, order) -> before[id] == order || copied[id] == order }
}

/** [next] and its subtasks as [all] has them, if nobody touched any; null otherwise. */
fun untouchedSubtasks(all: List<SyncTask>, next: SyncTask): Set<String>? {
    val tree = TaskTree(all)
    val found = mutableSetOf<String>()
    fun walk(task: SyncTask): Boolean = (tree.children(task.id) +
        dependencyIds(task.dependenciesJson).filter { it.startsWith(subtasksOf(task.id)) })
        .mapNotNull(tree.byId::get).all {
            found += it.id
            !it.completed && it.spentDurationMillis == 0L && walk(it)
        }
    return found.takeIf { walk(next) }
}
