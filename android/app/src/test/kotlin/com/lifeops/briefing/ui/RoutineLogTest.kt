package com.lifeops.briefing.ui

import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoutineLogTest {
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
            db.historyEventDao().deleteById(skip)
            assertFalse(view().skipped)

            val done = RoutineLog.record(db, id, skipped = false)
            assertEquals(1, view().doneDays.size)
            db.historyEventDao().deleteById(done)
            assertEquals(before, view())
        } finally {
            db.close()
        }
    }
}
