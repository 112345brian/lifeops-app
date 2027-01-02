package com.lifeops.briefing.scheduling

import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.PartRules

/**
 * [fits] and [dayPlan] plan what this returns, which is what they were given: parts reach the
 * planner earlier, through [PartsPlan], where tasks become [Due]s.
 */
fun planParts(tasks: List<Due>): List<Due> = tasks

/**
 * What parts and waiting-on change for the planner (issue #24), worked out from every task.
 * A whole is planned after its open parts, its own estimate on top of theirs; its parts are
 * owed by its due date unless theirs is earlier; and nothing waiting on something outside
 * the list, or on a task that is, is planned. With no links and nothing waiting on, the
 * planner gets what it always got. [rules] is only asked where some task has parts.
 */
class PartsPlan(private val tasks: List<SyncTask>, private val rules: PartRules = DefaultPartRules) {
    private val open = tasks.filterNot { it.completed }
    private val tree = taskTree(tasks)
    private val linked = tasks.any { tree.links(it.id).isNotEmpty() }
    private val blockers: Map<String, List<Blocker>> =
        if (linked) open.associate { it.id to rules.blockers(it.id, tasks) } else emptyMap()

    /** For each part owed sooner through a whole than by its own date, that due time. */
    val deadlines: Map<String, Long> = if (linked) inherited() else emptyMap()

    /** Open tasks that are not planned until released. */
    val held: Set<String> = heldIds()

    private fun inherited(): Map<String, Long> {
        val byId = open.associateBy { it.id }
        val parts = open.flatMapTo(mutableSetOf()) { tree.children(it.id) }
        val found = HashMap<String, Long?>()
        // Remembered before it is worked out, so that a loop ends.
        fun due(task: SyncTask): Long? {
            if (task.id in found) return found[task.id]
            found[task.id] = task.deadlineEpochMillis
            val wholes = if (task.id in parts) rules.wholes(task.id, tasks) else emptyList()
            return (listOfNotNull(task.deadlineEpochMillis) + wholes.mapNotNull { whole -> byId[whole.id]?.let { due(it) } })
                .minOrNull().also { found[task.id] = it }
        }
        return open.mapNotNull { task ->
            due(task)?.takeIf { it != task.deadlineEpochMillis }?.let { task.id to it }
        }.toMap()
    }

    /** The due time [task] is planned for. */
    fun deadline(task: SyncTask): Long? = deadlines[task.id] ?: task.deadlineEpochMillis

    /** [list] with planned due times, for ordering only: these copies are never to be kept. */
    fun dated(list: List<SyncTask>): List<SyncTask> = if (deadlines.isEmpty()) list else list.map {
        val due = deadlines[it.id]
        if (due == null) it else it.copy(deadlineEpochMillis = due)
    }

    /**
     * For each task of [working], the ones of [working] it is planned after: what it waits for,
     * its open parts and the part before it. What is planned after a task with no work of its
     * own is planned after what that one is, too, as it takes no time to be over.
     */
    fun waits(working: Collection<SyncTask>): Map<String, List<String>> {
        val stored = waitingOn(working)
        val empty = working.filter { it.noOwnWork && !it.completed }.mapTo(mutableSetOf()) { it.id }
        if (!linked && empty.isEmpty()) return stored
        val live = working.filterNot { it.completed }
        val ids = live.mapTo(mutableSetOf()) { it.id }
        // One the rules were not asked about, such as a later occurrence, waits as stored.
        val direct = live.associate { task ->
            val before = blockers[task.id]?.mapNotNull {
                when (it) {
                    is Blocker.OpenPart -> it.id
                    is Blocker.WaitsFor -> it.id
                    is Blocker.EarlierPart -> it.id
                    is Blocker.WaitingOn -> null
                }
            } ?: stored[task.id].orEmpty()
            task.id to before.filter { it in ids && it != task.id }.distinct()
        }
        return direct.mapValues { (id, before) ->
            val all = LinkedHashSet<String>()
            val next = ArrayDeque(before)
            while (next.isNotEmpty()) {
                val other = next.removeFirst()
                if (other != id && all.add(other) && other in empty) next.addAll(direct[other].orEmpty())
            }
            all.toList()
        }.filterValues { it.isNotEmpty() }
    }

    private fun heldIds(): Set<String> {
        val held = open.filter { task ->
            !task.waitingOn.isNullOrBlank() || blockers[task.id].orEmpty().any { it is Blocker.WaitingOn }
        }.mapTo(mutableSetOf()) { it.id }
        if (held.isEmpty()) return held
        val waits = waits(open)
        do {
            val more = waits.filter { (id, before) -> id !in held && before.any { it in held } }.keys
            held += more
        } while (more.isNotEmpty())
        return held
    }

    /**
     * The tasks something waits for, which keep their hours however long they are missed.
     * Being a part counts only where the whole still keeps its own: one neither due before
     * [since] nor waited for itself.
     */
    fun waitedFor(since: Long): Set<String> {
        val waits = waits(open)
        if (!linked) return waits.values.flatten().toSet()
        val byId = open.associateBy { it.id }
        val out = waits.flatMapTo(mutableSetOf()) { (id, before) ->
            val parts = tree.children(id)
            before.filter { it !in parts }
        }
        do {
            val more = open.filter { whole -> whole.id in out || deadline(whole).let { it == null || it >= since } }
                .flatMap { waits[it.id].orEmpty() }.filter { it !in out }
            out += more
        } while (more.isNotEmpty())
        return out
    }
}
