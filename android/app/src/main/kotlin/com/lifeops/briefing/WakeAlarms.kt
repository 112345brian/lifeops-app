package com.lifeops.briefing

import java.time.LocalDateTime
import com.lifeops.briefing.data.hourSets
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.lifeops.briefing.availability.RoutineGate
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException

/** Routines come due by date, and snoozed deadlines return: both are looked at then. */
internal const val MORNING = 8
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
    /** Routine windows and start dates: a reminder or a row appears or goes. */
    gates: List<RoutineGate> = emptyList(),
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
    val edges = gates.mapNotNull { it.nextChange(now.atZone(zone).toLocalDateTime())?.atZone(zone)?.toInstant() }
    var next = (fixed + edges + morning).filter { it >= floor }.min()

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

/** An entry long over that is still not tidied is one tidying cannot fix. */
private val STALE = Duration.ofMinutes(5)

/** [next], or sooner when a calendar entry is about to be over. Pure. */
internal fun wakeAt(next: Instant, expiry: Instant?, now: Instant): Instant {
    val tidy = expiry?.takeIf { it > now.minus(STALE) }?.coerceAtLeast(now.plusSeconds(60))
    return listOfNotNull(next, tidy).min()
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
            val db = LifeOpsDatabase.getInstance(context)
            val sets = db.hourSets()
            val gates = routinesWithDefaults(db).map { RoutineGate.of(it.constraintsJson, sets) }
            val zone = ZoneId.systemDefault()
            val budget = nextTonightChange(phoneDatedCosts(context), LocalDateTime.ofInstant(now, zone))?.atZone(zone)?.toInstant()
            val planned = nextMoment(tasks, planningHours(context), now, zone, busy, gates)
            val next = listOfNotNull(planned, budget).min()
            // Also wake when a calendar entry is over, to take it out or book the next.
            val over = listOfNotNull(LifeOpsCalendar.nextExpiry(context), TaskCalendarSync.nextRoll(context)).minOrNull()
            schedule(context, wakeAt(next, over, now))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("WakeAlarms", "could not schedule", e)
        }
    }
}

/** What a wake looks at; only under [LifeOpsComputeWorker.tickMutex]. */
private suspend fun catchUp(context: Context, routines: Boolean) {
    DeadlineReminders.checkFromConfig(context)
    if (routines) runRoutinesOnDue(context)
    BriefingWidget().updateAll(context)
}

/**
 * What the alarm does. A receiver can be killed at any point, so the next alarm
 * is set before anything else, and nothing here goes to the network: routines
 * that send tasks to FlowSavvy, and a wake that lands during a tick, are left to
 * [WakeWorker].
 */
internal suspend fun handleWake(
    context: Context,
    online: Boolean = routineTaskCreator(
        context, WidgetConfigStore.getFlowSavvyBaseUrl(context), WidgetConfigStore.getFlowSavvyToken(context),
    ) != null,
    enqueue: () -> Unit = { WakeWorker.enqueue(context) },
) {
    WakeAlarms.reschedule(context)
    Pomodoro.reschedule(context)
    // A budget window may have opened or closed: the widgets read again, and the notice follows.
    PhoneCosts.changed()
    BriefingWidget().updateAll(context)
    TonightNotice.sync(context)
    // A reboot drops the running timer's notification.
    TimerNotice.sync(context)
    // A tick under way does all of this itself; running beside it could make a task twice.
    val free = LifeOpsComputeWorker.tickMutex.tryLock()
    if (free) {
        try {
            catchUp(context, routines = !online)
        } finally {
            LifeOpsComputeWorker.tickMutex.unlock()
        }
    }
    // The tick under way may be past its checks already, so look again after it.
    if (online || !free) enqueue()
    WakeAlarms.reschedule(context)
}

/** A wake's work where it may take its time: it waits for a running tick. */
class WakeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        LifeOpsComputeWorker.tickMutex.withLock {
            RoutineRemoval.catchUp(applicationContext)
            catchUp(applicationContext, routines = true)
        }
        WakeAlarms.reschedule(applicationContext)
        return Result.success()
    }

    companion object {
        private const val NAME = "lifeops_wake"

        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequestBuilder<WakeWorker>().build(),
            )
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
                handleWake(app)
            } catch (e: Exception) {
                Log.w("WakeReceiver", "could not catch up", e)
            } finally {
                pending.finish()
            }
        }
    }
}
