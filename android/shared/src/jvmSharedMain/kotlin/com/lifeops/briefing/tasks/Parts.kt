package com.lifeops.briefing.tasks

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.reaches
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.sync.SyncTask
import org.json.JSONArray

/* Rules for parts and waiting-on (issue #23). A task's parts are what it waits for; where the
 * links are stored is in PartLinks.kt.
 *
 * Do a copy and a next repeat share their parts?
 * - A duplicate keeps what it waits for, but not the order given to parts, and has work of
 *   its own.
 * - A next repeat gets a new open copy of each part that is freshEachRepeat; any other is
 *   the same task in both (freshSubtasks). */

/** One reason a task cannot be worked on or finished yet. */
sealed interface Blocker {
    /** An open part of it that was put in order. One that is only waited for is a
     * [WaitsFor]: each link is reported once. */
    data class OpenPart(val id: String) : Blocker

    /** An open task it waits for. */
    data class WaitsFor(val id: String) : Blocker

    /** An open part before it in [whole], which has its parts in order. */
    data class EarlierPart(val id: String, val whole: String) : Blocker

    /** Something outside the list. */
    data class WaitingOn(val text: String, val checkAgainEpochMillis: Long?) : Blocker
}

/** What became of a wanted change. A caller must show [Refused.why]; nothing was changed then. */
sealed interface LinkResult {
    /** The tasks to save, only those that differ. Empty when it was already so. */
    data class Done(val changed: List<SyncTask>) : LinkResult
    data class Refused(val why: String) : LinkResult
}

/**
 * Pure: every function takes all tasks and stores nothing. Ids that name no task are skipped.
 *
 * - The parts of a task are its subtasks ([TaskTree]): a task has at most one parent.
 * - No loop across subtasks and waits-for together is ever made. One that two devices made is
 *   ignored by every reading here, never thrown.
 */
interface PartRules {
    /** The direct parts of [id], first to last. */
    fun parts(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** The parent of [id]: one task or none. */
    fun wholes(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** Parts, their parts and so on, each once, without [id] itself. */
    fun allParts(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** Empty when [id] is free to be worked on, which its start time aside. */
    fun blockers(id: String, tasks: List<SyncTask>): List<Blocker>

    /** Makes [part] a part of [whole], before the part [before] or last. One already there moves. */
    fun addPart(whole: String, part: String, tasks: List<SyncTask>, before: String? = null): LinkResult

    /** Takes [part] out of [whole]; the task itself stays. */
    fun removePart(whole: String, part: String, tasks: List<SyncTask>): LinkResult

    /** Replaces what [id] waits for, as stored in dependenciesJson. */
    fun setWaitsFor(id: String, waitsFor: List<String>, tasks: List<SyncTask>): LinkResult

    /** The open parts to ask about before [id] is finished or deleted. Neither may finish or
     * delete them without the user's answer. */
    fun openParts(id: String, tasks: List<SyncTask>): List<SyncTask>
}

object DefaultPartRules : PartRules {
    /** The links of the list last asked about: lists and planners ask about every task of one. */
    @Volatile private var last: Links? = null

    private fun links(tasks: List<SyncTask>): Links = last?.takeIf { it.isOf(tasks) } ?: Links(tasks).also { last = it }

    override fun parts(id: String, tasks: List<SyncTask>): List<SyncTask> = links(tasks).run { parts(id).mapNotNull(byId::get) }

    override fun wholes(id: String, tasks: List<SyncTask>): List<SyncTask> = links(tasks).run { wholes(id).mapNotNull(byId::get) }

    override fun allParts(id: String, tasks: List<SyncTask>): List<SyncTask> =
        links(tasks).run { allParts(id).mapNotNull(byId::get) }

    /** A part of a part that has to wait its turn waits too. Of the parts before it, only the
     * nearest open one is named: that one waits for those before it. */
    override fun blockers(id: String, tasks: List<SyncTask>): List<Blocker> {
        val task = tasks.find { it.id == id }?.takeUnless { it.completed } ?: return emptyList()
        // A finished task holds nothing back, so only links between open ones count.
        val links = links(tasks)
        val open = links.open
        val found = mutableListOf<Blocker>()
        val named = open.parts(id)
        named.forEach { found += Blocker.OpenPart(it) }
        links.waiting[id]?.filter { it !in named }?.forEach { found += Blocker.WaitsFor(it) }
        val chain = open.selfAndAbove(id)
        for (whole in chain.flatMap(open::wholes).distinct()) {
            if (open.byId.getValue(whole).partsInOrder != true) continue
            val siblings = open.parts(whole)
            for (turn in siblings.filter { it in chain }) {
                siblings.subList(0, siblings.indexOf(turn))
                    .lastOrNull { it != id && !reaches(it, id, open.withOrder) }
                    ?.let { found += Blocker.EarlierPart(it, whole) }
            }
        }
        task.waitingOn?.takeIf { it.isNotBlank() }?.let { found += Blocker.WaitingOn(it, task.checkAgainEpochMillis) }
        return found.distinct()
    }

    override fun addPart(whole: String, part: String, tasks: List<SyncTask>, before: String?): LinkResult {
        val task = tasks.find { it.id == whole } ?: return LinkResult.Refused("No such task")
        if (part == whole) return LinkResult.Refused("A task can't be part of itself")
        val child = tasks.find { it.id == part } ?: return LinkResult.Refused("No such task")
        val tree = taskTree(tasks)
        if (part in tree.ancestors(whole)) return LinkResult.Refused("That would make a loop")
        val had = tree.children(whole)
        if (before == part && part in had) return LinkResult.Done(emptyList())
        val wanted = (had - part).toMutableList()
        val at = wanted.indexOf(before).takeIf { it >= 0 } ?: wanted.size
        wanted.add(at, part)
        if (wanted == had) return LinkResult.Done(emptyList())
        var parent = placed(task, wanted, at)
        // One it waited for is a subtask now, which is link enough.
        val waits = dependencyIds(parent.dependenciesJson)
        if (part in waits) parent = parent.copy(dependenciesJson = JSONArray(waits - part).toString())
        val before2 = tree.parent(part)?.takeIf { it != whole }?.let(tree.byId::get)
        // One that becomes a subtask is made fresh each repeat, as a new one is; its estimate
        // is its own work and was never the parent's, so the parent keeps what it had.
        val moved = child.copy(parentId = whole, freshEachRepeat = child.freshEachRepeat || tree.parent(part) == null)
        return checked(tasks, listOfNotNull(parent, moved, before2?.withoutPart(part)))
    }

    override fun removePart(whole: String, part: String, tasks: List<SyncTask>): LinkResult {
        val task = tasks.find { it.id == whole } ?: return LinkResult.Refused("No such task")
        val child = tasks.find { it.id == part }?.takeIf { it.parentId == whole }
        return LinkResult.Done(
            listOfNotNull(task.withoutPart(part).takeIf { it != task }, child?.copy(parentId = null)),
        )
    }

    override fun setWaitsFor(id: String, waitsFor: List<String>, tasks: List<SyncTask>): LinkResult {
        val task = tasks.find { it.id == id } ?: return LinkResult.Refused("No such task")
        val had = dependencyIds(task.dependenciesJson)
        val there = tasks.mapTo(mutableSetOf()) { it.id }
        for (added in waitsFor - had.toSet()) {
            if (added == id) return LinkResult.Refused("A task can't wait for itself")
            if (added !in there) return LinkResult.Refused("No task $added")
        }
        // One already stored whose task is gone is dropped.
        val kept = waitsFor.distinct().filter { it != id && it in there }
        if (kept == had) return LinkResult.Done(emptyList())
        return checked(tasks, listOf(task.copy(dependenciesJson = JSONArray(kept).toString())))
    }

    override fun openParts(id: String, tasks: List<SyncTask>): List<SyncTask> = allParts(id, tasks).filter { !it.completed }

    /** [whole] with its parts in the order [wanted], of which the one at [at] is new or moved. As
     * few numbers as can be are rewritten, so that a change made elsewhere still merges. One
     * only waited for gets a number only if something must now follow it. */
    private fun placed(whole: SyncTask, wanted: List<String>, at: Int): SyncTask {
        val stored = partOrder(whole.partOrderJson)
        val ordered = whole.partIds.filter { it in wanted && it != wanted[at] }.toSet()
        fun renumbered(ids: List<String>) = ids.foldIndexed(whole) { i, task, part -> task.withPart(part, i * ORDER_GAP) }
        // Numbered ones come first, so all after an unnumbered one are unnumbered.
        if (wanted.take(at).any { it !in ordered }) return renumbered(wanted.take(at + 1))
        val low = if (at == 0) -1L else stored.getValue(wanted[at - 1])
        val high = wanted.getOrNull(at + 1)?.takeIf { it in ordered }?.let(stored::getValue)
        if (high == null) return whole.withPart(wanted[at], low + 1)
        if (high - low > 1) return whole.withPart(wanted[at], low + (high - low) / 2)
        return renumbered(wanted.filter { it in ordered || it == wanted[at] })
    }

    /** [changed] saved, unless that puts a link into a loop that was in none. */
    private fun checked(tasks: List<SyncTask>, changed: List<SyncTask>): LinkResult {
        val by = changed.associateBy { it.id }
        val after = tasks.map { by[it.id] ?: it }
        return if ((Links(after).loops() - links(tasks).loops()).isEmpty()) {
            LinkResult.Done(changed.filter { it !in tasks })
        }
        else LinkResult.Refused("That would make a loop")
    }
}

private const val ORDER_GAP = 1024L

/** The links between [tasks], "from cannot finish before to": parts as stored, and what parts
 * in order add to them. */
private class Links(private val tasks: List<SyncTask>) {
    private val snapshot = tasks.toTypedArray()

    /** Whether these are still the links of [other]: the same list, holding the same tasks. */
    fun isOf(other: List<SyncTask>): Boolean {
        if (other !== tasks || other.size != snapshot.size) return false
        var i = 0
        return other.all { it === snapshot[i++] }
    }

    val byId = snapshot.associateBy { it.id }

    private val tree = TaskTree(byId.values)

    private val stored: Map<String, List<String>> = byId.keys.associateWith { id -> tree.links(id).filter { it in byId } }

    /** The links between the open tasks. */
    val open: Links by lazy { Links(snapshot.filterNot { it.completed }) }

    val waiting: Map<String, List<String>> by lazy { waitingOn(snapshot.asList()) }

    fun parts(id: String): List<String> = tree.children(id)

    fun wholes(id: String): List<String> = listOfNotNull(tree.parent(id))

    fun allParts(id: String): List<String> = walk(id, ::parts) - id

    fun selfAndAbove(id: String): List<String> = walk(id, ::wholes)

    private fun walk(from: String, next: (String) -> List<String>): List<String> {
        val seen = linkedSetOf(from)
        val todo = ArrayDeque(listOf(from))
        while (todo.isNotEmpty()) next(todo.removeFirst()).forEach { if (seen.add(it)) todo.add(it) }
        return seen.toList()
    }

    /** The stored links, and for parts in order a wait from each later part, and from all its
     * parts, on each earlier one. */
    val withOrder: Map<String, List<String>> by lazy {
        val all = stored.mapValues { it.value.toMutableSet() }
        byId.values.filter { it.partsInOrder }.forEach { whole ->
            val parts = parts(whole.id)
            for (i in 1 until parts.size) {
                for (later in allParts(parts[i]) + parts[i]) {
                    all.getValue(later).addAll(parts.subList(0, i).filter { it != later })
                }
            }
        }
        all.mapValues { it.value.toList() }
    }

    fun loops(): Set<Pair<String, String>> {
        val all = withOrder
        return all.flatMap { (from, to) -> to.filter { reaches(it, from, all) }.map { from to it } }.toSet()
    }
}
