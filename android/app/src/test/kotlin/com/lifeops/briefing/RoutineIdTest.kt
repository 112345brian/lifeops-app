package com.lifeops.briefing

import android.app.Application
import androidx.room.Room
import com.lifeops.briefing.data.HistoryEventEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.routines.saveRoutine
import com.lifeops.briefing.ui.newRoutineId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A new routine's id comes from its title and never takes over another's history. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RoutineIdTest {
    private lateinit var db: LifeOpsDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun id(title: String) = runBlocking { newRoutineId(db, title) }

    private fun routine(id: String) = runBlocking {
        db.saveRoutine(RoutineEntity(id, id, 1, 7, RoutineEntity.ANCHOR_WINDOW, RoutineEntity.ON_DUE_NOTIFY))
    }

    private fun history(domain: String) = runBlocking {
        db.historyEventDao().insert(
            HistoryEventEntity(domain = domain, timestampEpochMillis = 1, eventType = HistoryEventEntity.EVENT_COMPLETED),
        )
    }

    @Test
    fun `the title becomes the id`() {
        assertEquals("water-plants", id("  Water   plants! "))
        assertEquals("über-öl", id("Über Öl"))
        assertEquals("gym-skip", id("gym_skip"))
        assertEquals("routine", id("✨"))
        assertEquals("routine", id("   "))
        assertEquals("a".repeat(40), id("a".repeat(100)))
    }

    @Test
    fun `an id in use, left in history or built in is passed over`() {
        routine("laundry")
        routine("laundry-2")
        assertEquals("laundry-3", id("Laundry"))
        history("dishes")
        history("mop_skip")
        assertEquals("dishes-2", id("Dishes"))
        assertEquals("mop-2", id("Mop"))
        assertEquals("gym-2", id("Gym"))
    }
}
