package com.lifeops.briefing

import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.activeRoutines
import android.content.Context
import android.util.Log
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.availability.Span
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toRoutine
import org.json.JSONArray
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.sync.withLock
import com.lifeops.briefing.routines.windowTime

/** The FlowSavvy side of "schedule a task", used only when Settings sends tasks there. */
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

/** Where "schedule a task" puts its task. This phone unless the user says otherwise. */
object ScheduledTaskSetting {
    private const val KEY = "in_flowsavvy"

    private fun prefs(context: Context) = context.getSharedPreferences("lifeops_task_target", Context.MODE_PRIVATE)

    fun inFlowSavvy(context: Context): Boolean = prefs(context).getBoolean(KEY, false)

    fun setInFlowSavvy(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY, value).apply()
    }
}

/** Null keeps tasks on the phone: the setting is off, or there is no account to send them to. */
internal fun routineTaskCreator(context: Context, baseUrl: String?, token: String?): RoutineTaskCreator? =
    if (ScheduledTaskSetting.inFlowSavvy(context) && baseUrl != null && token != null) {
        RealRoutineTaskCreator(FlowSavvyClient(baseUrl, token))
    } else {
        null
    }

/** Marks an on-phone task as made by a routine; its source id is the routine's. */
private const val TASK_SOURCE = "routine"
/** A routine has no duration of its own; the task can be edited on the phone. */
private const val TASK_MINUTES = 30L
private const val TASKS_PREFS = "lifeops_routine_tasks"

/** These two are never nudged about before their first log: "unknown" is not "overdue". */
private val SILENT_UNTIL_LOGGED = setOf("partner", "friends")

/**
 * Carries out each routine's on-due setting: a notification, or a task. The
 * task is made on this phone unless [flowSavvy] is given (see [routineTaskCreator]).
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
    flowSavvy: RoutineTaskCreator? = null,
    /** Routines the rule script says to stop asking about. */
    silenced: Set<String> = emptySet(),
    /** Windows a rule script set, over the ones stored with the routine. */
    gates: Map<String, RoutineGate> = emptyMap(),
) = RoutineRemoval.lock.withLock {
    // Defaults are only written when the Routines screen is first opened.
    for (entity in db.routineDao().activeRoutines()) {
        try {
            val gate = gates[entity.id] ?: RoutineGate.of(entity.constraintsJson, db.hourSets())
            runOnDue(context, db, entity, now, gymPlanned, flowSavvy, entity.id in silenced || !gate.openAt(now), gate)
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
    flowSavvy: RoutineTaskCreator?,
    quiet: Boolean,
    gate: RoutineGate,
) {
    val routine = entity.toRoutine()
    val done = db.historyEventDao().getTimestampsIsoForDomain(entity.id)
    val skips = db.historyEventDao().getTimestampsIsoForDomain("${entity.id}_skip")
    val status = status(routine, done, now)
    val lastDone = done.maxOfOrNull { it.take(10) }
    // A several-times routine stays "due" after today's session; do not nag about it today.
    val doneToday = lastDone == now.toLocalDate().toString()
    // A windowed routine asks once per opening, until ticked or skipped there.
    val span = gate.span(now)
    // An ended routine asks nothing more, windowed or not, even before it is removed.
    val due = if (quiet || RoutineRemoval.isOver(db, entity, now.toLocalDate())) {
        false
    } else if (gate.windowed) {
        !gate.answered(done + skips, now)
    } else {
        status.due && !doneToday &&
            !isSkipped(routine.times, routine.perDays, skips, done, now) &&
            !(entity.id in SILENT_UNTIL_LOGGED && done.isEmpty())
    }
    val key = "routine:${entity.id}"
    if (!due) {
        Reminders.cancel(context, key)
        return
    }
    val count = (status as? RoutineStatus.Window)?.timesThisWindow ?: ""
    val instance = span?.let { "window|${it.start}" }
        ?: "${lastDone ?: "never"}|${skips.maxOfOrNull { it.take(10) } ?: ""}|$count"
    fun notifyDue() {
        // Not recorded, so the morning tick posts it.
        if (heldForMorning(now, span)) return
        // A refused post is not recorded, so the next tick tries again.
        val text = span?.let { "Due ${windowTime(it.end)}" } ?: "${entity.title} is due."
        Reminders.postOnce(context, key, instance, entity.title, text)
    }
    when (entity.onDue) {
        RoutineEntity.ON_DUE_NOTIFY -> notifyDue()
        RoutineEntity.ON_DUE_SCHEDULE_TASK -> {
            // The gym planner already books gym sessions.
            if (entity.id == "gym" && gymPlanned) return
            val handled = context.getSharedPreferences(TASKS_PREFS, Context.MODE_PRIVATE)
            if (handled.getString(entity.id, null) == instance) return
            try {
                if (flowSavvy != null) {
                    val marker = "[routine:${entity.id}]"
                    if (!flowSavvy.hasOpenTask(entity.title, marker)) flowSavvy.create(remoteTask(entity, marker, now, span))
                } else {
                    val open = db.ownedTaskDao().getAll()
                        .any { !it.completed && it.sourceProvider == TASK_SOURCE && it.sourceId == entity.id }
                    if (!open) {
                        val repository = OwnedTaskRepository(db)
                        repository.insert(repository.withDefaultBuffer(routineTask(entity, now, span))
                            .copy(createdAtEpochMillis = System.currentTimeMillis()))
                    }
                }
            } catch (e: Exception) {
                notifyDue()
                throw e
            }
            handled.edit().putString(entity.id, instance).commit()
        }
    }
}

/**
 * A routine comes due at midnight, by date. Its reminder waits for the morning.
 * A window that opens at a time of its own is left alone: the user picked it.
 */
private fun heldForMorning(now: LocalDateTime, span: Span?): Boolean {
    val morning = now.toLocalDate().atTime(MORNING, 0)
    if (now >= morning) return false
    return span == null || (span.start.toLocalTime() == LocalTime.MIDNIGHT && span.end > morning)
}

private fun dueDay(now: LocalDateTime): LocalDate = now.toLocalDate().let { if (now.hour < 20) it else it.plusDays(1) }

private fun remoteTask(entity: RoutineEntity, marker: String, now: LocalDateTime, span: Span?): Map<String, Any?> = mapOf(
    "title" to entity.title.ifBlank { entity.id },
    "notes" to marker,
    "durationMinutes" to TASK_MINUTES,
    "canBeStartedAt" to (span?.start?.let { "$it:00".take(19) } ?: "${now.toLocalDate()}T00:00:00"),
    "dueDateTime" to (span?.end?.let { "$it:00".take(19) } ?: "${dueDay(now)}T20:00:00"),
)

private fun routineTask(entity: RoutineEntity, now: LocalDateTime, span: Span?): OwnedTaskEntity {
    val today: LocalDate = now.toLocalDate()
    val due = dueDay(now)
    fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    return OwnedTaskEntity(
        id = "local:${UUID.randomUUID()}",
        title = entity.title.ifBlank { entity.id },
        estimatedDurationMillis = TASK_MINUTES * 60_000L,
        earliestStartEpochMillis = millis(span?.start ?: today.atStartOfDay()),
        deadlineEpochMillis = millis(span?.end ?: due.atTime(20, 0)),
        sourceProvider = TASK_SOURCE,
        sourceId = entity.id,
    )
}
