package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toRoutine
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** Marks an on-phone task as made by a routine; its source id is the routine's. */
private const val TASK_SOURCE = "routine"
/** A routine has no duration of its own; the task can be edited on the phone. */
private const val TASK_MINUTES = 30L
private const val TASKS_PREFS = "lifeops_routine_tasks"

/** These two are never nudged about before their first log: "unknown" is not "overdue". */
private val SILENT_UNTIL_LOGGED = setOf("partner", "friends")

/**
 * Carries out each routine's on-due setting: a notification, or a task on this
 * phone. Nothing here writes to an outside account.
 *
 * One due instance is one last completion (plus the last skip, and for
 * "N in any period" routines the count), so a routine that stays due is
 * announced or scheduled once, not on every tick. [gymPlanned] is true when the
 * gym planner is running and books gym sessions itself.
 */
internal suspend fun runRoutineOnDue(
    context: Context,
    db: LifeOpsDatabase,
    now: LocalDateTime,
    gymPlanned: Boolean,
) {
    // Defaults are only written when the Routines screen is first opened.
    val saved = db.routineDao().getAll()
    val routines = saved + RoutineDefaults.ALL.filter { d -> saved.none { it.id == d.id } }
    for (entity in routines) {
        try {
            runOnDue(context, db, entity, now, gymPlanned)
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
    gymPlanned: Boolean,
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
            // The gym planner already books gym sessions.
            if (entity.id == "gym" && gymPlanned) return
            val handled = context.getSharedPreferences(TASKS_PREFS, Context.MODE_PRIVATE)
            if (handled.getString(entity.id, null) == instance) return
            try {
                val open = db.ownedTaskDao().getAll()
                    .any { !it.completed && it.sourceProvider == TASK_SOURCE && it.sourceId == entity.id }
                if (!open) db.ownedTaskDao().insert(routineTask(entity, now))
            } catch (e: Exception) {
                notifyDue()
                throw e
            }
            handled.edit().putString(entity.id, instance).commit()
        }
    }
}

private fun routineTask(entity: RoutineEntity, now: LocalDateTime): OwnedTaskEntity {
    val today: LocalDate = now.toLocalDate()
    val due = if (now.hour < 20) today else today.plusDays(1)
    fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return OwnedTaskEntity(
        id = "local:${UUID.randomUUID()}",
        title = entity.title.ifBlank { entity.id },
        estimatedDurationMillis = TASK_MINUTES * 60_000L,
        earliestStartEpochMillis = millis(today.atStartOfDay()),
        deadlineEpochMillis = millis(due.atTime(20, 0)),
        sourceProvider = TASK_SOURCE,
        sourceId = entity.id,
    )
}
