package com.lifeops.briefing

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

data class PomodoroSettings(
    val on: Boolean = false,
    val work: Int = 25,
    val rest: Int = 5,
    val longRest: Int = 15,
    val every: Int = 4,
)

/**
 * Work blocks and breaks on top of the task timer, off unless turned on. Only the
 * end of the current block is stored, with an alarm for it, so nothing has to keep
 * running. A work block is logged up to its own end: break time, or a late alarm,
 * never counts as time on the task.
 */
object Pomodoro {
    internal const val KEY = "pomodoro"
    private const val ACTION_END = "com.lifeops.briefing.POMODORO_END"
    private const val ACTION_NEXT = "com.lifeops.briefing.POMODORO_NEXT"

    private fun prefs(context: Context) = context.getSharedPreferences("pomodoro", Context.MODE_PRIVATE)

    fun settings(context: Context): PomodoroSettings = prefs(context).let {
        PomodoroSettings(it.getBoolean("on", false), it.getInt("work", 25), it.getInt("rest", 5),
            it.getInt("longRest", 15), it.getInt("every", 4))
    }

    fun save(context: Context, s: PomodoroSettings) {
        prefs(context).edit().putBoolean("on", s.on).putInt("work", s.work.coerceIn(1, 180))
            .putInt("rest", s.rest.coerceIn(1, 60)).putInt("longRest", s.longRest.coerceIn(1, 90))
            .putInt("every", s.every.coerceIn(2, 12)).apply()
        if (!s.on) clear(context)
    }

    data class Block(val task: String, val working: Boolean, val endsAt: Long)

    /** The block or break under way, or the break that has just ended. */
    fun current(context: Context): Block? = prefs(context).let {
        val task = it.getString("task", null) ?: return null
        Block(task, it.getBoolean("working", true), it.getLong("endsAt", 0))
    }

    /** Where a running session on [task] stops counting, if a work block bounds it. */
    fun workEndsAt(context: Context, task: String): Long? =
        current(context)?.takeIf { it.task == task && it.working }?.endsAt

    /** A timer was started: a work block begins, ending any other. */
    suspend fun started(context: Context, repository: OwnedTaskRepository, task: String, now: Long = System.currentTimeMillis()) {
        if (!settings(context).on) return
        current(context)?.takeIf { it.working && it.task != task }?.let {
            TaskTimers.stop(context, repository, it.task, now)
        }
        begin(context, Block(task, true, now + settings(context).work * 60_000L))
    }

    /** The user stopped the timer on [task]. */
    fun stopped(context: Context, task: String) {
        if (current(context)?.task == task) clear(context)
    }

    /** The alarm went off, or the tick noticed the block is over. */
    suspend fun end(context: Context, repository: OwnedTaskRepository, now: Long = System.currentTimeMillis()) {
        val block = current(context) ?: return
        if (now < block.endsAt || prefs(context).getBoolean("over", false)) return
        // Deleted elsewhere while it ran: no break to take for it.
        if (!repository.exists(block.task)) {
            TaskTimers.discard(context, block.task)
            clear(context)
            return
        }
        val s = settings(context)
        if (block.working) {
            TaskTimers.stop(context, repository, block.task, block.endsAt)
            val count = prefs(context).getInt("count", 0) + 1
            prefs(context).edit().putInt("count", count).commit()
            val minutes = if (count % s.every == 0) s.longRest else s.rest
            begin(context, Block(block.task, false, block.endsAt + minutes * 60_000L))
            notify(context, "$minutes min break", "rest|${block.endsAt}", "Skip break")
        } else {
            prefs(context).edit().putBoolean("over", true).commit()
            notify(context, "Break over", "work|${block.endsAt}", "Start")
        }
    }

    /** One tap: the next work block, breaking off the break if it is still on. */
    suspend fun next(context: Context, repository: OwnedTaskRepository, now: Long = System.currentTimeMillis()) {
        val block = current(context)?.takeIf { !it.working } ?: return
        Reminders.cancel(context, KEY)
        TaskTimers.start(context, block.task, now)
        started(context, repository, block.task, now)
    }

    private fun begin(context: Context, block: Block) {
        prefs(context).edit().putString("task", block.task).putBoolean("working", block.working)
            .putLong("endsAt", block.endsAt).putBoolean("over", false).commit()
        if (block.working) Reminders.cancel(context, KEY)
        schedule(context, block.endsAt)
    }

    fun clear(context: Context) {
        prefs(context).edit().remove("task").remove("endsAt").remove("working").remove("over").commit()
        context.getSystemService(AlarmManager::class.java).cancel(intent(context, ACTION_END))
        Reminders.cancel(context, KEY)
    }

    /** Exact when the phone allows it; otherwise the alarm may be some minutes late. */
    fun exactAllowed(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Also sets the alarm again after a restart, which drops alarms. */
    fun reschedule(context: Context) {
        current(context)?.takeIf { !prefs(context).getBoolean("over", false) }?.let { schedule(context, it.endsAt) }
    }

    private fun schedule(context: Context, at: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (exactAllowed(context)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(context, ACTION_END))
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent(context, ACTION_END))
        }
    }

    private fun intent(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, PomodoroReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notify(context: Context, title: String, instance: String, action: String) {
        Reminders.postOnce(context, KEY, instance, title, "Pomodoro",
            NotificationCompat.Action(0, action, intent(context, ACTION_NEXT)))
    }

    internal fun isNext(action: String?) = action == ACTION_NEXT
}

class PomodoroReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val repository = OwnedTaskRepository(LifeOpsDatabase.getInstance(app))
                if (Pomodoro.isNext(intent.action)) Pomodoro.next(app, repository) else Pomodoro.end(app, repository)
                TimerNotice.sync(app)
            } catch (e: Exception) {
                Log.w("Pomodoro", "could not move on", e)
            } finally {
                pending.finish()
            }
        }
    }
}
