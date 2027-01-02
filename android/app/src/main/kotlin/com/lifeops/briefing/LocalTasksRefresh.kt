package com.lifeops.briefing

import com.lifeops.briefing.calendar.DAY_FROM
import com.lifeops.briefing.calendar.DAY_UNTIL
import com.lifeops.briefing.data.OwnedTaskRepository
import java.time.LocalTime
import com.lifeops.briefing.scheduling.ESTIMATE_KEY
import java.time.Instant
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.data.PhoneCalendar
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
import com.lifeops.briefing.scheduling.maxSeed
import com.lifeops.briefing.scheduling.workHours
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.time.Duration

/** Call after changing tasks on the phone: redraws the widgets now and queues a tick
 * so attention and hours catch up. */
suspend fun localTasksChanged(context: Context) {
    // The task widgets, and News too: a sync may have brought news settings.
    com.lifeops.briefing.news.redrawNews(context)
    PartsWidget().updateAll(context)
    com.lifeops.briefing.board.BoardRefresh.redraw(context)
    // Now, not at the next tick: a finished task's reminder should not linger.
    ReminderOutputs.sync(context)
    TonightNotice.sync(context)
    LifeOpsComputeWorker.enqueueOnce(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
}

/** The phone calendar's taken time, as far ahead as warnings look. */
fun upcomingBusy(context: Context): List<TimeSpan> =
    Instant.now().let { PhoneCalendar.busy(context, it, it.plus(Duration.ofDays(120))) }

/** The time tasks can have each day, and the named scheduling hours; set in Settings. */
fun planningHours(context: Context): WorkHours {
    val prefs = context.getSharedPreferences("planning", Context.MODE_PRIVATE)
    val local = localHours(context)
    val db = LifeOpsDatabase.getInstance(context)
    val sets = runBlocking {
        // Days off and the daily maximum were kept on this phone alone; they are synced now.
        if (local.daysOff.isNotEmpty()) {
            db.setHourSettings(daysOffChanges(emptySet(), local.daysOff))
            prefs.edit().putString("workHours", local.copy(daysOff = emptySet()).encode()).apply()
        }
        // Stamped just above the computer's, so that the phone's wins the first time.
        val seed = maxSeed(db.hourSettingDao().getAll().associate { it.key to it.value }, local)
        if (seed.isNotEmpty()) db.setHourSettings(seed, now = 2)
        db.hourSets()
    }
    return local.copy(daysOff = emptySet()).including(sets)
}

/** What this phone alone holds, without the database. */
private fun localHours(context: Context): WorkHours {
    val prefs = context.getSharedPreferences("planning", Context.MODE_PRIVATE)
    return workHours(Duration.ofHours(prefs.getInt("hoursPerDay", 3).toLong()), prefs.getString("workHours", null))
        .copy(dayFrom = dayFrom(context), dayUntil = dayUntil(context))
}

/** The part of the day planned in when no scheduling hours say otherwise; set on the Tasks screen. */
internal fun dayFrom(context: Context): LocalTime = dayTime(context, "dayFrom", DAY_FROM)

internal fun dayUntil(context: Context): LocalTime = dayTime(context, "dayUntil", DAY_UNTIL)

private fun dayTime(context: Context, key: String, default: LocalTime): LocalTime = LocalTime.ofSecondOfDay(
    context.getSharedPreferences("planning", Context.MODE_PRIVATE).getInt(key, default.toSecondOfDay()).toLong(),
)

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

/** A change to the named scheduling hours, such as [com.lifeops.briefing.scheduling.nameChange]. */
suspend fun saveHourSettings(context: Context, changes: Map<String, String>) {
    val db = LifeOpsDatabase.getInstance(context)
    db.setHourSettings(changes)
    // A default estimate or a tag's settings reach the tasks at once.
    if (ESTIMATE_KEY in changes || changes.keys.any { it.startsWith("tag") }) OwnedTaskRepository(db).applyLearned()
}
