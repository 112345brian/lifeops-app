package com.lifeops.briefing

import com.lifeops.briefing.routines.routineSkipTimes
import com.lifeops.briefing.routines.routineDoneTimes
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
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

    /** Nothing new is posted between [quietStart] and [quietEnd]. */
    fun quiet(context: Context): Boolean = prefs(context).getBoolean("quiet", false)

    /** Minutes after midnight, as is [quietEnd]. */
    fun quietStart(context: Context): Int = prefs(context).getInt("quiet_start", 22 * 60)

    fun quietEnd(context: Context): Int = prefs(context).getInt("quiet_end", 7 * 60)

    fun setQuiet(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("quiet", on).apply()
    }

    fun setQuietHours(context: Context, start: Int, end: Int) {
        prefs(context).edit().putInt("quiet_start", start).putInt("quiet_end", end).apply()
    }

    /** When the quiet hours holding at [at] are over; null outside them. */
    fun quietUntil(context: Context, at: Instant, zone: ZoneId): Instant? =
        if (quiet(context)) quietEndsAt(at, zone, quietStart(context), quietEnd(context)) else null
}

/**
 * The one alarm for task reminders, snoozes that run out and the end of quiet
 * hours. Setting it replaces it. It is apart from [WakeAlarms].
 */
internal object ReminderAlarm {
    const val ACTION = "com.lifeops.briefing.TASK_REMINDER"

    private fun prefs(context: Context) = context.getSharedPreferences("reminder_alarm", Context.MODE_PRIVATE)

    private fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, TaskReminderReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun set(context: Context, at: Instant?) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (at == null) {
            if (!prefs(context).contains("at")) return
            alarms.cancel(intent(context))
            prefs(context).edit().remove("at").apply()
            return
        }
        if (Pomodoro.exactAllowed(context)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent(context))
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent(context))
        }
        prefs(context).edit().putLong("at", at.toEpochMilli()).apply()
    }

    /** No later than [at]; an alarm already due before then stays. */
    fun noLaterThan(context: Context, at: Instant, now: Instant) {
        val current = prefs(context).getLong("at", 0)
        if (current > now.toEpochMilli() && current <= at.toEpochMilli()) return
        set(context, at)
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
                    PartsReminders.dismissStale(context, tasks.map { it.toSync() }, now)
                    dismissSettledRoutines(context, data, now, zone)
                    ReminderAlarm.set(context, DeadlineReminders.nextWake(context, tasks, now, zone))
                } else {
                    Reminders.dismissAll(context)
                    ReminderAlarm.set(context, null)
                }
                // A block or break for a task that is gone, unless its timer still runs.
                Pomodoro.current(context)?.let { block ->
                    val open = tasks.any { it.id == block.task && !it.completed }
                    if (!open && block.task !in TaskTimers.all(context)) Pomodoro.clear(context)
                }
                LifeOpsCalendar.sync(context, data, tasks, now, zone)
                TaskCalendarSync.sync(context, data, tasks, now, zone)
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
            val settled = id !in known || (db.routineDoneTimes(id) + db.routineSkipTimes(id)).any { it.startsWith(today) }
            if (settled) Reminders.cancel(context, key)
        }
    }

    private const val ROUTINE = "routine:"
}
