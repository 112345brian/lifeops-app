package com.lifeops.briefing.ui

import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.RoutineEntity
import org.junit.Assert.assertThrows
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.routines.allHistory
import com.lifeops.briefing.routines.saveRoutine
import com.lifeops.briefing.withLocalTasks

@RunWith(RobolectricTestRunner::class)
class RoutineLogTest {
    private val hours = com.lifeops.briefing.scheduling.WorkHours(java.time.Duration.ofHours(3))

    private fun inMemory() = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
        .allowMainThreadQueries().build()

    private fun custom(id: String) = RoutineEntity(id, id, 1, 14, RoutineEntity.ANCHOR_SINCE_LAST, RoutineEntity.ON_DUE_NOTIFY)

    @Test
    fun `deleting a routine keeps its history and refuses a built-in`() = runBlocking {
        val db = inMemory()
        try {
            db.saveRoutine(custom("plants"))
            RoutineLog.load(db)
            RoutineLog.record(db, "plants", skipped = false)
            RoutineLog.delete(db, "plants")
            assertTrue(RoutineLog.load(db).none { it.routine.id == "plants" })
            assertEquals(1, db.allHistory().count { it.domain == "plants" })
            for (builtIn in listOf("gym", "partner", "friends", "meal")) {
                assertFalse(RoutineLog.canDelete(builtIn))
                assertThrows(IllegalArgumentException::class.java) { runBlocking { RoutineLog.delete(db, builtIn) } }
            }
            assertEquals(4, RoutineLog.load(db).size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `a reload keeps rows where they are`() = runBlocking {
        val db = inMemory()
        try {
            val shown = RoutineLog.load(db)
            RoutineLog.record(db, shown.first().routine.id, skipped = false)
            db.saveRoutine(custom("aaa"))
            val fresh = RoutineLog.load(db)
            assertEquals(shown.map { it.routine.id } + "aaa", keepOrder(shown, fresh).map { it.routine.id })
            assertEquals(fresh, keepOrder(emptyList(), fresh))
        } finally {
            db.close()
        }
    }

    @Test
    fun `local tasks join the board once`() {
        fun task(id: String, priority: Int = 0, done: Boolean = false, source: String? = null) = OwnedTaskEntity(
            id = id, title = id, estimatedDurationMillis = 60_000, earliestStartEpochMillis = 0,
            priority = priority, completed = done, sourceProvider = source?.let { "flowsavvy" }, sourceId = source,
        )
        val remote = NextTasksState(tasks = listOf(NextTask("7", "Remote", null)))
        val owned = listOf(task("local:a"), task("local:b", priority = 2), task("local:done", done = true),
            task("flowsavvy:7", source = "7"), task("flowsavvy:8", source = "8"))
        // The phone copy takes the place of its FlowSavvy original.
        assertEquals(listOf("flowsavvy:7", "local:b", "flowsavvy:8", "local:a"), withLocalTasks(remote, owned, hours).tasks.map { it.id })
        assertEquals(emptyList<NextTask>(), withLocalTasks(remote, listOf(task("flowsavvy:7", done = true, source = "7")), hours).tasks)
        assertEquals(remote, withLocalTasks(remote, emptyList(), hours))
    }

    @Test
    fun `done and skip change what a routine shows, and undo puts it back`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val id = RoutineLog.load(db).first().routine.id
            suspend fun view() = RoutineLog.load(db).first { it.routine.id == id }
            val before = view()

            val skip = RoutineLog.record(db, id, skipped = true)
            assertTrue(view().skipped)
            assertEquals(before.status, view().status)
            RoutineLog.undo(db, id, skip)
            assertFalse(view().skipped)

            val done = RoutineLog.record(db, id, skipped = false)
            assertEquals(1, view().doneDays.size)
            RoutineLog.undo(db, id, done)
            assertEquals(before, view())
        } finally {
            db.close()
        }
    }
}
