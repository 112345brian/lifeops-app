package com.lifeops.briefing

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.rules.Unblocking
import com.lifeops.briefing.rules.blockedTasks
import com.lifeops.briefing.rules.checkAgainDue
import com.lifeops.briefing.rules.nextCheckAgain
import com.lifeops.briefing.rules.reviewWeek
import com.lifeops.briefing.rules.stalledWholes
import com.lifeops.briefing.rules.unblocking
import com.lifeops.briefing.sync.SyncTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

private const val UNBLOCKED = "unblocked:"
private const val CHECK_AGAIN = "checkagain:"
private const val REVIEW = "partsreview"
private const val NAMED = 3

/**
 * The phone's notifications about parts and waiting-on (issue #39). They run
 * with the compute tick, through [Reminders], so the notification switch and
 * quiet hours hold them too. Each also has a switch of its own, on to begin with.
 */
internal object PartsAutomations {
    enum class Automation(val key: String, val title: String, val detail: String) {
        UNBLOCKED_TASKS("unblocked", "Unblocked tasks", "When nothing holds a task back any more"),
        ASK_AGAIN("check_again", "Check again", "At the time set on a task that is waiting"),
        WEEKLY_REVIEW("weekly_review", "Weekly review", "Mondays, tasks with parts that have not moved"),
    }

    private val lock = Mutex()

    private fun prefs(context: Context) = context.getSharedPreferences("parts_automations", Context.MODE_PRIVATE)

    fun enabled(context: Context, automation: Automation): Boolean = prefs(context).getBoolean(automation.key, true)

    fun setEnabled(context: Context, automation: Automation, on: Boolean) {
        prefs(context).edit().putBoolean(automation.key, on).apply()
        if (!on) clear(context, automation)
    }

    /** Takes down what [automation] has posted and forgets what it was going to say. */
    private fun clear(context: Context, automation: Automation) {
        when (automation) {
            Automation.UNBLOCKED_TASKS -> {
                // Forgotten, so that turning it on again does not report the time it was off.
                prefs(context).edit().remove("blocked").remove("pending").apply()
                cancelPosted(context) { it.startsWith(UNBLOCKED) }
            }
            Automation.ASK_AGAIN -> cancelPosted(context) { it.startsWith(CHECK_AGAIN) }
            Automation.WEEKLY_REVIEW -> cancelPosted(context) { it == REVIEW }
        }
    }

    private fun cancelPosted(context: Context, which: (String) -> Boolean) {
        Reminders.posted(context).filter(which).forEach { Reminders.cancel(context, it) }
    }

    /** Never throws: the next tick tries again. */
    suspend fun run(
        context: Context,
        db: LifeOpsDatabase? = null,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        lock.withLock {
            try {
                val tasks = (db ?: LifeOpsDatabase.getInstance(context)).ownedTaskDao().getAll().map { it.toSync() }
                if (enabled(context, Automation.UNBLOCKED_TASKS)) unblocked(context, tasks, now, zone)
                if (enabled(context, Automation.ASK_AGAIN)) checkAgain(context, tasks, now, zone)
                if (enabled(context, Automation.WEEKLY_REVIEW)) review(context, tasks, now, zone)
                setAlarm(context, tasks, now, zone)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PartsAutomations", "could not check parts and waiting", e)
            }
        }
        // Due dates of tasks with parts: no switch of its own here, and a failure above does not stop it.
        PartsReminders.run(context, db, now, zone)
    }

    private fun unblocked(context: Context, tasks: List<SyncTask>, now: Instant, zone: ZoneId) {
        val prefs = prefs(context)
        val previous = prefs.getStringSet("blocked", null)?.let {
            Unblocking(it.toSet(), prefs.getStringSet("pending", null).orEmpty().toSet())
        }
        val open = tasks.filterNot { it.completed }.associateBy { it.id }
        val next = unblocking(previous, blockedTasks(tasks).keys, open.keys)
        cancelPosted(context) {
            it.startsWith(UNBLOCKED) && it.removePrefix(UNBLOCKED).let { id -> id !in open || id in next.blocked }
        }
        // With notifications off nothing is saved up, or it would all arrive at once later.
        val pending = if (ReminderSettings.notify(context)) next.pending.toMutableSet() else mutableSetOf()
        for (id in pending.toList()) {
            val task = open.getValue(id)
            if (task.earliestStartEpochMillis > now.toEpochMilli()) continue
            if (Reminders.postOnce(
                    context, UNBLOCKED + id, "${now.toEpochMilli()}", task.title, "Unblocked", at = now, zone = zone,
                )
            ) {
                pending.remove(id)
            }
        }
        prefs.edit().putStringSet("blocked", next.blocked).putStringSet("pending", pending).apply()
    }

    private fun checkAgain(context: Context, tasks: List<SyncTask>, now: Instant, zone: ZoneId) {
        val due = checkAgainDue(tasks, now.toEpochMilli())
        val keys = due.mapTo(mutableSetOf()) { CHECK_AGAIN + it.id }
        cancelPosted(context) { it.startsWith(CHECK_AGAIN) && it !in keys }
        for (task in due) {
            // Refused in quiet hours, and then posted by a later run.
            Reminders.postOnce(
                context, CHECK_AGAIN + task.id, "${task.checkAgainEpochMillis}", task.title,
                "Check again: waiting on ${task.waitingOn}", at = now, zone = zone,
            )
        }
    }

    private fun review(context: Context, tasks: List<SyncTask>, now: Instant, zone: ZoneId) {
        val prefs = prefs(context)
        val week = reviewWeek(now.atZone(zone).toLocalDateTime()).toString()
        if (prefs.getString("reviewed", null) == week) return
        val stalled = stalledWholes(tasks, now.toEpochMilli())
        val said = stalled.isEmpty() || Reminders.postOnce(
            context, REVIEW, week,
            if (stalled.size == 1) "1 stalled task" else "${stalled.size} stalled tasks",
            stalled.take(NAMED).joinToString(", ") { it.title } +
                (if (stalled.size > NAMED) " and ${stalled.size - NAMED} more" else ""),
            at = now, zone = zone,
        )
        if (said) prefs.edit().putString("reviewed", week).apply()
    }

    /** For the next check-again time, and for the end of quiet hours when something is held. */
    private fun setAlarm(context: Context, tasks: List<SyncTask>, now: Instant, zone: ZoneId) {
        val millis = now.toEpochMilli()
        val wanted = mutableListOf<Instant>()
        if (ReminderSettings.notify(context)) {
            val checking = enabled(context, Automation.ASK_AGAIN)
            if (checking) {
                nextCheckAgain(tasks, millis)?.let {
                    val at = Instant.ofEpochMilli(it)
                    wanted += ReminderSettings.quietUntil(context, at, zone) ?: at
                }
            }
            val held = (checking && checkAgainDue(tasks, millis).isNotEmpty()) ||
                prefs(context).getStringSet("pending", null).orEmpty().isNotEmpty()
            if (held) ReminderSettings.quietUntil(context, now, zone)?.let { wanted += it }
        }
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, PartsAutomationReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val at = wanted.minOrNull()?.toEpochMilli()
        when {
            at == null -> alarms.cancel(intent)
            Pomodoro.exactAllowed(context) -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }
    }
}

/** The check-again alarm, and what drops alarms or moves the clock. */
class PartsAutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                PartsAutomations.run(app)
            } finally {
                pending.finish()
            }
        }
    }
}
