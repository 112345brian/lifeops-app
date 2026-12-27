package com.lifeops.briefing

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.isAvailable
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.label
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/**
 * Says so when a task becomes tight or short of time. Once per task and deadline,
 * again only if tight turns into short; "Tomorrow" asks again the next morning.
 * Overdue work is reported elsewhere.
 */
internal object DeadlineReminders {
    private const val PREFS = "deadline_reminders"
    private const val SAID = "said:"
    private const val SNOOZE = "snooze:"
    private const val ACTION_SNOOZE = "com.lifeops.briefing.SNOOZE_DEADLINE"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(id: String) = "deadline:$id"

    /** Never throws: a failed check is tried again on the next tick. */
    suspend fun checkFromConfig(context: Context) {
        try {
            val db = LifeOpsDatabase.getInstance(context)
            // Sessions from the computer may have taught something since the last tick.
            OwnedTaskRepository(db).applyLearned()
            OwnedTaskRepository(db).rollMissed(System.currentTimeMillis(), TaskTimers.all(context).keys)
            val tasks = db.ownedTaskDao().getAll()
            val now = Instant.now()
            val last = tasks.filter { !it.completed }.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
                ?.let(Instant::ofEpochMilli)
            val busy = if (last != null && last > now) PhoneCalendar.busy(context, now, last) else emptyList()
            check(context, tasks, now, planningHours(context), busy = busy)
            ReminderOutputs.sync(context, db, now)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("DeadlineReminders", "could not check deadlines", e)
        }
    }

    fun check(
        context: Context,
        tasks: List<OwnedTaskEntity>,
        now: Instant,
        hours: WorkHours,
        zone: ZoneId = ZoneId.systemDefault(),
        busy: List<TimeSpan> = emptyList(),
    ) {
        // Nothing is said about a task that is not available yet.
        val open = tasks.filter {
            !it.completed && it.deadlineEpochMillis != null && it.isAvailable(now.toEpochMilli())
        }
        val verdicts = ownedFits(tasks, hours, now, zone, busy)
        val titles = tasks.associate { it.id to it.title }
        val prefs = prefs(context)
        val showing = mutableSetOf<String>()
        for (task in open.sortedBy { it.deadlineEpochMillis }) {
            val fit = verdicts.getValue(task.id)
            val level = when {
                fit.overdue -> 0
                fit.short -> 2
                fit.tight -> 1
                else -> 0
            }
            if (level == 0) continue
            showing += task.id
            if (now.toEpochMilli() < prefs.getLong(SNOOZE + task.id, 0)) continue
            val instance = "${task.deadlineEpochMillis}|$level"
            val said = prefs.getString(SAID + task.id, null)
            val saidLevel = said?.takeIf { it.substringBefore('|') == "${task.deadlineEpochMillis}" }
                ?.substringAfter('|')?.toIntOrNull() ?: 0
            // Short eased to tight: what is on the shade is no longer true.
            if (level < saidLevel) Reminders.cancel(context, key(task.id))
            if (level <= saidLevel) continue
            val tomorrow = NotificationCompat.Action(0, "Tomorrow", snoozeIntent(context, task.id))
            if (Reminders.postOnce(context, key(task.id), instance, task.title, fit.label(task.id, titles::get), tomorrow)) {
                prefs.edit().putString(SAID + task.id, instance).apply()
            }
        }
        // Done, deleted or fine again: off the shade, but still remembered.
        prefs.all.keys.filter { it.startsWith(SAID) }.map { it.removePrefix(SAID) }
            .filter { it !in showing }.forEach { Reminders.cancel(context, key(it)) }
    }

    /** Takes down reminders for tasks done, deleted, moved or past their deadline. Posts nothing. */
    fun dismissStale(context: Context, tasks: List<OwnedTaskEntity>, now: Instant) {
        val byId = tasks.associateBy { it.id }
        prefs(context).all.forEach { (name, value) ->
            if (!name.startsWith(SAID)) return@forEach
            val id = name.removePrefix(SAID)
            val task = byId[id]
            val deadline = task?.deadlineEpochMillis
            if (task == null || task.completed || deadline == null || deadline <= now.toEpochMilli() ||
                (value as? String)?.substringBefore('|') != "$deadline"
            ) {
                Reminders.cancel(context, key(id))
            }
        }
    }

    private fun snoozeIntent(context: Context, id: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, DeadlineSnoozeReceiver::class.java).setAction(ACTION_SNOOZE)
            .setData(Uri.fromParts("lifeops-task", id, null)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Quiet until 8 tomorrow morning, then it is announced again if it still applies. */
    fun snooze(context: Context, id: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()) {
        val until = now.atZone(zone).toLocalDate().plusDays(1).atTime(8, 0).atZone(zone).toInstant().toEpochMilli()
        prefs(context).edit().putLong(SNOOZE + id, until).remove(SAID + id).apply()
        Reminders.cancel(context, key(id))
        Reminders.forget(context, key(id))
    }
}

class DeadlineSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        intent.data?.schemeSpecificPart?.let { DeadlineReminders.snooze(context, it) }
    }
}
