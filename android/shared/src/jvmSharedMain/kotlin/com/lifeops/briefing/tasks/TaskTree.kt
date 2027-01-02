package com.lifeops.briefing.tasks

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.sync.SyncTask
import org.json.JSONArray

/*
 * Subtasks nest to any depth. A subtask names its parent ([SyncTask.parentId]); waiting for
 * another task is a separate link (dependenciesJson). The parent's partOrderJson only says in
 * what order its subtasks come, -1 for one taken out.
 *
 * Builds before parentId kept a part in the parent instead, in partOrderJson or, for a task
 * split into subtasks, in dependenciesJson. A task with no parentId is still claimed by those,
 * so nothing has to be converted before it reads right; [adopted] writes the parent down.
 */

/** The parents among [tasks]. Ids that name no task are skipped and loops are broken the same
 * way on every device, so this is always a forest. */
class TaskTree(tasks: Collection<SyncTask>) {
    val byId: Map<String, SyncTask> = tasks.associateBy { it.id }

    private val parents: Map<String, String> = parentsOf(byId)

    private val below: Map<String, List<String>> = parents.entries.groupBy({ it.value }, { it.key })
        .mapValues { (parent, ids) ->
            val whole = byId.getValue(parent)
            val order = partOrder(whole.partOrderJson)
            val listed = dependencyIds(whole.dependenciesJson)
            ids.sortedWith(
                compareBy<String> { order[it]?.takeIf { place -> place >= 0 } ?: Long.MAX_VALUE }
                    .thenBy { listed.indexOf(it).takeIf { at -> at >= 0 } ?: Int.MAX_VALUE }
                    .thenBy { byId.getValue(it).createdAtEpochMillis ?: Long.MAX_VALUE }
                    .thenBy { it },
            )
        }

    val isEmpty: Boolean get() = parents.isEmpty()

    /** Whether the parent [id] names took it out, as a build that ignores parentId does. */
    fun disowned(id: String): Boolean = byId[id]?.let { disowned(it, byId) } == true

    /** Null for a task at top level, which one whose parent is gone is. */
    fun parent(id: String): String? = parents[id]

    /** The direct subtasks, first to last. */
    fun children(id: String): List<String> = below[id].orEmpty()

    /** Subtasks, theirs and so on, each after its parent, without [id]. */
    fun descendants(id: String): List<String> {
        val found = mutableListOf<String>()
        fun walk(at: String): Unit = children(at).forEach {
            found += it
            walk(it)
        }
        walk(id)
        return found
    }

    /** The parent, its parent and so on, nearest first. */
    fun ancestors(id: String): List<String> = generateSequence(parent(id), ::parent).toList()

    /** What [id] cannot finish before: its subtasks, then what it waits for. May name tasks
     * that are gone. */
    fun links(id: String): List<String> =
        (children(id) + byId[id]?.let { dependencyIds(it.dependenciesJson) }.orEmpty()).distinct().filter { it != id }
}

/** The tree of the list last asked about: screens and planners ask about every task of one. */
private class Built(val list: Collection<SyncTask>, val snapshot: Array<SyncTask>, val tree: TaskTree) {
    fun isOf(other: Collection<SyncTask>): Boolean {
        if (other !== list || other.size != snapshot.size) return false
        var i = 0
        return other.all { it === snapshot[i++] }
    }
}

@Volatile
private var last: Built? = null

fun taskTree(tasks: Collection<SyncTask>): TaskTree = last?.takeIf { it.isOf(tasks) }?.tree
    ?: TaskTree(tasks).also { last = Built(tasks, tasks.toTypedArray(), it) }

/** Child to parent: what the child says, else the one an older build's data gives it. */
private fun parentsOf(byId: Map<String, SyncTask>): Map<String, String> {
    val claimed = HashMap<String, String>()
    // The smallest id first, so that every device gives a part of several the same parent.
    for (whole in byId.values.sortedBy { it.id }) {
        val order = partOrder(whole.partOrderJson)
        val split = dependencyIds(whole.dependenciesJson).filter { it in subtaskWholesPrefix(whole.id) && order[it] != REMOVED_PART }
        for (part in order.filterValues { it >= 0 }.keys + split) {
            val task = byId[part] ?: continue
            if ((task.parentId == null || disowned(task, byId)) && part != whole.id) claimed.putIfAbsent(part, whole.id)
        }
    }
    val parents = HashMap<String, String>(claimed)
    byId.values.forEach { task ->
        val said = task.parentId ?: return@forEach
        if (said != task.id && said in byId && !disowned(task, byId)) parents[task.id] = said
    }
    // A loop two devices made: the one with the smallest id comes out to the top level.
    val settled = HashSet<String>()
    for (start in parents.keys.sorted()) {
        val path = LinkedHashSet<String>()
        var at: String? = start
        while (at != null && at !in settled && path.add(at)) at = parents[at]
        if (at != null && at !in settled) {
            parents.remove(path.dropWhile { it != at }.min())
        }
        settled += path
    }
    return parents
}

private fun disowned(task: SyncTask, byId: Map<String, SyncTask>): Boolean {
    val said = task.parentId?.let(byId::get) ?: return false
    return said.partOrderJson != "{}" && partOrder(said.partOrderJson)[task.id] == REMOVED_PART
}

/** The ids that are steps split out of [whole], for `in`. */
private class Prefixed(private val prefix: String) {
    operator fun contains(id: String) = id.startsWith(prefix)
}

private fun subtaskWholesPrefix(whole: String) = Prefixed(subtasksOf(whole))

/**
 * [tasks] with each parent written on its subtask, and with no subtask left in what its parent
 * waits for. A part of several keeps one parent and is waited for by the others. Running this
 * on its own result changes nothing. Order is kept.
 */
fun adopted(tasks: List<SyncTask>): List<SyncTask> {
    if (tasks.none { it.partOrderJson != "{}" || it.parentId != null || it.dependenciesJson != "[]" }) return tasks
    val tree = TaskTree(tasks)
    return tasks.map { task ->
        var out = task
        val parent = tree.parent(task.id)
        if (task.parentId == null || tree.disowned(task.id)) {
            // Parts of older builds never held a finish back, so one still open under a
            // finished task is not written down: [settled] tells it apart by that.
            val said = parent?.takeUnless { !task.completed && tree.byId.getValue(it).completed }
            if (said != task.parentId) out = out.copy(parentId = said)
        }
        val children = tree.children(task.id)
        val waits = dependencyIds(task.dependenciesJson)
        val also = partOrder(task.partOrderJson).filter { (id, place) ->
            place >= 0 && id != task.id && tree.byId[id]?.parentId == null && tree.parent(id).let { it != null && it != task.id }
        }.keys
        val kept = waits.filter { it !in children } + also.sorted().filter { it !in waits }
        if (children.isNotEmpty()) {
            var order = partOrder(out.partOrderJson)
            var next = order.values.maxOfOrNull { it } ?: REMOVED_PART
            children.filter { (order[it] ?: REMOVED_PART) < 0 }.forEach {
                next = next.coerceAtLeast(REMOVED_PART) + 1
                order = order + (it to next)
            }
            if (order != partOrder(out.partOrderJson)) out = out.copy(partOrderJson = partOrderJson(order))
        }
        if (kept != waits) out = out.copy(dependenciesJson = JSONArray(kept).toString())
        out
    }
}

/** A parent is done only when all below it is: one ticked while a subtask was added elsewhere
 * reads as open until that subtask is done. A subtask that does not name its parent is an older
 * build's part under a task finished then, which stays finished. */
fun settled(tasks: List<SyncTask>): List<SyncTask> {
    if (tasks.none { it.completed }) return tasks
    val tree = TaskTree(tasks)
    if (tree.isEmpty) return tasks
    val open = HashSet<String>()
    for (task in tasks) {
        if (task.completed) continue
        var at = task
        while (true) {
            val parent = tree.parent(at.id)?.takeIf { it == at.parentId } ?: break
            if (!open.add(parent)) break
            at = tree.byId.getValue(parent)
        }
    }
    return tasks.map { if (it.completed && it.id in open) it.copy(completed = false, completedAtEpochMillis = null) else it }
}

/** Time on a task and everything below it. Nothing is counted twice: each task has only its own
 * work, and logged time stays wherever it was logged. */
data class TreeHours(val spentMillis: Long, val remainingMillis: Long) {
    val totalMillis: Long get() = spentMillis + remainingMillis
}

fun treeHours(id: String, tasks: Collection<SyncTask>): TreeHours {
    val tree = taskTree(tasks)
    val all = (listOf(id) + tree.descendants(id)).mapNotNull(tree.byId::get)
    return TreeHours(
        all.sumOf { it.spentDurationMillis },
        all.sumOf { if (it.completed || it.noOwnWork) 0L else it.remainingDurationMillis },
    )
}

/**
 * [all] with the new task [child] made the last subtask of [parentId]. It is a share of the
 * parent's work, so the parent's own estimate gives up as much; a parent that had no estimate
 * of the user's, or none left, takes no time of its own.
 */
fun withSubtask(all: List<SyncTask>, parentId: String, child: SyncTask): List<SyncTask> {
    val parent = requireNotNull(all.find { it.id == parentId }) { "No such task" }
    require(all.none { it.id == child.id }) { "That task is already here" }
    var whole = parent.withPart(child.id)
    if (!parent.noOwnWork) {
        val left = parent.estimatedDurationMillis - parent.spentDurationMillis - child.estimatedDurationMillis
        val first = taskTree(all).children(parentId).isEmpty()
        whole = if (left <= 0 || first && parent.estimateGuessed && parent.spentDurationMillis == 0L) {
            whole.copy(noOwnWork = true)
        } else {
            whole.copy(estimatedDurationMillis = parent.estimatedDurationMillis - child.estimatedDurationMillis)
        }
    }
    return settled(all.map { if (it.id == parentId) whole else it } + child.copy(parentId = parentId, freshEachRepeat = true))
}

/** [withSubtask] for the new task [childId] already saved among [all], as quick add and voice
 * make one. Nothing changes if either is gone. */
fun madeSubtask(all: List<SyncTask>, parentId: String, childId: String): List<SyncTask> {
    val child = all.find { it.id == childId } ?: return all
    if (all.none { it.id == parentId }) return all
    return withSubtask(all.filterNot { it.id == childId }, parentId, child)
}

/** A new open subtask of [parent] titled [title], taking after it: it starts no sooner and
 * waits for what the parent waits for. */
fun newSubtask(parent: SyncTask, id: String, title: String, estimateMillis: Long, now: Long): SyncTask = SyncTask(
    id = id, title = cleanTitle(title), estimatedDurationMillis = estimateMillis, estimateGuessed = true,
    earliestStartEpochMillis = parent.earliestStartEpochMillis, dependenciesJson = parent.dependenciesJson,
    priority = parent.priority,
    prioritySource = parent.prioritySource, tags = parent.tags, hoursSpec = parent.hoursSpec, kind = parent.kind,
    syncCalendar = parent.syncCalendar, bufferBeforeMinutes = parent.bufferBeforeMinutes,
    bufferAfterMinutes = parent.bufferAfterMinutes, createdAtEpochMillis = now,
)

/** [id] moved to be the last subtask of the sibling before it; null when there is none. */
fun indentParent(id: String, tasks: List<SyncTask>): String? {
    val tree = taskTree(tasks)
    val siblings = tree.children(tree.parent(id) ?: return null)
    return siblings.getOrNull(siblings.indexOf(id) - 1)
}

/** One row of a tree as it is listed: [depth] 0 for a direct subtask. */
data class TreeRow(val task: SyncTask, val depth: Int)

/** Everything below [root], in the order it is listed. */
fun treeRows(root: String, tasks: List<SyncTask>): List<TreeRow> {
    val tree = taskTree(tasks)
    val rows = mutableListOf<TreeRow>()
    fun walk(at: String, depth: Int): Unit = tree.children(at).forEach {
        rows += TreeRow(tree.byId.getValue(it), depth)
        walk(it, depth + 1)
    }
    walk(root, 0)
    return rows
}

/** [all] without [id] and everything below it. */
fun withoutSubtree(all: List<SyncTask>, id: String): List<SyncTask> {
    val gone = (taskTree(all).descendants(id) + id).toSet()
    return all.filterNot { it.id in gone }
}
