package com.lifeops.briefing.data

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OwnedTaskRepositoryTest {
    private lateinit var db: LifeOpsDatabase
    private lateinit var repository: OwnedTaskRepository

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()
        repository = OwnedTaskRepository(db)
    }
    @After fun close() { db.close() }

    @Test fun nativeTaskRemainsIndependentOfCache() = runBlocking {
        val a = repository.create("  Report  ", 60_000, 0, 300_000, 3)
        val b = repository.create("Report", 60_000, 0)
        assertNotEquals(a.id, b.id)
        assertEquals("Report", db.ownedTaskDao().getById(a.id)?.title)
        assertEquals(60_000L, a.remainingDurationMillis)
        assertTrue(db.taskCacheDao().getAll().isEmpty())
    }

    @Test fun progressKeepsOverrunsAndNeverCompletes() = runBlocking {
        val a = repository.create("Report", 60_000, 0)
        assertEquals(40_000L, repository.recordProgress(a.id, 20_000).remainingDurationMillis)
        val over = repository.recordProgress(a.id, 100_000)
        assertFalse(over.completed)
        assertEquals(120_000L, over.spentDurationMillis)
        // Still open and never negative.
        assertEquals(60_000L, over.remainingDurationMillis)
        assertEquals(listOf(a.id), db.ownedTaskDao().getOutstanding().map { it.id })
        repository.setCompleted(a.id, true)
        val reopened = repository.setCompleted(a.id, false)
        assertEquals(120_000L, reopened.spentDurationMillis)
        assertEquals(listOf(a.id), db.ownedTaskDao().getOutstanding().map { it.id })
    }

    @Test fun completeDoesNotInventElapsedEffort() = runBlocking {
        val a = repository.create("Report", 60_000, 0)
        val done = repository.setCompleted(a.id, true)
        assertEquals(0L, done.completedDurationMillis)
        assertEquals(0L, done.remainingDurationMillis)
        assertTrue(db.ownedTaskDao().getOutstanding().isEmpty())
    }

    @Test fun constraintsSurvivePersistence() = runBlocking {
        val task = OwnedTaskEntity("local:constraints", "Task", 60_000,
            earliestStartEpochMillis = 0, dependenciesJson = "[\"other\"]",
            pinnedBlocksJson = "[{\"start\":0,\"end\":60000}]", recurrenceJson = "{\"weekly\":true}")
        db.ownedTaskDao().insert(task)
        assertEquals(task, db.ownedTaskDao().getById(task.id))
    }

    @Test fun migrationFromV3PreservesExistingCacheAndValidatesNewTable() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val name = "owned-task-migration-test.db"
        context.deleteDatabase(name)
        val before = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name).allowMainThreadQueries().build()
        before.taskCacheDao().insert(TaskCacheEntity("keep", "Keep this"))
        before.close()
        // Reconstitute v3: v4 is additive, so dropping its table leaves the v3
        // tables unchanged. Opening Room then executes and validates 3 -> 4.
        SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("DROP TABLE owned_tasks")
            routinesBeforeSeven(it)
            it.version = 3
        }
        val after = Room.databaseBuilder(context, LifeOpsDatabase::class.java, name)
            .allowMainThreadQueries().addMigrations(LifeOpsDatabase.MIGRATION_3_4, LifeOpsDatabase.MIGRATION_4_5, LifeOpsDatabase.MIGRATION_5_6, LifeOpsDatabase.MIGRATION_6_7,
                LifeOpsDatabase.MIGRATION_7_8, LifeOpsDatabase.MIGRATION_8_9,
                LifeOpsDatabase.MIGRATION_9_10).build()
        try {
            assertEquals("Keep this", after.taskCacheDao().getById("keep")?.title)
            assertTrue(after.ownedTaskDao().getAll().isEmpty())
            after.ownedTaskDao().insert(OwnedTaskEntity("new", "New", 60_000, earliestStartEpochMillis = 0))
            assertEquals("New", after.ownedTaskDao().getById("new")?.title)
        } finally {
            after.close()
            context.deleteDatabase(name)
        }
    }
}
