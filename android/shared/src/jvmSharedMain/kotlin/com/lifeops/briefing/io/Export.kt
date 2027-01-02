package com.lifeops.briefing.io

import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.encode
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.duplicated
import com.lifeops.briefing.tasks.partOrder
import com.lifeops.briefing.tasks.partOrderJson
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/** Everything about [tasks], read back by [parseImport]. */
fun exportJson(tasks: List<SyncTask>): String = JSONObject()
    .put("lifeops", 1)
    .put("tasks", JSONArray(tasks.map { JSONObject(it.encode()) }))
    .toString(1)

/** [tasks] for a spreadsheet: less than [exportJson], but titles, dates and links are kept. */
fun exportCsv(tasks: List<SyncTask>, zone: ZoneId = ZoneId.systemDefault()): String {
    fun time(at: Long?) =
        at?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime().toString().take(16).replace('T', ' ') }.orEmpty()
    fun yes(value: Boolean) = if (value) "yes" else ""
    val tree = TaskTree(tasks)
    val header = listOf(
        "id", "title", "notes", "start", "due", "completed", "minutes", "priority", "tags", "parts", "waits for",
        "only parts", "in order",
    )
    return writeCsv(listOf(header) + tasks.map { task ->
        listOf(
            task.id, task.title, task.notes.orEmpty(), time(task.earliestStartEpochMillis),
            time(task.deadlineEpochMillis), yes(task.completed),
            // A figure the app filled in is worked out again where it lands.
            if (task.estimateGuessed) "" else (task.estimatedDurationMillis / 60_000).toString(),
            task.priority.toString(), task.tags.joinToString("; "), tree.children(task.id).joinToString(";"),
            dependencyIds(task.dependenciesJson).joinToString(";"), yes(task.noOwnWork), yes(task.partsInOrder),
        )
    })
}

/** A template used: [root] and all its parts copied as new work, linked among themselves as the
 * originals are. The copy of [root] is first, called [title] if that is not blank. */
fun copyWithParts(root: String, tasks: List<SyncTask>, newId: () -> String, title: String? = null): List<SyncTask> {
    val top = requireNotNull(tasks.find { it.id == root }) { "No such task" }
    val tree = listOf(top) + DefaultPartRules.allParts(root, tasks)
    val ids = tree.associate { it.id to newId() }
    return tree.map { task ->
        val copy = duplicated(task, ids.getValue(task.id))
        copy.copy(
            title = title?.trim()?.takeIf { it.isNotEmpty() && task.id == root } ?: task.title,
            partOrderJson = partOrderJson(
                partOrder(task.partOrderJson).filter { (id, order) -> order >= 0 && id in ids }
                    .mapKeys { ids.getValue(it.key) },
            ),
            parentId = task.parentId?.let(ids::get),
            partsInOrder = task.partsInOrder,
            noOwnWork = task.noOwnWork,
            dependenciesJson = JSONArray(dependencyIds(task.dependenciesJson).map { ids[it] ?: it }).toString(),
        )
    }
}
