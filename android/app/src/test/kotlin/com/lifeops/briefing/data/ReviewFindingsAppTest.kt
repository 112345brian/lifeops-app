package com.lifeops.briefing.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.toSync
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReviewFindingsAppTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun task(id: String) = OwnedTaskEntity(
        id = id, title = id, estimatedDurationMillis = 3_600_000, earliestStartEpochMillis = 0,
    )

    private fun open(name: String) = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name)
        .allowMainThreadQueries()
        .addMigrations(*LifeOpsDatabase.MIGRATIONS).build()

    @Test
    fun upgradingFromNineteenKeepsFinishedTasksFinished() = runBlocking {
        val name = "migration-19-20.db"
        context.deleteDatabase(name)
        open(name).apply {
            runBlocking {
                ownedTaskDao().insert(
                    task("done").copy(completed = true, completedAtEpochMillis = 5, partOrderJson = """{"a":0}"""))
                ownedTaskDao().insert(task("a"))
                ownedTaskDao().insert(task("open").copy(partOrderJson = """{"b":0}"""))
                ownedTaskDao().insert(task("b"))
            }
        }.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            // The table as 19 had it: without parentId.
            val sql = db.rawQuery("SELECT sql FROM sqlite_master WHERE name = 'owned_tasks'", null).use {
                it.moveToFirst()
                it.getString(0)
            }
            val older = sql.replace(Regex("`parentId` TEXT\\s*,\\s*|\\s*,\\s*`parentId` TEXT"), "")
            val columns = db.rawQuery("SELECT * FROM owned_tasks LIMIT 0", null).use { cursor ->
                cursor.columnNames.filter { it != "parentId" }.joinToString { "`$it`" }
            }
            db.execSQL("ALTER TABLE owned_tasks RENAME TO owned_tasks_new")
            db.execSQL(older)
            db.execSQL("INSERT INTO owned_tasks ($columns) SELECT $columns FROM owned_tasks_new")
            db.execSQL("DROP TABLE owned_tasks_new")
            db.version = 19
        }
        val upgraded = open(name)
        try {
            val rows = upgraded.ownedTaskDao().getAll().associateBy { it.id }
            assertTrue(rows.getValue("done").completed)
            assertEquals(5L, rows.getValue("done").completedAtEpochMillis)
            assertNull(rows.getValue("a").parentId)
            assertEquals("open", rows.getValue("b").parentId)
            assertEquals("done", TaskTree(rows.values.map { it.toSync() }).parent("a"))
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun rollingAMissedRepeatTakesAlongSubtasksThatAreNotMadeFresh() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        try {
            val repository = OwnedTaskRepository(db)
            val whole = repository.create(
                "Laundry", 3_600_000, 0, 1_000, recurrence = Recurrence(1, Recurrence.Unit.WEEK),
                options = TaskOptions(dropIfMissed = true),
            )
            val part = repository.create("Soap", 60_000, 0)
            repository.addPart(whole.id, part.id)
            repository.change(part.id) { it.copy(freshEachRepeat = false) }
            assertEquals(1, repository.rollMissed(System.currentTimeMillis()))
            assertEquals("${whole.id}~1", db.ownedTaskDao().getById(part.id)!!.parentId)
        } finally {
            db.close()
        }
    }
}
