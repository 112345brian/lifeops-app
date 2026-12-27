package com.lifeops.briefing

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.ExistingWorkPolicy

/** Call after changing tasks on the phone: redraws the widgets now and queues a tick
 * so attention and hours catch up. */
suspend fun localTasksChanged(context: Context) {
    BriefingWidget().updateAll(context)
    LifeOpsComputeWorker.enqueueOnce(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
}

/** Hours a day the user says tasks can have; set on the Tasks screen. */
fun planningHoursPerDay(context: Context): Int =
    context.getSharedPreferences("planning", Context.MODE_PRIVATE).getInt("hoursPerDay", 3)
