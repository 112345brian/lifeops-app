package com.lifeops.briefing

import android.content.Context
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.scheduling.DEFAULT_MAX
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.maxChanges
import java.time.DayOfWeek
import java.time.Duration

/**
 * What a new install gets and an existing one never does: the built-in routines
 * start switched off, and the app asks once how much time there is. A new
 * install is one whose database is being made, so an upgrade is never touched.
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

    /** Whether to show the setup screen. Opens the database, so not for the main thread on a first start. */
    fun pending(context: Context): Boolean {
        if (!context.getDatabasePath(LifeOpsDatabase.DATABASE_NAME).exists()) {
            LifeOpsDatabase.getInstance(context).openHelper.writableDatabase
        }
        return prefs(context).getBoolean("askSetup", false)
    }

    /** Never ask again. */
    fun done(context: Context) = prefs(context).edit().putBoolean("askSetup", false).apply()

    /**
     * Keeps [hours] a day on [days] and none on the rest. The answer offered (3 h,
     * every day) is not written, so that it cannot replace hours synced from elsewhere.
     */
    suspend fun save(context: Context, hours: Int, days: Set<DayOfWeek>) {
        val perDay = Duration.ofHours(hours.toLong())
        val none = (DayOfWeek.entries - days).associateWith { Duration.ZERO }
        if (perDay != DEFAULT_MAX || none.isNotEmpty()) {
            saveHourSettings(context, maxChanges(WorkHours(perDay, weekly = none)))
        }
        done(context)
    }
}
