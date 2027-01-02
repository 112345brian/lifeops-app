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
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.label
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Says so when a task becomes tight or short of time, once per task and deadline,
 * again only if tight turns into short; and when one of the task's own reminders
 * falls due. Either can be snoozed, which changes nothing about the task.
 * Overdue work is reported elsewhere.
 */
internal object DeadlineReminders {
    private const val PREFS = "deadline_reminders"
    private const val SAID = "said:"
    private const val SNOOZE = "snooze:"
    /** "<until>|<due>" of a snoozed task reminder. */
    private const val LATER = "later:"
    /** The due time of a task reminder that has been said. */
    private const val SHOWN = "shown:"
    private const val REMIND = "remind:"
    private const val TASK_SCHEME = "lifeops-task"
    private const val REMINDER_SCHEME = "lifeops-reminder"
    private const val DAY = 24 * 60 * 60_000L

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun key(id: String) = "deadline:$id"
    private fun key(id: String, reminder: TaskReminder) = "$REMIND$id:${reminder.spec}"

    /** Never throws: a failed check is tried again on the next tick. */
    suspend fun checkFromConfig(context: Context) = refresh(context, roll = true)

    /**
     * What the reminder alarm does. It rolls no task on, so it is safe beside a
     * running tick. Never throws.
     */
    suspend fun remind(context: Context) = refresh(context, roll = false)

    private suspend fun refresh(context: Context, roll: Boolean) {
        try {
            val db = LifeOpsDatabase.getInstance(context)
            if (roll) {
                // Sessions from the computer may have taught something since the last tick.
                OwnedTaskRepository(db).applyLearned()
                OwnedTaskRepository(db).rollMissed(System.currentTimeMillis(), TaskTimers.all(context).keys)
            }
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
        // Not available yet is still warned about: by then there may be no time left.
        val verdicts = ownedFits(tasks, hours, now, zone, busy)
        // A task with parts has one notification: this one only until PartsReminders has something to say.
        val elsewhere = leftToPartsReminders(
            tasks.map { it.toSync() }, verdicts.filterValues { it.short && !it.overdue }.keys, now, zone,
        )
        val open = tasks.filter { !it.completed && it.deadlineEpochMillis != null && it.id !in elsewhere }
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
            if (Reminders.postOnce(
                    context, key(task.id), instance, task.title, fit.label(task.id, titles::get),
                    more = snoozeActions(context, TASK_SCHEME, task.id, now, zone), at = now, zone = zone,
                )
            ) {
                prefs.edit().putString(SAID + task.id, instance).apply()
            }
        }
        // Done, deleted or fine again: off the shade, but still remembered.
        prefs.all.keys.filter { it.startsWith(SAID) }.map { it.removePrefix(SAID) }
            .filter { it !in showing }.forEach { Reminders.cancel(context, key(it)) }
        remindOfTasks(context, tasks, now, zone)
    }

    /**
     * Posts each task's reminders that have fallen due. One more than a day old is
     * let go, unless it counts back from a deadline that is still ahead.
     */
    private fun remindOfTasks(context: Context, tasks: List<OwnedTaskEntity>, now: Instant, zone: ZoneId) {
        val prefs = prefs(context)
        val millis = now.toEpochMilli()
        val format = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")
        for (task in tasks.filter { !it.completed }) {
            val deadline = task.deadlineEpochMillis
            for (reminder in taskReminders(task.remindersJson, deadline)) {
                val key = key(task.id, reminder)
                // A snooze holds only for the time it was made for.
                val until = prefs.getString(LATER + key, null)
                    ?.takeIf { it.substringAfter('|') == "${reminder.due}" }?.substringBefore('|')?.toLongOrNull()
                val from = maxOf(reminder.due, until ?: 0)
                if (millis < from) continue
                if (millis - from >= DAY && !(reminder.relative && deadline != null && millis < deadline)) continue
                val text = deadline?.let { "Due ${Instant.ofEpochMilli(it).atZone(zone).format(format)}" } ?: "Reminder"
                if (Reminders.postOnce(
                        context, key, "${reminder.due}", task.title, text,
                        more = snoozeActions(context, REMINDER_SCHEME, key, now, zone), at = now, zone = zone,
                    )
                ) {
                    prefs.edit().putLong(SHOWN + key, reminder.due).apply()
                }
            }
        }
    }

    /** When [ReminderAlarm] should ring next; null when nothing is waiting. */
    fun nextWake(context: Context, tasks: List<OwnedTaskEntity>, now: Instant, zone: ZoneId): Instant? {
        val snoozes = prefs(context).all.mapNotNull { (name, value) ->
            when {
                name.startsWith(SNOOZE) -> value as? Long
                name.startsWith(LATER) -> (value as? String)?.substringBefore('|')?.toLongOrNull()
                else -> null
            }
        }
        return nextReminderWake(tasks, snoozes, now) { ReminderSettings.quietUntil(context, it, zone) }
    }

    /** Task reminders whose task is done or gone, or whose time has moved. */
    private fun dismissMoved(context: Context, tasks: List<OwnedTaskEntity>) {
        val due = tasks.filter { !it.completed }.flatMap { task ->
            taskReminders(task.remindersJson, task.deadlineEpochMillis).map { key(task.id, it) to it.due }
        }.toMap()
        val prefs = prefs(context)
        val edit = prefs.edit()
        prefs.all.forEach { (name, value) ->
            if (name.startsWith(SHOWN)) {
                val key = name.removePrefix(SHOWN)
                if (due[key] == value) return@forEach
                Reminders.cancel(context, key)
                edit.remove(name)
            } else if (name.startsWith(LATER)) {
                if ("${due[name.removePrefix(LATER)]}" != (value as? String)?.substringAfter('|')) edit.remove(name)
            }
        }
        edit.apply()
    }

    /** Takes down reminders for tasks done, deleted, moved or past their deadline. Posts nothing. */
    fun dismissStale(context: Context, tasks: List<OwnedTaskEntity>, now: Instant) {
        dismissMoved(context, tasks)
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

    private fun snoozeActions(
        context: Context, scheme: String, subject: String, now: Instant, zone: ZoneId,
    ): List<NotificationCompat.Action> = snoozeChoices(now, zone).map { choice ->
        val intent = Intent(context, DeadlineSnoozeReceiver::class.java).setAction(choice.intentAction)
            .setData(Uri.fromParts(scheme, subject, null))
        NotificationCompat.Action(
            0, choice.label,
            PendingIntent.getBroadcast(
                context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
    }

    /** Quiet until the chosen time, then it is announced again if it still applies. */
    fun snooze(
        context: Context, id: String, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
        choice: Snooze = Snooze.TOMORROW,
    ) {
        val until = snoozedUntil(choice, now, zone)
        prefs(context).edit().putLong(SNOOZE + id, until.toEpochMilli()).remove(SAID + id).apply()
        Reminders.cancel(context, key(id))
        Reminders.forget(context, key(id))
        wakeFor(context, until, now, zone)
    }

    /** As [snooze], for one of a task's own reminders. */
    private fun snoozeReminder(context: Context, key: String, now: Instant, zone: ZoneId, choice: Snooze) {
        val due = prefs(context).getLong(SHOWN + key, 0)
        Reminders.cancel(context, key)
        if (due == 0L) return
        val until = snoozedUntil(choice, now, zone)
        prefs(context).edit().putString(LATER + key, "${until.toEpochMilli()}|$due").apply()
        Reminders.forget(context, key)
        wakeFor(context, until, now, zone)
    }

    private fun wakeFor(context: Context, until: Instant, now: Instant, zone: ZoneId) =
        ReminderAlarm.noLaterThan(context, ReminderSettings.quietUntil(context, until, zone) ?: until, now)

    /** A pressed snooze button. An action from before there were choices means tomorrow. */
    fun snoozePressed(
        context: Context, intent: Intent, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(),
    ) {
        val data = intent.data ?: return
        val subject = data.schemeSpecificPart ?: return
        val choice = Snooze.values().firstOrNull { it.intentAction == intent.action } ?: Snooze.TOMORROW
        if (data.scheme == REMINDER_SCHEME) {
            snoozeReminder(context, subject, now, zone, choice)
        } else {
            snooze(context, subject, now, zone, choice)
        }
    }
}

class DeadlineSnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DeadlineReminders.snoozePressed(context, intent)
    }
}

/** The reminder alarm, and what drops alarms or moves the clock. */
class TaskReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                DeadlineReminders.remind(app)
            } finally {
                pending.finish()
            }
        }
    }
}
