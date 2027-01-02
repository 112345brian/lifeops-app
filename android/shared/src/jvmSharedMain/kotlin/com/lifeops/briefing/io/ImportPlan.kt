package com.lifeops.briefing.io

import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.reaches
import com.lifeops.briefing.defaultEstimateMillis
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tags.PRIORITY_AUTO
import com.lifeops.briefing.tags.PRIORITY_PICKED
import com.lifeops.briefing.tasks.withPart
import org.json.JSONArray

/** What importing would do. Nothing is stored by making one. */
data class ImportPlan(
    val format: String,
    /** New tasks, whole and already linked to each other. */
    val add: List<SyncTask>,
    /** Every task that was here, some with new parts: compare with what was given. */
    val here: List<SyncTask>,
    /** In the file and already here; left as they are. */
    val already: Int,
    /** In the file but deleted here before; a delete is final. */
    val deleted: Int,
    val warnings: List<String>,
)

/**
 * [bundle] against the tasks here. A task is added once by its id; a link is made only where an
 * end of it is new, so what was unlinked by hand stays so. [deleted] are ids that cannot be used
 * again. The roots of [bundle] become parts of [into].
 */
fun planImport(
    bundle: ImportBundle, existing: List<SyncTask>, now: Long, deleted: Set<String> = emptySet(),
    bufferMinutes: Int = 0, into: String? = null,
): ImportPlan {
    val graph = LinkedHashMap<String, SyncTask>()
    existing.forEach { graph[it.id] = it }
    val fresh = bundle.tasks.filter { it.id !in graph && it.id !in deleted }.distinctBy { it.id }
    val added = fresh.mapTo(linkedSetOf()) { it.id }
    fresh.forEach { graph[it.id] = it.full ?: it.asTask(now, bufferMinutes) }

    val tree = TaskTree(graph.values)
    val links = graph.keys.associateWithTo(mutableMapOf(), tree::links)
    var refused = 0
    fun allowed(from: String, to: String) = (from != to && !reaches(to, from, links)).also { if (!it) refused++ }
    fun link(whole: String, part: String) {
        val task = graph[whole] ?: return
        if (part !in graph || (whole !in added && part !in added) || part in links.getValue(whole)) return
        if (!allowed(whole, part)) return
        graph[whole] = task.withPart(part)
        links[whole] = links.getValue(whole) + part
    }
    bundle.tasks.forEach { item -> item.parts.forEach { link(item.id, it) } }
    if (into != null) bundle.roots.forEach { link(into, it) }
    for (item in fresh.filter { it.full == null }) {
        for (before in item.waitsFor.distinct()) {
            if (before !in graph || !allowed(item.id, before)) continue
            val task = graph.getValue(item.id)
            graph[item.id] = task.copy(
                dependenciesJson = JSONArray(dependencyIds(task.dependenciesJson) + before).toString(),
            )
            links[item.id] = links.getValue(item.id) + before
        }
    }
    return ImportPlan(
        bundle.format,
        added.map(graph::getValue),
        existing.map { graph.getValue(it.id) },
        bundle.tasks.count { it.id !in added && it.id !in deleted },
        bundle.tasks.count { it.id in deleted && existing.none { here -> here.id == it.id } },
        bundle.warnings + if (refused == 0) emptyList() else listOf("$refused links that would loop left out"),
    )
}

private fun ImportedTask.asTask(now: Long, bufferMinutes: Int) = SyncTask(
    id = id,
    title = title,
    estimatedDurationMillis = minutes?.let { it * 60_000 } ?: defaultEstimateMillis,
    estimateGuessed = minutes == null,
    earliestStartEpochMillis = start ?: now,
    deadlineEpochMillis = deadline,
    priority = priority,
    prioritySource = if (priority == 0) PRIORITY_AUTO else PRIORITY_PICKED,
    completed = completed,
    completedAtEpochMillis = completedAt.takeIf { completed },
    createdAtEpochMillis = createdAt,
    notes = notes,
    tags = tags,
    noOwnWork = container,
    partsInOrder = partsInOrder,
    bufferBeforeMinutes = bufferMinutes,
    bufferAfterMinutes = bufferMinutes,
)

/** The titles of what [plan] would add, each part under its first whole. */
fun previewLines(plan: ImportPlan): List<String> {
    val byId = plan.add.associateBy { it.id }
    val tree = TaskTree(plan.add)
    val held = plan.add.flatMapTo(mutableSetOf()) { tree.children(it.id) }
    val shown = mutableSetOf<String>()
    val out = mutableListOf<String>()
    fun show(task: SyncTask, depth: Int) {
        if (!shown.add(task.id)) return
        out += "    ".repeat(depth.coerceAtMost(8)) + task.title + if (task.completed) " (done)" else ""
        tree.children(task.id).mapNotNull(byId::get).forEach { show(it, depth + 1) }
    }
    plan.add.filter { it.id !in held }.forEach { show(it, 0) }
    plan.add.forEach { show(it, 0) }
    return out
}
