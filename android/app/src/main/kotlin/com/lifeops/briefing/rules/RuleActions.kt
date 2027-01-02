package com.lifeops.briefing.rules

import com.lifeops.briefing.routines.routine
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.tasks.cleanTitle
import com.lifeops.briefing.tasks.parseDueAt
import androidx.room.withTransaction
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.availability.requireCanFinish
import com.lifeops.briefing.toSync
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.withLead
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.reanchored
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/** In a task's sourceJson: the routine a script made it for. */
internal const val MADE_BY = "routine"
private const val MAX_REMEMBERED = 1_000
private const val MAX_STATE_CHARS = 32_000
private const val MAX_MINUTES = 100_000L

/**
 * Carries out what a script asked for, once per key. It can only post a
 * notification, store state, and change tasks made on this phone: nothing here
 * reaches FlowSavvy or YNAB, and copies imported from FlowSavvy are left alone.
 */
internal class RuleActions(
    private val db: LifeOpsDatabase,
    private val store: RuleStore,
    private val notify: (key: String, title: String, text: String) -> Boolean,
    private val complete: suspend (id: String, done: Boolean) -> Unit,
    private val delete: suspend (id: String) -> Unit,
) {
    suspend fun run(actions: List<RuleAction>, now: LocalDateTime) {
        val ran = LinkedHashSet(store.ran)
        val problems = mutableListOf<String>()
        for (action in actions) {
            // A key still being asked for moves to the newest end, so it is never forgotten.
            if (ran.remove(action.key)) {
                ran.add(action.key)
                continue
            }
            try {
                perform(action, now)
                ran.add(action.key)
                store.ran = ran.toList().takeLast(MAX_REMEMBERED)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problems.add("${action.key}: ${e.message ?: e.javaClass.simpleName}")
            }
        }
        store.ran = ran.toList().takeLast(MAX_REMEMBERED)
        store.problem = problems.joinToString("\n").takeIf { it.isNotEmpty() }
    }

    private suspend fun perform(action: RuleAction, now: LocalDateTime) {
        val args = action.args
        when (action.type) {
            "notify" -> {
                val text = requireNotNull(args.text("text")) { "notify needs text" }
                check(notify(action.key, args.text("title") ?: "LifeOps", text)) { "Notifications are off" }
                madeBy(args)?.let { store.notified = store.notified + (action.key to it) }
            }
            "set_state" -> {
                val state = store.state
                args.keys().forEach { if (args.isNull(it)) state.remove(it) else state.put(it, args.get(it)) }
                require(state.toString().length <= MAX_STATE_CHARS) { "State is too large" }
                store.state = state
            }
            "create_task" -> {
                val task = OwnedTaskEntity(
                    id = "rule:${action.key}",
                    title = cleanTitle(requireNotNull(args.text("title")) { "create_task needs a title" }),
                    estimatedDurationMillis = (args.minutes() ?: 30) * 60_000,
                    earliestStartEpochMillis = args.text("available_from")?.let(::opening) ?: now.epochMillis(),
                    deadlineEpochMillis = args.text("due")?.let(::deadline),
                    priority = args.optInt("priority", 0),
                    // Removing the routine removes the task.
                    sourceJson = madeBy(args)?.let { JSONObject().put(MADE_BY, it).toString() },
                )
                val repository = OwnedTaskRepository(db)
                repository.insertIfAbsent(
                    listOf(repository.withDefaultBuffer(task).copy(createdAtEpochMillis = System.currentTimeMillis())))
            }
            "update_task" -> {
                val done = if (args.has("done")) args.getBoolean("done") else null
                // Read and written in one go, so a sync in between is not undone.
                val id = db.withTransaction {
                val task = requireNotNull(localTask(args)) { "No such task" }
                val estimate = args.minutes()?.times(60_000) ?: task.estimatedDurationMillis
                val due = when {
                    !args.has("due") -> task.deadlineEpochMillis
                    args.isNull("due") -> null
                    else -> deadline(requireNotNull(args.text("due")) { "Blank due date" })
                }
                val from = if (args.has("available_from")) {
                    args.text("available_from")?.let(::opening) ?: minOf(now.epochMillis(), task.earliestStartEpochMillis)
                } else {
                    null
                }
                val rule = reanchored(task.recurrenceJson, task.deadlineEpochMillis, due)
                val next = task.copy(
                    earliestStartEpochMillis = from ?: task.earliestStartEpochMillis,
                    title = args.text("title")?.let(::cleanTitle) ?: task.title,
                    estimatedDurationMillis = estimate,
                    // A number a rule gives is not ours to learn over.
                    estimateGuessed = task.estimateGuessed && args.minutes() == null,
                    deadlineEpochMillis = due,
                    recurrenceJson = if (from == null) rule else withLead(rule, from.takeIf { args.text("available_from") != null }, due),
                    priority = if (args.has("priority")) args.getInt("priority") else task.priority,
                    placedAfter = task.placedAfter.takeIf { !args.has("priority") || args.getInt("priority") == task.priority },
                )
                // A done that would be refused is refused before anything is written, or
                // the retries on later ticks would keep writing over the user's edits.
                if (done == true) {
                    val all = db.ownedTaskDao().getAll().map { if (it.id == next.id) next.toSync() else it.toSync() }
                    requireCanFinish(next.toSync(), System.currentTimeMillis(), all)
                }
                OwnedTaskRepository(db).save(next)
                next.id
                }
                if (done != null) complete(id, done)
            }
            // A task already gone is what was asked for.
            "delete_task" -> localTask(args)?.let { delete(it.id) }
            else -> error("Unknown action ${action.type}")
        }
    }

    /** The routine whose check or done asked for this, if it exists. */
    private suspend fun madeBy(args: JSONObject): String? =
        args.text("routine")?.takeIf { db.routine(it)?.off == false }

    private suspend fun localTask(args: JSONObject): OwnedTaskEntity? {
        val id = requireNotNull(args.text("id")) { "A task id is needed" }
        val task = db.ownedTaskDao().getById(id)
        require(task?.sourceProvider == null && !id.startsWith("flowsavvy:")) { "Only tasks made on this phone can change" }
        return task
    }

    private fun JSONObject.text(name: String): String? =
        if (isNull(name)) null else opt(name)?.toString()?.replace("\u0000", "")?.trim()?.take(500)?.takeIf { it.isNotEmpty() }

    private fun JSONObject.minutes(): Long? =
        if (isNull("minutes")) null else getLong("minutes").also { require(it in 1..MAX_MINUTES) { "Bad minutes: $it" } }

    /** "2027-01-04" means from the start of that day. */
    private fun opening(value: String): Long =
        requireNotNull(RoutineGate.parseTime(value)) { "Bad available_from: $value" }.epochMillis()

    private fun deadline(value: String): Long = parseDueAt(value).epochMillis()

    private fun LocalDateTime.epochMillis() = atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}
