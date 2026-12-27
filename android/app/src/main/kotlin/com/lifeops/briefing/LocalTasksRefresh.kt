package com.lifeops.briefing

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.ExistingWorkPolicy
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.workHours
import kotlinx.coroutines.runBlocking
import java.time.Duration

/** Call after changing tasks on the phone: redraws the widgets now and queues a tick
 * so attention and hours catch up. */
suspend fun localTasksChanged(context: Context) {
    BriefingWidget().updateAll(context)
    // Now, not at the next tick: a finished task's reminder should not linger.
    ReminderOutputs.sync(context)
    LifeOpsComputeWorker.enqueueOnce(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
}

/** The time tasks can have each day, and the named scheduling hours; set on the
 * Tasks screen and in Settings. */
fun planningHours(context: Context): WorkHours {
    val prefs = context.getSharedPreferences("planning", Context.MODE_PRIVATE)
    val local = workHours(Duration.ofHours(prefs.getInt("hoursPerDay", 3).toLong()), prefs.getString("workHours", null))
    val db = LifeOpsDatabase.getInstance(context)
    val sets = runBlocking {
        // Days off were kept on this phone alone; they are synced now.
        if (local.daysOff.isNotEmpty()) {
            db.setHourSettings(daysOffChanges(emptySet(), local.daysOff))
            prefs.edit().putString("workHours", local.copy(daysOff = emptySet()).encode()).apply()
        }
        db.hourSets()
    }
    return local.copy(daysOff = emptySet()).including(sets)
}

fun savePlanningHours(context: Context, hours: WorkHours) {
    val before = planningHours(context)
    saveHourSettings(context, daysOffChanges(before.daysOff, hours.daysOff))
    context.getSharedPreferences("planning", Context.MODE_PRIVATE).edit()
        .putString("workHours", hours.copy(daysOff = emptySet()).encode()).apply()
}

/** A change to the named scheduling hours, such as [com.lifeops.briefing.scheduling.nameChange]. */
fun saveHourSettings(context: Context, changes: Map<String, String>) {
    runBlocking { LifeOpsDatabase.getInstance(context).setHourSettings(changes) }
}
