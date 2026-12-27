package com.lifeops.briefing

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.ExistingWorkPolicy
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.workHours
import java.time.Duration

/** Call after changing tasks on the phone: redraws the widgets now and queues a tick
 * so attention and hours catch up. */
suspend fun localTasksChanged(context: Context) {
    BriefingWidget().updateAll(context)
    // Now, not at the next tick: a finished task's reminder should not linger.
    ReminderOutputs.sync(context)
    LifeOpsComputeWorker.enqueueOnce(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
}

/** The time tasks can have each day; set on the Tasks screen and in Settings. */
fun planningHours(context: Context): WorkHours {
    val prefs = context.getSharedPreferences("planning", Context.MODE_PRIVATE)
    return workHours(Duration.ofHours(prefs.getInt("hoursPerDay", 3).toLong()), prefs.getString("workHours", null))
}

fun savePlanningHours(context: Context, hours: WorkHours) {
    context.getSharedPreferences("planning", Context.MODE_PRIVATE).edit().putString("workHours", hours.encode()).apply()
}
