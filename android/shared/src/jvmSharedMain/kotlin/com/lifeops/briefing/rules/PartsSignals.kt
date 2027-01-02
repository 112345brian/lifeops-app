package com.lifeops.briefing.rules

import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.availability.waitingOn
import com.lifeops.briefing.logEntries
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.Blocker
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.PartRules
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/* What the automations of issue #39 and the rule script's facts read from parts,
 * waits-for and waiting-on. Pure: nothing here stores or posts anything. */

private const val DAY_MILLIS = 24 * 60 * 60_000L

/** A whole with no movement for this long is stalled. */
const val STALLED_DAYS = 7L

/** Every open task that something holds back, with what does. */
fun blockedTasks(tasks: List<SyncTask>, rules: PartRules = DefaultPartRules): Map<String, List<Blocker>> {
    // A finished task holds nothing back, and the rules cost less on fewer tasks.
    val open = tasks.filterNot { it.completed }
    // Only the rules know about turns and ordered parts; anything else just waits.
    val turns = open.any { it.partsInOrder }
    val tree = taskTree(open)
    val linked = open.filter { turns || tree.children(it.id).isNotEmpty() }
        .flatMapTo(mutableSetOf()) { tree.links(it.id) + it.id }
    val waits = waitingOn(open)
    return open.associate { task ->
        task.id to if (task.id in linked) {
            rules.blockers(task.id, open)
        } else {
            val found: List<Blocker> = waits[task.id].orEmpty().map { Blocker.WaitsFor(it) }
            val outside = task.waitingOn?.takeIf { it.isNotBlank() }
                ?.let { Blocker.WaitingOn(it, task.checkAgainEpochMillis) }
            found + listOfNotNull(outside)
        }
    }.filterValues { it.isNotEmpty() }
}

/** What is remembered between runs to tell when a task has become free. */
data class Unblocking(
    val blocked: Set<String>,
    /** Free again and not yet said. */
    val pending: Set<String> = emptySet(),
)

/** [previous] is null the first time, when nothing is news. */
fun unblocking(previous: Unblocking?, blocked: Set<String>, open: Set<String>): Unblocking {
    val freed = previous?.let { it.pending + (it.blocked - blocked) }.orEmpty()
    return Unblocking(blocked, freed.filterTo(mutableSetOf()) { it in open && it !in blocked })
}

private fun SyncTask.asksAgain() = !completed && !waitingOn.isNullOrBlank()

/** Waiting-on tasks whose time to ask again has come. */
fun checkAgainDue(tasks: List<SyncTask>, now: Long): List<SyncTask> =
    tasks.filter { task -> task.asksAgain() && task.checkAgainEpochMillis?.let { it <= now } == true }

/** The next time one of them comes. */
fun nextCheckAgain(tasks: List<SyncTask>, now: Long): Long? =
    tasks.filter { it.asksAgain() }.mapNotNull { it.checkAgainEpochMillis }.filter { it > now }.minOrNull()

/** The last time something was noted on the task: made, finished or worked on. */
private fun lastMoved(task: SyncTask): Long? {
    // Session ids are "timer:<millis>" or "log:<millis>[:...]"; others say no time.
    val sessions = logEntries(task.spentJson).keys.mapNotNull {
        it.substringAfter(':').substringBefore(':').toLongOrNull()
    }
    return (sessions + listOfNotNull(task.createdAtEpochMillis, task.completedAtEpochMillis)).maxOrNull()
}

/**
 * Open tasks with open parts where neither it nor anything under it has moved for
 * [STALLED_DAYS]. One not started yet, or waiting on something outside (which has
 * its own reminder), is not stalled. Only the outermost of nested ones is named.
 */
fun stalledWholes(tasks: List<SyncTask>, now: Long, rules: PartRules = DefaultPartRules): List<SyncTask> {
    val since = now - STALLED_DAYS * DAY_MILLIS
    val under = HashMap<String, Set<String>>()
    val stalled = tasks.filter { whole ->
        if (whole.completed || taskTree(tasks).children(whole.id).isEmpty()) return@filter false
        if (!whole.waitingOn.isNullOrBlank() || whole.earliestStartEpochMillis > now) return@filter false
        val parts = rules.allParts(whole.id, tasks)
        under[whole.id] = parts.mapTo(mutableSetOf()) { it.id }
        parts.any { !it.completed } && (parts + whole).all { task -> lastMoved(task).let { it == null || it <= since } }
    }
    return stalled.filter { task -> stalled.none { task.id in under.getValue(it.id) } }
}

/** The weekly review's week: the last Monday 9:00 at or before [now]. */
fun reviewWeek(now: LocalDateTime): LocalDateTime {
    val monday = now.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atTime(9, 0)
    return if (monday.isAfter(now)) monday.minusWeeks(1) else monday
}

/**
 * Adds `blockedTasks` and `wholes` to a rule script's facts. The facts already
 * there, `tasks` among them, are left as they are, so old scripts see no change.
 */
fun addPartsFacts(
    facts: JSONObject,
    tasks: List<SyncTask>,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
): JSONObject {
    fun day(millis: Long?): Any =
        millis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() } ?: JSONObject.NULL

    val byId = tasks.associateBy { it.id }
    val blocked = blockedTasks(tasks).map { (id, blockers) ->
        val task = byId.getValue(id)
        val by = blockers.map { blocker ->
            when (blocker) {
                is Blocker.OpenPart -> JSONObject().put("type", "part").put("id", blocker.id)
                is Blocker.WaitsFor -> JSONObject().put("type", "task").put("id", blocker.id)
                is Blocker.EarlierPart -> JSONObject().put("type", "turn").put("id", blocker.id).put("whole", blocker.whole)
                is Blocker.WaitingOn -> JSONObject().put("type", "outside").put("text", blocker.text)
                    .put("checkAgain", day(blocker.checkAgainEpochMillis))
            }
        }
        JSONObject().put("id", id).put("title", task.title).put("due", day(task.deadlineEpochMillis))
            .put("by", JSONArray(by))
    }
    val stalled = stalledWholes(tasks, now).mapTo(mutableSetOf()) { it.id }
    val wholes = tasks.filter { !it.completed && taskTree(tasks).children(it.id).isNotEmpty() }.mapNotNull { whole ->
        val parts = DefaultPartRules.parts(whole.id, tasks)
        if (parts.isEmpty()) return@mapNotNull null
        JSONObject().put("id", whole.id).put("title", whole.title).put("due", day(whole.deadlineEpochMillis))
            .put("open", parts.count { !it.completed }).put("done", parts.count { it.completed })
            .put("stalled", whole.id in stalled)
            .put("parts", JSONArray(parts.map {
                JSONObject().put("id", it.id).put("title", it.title).put("done", it.completed)
            }))
    }
    return facts.put("blockedTasks", JSONArray(blocked)).put("wholes", JSONArray(wholes))
}
