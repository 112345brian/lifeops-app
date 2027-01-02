package com.lifeops.briefing

import android.content.Context
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.offIds
import com.lifeops.briefing.ui.computerCategories
import com.lifeops.briefing.scheduling.DEFAULT_MAX
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.maxChanges
import java.time.DayOfWeek
import java.time.Duration
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What setup asks about. [routine] is the built-in one the pick switches on. */
enum class Pick(val label: String, val routine: String?) {
    TASKS("Tasks", null),
    PARTNER("Partner", "partner"),
    FRIENDS("Friends", "friends"),
    GYM("Gym", "gym"),
    MEALS("Meal prep", "meal"),
    MONEY("Money", null),
}

data class SetupAnswers(val picks: Set<Pick>, val hours: Int, val days: Set<DayOfWeek>)

/**
 * What a new install gets and an existing one never does: the built-in routines
 * start switched off, and the app asks once what it is for. A new install is
 * one whose database is being made, so an upgrade is never touched. Settings
 * can run setup again.
 */
object FirstRun {
    private fun prefs(context: Context) = context.getSharedPreferences("first_run", Context.MODE_PRIVATE)

    /** Run by Room only when it creates the database, never on an upgrade. */
    fun databaseCallback(context: Context): RoomDatabase.Callback = object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            RoutineDefaults.ALL.forEach {
                db.execSQL(
                    "INSERT OR IGNORE INTO routines " +
                        "(id, title, timesPerWindow, perDays, anchor, onDue, constraintsJson, off) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 1)",
                    arrayOf<Any?>(it.id, it.title, it.timesPerWindow, it.perDays, it.anchor, it.onDue, it.constraintsJson),
                )
            }
            prefs(context).edit().putBoolean("askSetup", true).commit()
        }
    }

    /**
     * What [pending] would say, where that is saved; null where only the opened
     * database can tell. The file is there before the callback above has run, so
     * its being there says nothing.
     */
    fun known(context: Context): Boolean? {
        val prefs = prefs(context)
        if (!context.getDatabasePath(LifeOpsDatabase.DATABASE_NAME).exists() || !prefs.contains("askSetup")) return null
        return prefs.getBoolean("askSetup", false)
    }

    /** Whether to show the setup screen. Opens the database, so not for the main thread. */
    fun pending(context: Context): Boolean {
        // Returns only once the database is made and its callback has run, whoever opened it first.
        LifeOpsDatabase.getInstance(context).openHelper.writableDatabase
        val prefs = prefs(context)
        // An existing install: saved, so that the next start need not wait.
        if (!prefs.contains("askSetup")) prefs.edit().putBoolean("askSetup", false).apply()
        return prefs.getBoolean("askSetup", false)
    }

    /** Never ask again. */
    fun done(context: Context) = prefs(context).edit().putBoolean("askSetup", false).apply()

    /** False only after setup was answered without tasks. An existing install has not been asked. */
    fun wantsTasks(context: Context) = prefs(context).getBoolean("tasks", !prefs(context).getBoolean("askSetup", false))

    fun moneyConnected(context: Context) =
        WidgetConfigStore.getYnabToken(context) != null || computerCategories(context) != null

    /** What setup starts from: nothing on a new install, what is in use otherwise. */
    suspend fun current(context: Context): SetupAnswers {
        val off = LifeOpsDatabase.getInstance(context).routineDao().offIds()
        val picks = Pick.entries.filter {
            when (it) {
                Pick.TASKS -> wantsTasks(context)
                Pick.MONEY -> moneyConnected(context)
                else -> it.routine !in off
            }
        }.toSet()
        val hours = planningHours(context)
        val max = DayOfWeek.entries.associateWith { hours.weekly[it] ?: hours.perDay }
        val days = max.filterValues { it > Duration.ZERO }.keys
        val usual = days.map { max.getValue(it) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        return SetupAnswers(picks, (usual ?: DEFAULT_MAX).toHours().toInt().coerceIn(1, 16), days)
    }

    /**
     * Switches the built-in routines to match [after] and writes the hours, but
     * only those changed from [before], so that synced ones are not replaced by
     * what was merely shown.
     */
    suspend fun save(
        context: Context, before: SetupAnswers, after: SetupAnswers,
        // Tests have no WorkManager.
        changed: suspend (Context) -> Unit = { localTasksChanged(it) },
    ) = withContext(NonCancellable) {
        val db = LifeOpsDatabase.getInstance(context)
        if (Pick.TASKS in after.picks && (after.hours != before.hours || after.days != before.days)) {
            val kept = planningHours(context)
            val sameHours = after.hours == before.hours
            val perDay = if (sameHours) kept.perDay else Duration.ofHours(after.hours.toLong())
            val weekly = DayOfWeek.entries.mapNotNull { day ->
                when {
                    day !in after.days -> day to Duration.ZERO
                    sameHours && day in before.days -> kept.weekly[day]?.let { day to it }
                    else -> null
                }
            }.toMap()
            saveHourSettings(context, maxChanges(WorkHours(perDay, weekly = weekly)))
        }
        prefs(context).edit().putBoolean("tasks", Pick.TASKS in after.picks).apply()
        val off = db.routineDao().offIds()
        Pick.entries.forEach { pick ->
            val id = pick.routine ?: return@forEach
            val on = pick in after.picks
            if (on == (id in off)) RoutineSwitch.set(context, db, id, on, changed = changed)
        }
        done(context)
    }
}
