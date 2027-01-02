package com.lifeops.briefing.pins

import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.sync.SyncTask

/* What the sidebar shows, kept in the synced settings. Tags show until hidden;
 * a task shows only once pinned, and drops off when finished. */

const val PINNED_TASK = "pin:task:"
/** "off" hides a tag. Renamed and deleted with the tag, see `tagEdit`. */
const val HIDDEN_TAG = "pin:tag:"
private const val OFF = "off"

fun isPinned(stored: Map<String, String>, taskId: String): Boolean = !stored[PINNED_TASK + taskId].isNullOrBlank()

/** Open pinned tasks, in the order pinned. */
fun pinnedTasks(stored: Map<String, String>, tasks: List<SyncTask>): List<SyncTask> =
    tasks.filter { !it.completed && isPinned(stored, it.id) }
        .sortedWith(compareBy<SyncTask> { stored[PINNED_TASK + it.id]?.toLongOrNull() ?: 0L }.thenBy { it.id })

fun pinTask(taskId: String, pinned: Boolean, nowMillis: Long): Map<String, String> =
    mapOf(PINNED_TASK + taskId to if (pinned) "$nowMillis" else "")

fun tagShown(stored: Map<String, String>, tag: String): Boolean = stored[HIDDEN_TAG + tag] != OFF

fun showTag(tag: String, shown: Boolean): Map<String, String> = mapOf(HIDDEN_TAG + tag to if (shown) "" else OFF)

/** [taskId] and everything it waits for, however far down, each once; itself first.
 * Empty when there is no such task. Loops and links to deleted tasks are ignored. */
fun chainOf(taskId: String, tasks: List<SyncTask>): List<SyncTask> {
    val byId = tasks.associateBy { it.id }
    val tree = taskTree(tasks)
    val seen = LinkedHashMap<String, SyncTask>()
    val next = ArrayDeque(listOf(taskId))
    while (next.isNotEmpty()) {
        val id = next.removeFirst()
        if (id in seen) continue
        val task = byId[id] ?: continue
        seen[id] = task
        next.addAll(tree.links(task.id))
    }
    return seen.values.toList()
}
