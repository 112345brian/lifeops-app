package com.lifeops.briefing.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.allTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagsMigrationTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun task(id: String) = OwnedTaskEntity(
        id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
    )

    private fun open(name: String) = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name)
        .allowMainThreadQueries()
        .addMigrations(*LifeOpsDatabase.MIGRATIONS).build()

    /** A database as [version] left it: each task filed under one of [lists] or none. */
    private fun older(name: String, version: Int, lists: Map<String, String?>, rows: suspend (LifeOpsDatabase) -> Unit = {}) {
        context.deleteDatabase(name)
        open(name).apply {
            runBlocking {
                lists.keys.forEach { ownedTaskDao().insert(task(it)) }
                rows(this@apply)
            }
        }.close()
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            // The later columns may stay: the upgrade copies only the ones it names.
            db.execSQL("ALTER TABLE `owned_tasks` ADD COLUMN `listName` TEXT")
            lists.forEach { (id, list) ->
                db.execSQL("UPDATE owned_tasks SET listName = ? WHERE id = ?", arrayOf<Any?>(list, id))
            }
            db.version = version
        }
    }

    @Test
    fun upgradingFromThirteenMakesEachListATagOfItsTasks() = runBlocking {
        val name = "migration-13-14.db"
        older(name, 13, mapOf("a" to "Home", "b" to " Work\nlate ", "c" to null, "d" to "")) {
            it.hourSettingDao().put(listOf(
                HourSettingEntity("list:Home", "any", 7), HourSettingEntity("listcolour:Home", "#123456", 7),
            ))
        }
        val upgraded = open(name)
        try {
            val tasks = upgraded.ownedTaskDao().getAll().sortedBy { it.id }
            assertEquals(listOf(listOf("Home"), listOf("Work late"), emptyList(), emptyList()), tasks.map { it.tags })
            assertEquals(listOf(0, 0, 0, 0), tasks.map { it.prioritySource })
            assertEquals(listOf("a", "b", "c", "d"), tasks.map { it.title })
            // Colour and hours stay under the keys they had.
            val stored = upgraded.tasteSettings()
            assertEquals("#123456", stored["listcolour:Home"])
            assertEquals("any", stored["list:Home"])
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun upgradingFromTwelveRecordsTheNamesAndKeepsEveryRow() = runBlocking {
        val name = "migration-12-14.db"
        older(name, 12, mapOf("a" to "Home", "b" to "Home", "c" to "Work", "d" to null)) {
            it.hourSettingDao().put(listOf(HourSettingEntity("list:Quiet", "any", 7)))
        }
        val upgraded = open(name)
        try {
            val rows = upgraded.hourSettingDao().getAll().associateBy { it.key }
            assertEquals(setOf("list:Quiet", "listcolour:Home", "listcolour:Quiet", "listcolour:Work"), rows.keys)
            assertEquals(1L, rows.getValue("listcolour:Home").changedAt)
            assertEquals(3, allTags(rows.mapValues { it.value.value }, emptyList()).map { it.colour }.distinct().size)
            assertEquals(listOf(listOf("Home"), listOf("Home"), listOf("Work"), emptyList()),
                upgraded.ownedTaskDao().getAll().sortedBy { it.id }.map { it.tags })
        } finally {
            upgraded.close()
            context.deleteDatabase(name)
        }
    }

    @Test
    fun aTagsSettingsReachItsTasksAndDeletingItOnlyUntags() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
        try {
            db.ownedTaskDao().insert(task("a").copy(tags = listOf("Home", "Chores"), estimateGuessed = true))
            applyTag(context, db, TagAction.Change("Home", newName = "House", priority = 1, minutes = 20))
            val changed = db.ownedTaskDao().getById("a")!!
            assertEquals(listOf("House", "Chores"), changed.tags)
            assertEquals(1, changed.priority)
            assertEquals(20 * 60_000L, changed.estimatedDurationMillis)
            applyTag(context, db, TagAction.Delete("House"))
            val left = db.ownedTaskDao().getById("a")!!
            assertEquals(listOf("Chores"), left.tags)
            assertEquals(0, left.priority)
        } finally {
            db.close()
        }
    }
}
