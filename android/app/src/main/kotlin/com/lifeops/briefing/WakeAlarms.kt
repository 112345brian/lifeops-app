package com.lifeops.briefing

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.glance.appwidget.updateAll
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/** Routines come due by date, and snoozed deadlines return: both are looked at then. */
private const val MORNING = 8
private val SOON = Duration.ofDays(1)
/** Verdicts are not looked for further ahead than this; the daily alarm gets there. */
private val HORIZON = Duration.ofDays(60)

/**
 * The next time something this app shows would be different although nothing
 * was edited: a task turning tight or short, a deadline a day away or arriving,
 * a task becoming startable, or the morning. Pure.
 */
internal fun nextMoment(
    tasks: List<OwnedTaskEntity>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Instant {
    val floor = now.plusSeconds(60)
    val today = now.atZone(zone).toLocalDate()
    val morning = today.atTime(MORNING, 0).atZone(zone).toInstant().takeIf { it >= floor }
        ?: today.plusDays(1).atTime(MORNING, 0).atZone(zone).toInstant()
    val open = tasks.filter { it.remainingDurationMillis > 0 }
    val fixed = open.flatMap { task ->
        listOfNotNull(
            task.deadlineEpochMillis?.let(Instant::ofEpochMilli),
            task.deadlineEpochMillis?.let { Instant.ofEpochMilli(it).minus(SOON) },
            Instant.ofEpochMilli(task.earliestStartEpochMillis),
        )
    }
    var next = (fixed + morning).filter { it >= floor }.min()

    fun levels(at: Instant) = ownedFits(open, hours, at, zone, busy)
        .mapValues { (_, fit) -> if (fit.overdue) 0 else if (fit.short) 2 else if (fit.tight) 1 else 0 }
    val before = levels(now)
    fun worse(at: Instant) = levels(at).any { (id, level) -> level > (before[id] ?: 0) }
    // Time only runs out, so the first moment anything is worse can be bisected.
    var low = floor
    var high = open.mapNotNull { it.deadlineEpochMillis }.maxOrNull()?.let(Instant::ofEpochMilli)
        ?.coerceAtMost(now.plus(HORIZON))?.coerceAtMost(next) ?: return next
    if (high <= low) return next
    // Just before a deadline, since at it the task reads as overdue instead.
    val end = high.minusSeconds(60)
    if (end <= low || !worse(end)) return next
    high = end
    while (Duration.between(low, high) > Duration.ofMinutes(1)) {
        val middle = low.plus(Duration.between(low, high).dividedBy(2))
        if (worse(middle)) high = middle else low = middle
    }
    return minOf(next, high)
}

/**
 * One alarm on the phone for the next such moment, so notifications and widgets
 * keep up with the app closed, with no server or network. Setting it again
 * replaces it, so there is never a stale or second one. What it posts goes
 * through the same once-only reminders as the background tick.
 */
internal object WakeAlarms {
    private const val ACTION = "com.lifeops.briefing.WAKE"

    fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, WakeReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun schedule(context: Context, at: Instant) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        if (Pomodoro.exactAllowed(context)) {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent(context))
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent(context))
        }
    }

    /** Never throws: the periodic tick tries again. */
    suspend fun reschedule(context: Context) {
        try {
            val tasks = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll()
            val now = Instant.now()
            val busy = PhoneCalendar.busy(context, now, now.plus(HORIZON))
            val next = nextMoment(tasks, planningHours(context), now, ZoneId.systemDefault(), busy)
            // Also wake when a calendar entry is over, to take it out.
            val expiry = LifeOpsCalendar.nextExpiry(context)?.coerceAtLeast(now.plusSeconds(60))
            schedule(context, listOfNotNull(next, expiry).min())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("WakeAlarms", "could not schedule", e)
        }
    }
}

/** The alarm, and the phone starting, which drops every alarm. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                Pomodoro.reschedule(app)
                // A reboot drops the running timer's notification.
                TimerNotice.sync(app)
                // A tick under way does all of this itself; running beside it could make a task twice.
                if (LifeOpsComputeWorker.tickMutex.tryLock()) {
                    try {
                        DeadlineReminders.checkFromConfig(app)
                        runRoutinesOnDue(app)
                        BriefingWidget().updateAll(app)
                    } finally {
                        LifeOpsComputeWorker.tickMutex.unlock()
                    }
                }
                WakeAlarms.reschedule(app)
            } catch (e: Exception) {
                Log.w("WakeReceiver", "could not catch up", e)
            } finally {
                pending.finish()
            }
        }
    }
}
