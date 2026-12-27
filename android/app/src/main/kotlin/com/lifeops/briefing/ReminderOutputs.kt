package com.lifeops.briefing

import android.content.Context
import android.util.Log
import com.lifeops.briefing.data.LifeOpsDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/** The two ways of being reminded, each on or off by itself. */
object ReminderSettings {
    private fun prefs(context: Context) = context.getSharedPreferences("reminder_outputs", Context.MODE_PRIVATE)

    /** Notifications and alarms. The running timer and Pomodoro are not covered. */
    fun notify(context: Context): Boolean = prefs(context).getBoolean("notify", true)

    fun calendar(context: Context): Boolean = prefs(context).getBoolean("calendar", false)

    /** Off: a calendar entry that is over stays, without its alert. */
    fun removeFinished(context: Context): Boolean = prefs(context).getBoolean("remove_finished", false)

    fun setRemoveFinished(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("remove_finished", on).apply()
    }

    fun setNotify(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("notify", on).apply()
        if (!on) Reminders.dismissAll(context)
    }

    fun setCalendar(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("calendar", on).apply()
    }
}

/**
 * Takes away whatever no longer applies and brings the LifeOps calendar in step.
 * It never posts anything, so it is safe to run after every change.
 */
internal object ReminderOutputs {
    private val mutex = Mutex()

    /** Never throws: the next change or tick tries again. */
    suspend fun sync(
        context: Context, db: LifeOpsDatabase? = null, now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val data = db ?: LifeOpsDatabase.getInstance(context)
                TaskCompletion.settle(context, data)
                val tasks = data.ownedTaskDao().getAll()
                if (ReminderSettings.notify(context)) {
                    DeadlineReminders.dismissStale(context, tasks, now)
                    dismissSettledRoutines(context, data, now, zone)
                } else {
                    Reminders.dismissAll(context)
                }
                // A block or break for a task that is gone, unless its timer still runs.
                Pomodoro.current(context)?.let { block ->
                    val open = tasks.any { it.id == block.task && !it.completed }
                    if (!open && block.task !in TaskTimers.all(context)) Pomodoro.clear(context)
                }
                LifeOpsCalendar.sync(context, data, tasks, now, zone)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ReminderOutputs", "could not bring reminders in step", e)
            }
        }
    }

    /** A routine done or skipped today, or deleted, is no longer worth saying. */
    private suspend fun dismissSettledRoutines(context: Context, db: LifeOpsDatabase, now: Instant, zone: ZoneId) {
        val posted = Reminders.posted(context).filter { it.startsWith(ROUTINE) }
        if (posted.isEmpty()) return
        val known = routinesWithDefaults(db).map { it.id }.toSet()
        val today = now.atZone(zone).toLocalDate().toString()
        for (key in posted) {
            val id = key.removePrefix(ROUTINE)
            val settled = id !in known || (db.historyEventDao().getTimestampsIsoForDomain(id) +
                db.historyEventDao().getTimestampsIsoForDomain("${id}_skip")).any { it.startsWith(today) }
            if (settled) Reminders.cancel(context, key)
        }
    }

    private const val ROUTINE = "routine:"
}
