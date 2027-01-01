package com.lifeops.briefing.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.lifeops.briefing.lists.ListAction
import com.lifeops.briefing.lists.ListFate
import com.lifeops.briefing.lists.taskLists
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ListsMigrationTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun task(id: String, list: String?) = OwnedTaskEntity(
        id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0, listName = list,
    )

    @Test
    fun upgradingFromTwelveMakesListsOfTheNamesAndKeepsEveryRow() = runBlocking {
        val name = "migration-12-13.db"
        context.deleteDatabase(name)
        fun open() = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name)
            .allowMainThreadQueries()
            .addMigrations(*LifeOpsDatabase.MIGRATIONS).build()
        open().apply {
            ownedTaskDao().insert(task("a", "Home"))
            ownedTaskDao().insert(task("b", "Home"))
            ownedTaskDao().insert(task("c", "Work"))
            ownedTaskDao().insert(task("d", null))
            hourSettingDao().put(listOf(HourSettingEntity("list:Quiet", "any", 7)))
        }.close()
        // The tables are the same at 12, so only the version is put back.
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.version = 12
        }
        val upgraded = open()
        try {
            val rows = upgraded.hourSettingDao().getAll().associateBy { it.key }
            assertEquals(setOf("list:Quiet", "listcolour:Home", "listcolour:Quiet", "listcolour:Work"), rows.keys)
            assertEquals(HourSettingEntity("list:Quiet", "any", 7), rows["list:Quiet"])
            assertEquals(1L, rows.getValue("listcolour:Home").changedAt)
            assertEquals(3, taskLists(rows.mapValues { it.value.value }, emptyList()).map { it.colour }.distinct().size)
            assertEquals(listOf("Home", "Home", "Work", null),
                upgraded.ownedTaskDao().getAll().sortedBy { it.id }.map { it.listName })
        } finally {
            upgraded.close()
        }
    }

    @Test
    fun renamingAndDeletingAListChangeTheStoredTasks() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        try {
            db.ownedTaskDao().insert(task("a", "Home"))
            applyList(context, db, ListAction.Change("Home", newName = "House"))
            assertEquals("House", db.ownedTaskDao().getById("a")?.listName)
            applyList(context, db, ListAction.Delete("House", ListFate.Move()))
            assertEquals(null, db.ownedTaskDao().getById("a")?.listName)
            assertEquals(emptyList<String>(), taskLists(db.tasteSettings(), emptyList()).map { it.name })
        } finally {
            db.close()
        }
    }
}
