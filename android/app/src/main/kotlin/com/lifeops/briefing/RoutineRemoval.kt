package com.lifeops.briefing

import com.lifeops.briefing.tasks.routine
import com.lifeops.briefing.routines.routine
import com.lifeops.briefing.routines.routines
import com.lifeops.briefing.routines.routineSeries
import com.lifeops.briefing.routines.currentRoutineTask
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.OwnedTaskRepository
import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.rules.MADE_BY
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.rules.RuleRoutine
import com.lifeops.briefing.rules.RuleStore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import com.lifeops.briefing.routines.RoutineLog

/** The FlowSavvy side of removing a routine. */
internal interface RoutineTaskRemover {
    /** Unfinished tasks whose notes carry [marker]. */
    fun openTaskIds(marker: String): List<String>
    fun delete(id: String)
    /** Unfinished blocks the gym planner booked. */
    fun plannedGymIds(): List<String> = emptyList()
}

internal class RealRoutineTaskRemover(private val client: FlowSavvyClient) : RoutineTaskRemover {
    override fun openTaskIds(marker: String): List<String> = openIds { it.optString("notes").contains(marker) }

    override fun plannedGymIds(): List<String> = openIds {
        val title = it.optString("title")
        title == WIND_DOWN_TITLE || (title == "Gym" && it.optString("notes").contains(GYM_PLANNER_NOTE))
    }

    private fun openIds(match: (JSONObject) -> Boolean): List<String> {
        val items = client.listItems(mapOf("itemType" to "task", "completed" to false))
            .optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).map { items.getJSONObject(it) }
            .filter { !it.optBoolean("completed") && match(it) }
            .mapNotNull { it.optString("id").takeIf(String::isNotEmpty) }
    }

    override fun delete(id: String) {
        try {
            client.deleteItem(id)
        } catch (e: FlowSavvyHttpException) {
            if (e.statusCode != 404) throw e
        }
    }
}

/**
 * Removes a routine, by hand or once it has ended, with what it left pending.
 * History, finished tasks and past calendar entries are not touched here.
 */
internal object RoutineRemoval {
    /** Held while routines are acted on or removed, so neither sees half of the other. */
    val lock = Mutex()

    /** An ending by count waits this long, so the last "done" can still be undone. */
    private const val UNDO_MS = 10 * 60_000L

    private const val ON_DUE_PREFS = "lifeops_routine_tasks"

    /** Removed routines whose FlowSavvy tasks are still to be taken out. */
    private fun pending(context: Context) =
        context.getSharedPreferences("lifeops_routine_removals", Context.MODE_PRIVATE)

    /** The last completion wanted has been made. */
    suspend fun countReached(db: LifeOpsDatabase, entity: RoutineEntity): Boolean {
        val last = db.currentRoutineTask(entity.id) ?: return false
        return last.completed && Recurrence.parse(last.recurrenceJson)?.count == 1
    }

    /** Nothing more should be asked of it, though it may not be removed yet. */
    suspend fun isOver(db: LifeOpsDatabase, entity: RoutineEntity, today: LocalDate): Boolean {
        if (entity.endsOn?.let { today.toString() > it } == true || countReached(db, entity)) return true
        return entity.endsOn != null && db.currentRoutineTask(entity.id)?.completed == true
    }

    private suspend fun isDueForRemoval(db: LifeOpsDatabase, entity: RoutineEntity, now: Instant, zone: ZoneId): Boolean {
        if (!RoutineLog.canDelete(entity.id)) return false
        if (entity.endsOn?.let { now.atZone(zone).toLocalDate().toString() > it } == true) return true
        if (!countReached(db, entity)) return false
        val at = db.currentRoutineTask(entity.id)?.completedAtEpochMillis ?: return true
        return at <= now.toEpochMilli() - UNDO_MS
    }

    /** Removes what has ended and retries FlowSavvy. Never throws. */
    suspend fun catchUp(context: Context) {
        try {
            val db = LifeOpsDatabase.getInstance(context)
            removeEnded(context, db)
            val url = WidgetConfigStore.getFlowSavvyBaseUrl(context) ?: return
            val token = WidgetConfigStore.getFlowSavvyToken(context) ?: return
            cleanFlowSavvy(context, db, RealRoutineTaskRemover(FlowSavvyClient(url, token)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("RoutineRemoval", "could not catch up", e)
        }
    }

    /** True when something was removed. */
    suspend fun removeEnded(
        context: Context, db: LifeOpsDatabase, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    ): Boolean {
        var removed = false
        for (entity in db.routines()) {
            if (!isDueForRemoval(db, entity, now, zone)) continue
            try {
                remove(context, db, entity.id, now, zone)
                removed = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("RoutineRemoval", "could not remove '${entity.id}'", e)
            }
        }
        return removed
    }

    /** Throws for a built-in. The routine goes last, so a failure can be tried again. */
    suspend fun remove(
        context: Context, db: LifeOpsDatabase, id: String, now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        require(RoutineLog.canDelete(id)) { "$id cannot be deleted" }
        syncBeforeDeleting(context, db, id)
        takeBack(context, db, id, now, zone) { entity ->
            remember(context, entity)
            forgetScriptValues(context, id)
            db.routineSeries(id).filter { !it.completed }.forEach { removeTask(context, db, it.id) }
            RoutineLog.delete(db, id)
        }
    }

    /** For a built-in switched off: what it left pending goes; its row, history and script values stay. */
    suspend fun clearPending(
        context: Context, db: LifeOpsDatabase, id: String, now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        if (id == "gym") {
            PrefsGymBookedStore(context).clear()
            StickyNudges.publish(context, StickyNudges.GYM, null, now.atZone(zone).toLocalDate())
            Reminders.cancel(context, StickyNudges.GYM)
        }
        takeBack(context, db, id, now, zone) {
            val store = RuleStore(context)
            store.labels = store.labels - id
        }
    }

    /** A task finished on the computer must arrive as finished before anything is deleted. */
    suspend fun syncBeforeDeleting(context: Context, db: LifeOpsDatabase, id: String) {
        val open = db.ownedTaskDao().getAll().any { !it.completed && (isFrom(it, id) || it.toSync().routine?.id == id) }
        if (open) TaskSync.syncIfConfigured(context)
    }

    private suspend fun takeBack(
        context: Context, db: LifeOpsDatabase, id: String, now: Instant, zone: ZoneId,
        last: suspend (RoutineEntity) -> Unit,
    ) {
        val gone = mutableSetOf<String>()
        lock.withLock {
            RoutineRules.withoutActions {
                val entity = db.routine(id) ?: return@withoutActions
                pending(context).edit().putBoolean(id, true).commit()
                db.ownedTaskDao().getAll().filter { !it.completed && isFrom(it, id) }.forEach {
                    removeTask(context, db, it.id)
                    gone += it.id
                }
                forgetNotices(context, id)
                last(entity)
            }
        }
        // Waits for a calendar update under way, then takes out what is still ahead.
        ReminderOutputs.sync(context, db, now, zone)
        LifeOpsCalendar.removeUpcoming(context, now) { key ->
            (key.startsWith("routine:") && key.substringBeforeLast(':') == "routine:$id") ||
                (!key.startsWith("routine:") && key.substringAfter(':') in gone)
        }
    }

    /** For a new routine that takes a removed one's id. */
    fun forget(context: Context, id: String) {
        pending(context).edit().remove(id).commit()
        val store = RuleStore(context)
        store.removed = store.removed.filterNot { it.id == id }
    }

    /** Deletes only unfinished tasks marked as made for a removed routine. */
    suspend fun cleanFlowSavvy(context: Context, db: LifeOpsDatabase, remote: RoutineTaskRemover) = lock.withLock {
        for (id in pending(context).all.keys.toList()) {
            try {
                val planned = if (id == "gym") remote.plannedGymIds() else emptyList()
                (remote.openTaskIds(marker(id)) + planned).distinct().forEach {
                    remote.delete(it)
                    db.taskCacheDao().deleteById(it)
                }
                pending(context).edit().remove(id).commit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("RoutineRemoval", "FlowSavvy tasks of '$id' are left for later", e)
            }
        }
    }

    private fun marker(id: String) = "[routine:$id]"

    /** Made for the routine: on this phone, by its script, or a copy imported from FlowSavvy. */
    private fun isFrom(task: OwnedTaskEntity, id: String): Boolean {
        if (task.sourceProvider == "routine") return task.sourceId == id
        val source = runCatching { JSONObject(task.sourceJson.orEmpty()) }.getOrNull() ?: return false
        return when (task.sourceProvider) {
            null -> source.optString(MADE_BY) == id
            "flowsavvy" -> source.optString("notes").contains(marker(id))
            else -> false
        }
    }

    private suspend fun removeTask(context: Context, db: LifeOpsDatabase, task: String) {
        TaskDeletion.delete(context, db, task)
        Reminders.forget(context, "deadline:$task")
    }

    private fun remember(context: Context, entity: RoutineEntity) {
        val store = RuleStore(context)
        val routine = runCatching { entity.toRoutine() }.getOrNull()
        val anchor = routine?.anchor ?: Anchor.WINDOW
        store.removed = store.removed.filterNot { it.id == entity.id } +
            RuleRoutine(entity.id, entity.title, entity.timesPerWindow, entity.perDays, anchor)
    }

    private fun forgetNotices(context: Context, id: String) {
        Reminders.cancel(context, "routine:$id")
        Reminders.forget(context, "routine:$id")
        context.getSharedPreferences(ON_DUE_PREFS, Context.MODE_PRIVATE).edit().remove(id).commit()
        val store = RuleStore(context)
        val (mine, others) = store.notified.entries.partition { it.value == id }
        mine.forEach { NotificationManagerCompat.from(context).cancel(it.key, 0) }
        store.notified = others.associate { it.key to it.value }
    }

    private fun forgetScriptValues(context: Context, id: String) {
        val store = RuleStore(context)
        val state = store.state
        store.labels = store.labels - id
    }
}
