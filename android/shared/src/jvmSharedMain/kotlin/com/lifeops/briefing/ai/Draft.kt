package com.lifeops.briefing.ai

import com.lifeops.briefing.STEPS
import com.lifeops.briefing.acceptedTotal
import com.lifeops.briefing.attach.ProposedStep
import com.lifeops.briefing.attach.fittedMinutes
import com.lifeops.briefing.attach.sha256Hex
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.cleanPart
import com.lifeops.briefing.doneItemsMillis
import com.lifeops.briefing.itemMap
import com.lifeops.briefing.stepMinutes
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.WRAP_UP
import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.tasks.adopted
import com.lifeops.briefing.tasks.subtaskId
import com.lifeops.briefing.withItem
import org.json.JSONArray

/*
 * A breakdown draft is a tree: [ProposedStep]s naming their parent, siblings in list
 * order. Only leaves take time; a node with parts is done when they are.
 */

/** Every node with an id of its own, and a parent that is not there taken as none. */
fun keyed(steps: List<ProposedStep>): List<ProposedStep> {
    val named = steps.mapIndexed { i, s -> if (s.id.isEmpty()) s.copy(id = "k$i") else s }
    val ids = named.mapTo(mutableSetOf()) { it.id }
    return named.map { if (it.parent in ids && it.parent != it.id) it else it.copy(parent = "") }
}

/** In reading order, each with how deep it is. */
fun outline(steps: List<ProposedStep>): List<Pair<ProposedStep, Int>> {
    val under = steps.groupBy { it.parent }
    val out = mutableListOf<Pair<ProposedStep, Int>>()
    fun walk(parent: String, depth: Int) {
        under[parent].orEmpty().forEach {
            out += it to depth
            walk(it.id, depth + 1)
        }
    }
    walk("", 0)
    return out
}

/** [id] and everything in it. */
private fun branch(steps: List<ProposedStep>, id: String): Set<String> {
    val under = steps.groupBy { it.parent }
    val found = linkedSetOf<String>()
    fun walk(node: String) {
        if (found.add(node)) under[node].orEmpty().forEach { walk(it.id) }
    }
    walk(id)
    return found
}

/** Without [id] and its parts. */
fun withoutBranch(steps: List<ProposedStep>, id: String): List<ProposedStep> =
    branch(steps, id).let { gone -> steps.filterNot { it.id in gone } }

/** With a blank, unestimated step added last under [parent]. */
fun withStep(steps: List<ProposedStep>, parent: String): List<ProposedStep> {
    val ids = steps.mapTo(mutableSetOf()) { it.id }
    val id = generateSequence(1) { it + 1 }.map { "u$it" }.first { it !in ids }
    return steps + ProposedStep("", 0, claude = 0, id = id, parent = parent)
}

/** [id] swapped with the sibling [by] places on; unchanged when there is none. */
fun moved(steps: List<ProposedStep>, id: String, by: Int): List<ProposedStep> {
    val from = steps.indexOfFirst { it.id == id }
    if (from < 0) return steps
    val siblings = steps.indices.filter { steps[it].parent == steps[from].parent }
    val to = siblings.getOrNull(siblings.indexOf(from) + by) ?: return steps
    return steps.toMutableList().also { it[from] = steps[to]; it[to] = steps[from] }
}

/** The steps that can be made: those with a name, inside named steps. */
fun namedDraft(steps: List<ProposedStep>): List<ProposedStep> {
    var out = keyed(steps)
    out.filter { cleanPart(it.name).isEmpty() }.forEach { out = withoutBranch(out, it.id) }
    return out
}

/**
 * The minutes each node of [steps] gets, by id: a leaf its own, or a share of what its
 * parent's figure (else the task's) leaves after the estimated ones; a node with parts
 * the sum of theirs. With [keepTotal] the leaves are fitted to the task's total in the
 * same proportions.
 */
fun draftMinutes(task: SyncTask, steps: List<ProposedStep>, keepTotal: Boolean): Map<String, Long> {
    val nodes = namedDraft(steps)
    val under = nodes.groupBy { it.parent }
    fun figure(node: ProposedStep): Long? {
        if (node.minutes > 0) return node.minutes
        val parts = under[node.id] ?: return null
        val known = parts.map(::figure)
        return if (known.any { it == null }) null else known.sumOf { it!! }
    }
    val given = mutableMapOf<String, Long>()
    fun share(parent: String, budget: Long) {
        val parts = under[parent].orEmpty()
        val figures = parts.map(::figure)
        val unknown = figures.count { it == null }
        val each = if (unknown == 0) 0L else
            stepMinutes((budget - figures.sumOf { it ?: 0L }).coerceAtLeast(0) / unknown)
        parts.zip(figures).forEach { (node, own) ->
            if (node.id in under) share(node.id, own ?: each)
            else given[node.id] = stepMinutes(own ?: each)
        }
    }
    share("", ((acceptedTotal(task) - doneItemsMillis(task)) / 60_000).coerceAtLeast(0))
    val leaves = outline(nodes).map { it.first }.filter { it.id !in under }
    val fitted = fittedMinutes(task, leaves.map { it.copy(minutes = given.getValue(it.id)) }, keepTotal)
    val out = leaves.map { it.id }.zip(fitted).toMap().toMutableMap()
    fun total(node: ProposedStep): Long = out[node.id] ?: under[node.id].orEmpty().sumOf { total(it) }.also { out[node.id] = it }
    nodes.forEach { total(it) }
    return out
}

/** The minutes of the whole draft: its top steps. */
fun draftTotal(steps: List<ProposedStep>, minutes: Map<String, Long>): Long =
    namedDraft(steps).filter { it.parent.isEmpty() }.sumOf { minutes[it.id] ?: 0L }

/**
 * [tasks] with the draft accepted: every node is a subtask of the one above, and a
 * node with parts has no work of its own. A step that task already has by name is kept
 * as it is. [seed] is the proposal's id, so that two devices accepting it make the
 * same tasks.
 */
fun applyDraft(
    tasks: List<SyncTask>, id: String, seed: String, steps: List<ProposedStep>, keepTotal: Boolean,
): List<SyncTask> {
    val whole = requireNotNull(tasks.find { it.id == id }) { "Unknown task: $id" }
    val nodes = namedDraft(steps)
    require(nodes.isNotEmpty()) { "No steps to add" }
    val minutes = draftMinutes(whole, nodes, keepTotal)
    val under = nodes.groupBy { it.parent }
    val all = LinkedHashMap<String, SyncTask>().apply { tasks.forEach { put(it.id, it) } }
    var madeLeaves = 0L

    fun add(parentId: String, node: ProposedStep) {
        val parent = all.getValue(parentId)
        val title = cleanPart(node.name)
        val parts = under[node.id].orEmpty()
        val held = TaskTree(all.values).children(parentId).mapNotNull { all[it] }
            .find { it.title.equals(title, ignoreCase = true) }
        if (held != null) {
            val had = all.size
            parts.forEach { add(held.id, it) }
            // Its estimate was the work its new parts now hold.
            if (all.size > had) all[held.id] = all.getValue(held.id).copy(noOwnWork = true)
            return
        }
        val child = subtaskId(parentId, sha256Hex("$seed:${node.id}".toByteArray()).take(8))
        if (child in all) return
        if (parts.isEmpty()) madeLeaves += minutes.getValue(node.id) * 60_000
        all[child] = SyncTask(
                id = child, title = title, parentId = parentId, noOwnWork = parts.isNotEmpty(),
                estimatedDurationMillis = if (parts.isEmpty()) minutes.getValue(node.id) * 60_000 else WRAP_UP,
                estimateGuessed = false, claudeMillis = if (parts.isEmpty()) node.claude * 60_000 else 0,
                claudeWhy = node.why.ifBlank { null },
                earliestStartEpochMillis = whole.earliestStartEpochMillis,
                deadlineEpochMillis = whole.deadlineEpochMillis,
                priority = whole.priority, prioritySource = whole.prioritySource,
                dependenciesJson = whole.dependenciesJson, kind = whole.kind, tags = whole.tags,
                hoursSpec = whole.hoursSpec, location = whole.location, freshEachRepeat = true,
                syncCalendar = whole.syncCalendar,
        )
        val above = all.getValue(parentId)
        all[parentId] = above.copy(
            dependenciesJson = JSONArray((dependencyIds(above.dependenciesJson) + child).distinct()).toString(),
        )
        parts.forEach { add(child, it) }
    }
    under[""].orEmpty().forEach { add(id, it) }
    // What its subtasks already held, at every depth. One that gained parts holds only its time.
    val before = TaskTree(tasks)
    val heldMillis = before.descendants(id).mapNotNull(all::get).sumOf {
        when {
            it.completed -> 0L
            !it.noOwnWork -> it.estimatedDurationMillis
            before.byId.getValue(it.id).noOwnWork -> 0L
            else -> it.spentDurationMillis
        }
    }

    // The total stays the user's unless they took the draft's; what no subtask holds is the task's own.
    val sum = draftTotal(nodes, minutes) * 60_000
    val total = if (keepTotal) maxOf(acceptedTotal(whole), sum) else sum
    val own = (total - whole.spentDurationMillis - madeLeaves - heldMillis).coerceAtLeast(0)
    var out = all.getValue(id).copy(
        shape = null, estimatedDurationMillis = whole.spentDurationMillis + maxOf(own, WRAP_UP),
        estimateGuessed = false, noOwnWork = whole.noOwnWork || own == 0L,
    )
    if (whole.shape == STEPS) {
        itemMap(whole.itemsJson).keys.filter { !it.startsWith("_") }.forEach { out = out.withItem(it, "gone" to true) }
    }
    all[id] = out
    return adopted(all.values.toList())
}
