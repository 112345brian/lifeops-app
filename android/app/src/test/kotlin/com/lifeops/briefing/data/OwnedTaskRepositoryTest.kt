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

    @Test fun repeatedImportPreservesLocalEditsAndSource() = runBlocking {
        val cached = TaskCacheEntity("remote", "Original", dueAtEpochMillis = 300_000, sourceJson = "{\"custom\":true}")
        db.taskCacheDao().insert(cached)
        val candidate = ReviewedCacheTask("remote", 60_000, 0)
        assertEquals(ImportResult(1, 0), repository.importReviewedCache(listOf(candidate)))
        val imported = db.ownedTaskDao().getById("flowsavvy:remote")!!
        db.ownedTaskDao().update(imported.copy(title = "Local edit", completedDurationMillis = 10_000))
        db.taskCacheDao().upsert(cached.copy(title = "Remote changed"))
        assertEquals(ImportResult(0, 1), repository.importReviewedCache(listOf(candidate)))
        val retained = db.ownedTaskDao().getById(imported.id)!!
        assertEquals("Local edit", retained.title)
        assertEquals(10_000L, retained.completedDurationMillis)
        assertEquals(cached.sourceJson, retained.sourceJson)
        assertEquals("remote", retained.sourceId)
        assertEquals(300_000L, retained.deadlineEpochMillis)
    }

    @Test fun invalidImportBatchDoesNotPartiallyInsert() = runBlocking {
        db.taskCacheDao().insert(TaskCacheEntity("exists", "Task"))
        try {
            repository.importReviewedCache(listOf(ReviewedCacheTask("exists", 60_000, 0), ReviewedCacheTask("missing", 60_000, 0)))
            fail("Missing cache row must fail")
        } catch (_: IllegalArgumentException) { }
        assertTrue(db.ownedTaskDao().getAll().isEmpty())
    }

    @Test fun constraintsSurvivePersistence() = runBlocking {
        val task = OwnedTaskEntity("local:constraints", "Task", 60_000,
            earliestStartEpochMillis = 0, dependenciesJson = "[\"other\"]",
            pinnedBlocksJson = "[{\"start\":0,\"end\":60000}]", recurrenceJson = "{\"weekly\":true}")
        db.ownedTaskDao().insert(task)
        assertEquals(task, db.ownedTaskDao().getById(task.id))
    }

    @Test fun planningUsesRemainingEffortAndCompletedPrerequisites() {
        val task = OwnedTaskEntity("task", "Task", 120_000, completedDurationMillis = 60_000,
            earliestStartEpochMillis = 10_000, deadlineEpochMillis = 500_000,
            dependenciesJson = "[\"done\",\"pending\"]",
            pinnedBlocksJson = "[{\"startEpochMillis\":10000,\"endEpochMillis\":70000}]")
        val planned = task.toPlanningTask(setOf("done"))!!
        assertEquals(60_000L, planned.remaining.toMillis())
        assertEquals(setOf("pending"), planned.dependencies)
        assertEquals(10_000L, planned.pinned.single().start.toEpochMilli())
        assertNull(task.copy(completed = true).toPlanningTask())
    }

    @Test fun planningRefusesUnsupportedRecurrenceAndMalformedConstraints() {
        val task = OwnedTaskEntity("task", "Task", 60_000, earliestStartEpochMillis = 0)
        for (invalid in listOf(task.copy(recurrenceJson = "{}"), task.copy(dependenciesJson = "[123]"),
            task.copy(pinnedBlocksJson = "[{\"start\":0,\"end\":60000}]"))) {
            try {
                invalid.toPlanningTask()
                fail("Unsupported constraints must be surfaced")
            } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun overdueTaskKeepsDeadlineForPlannerConflictReporting() = runBlocking {
        val task = repository.create("Overdue", 60_000, 500_000, 100_000)
        assertEquals(100_000L, task.toPlanningTask()!!.deadline!!.toEpochMilli())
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
            .allowMainThreadQueries().addMigrations(LifeOpsDatabase.MIGRATION_3_4, LifeOpsDatabase.MIGRATION_4_5, LifeOpsDatabase.MIGRATION_5_6, LifeOpsDatabase.MIGRATION_6_7).build()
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
