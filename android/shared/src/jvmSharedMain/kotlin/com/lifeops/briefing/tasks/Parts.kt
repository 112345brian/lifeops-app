package com.lifeops.briefing.tasks

import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.availability.reaches
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.sync.SyncTask
import org.json.JSONArray

/* Rules for parts, waits-for and waiting-on (issue #23). The stored links are in PartLinks.kt,
 * waits-for stays in [SyncTask.dependenciesJson].
 *
 * Do a copy and a next repeat share their parts?
 * - A duplicate should not: it is new work, and a shared part would already be done or would be
 *   finished for both. It starts with no parts and with work of its own (duplicated, in
 *   Duplicate.kt, is to clear partOrderJson and noOwnWork).
 * - A next repeat should treat a part as it treats what it waits for: one that is
 *   freshEachRepeat gets a new open copy, any other is the same task in both. Until
 *   freshSubtasks copies parts, every part is shared. isUntouchedSuccessor (Recurrence.kt)
 *   compares the stored parts, so it has to allow for the copies first. */

/** One reason a task cannot be worked on or finished yet. */
sealed interface Blocker {
    /** A part of it that is still open. */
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
 * - No loop across parts and waits-for together is ever made. One that two devices made is
 *   ignored by every reading here, never thrown.
 * - A task may be part of several wholes, and is counted once.
 */
interface PartRules {
    /** The direct parts of [id], first to last. */
    fun parts(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** The tasks [id] is directly a part of. */
    fun wholes(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** Parts, their parts and so on, each once, without [id] itself. */
    fun allParts(id: String, tasks: List<SyncTask>): List<SyncTask>

    /** Empty when [id] is free to be worked on, which its start time aside. */
    fun blockers(id: String, tasks: List<SyncTask>): List<Blocker>

    /** Makes [part] a part of [whole], before the part [before] or last. One already there moves. */
    fun addPart(whole: String, part: String, tasks: List<SyncTask>, before: String? = null): LinkResult

    /** Takes [part] out of [whole]; the task itself stays. */
    fun removePart(whole: String, part: String, tasks: List<SyncTask>): LinkResult

    /** Replaces what [id] waits for. */
    fun setWaitsFor(id: String, waitsFor: List<String>, tasks: List<SyncTask>): LinkResult

    /** The open parts to ask about before [id] is finished or deleted. Neither may finish or
     * delete them without the user's answer. */
    fun openParts(id: String, tasks: List<SyncTask>): List<SyncTask>
}

object DefaultPartRules : PartRules {
    override fun parts(id: String, tasks: List<SyncTask>): List<SyncTask> = Links(tasks).run { parts(id).mapNotNull(byId::get) }

    override fun wholes(id: String, tasks: List<SyncTask>): List<SyncTask> = Links(tasks).run { wholes(id).mapNotNull(byId::get) }

    override fun allParts(id: String, tasks: List<SyncTask>): List<SyncTask> =
        Links(tasks).run { allParts(id).mapNotNull(byId::get) }

    /** A part of a part that has to wait its turn waits too. Of the parts before it, only the
     * nearest open one is named: that one waits for those before it. */
    override fun blockers(id: String, tasks: List<SyncTask>): List<Blocker> {
        val task = tasks.find { it.id == id }?.takeUnless { it.completed } ?: return emptyList()
        // A finished task holds nothing back, so only links between open ones count.
        val open = Links(tasks.filterNot { it.completed })
        val found = mutableListOf<Blocker>()
        open.parts(id).forEach { found += Blocker.OpenPart(it) }
        waitingOn(tasks)[id]?.forEach { found += Blocker.WaitsFor(it) }
        val chain = open.selfAndAbove(id)
        val all = open.withOrder()
        for (whole in chain.flatMap(open::wholes).distinct()) {
            if (open.byId.getValue(whole).partsInOrder != true) continue
            val siblings = open.parts(whole)
            for (turn in siblings.filter { it in chain }) {
                siblings.subList(0, siblings.indexOf(turn))
                    .lastOrNull { it != id && !reaches(it, id, all) }
                    ?.let { found += Blocker.EarlierPart(it, whole) }
            }
        }
        task.waitingOn?.takeIf { it.isNotBlank() }?.let { found += Blocker.WaitingOn(it, task.checkAgainEpochMillis) }
        return found.distinct()
    }

    override fun addPart(whole: String, part: String, tasks: List<SyncTask>, before: String?): LinkResult {
        val task = tasks.find { it.id == whole } ?: return LinkResult.Refused("No such task")
        if (part == whole) return LinkResult.Refused("A task can't be part of itself")
        if (tasks.none { it.id == part }) return LinkResult.Refused("No such task")
        val had = task.partIds
        if (before == part && part in had) return LinkResult.Done(emptyList())
        val wanted = (had - part).toMutableList()
        val at = wanted.indexOf(before).takeIf { it >= 0 } ?: wanted.size
        wanted.add(at, part)
        if (wanted == had) return LinkResult.Done(emptyList())
        return checked(tasks, placed(task, wanted, at))
    }

    override fun removePart(whole: String, part: String, tasks: List<SyncTask>): LinkResult {
        val task = tasks.find { it.id == whole } ?: return LinkResult.Refused("No such task")
        return LinkResult.Done(listOf(task.withoutPart(part)).filter { it != task })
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
        return checked(tasks, task.copy(dependenciesJson = JSONArray(kept).toString()))
    }

    override fun openParts(id: String, tasks: List<SyncTask>): List<SyncTask> = allParts(id, tasks).filter { !it.completed }

    /** [whole] with its parts in the order [wanted], of which the one at [at] is new or moved. As
     * few numbers as can be are rewritten, so that a change made elsewhere still merges. */
    private fun placed(whole: SyncTask, wanted: List<String>, at: Int): SyncTask {
        val stored = partOrder(whole.partOrderJson)
        val low = if (at == 0) -1L else stored.getValue(wanted[at - 1])
        val high = wanted.getOrNull(at + 1)?.let(stored::getValue)
        if (high == null) return whole.withPart(wanted[at], low + 1)
        if (high - low > 1) return whole.withPart(wanted[at], low + (high - low) / 2)
        return wanted.foldIndexed(whole) { i, task, part -> task.withPart(part, i * ORDER_GAP) }
    }

    /** [changed] saved, unless that puts a link into a loop that was in none. */
    private fun checked(tasks: List<SyncTask>, changed: SyncTask): LinkResult {
        val after = tasks.map { if (it.id == changed.id) changed else it }
        return if ((Links(after).loops() - Links(tasks).loops()).isEmpty()) LinkResult.Done(listOf(changed))
        else LinkResult.Refused("That would make a loop")
    }
}

private const val ORDER_GAP = 1024L

/** The links between [tasks], "from cannot finish before to": parts and waits-for as stored, and
 * what parts in order add to them. */
private class Links(tasks: List<SyncTask>) {
    val byId = tasks.associateBy { it.id }

    private val stored: Map<String, List<String>> = byId.mapValues { (id, task) ->
        (dependencyIds(task.dependenciesJson) + task.partIds).filter { it != id && it in byId }.distinct()
    }

    private val partLinks = mutableMapOf<String, List<String>>()

    /** Without those in a loop. */
    fun parts(id: String): List<String> = partLinks.getOrPut(id) {
        byId[id]?.partIds.orEmpty().filter { it != id && it in byId && !reaches(it, id, stored) }
    }

    fun wholes(id: String): List<String> = byId.keys.filter { id in parts(it) }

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
    fun withOrder(): Map<String, List<String>> {
        val all = stored.mapValues { it.value.toMutableSet() }
        byId.values.filter { it.partsInOrder }.forEach { whole ->
            val parts = parts(whole.id)
            for (i in 1 until parts.size) {
                for (later in allParts(parts[i]) + parts[i]) {
                    all.getValue(later).addAll(parts.subList(0, i).filter { it != later })
                }
            }
        }
        return all.mapValues { it.value.toList() }
    }

    fun loops(): Set<Pair<String, String>> {
        val all = withOrder()
        return all.flatMap { (from, to) -> to.filter { reaches(it, from, all) }.map { from to it } }.toSet()
    }
}
