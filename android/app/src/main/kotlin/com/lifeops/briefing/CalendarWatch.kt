package com.lifeops.briefing

import android.content.Context
import android.provider.CalendarContract
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lifeops.briefing.data.PhoneCalendar
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId

/**
 * Recomputes and redraws when the phone's calendar changes, while the calendar
 * setting is on. The system wakes it; it only reads, so it cannot retrigger itself.
 */
object CalendarWatch {
    internal const val NAME = "lifeops_calendar_watch"

    /** Arms or cancels the watch to match the setting and the permission. */
    fun sync(context: Context) {
        if (wanted(context)) arm(context, ExistingWorkPolicy.KEEP)
        else WorkManager.getInstance(context).cancelUniqueWork(NAME)
    }

    /** Whether the events that count differ from the last look. */
    internal fun changed(context: Context): Boolean {
        val zone = ZoneId.systemDefault()
        val start = LocalDate.now(zone).atStartOfDay(zone).toInstant()
        val seen = PhoneCalendar.events(context, start, start.plus(Duration.ofDays(366)), zone).hashCode()
        val prefs = context.getSharedPreferences("calendar_watch", Context.MODE_PRIVATE)
        if (prefs.contains("seen") && prefs.getInt("seen", 0) == seen) return false
        prefs.edit().putInt("seen", seen).apply()
        return true
    }

    internal fun wanted(context: Context) = PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)

    internal fun arm(context: Context, policy: ExistingWorkPolicy) {
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, policy, request())
    }

    /** A sync writes many rows: wait for it to settle, but not for long. */
    internal fun request(): OneTimeWorkRequest = OneTimeWorkRequestBuilder<CalendarWatchWorker>()
        .setConstraints(
            Constraints.Builder()
                .addContentUriTrigger(CalendarContract.CONTENT_URI, true)
                .setTriggerContentUpdateDelay(Duration.ofSeconds(5))
                .setTriggerContentMaxDelay(Duration.ofMinutes(1))
                .build(),
        )
        .build()
}

class CalendarWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!CalendarWatch.wanted(applicationContext)) return Result.success()
        // A trigger fires once. The next one queues behind this run; REPLACE would cancel it.
        CalendarWatch.arm(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        // Writing our own calendar also triggers this; only other calendars' events count.
        if (!CalendarWatch.changed(applicationContext)) return Result.success()
        PhoneCalendar.revision.value++
        // Redraws, and queues a tick: what fits may have changed, and the computer needs the new events.
        localTasksChanged(applicationContext)
        return Result.success()
    }
}
