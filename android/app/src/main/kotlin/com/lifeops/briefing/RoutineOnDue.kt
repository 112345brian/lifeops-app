package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toRoutine
import org.json.JSONArray
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.coroutines.cancellation.CancellationException

/** The FlowSavvy side of a routine set to "schedule a task". */
internal interface RoutineTaskCreator {
    fun hasOpenTask(title: String, marker: String): Boolean
    fun create(body: Map<String, Any?>)
}

internal class RealRoutineTaskCreator(private val client: FlowSavvyClient) : RoutineTaskCreator {
    override fun hasOpenTask(title: String, marker: String): Boolean {
        val items = client.listItems(mapOf("itemType" to "task", "query" to title, "completed" to false))
            .optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).any { items.getJSONObject(it).optString("notes").contains(marker) }
    }

    override fun create(body: Map<String, Any?>) {
        client.createTask(body)
    }
}

private const val TASKS_PREFS = "lifeops_routine_tasks"

/** These two are never nudged about before their first log: "unknown" is not "overdue". */
private val SILENT_UNTIL_LOGGED = setOf("partner", "friends")

/**
 * Carries out each routine's on-due setting: a notification, or a task.
 *
 * One due instance is one last completion (plus the last skip, and for
 * "N in any period" routines the count), so a routine that stays due is
 * announced or scheduled once, not on every tick. [tasks] is null when no task
 * account is set up; "schedule a task" then notifies instead.
 */
internal suspend fun runRoutineOnDue(
    context: Context,
    db: LifeOpsDatabase,
    now: LocalDateTime,
    tasks: RoutineTaskCreator?,
) {
    // Defaults are only written when the Routines screen is first opened.
    val saved = db.routineDao().getAll()
    val routines = saved + RoutineDefaults.ALL.filter { d -> saved.none { it.id == d.id } }
    for (entity in routines) {
        try {
            runOnDue(context, db, entity, now, tasks)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("RoutineOnDue", "on-due for routine '${entity.id}' failed", e)
        }
    }
}

private suspend fun runOnDue(
    context: Context,
    db: LifeOpsDatabase,
    entity: RoutineEntity,
    now: LocalDateTime,
    tasks: RoutineTaskCreator?,
) {
    val routine = entity.toRoutine()
    val done = db.historyEventDao().getTimestampsIsoForDomain(entity.id)
    val skips = db.historyEventDao().getTimestampsIsoForDomain("${entity.id}_skip")
    val status = status(routine, done, now)
    val lastDone = done.maxOfOrNull { it.take(10) }
    // A several-times routine stays "due" after today's session; do not nag about it today.
    val doneToday = lastDone == now.toLocalDate().toString()
    val due = status.due && !doneToday &&
        !isSkipped(routine.times, routine.perDays, skips, done, now) &&
        !(entity.id in SILENT_UNTIL_LOGGED && done.isEmpty())
    val key = "routine:${entity.id}"
    if (!due) {
        Reminders.cancel(context, key)
        return
    }
    val count = (status as? RoutineStatus.Window)?.timesThisWindow ?: ""
    val instance = "${lastDone ?: "never"}|${skips.maxOfOrNull { it.take(10) } ?: ""}|$count"
    fun notifyDue() {
        // A refused post is not recorded, so the next tick tries again.
        Reminders.postOnce(context, key, instance, entity.title, "${entity.title} is due.")
    }
    when (entity.onDue) {
        RoutineEntity.ON_DUE_NOTIFY -> notifyDue()
        RoutineEntity.ON_DUE_SCHEDULE_TASK -> {
            if (tasks == null) return notifyDue()
            // The gym planner already books gym sessions.
            if (entity.id == "gym") return
            val handled = context.getSharedPreferences(TASKS_PREFS, Context.MODE_PRIVATE)
            if (handled.getString(entity.id, null) == instance) return
            val marker = "[routine:${entity.id}]"
            try {
                if (!tasks.hasOpenTask(entity.title, marker)) tasks.create(routineTask(entity, marker, now))
            } catch (e: Exception) {
                notifyDue()
                throw e
            }
            handled.edit().putString(entity.id, instance).commit()
        }
    }
}

private fun routineTask(entity: RoutineEntity, marker: String, now: LocalDateTime): Map<String, Any?> {
    val today: LocalDate = now.toLocalDate()
    val due = if (now.hour < 20) today else today.plusDays(1)
    // Duration, list and scheduling hours are left to the account's own defaults.
    return mapOf(
        "title" to entity.title,
        "notes" to marker,
        "canBeStartedAt" to "${today}T00:00:00",
        "dueDateTime" to "${due}T20:00:00",
        "isAutoIgnored" to false,
    )
}
