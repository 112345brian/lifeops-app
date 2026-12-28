package com.lifeops.briefing

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.glance.appwidget.updateAll
import androidx.work.ExistingWorkPolicy
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.hourSets
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.daysOffChanges
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.workHours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
    val local = localHours(context)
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

/** What this phone alone holds, without the database. */
private fun localHours(context: Context): WorkHours {
    val prefs = context.getSharedPreferences("planning", Context.MODE_PRIVATE)
    return workHours(Duration.ofHours(prefs.getInt("hoursPerDay", 3).toLong()), prefs.getString("workHours", null))
}

/** [planningHours] for screens: the database is read off the main thread, and the
 * named hours arrive a moment after the first frame. */
@Composable
fun rememberPlanningHours(): WorkHours {
    val context = LocalContext.current
    val rows by remember(context) { LifeOpsDatabase.getInstance(context).hourSettingDao().observeAll() }
        .collectAsState(initial = emptyList())
    // Moves days off still kept on the phone into the synced settings.
    LaunchedEffect(context) { withContext(Dispatchers.IO) { planningHours(context) } }
    return localHours(context).copy(daysOff = emptySet())
        .including(hourSets(rows.associate { it.key to it.value }))
}

fun savePlanningHours(context: Context, hours: WorkHours) {
    val before = planningHours(context)
    saveHourSettings(context, daysOffChanges(before.daysOff, hours.daysOff))
    context.getSharedPreferences("planning", Context.MODE_PRIVATE).edit()
        .putInt("hoursPerDay", hours.perDay.toHours().toInt())
        .putString("workHours", hours.copy(daysOff = emptySet()).encode()).apply()
}

/** A change to the named scheduling hours, such as [com.lifeops.briefing.scheduling.nameChange]. */
fun saveHourSettings(context: Context, changes: Map<String, String>) {
    runBlocking { LifeOpsDatabase.getInstance(context).setHourSettings(changes) }
}
