package com.lifeops.briefing.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.lifeops.briefing.sync.decodeTask
import com.lifeops.briefing.sync.encode
import com.lifeops.briefing.toEntity
import com.lifeops.briefing.toSync
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What every reader of a task row relies on: nothing is lost on the way to the
 * shared form, to a saved line, or to the table and back. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TaskRowRoundTripTest {
    private val full = OwnedTaskEntity(
        id = "local:full", title = "Essay", estimatedDurationMillis = 3_600_000, completedDurationMillis = 60_000,
        earliestStartEpochMillis = 5, deadlineEpochMillis = 9, priority = 1, completed = true, splittable = true,
        minimumBlockMillis = 120_000, dependenciesJson = "[\"a\"]", recurrenceJson = "{\"every\":1,\"unit\":\"week\"}",
        sourceProvider = "p", sourceId = "s", sourceJson = "{}", kind = "essay", estimateGuessed = true,
        claudeMillis = 1000, claudeWhy = "why", assessment = "{\"text\":\"read\"}", sheet = "sheet", tags = listOf("Home", "Work"), prioritySource = 2,
        hoursSpec = "mon 09:00-10:00", wholeBlock = true, dropIfMissed = true, notes = "n", location = "l",
        colour = "#123456", bufferBeforeMinutes = 5, bufferAfterMinutes = 6, placedAfter = "x", freshEachRepeat = true, partOrderJson = "{\"a\":0,\"b\":-1}", partsInOrder = true,
        noOwnWork = true, waitingOn = "post", checkAgainEpochMillis = 7, createdAtEpochMillis = 8,
        completedAtEpochMillis = 9, routineJson = "{\"id\":\"gym\"}", daysJson = "{\"2027-01-01\":\"done\"}", remindersJson = "[{\"at\":5}]", syncCalendar = "cal:ab:Work",
    )

    @Test
    fun theSharedFormHoldsTheWholeRow() = assertEquals(full, full.toSync().toEntity())

    @Test
    fun aSavedLineHoldsTheWholeRow() = assertEquals(full, decodeTask(full.toSync().encode())!!.toEntity())

    /** The table as v15 had it, made from today's by leaving the new columns out. */
    @Test
    fun upgradingFromFifteenKeepsEveryRowAndAddsEmptyAttributes() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "migration-15-16.db"
        val added = listOf(
            "partOrderJson", "partsInOrder", "noOwnWork", "waitingOn", "checkAgainEpochMillis",
            "createdAtEpochMillis", "completedAtEpochMillis", "remindersJson", "syncCalendar", "assessment",
            "daysJson", "routineJson",
        )
        fun open() = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name)
            .allowMainThreadQueries().addMigrations(*LifeOpsDatabase.MIGRATIONS).build()
        val before = full.copy(
            partOrderJson = "{}", partsInOrder = false, noOwnWork = false, waitingOn = null,
            checkAgainEpochMillis = null, createdAtEpochMillis = null, completedAtEpochMillis = null,
            remindersJson = "[]", syncCalendar = null, assessment = null, daysJson = "{}", routineJson = null,
        )
        context.deleteDatabase(name)
        open().apply { ownedTaskDao().insert(full) }.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            val sql = db.rawQuery("SELECT sql FROM sqlite_master WHERE name = 'owned_tasks'", null)
                .use { it.moveToFirst(); it.getString(0) }
            val columns = db.rawQuery("PRAGMA table_info(owned_tasks)", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
            }.filterNot { it in added }.joinToString { "`$it`" }
            val old = added.fold(sql) { text, column -> text.replace(Regex("`$column` [^,)]*(, )?"), "") }
                .replace("`owned_tasks`", "`owned_old`")
            db.execSQL(old)
            db.execSQL("INSERT INTO owned_old ($columns) SELECT $columns FROM owned_tasks")
            db.execSQL("DROP TABLE owned_tasks")
            db.execSQL("ALTER TABLE owned_old RENAME TO owned_tasks")
            db.version = 15
        }
        val upgraded = open()
        try {
            assertEquals(before, upgraded.ownedTaskDao().getById(full.id))
            upgraded.ownedTaskDao().update(full)
            assertEquals(full, upgraded.ownedTaskDao().getById(full.id))
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun theTableHoldsTheWholeRow() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            db.ownedTaskDao().insert(full)
            assertEquals(full, db.ownedTaskDao().getById(full.id))
        } finally {
            db.close()
        }
    }
}
