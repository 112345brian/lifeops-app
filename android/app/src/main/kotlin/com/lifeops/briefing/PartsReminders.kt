package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.partIds
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.coroutines.cancellation.CancellationException

/* Reminders about the due date of a task with parts (issue #31): when it is short of time,
 * three days before and the morning of. */

private const val DAYS_BEFORE = 3L

internal enum class PartsStage { SHORT, SOON, TODAY }

/** A task with parts whose due date has something to say at some moment. */
internal data class PartsDue(
    val id: String,
    val title: String,
    val deadline: Long,
    /** Open parts at any depth, each counted once. */
    val open: Int,
    val total: Int,
    val stages: Set<PartsStage>,
)

/** One that only waits for others and has work of its own goes back to the deadline warnings
 * when they are done, as its due date still needs saying. */
private fun isWhole(task: SyncTask, tasks: List<SyncTask>): Boolean {
    val parts = DefaultPartRules.parts(task.id, tasks)
    return parts.isNotEmpty() && (task.noOwnWork || task.partIds.isNotEmpty() || parts.any { !it.completed })
}

/** The tasks whose due date is announced here, so that it is announced nowhere else; those
 * with all parts done too, which are not announced at all. */
internal fun coveredByPartsReminders(tasks: List<SyncTask>): Set<String> = tasks
    .filter { !it.completed && it.deadlineEpochMillis != null && isWhole(it, tasks) }
    .mapTo(mutableSetOf()) { it.id }

/** The covered tasks with a part still open and the due date still ahead. */
private fun waiting(tasks: List<SyncTask>, now: Instant): List<SyncTask> = tasks.filter {
    !it.completed && (it.deadlineEpochMillis ?: 0L) > now.toEpochMilli() && isWhole(it, tasks) &&
        DefaultPartRules.openParts(it.id, tasks).isNotEmpty()
}

/** The covered tasks that the deadline warnings leave alone at [now]: all but those with a part
 * still open that nothing is said about yet here, such as one that is only tight. Pure. */
internal fun leftToPartsReminders(tasks: List<SyncTask>, short: Set<String>, now: Instant, zone: ZoneId): Set<String> {
    val due = partsDue(tasks, short, now, zone).mapTo(mutableSetOf()) { it.id }
    val silent = waiting(tasks, now).map { it.id }.filterNot { it in due }
    return coveredByPartsReminders(tasks) - silent.toSet()
}

/**
 * What is due to be said at [now]. [short] names the tasks the planner finds short of time: a
 * whole is short when it is, or when an open part owed by its due date is. Pure.
 */
internal fun partsDue(tasks: List<SyncTask>, short: Set<String>, now: Instant, zone: ZoneId): List<PartsDue> =
    waiting(tasks, now).mapNotNull { whole ->
        val deadline = whole.deadlineEpochMillis!!
        val open = DefaultPartRules.openParts(whole.id, tasks)
        val day = Instant.ofEpochMilli(deadline).atZone(zone).toLocalDate()
        fun reached(daysBefore: Long) =
            now >= day.minusDays(daysBefore).atTime(MORNING, 0).atZone(zone).toInstant()
        val stages = buildSet {
            if (whole.id in short || open.any { (it.deadlineEpochMillis ?: deadline) >= deadline && it.id in short }) {
                add(PartsStage.SHORT)
            }
            if (reached(DAYS_BEFORE)) add(PartsStage.SOON)
            if (reached(0)) add(PartsStage.TODAY)
        }
        if (stages.isEmpty()) return@mapNotNull null
        PartsDue(whole.id, whole.title, deadline, open.size, DefaultPartRules.allParts(whole.id, tasks).size, stages)
    }

/** What the notification says under the title. Pure. */
internal fun partsText(due: PartsDue, now: Instant, zone: ZoneId): String {
    val at = Instant.ofEpochMilli(due.deadline).atZone(zone)
    val whenDue = if (at.toLocalDate() == now.atZone(zone).toLocalDate()) {
        "Due today " + at.format(DateTimeFormatter.ofPattern("HH:mm"))
    } else {
        "Due " + at.format(DateTimeFormatter.ofPattern("EEE d MMM, HH:mm"))
    }
    val short = if (PartsStage.SHORT in due.stages) " · Short of time" else ""
    return "$whenDue · ${due.open} of ${due.total} parts left$short"
}

/**
 * Posts them through [Reminders], so the notification switch and quiet hours hold them. A due
 * date has one notification: a later moment rewrites it, and no moment is said twice.
 */
internal object PartsReminders {
    private const val PREFS = "parts_reminders"
    /** "<due>|<stages>" of what has been said about a task. */
    private const val SAID = "said:"
    private val lock = Mutex()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(id: String) = "partsdue:$id"

    /** Never throws: the next tick tries again. */
    suspend fun run(
        context: Context,
        db: LifeOpsDatabase? = null,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        hours: WorkHours? = null,
    ) {
        lock.withLock {
            try {
                val entities = (db ?: LifeOpsDatabase.getInstance(context)).ownedTaskDao().getAll()
                val tasks = entities.map { it.toSync() }
                dismissStale(context, tasks, now)
                val last = waiting(tasks, now).maxOfOrNull { it.deadlineEpochMillis!! }
                if (last == null) {
                    takeDown(context, emptySet())
                    return@withLock
                }
                val busy = PhoneCalendar.busy(context, now, Instant.ofEpochMilli(last))
                val short = ownedFits(entities, hours ?: planningHours(context), now, zone, busy)
                    .filterValues { it.short && !it.overdue }.keys
                say(context, partsDue(tasks, short, now, zone), now, zone)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PartsReminders", "could not check the due dates of tasks with parts", e)
            }
        }
    }

    private fun say(context: Context, due: List<PartsDue>, now: Instant, zone: ZoneId) {
        val prefs = prefs(context)
        // Nothing applies any more, such as one no longer short of time.
        takeDown(context, due.mapTo(mutableSetOf()) { it.id })
        for (one in due) {
            val said = prefs.getString(SAID + one.id, null)
                ?.takeIf { it.substringBefore('|') == "${one.deadline}" }
                ?.substringAfter('|')?.split(',')
                ?.mapNotNull { name -> PartsStage.values().firstOrNull { it.name == name } }
                .orEmpty()
            if (said.containsAll(one.stages)) continue
            val instance = "${one.deadline}|" + (one.stages + said).sorted().joinToString(",")
            if (Reminders.postOnce(
                    context, key(one.id), instance, one.title, partsText(one, now, zone), at = now, zone = zone,
                )
            ) {
                prefs.edit().putString(SAID + one.id, instance).apply()
            }
        }
    }

    /** Off the shade, but still remembered, for every task said of and not in [keep]. */
    private fun takeDown(context: Context, keep: Set<String>) {
        prefs(context).all.keys.filter { it.startsWith(SAID) }.map { it.removePrefix(SAID) }
            .filter { it !in keep }.forEach { Reminders.cancel(context, key(it)) }
    }

    /** Takes down what is no longer true: done, deleted, all parts done, moved or past due.
     * Posts nothing. */
    fun dismissStale(context: Context, tasks: List<SyncTask>, now: Instant) {
        val current = waiting(tasks, now).associate { it.id to "${it.deadlineEpochMillis}" }
        prefs(context).all.forEach { (name, value) ->
            if (!name.startsWith(SAID)) return@forEach
            val id = name.removePrefix(SAID)
            if (current[id] != (value as? String)?.substringBefore('|')) Reminders.cancel(context, key(id))
        }
    }
}
