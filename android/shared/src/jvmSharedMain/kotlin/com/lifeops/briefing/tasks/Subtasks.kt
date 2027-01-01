package com.lifeops.briefing.tasks

import com.lifeops.briefing.Learning
import com.lifeops.briefing.STEPS
import com.lifeops.briefing.itemLabel
import com.lifeops.briefing.itemMap
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.withItem
import org.json.JSONArray

/** What is left of a task once all its work is in its subtasks: wrapping it up. */
private const val WRAP_UP = 5 * 60_000L

/** The same on every device, so two that split one task make one set of subtasks. */
private fun subtaskId(parent: String, item: String) = "local:sub-${parent.removePrefix("local:")}-$item"

/**
 * A subtask is a task of its own that the bigger one waits for, so each step of a
 * list becomes one. [tasks] with every open list split that way; the new tasks
 * come last. A repeating task keeps its list, which has to start over each time,
 * and a set of similar items stays a count.
 */
fun splitSteps(tasks: List<SyncTask>): List<SyncTask> {
    val splitting = tasks.filter { it.shape == STEPS && !it.completed && it.recurrenceJson == null }
    if (splitting.isEmpty()) return tasks
    val learning = Learning(tasks)
    val there = tasks.mapTo(mutableSetOf()) { it.id }
    val made = mutableListOf<SyncTask>()
    val parents = splitting.associate { parent ->
        val rows = learning.plan(parent).items
        val children = rows.map { row ->
            val item = row.item
            val given = item.userMillis.takeIf { it > 0 } ?: item.claudeMillis
            SyncTask(
                id = subtaskId(parent.id, item.id), title = itemLabel(parent.shape, item),
                estimatedDurationMillis = given.takeIf { it > 0 } ?: row.estimate.typical.coerceAtLeast(60_000),
                estimateGuessed = given <= 0, claudeMillis = item.claudeMillis,
                claudeWhy = item.why.ifBlank { null }, completed = row.done,
                earliestStartEpochMillis = parent.earliestStartEpochMillis,
                deadlineEpochMillis = parent.deadlineEpochMillis,
                priority = parent.priority, prioritySource = parent.prioritySource,
                dependenciesJson = parent.dependenciesJson, kind = parent.kind, tags = parent.tags,
                hoursSpec = parent.hoursSpec, location = parent.location,
                bufferBeforeMinutes = parent.bufferBeforeMinutes, bufferAfterMinutes = parent.bufferAfterMinutes,
            )
        }
        made += children.filter { it.id !in there }
        val inSubtasks = children.sumOf { it.estimatedDurationMillis }
        val own = (parent.estimatedDurationMillis - parent.spentDurationMillis - inSubtasks).coerceAtLeast(WRAP_UP)
        var out = parent.copy(
            shape = null, estimatedDurationMillis = parent.spentDurationMillis + own, estimateGuessed = false,
            dependenciesJson = JSONArray((dependencyIds(parent.dependenciesJson) + children.map { it.id }).distinct())
                .toString(),
        )
        itemMap(parent.itemsJson).keys.filter { !it.startsWith("_") }.forEach { out = out.withItem(it, "gone" to true) }
        parent.id to out
    }
    return tasks.map { parents[it.id] ?: it } + made
}
