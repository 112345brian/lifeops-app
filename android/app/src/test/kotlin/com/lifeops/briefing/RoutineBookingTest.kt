package com.lifeops.briefing

import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.routines.saveRoutine
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** A routine's time is booked once: by its own task, unless something else books it. */
@RunWith(RobolectricTestRunner::class)
class RoutineBookingTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var db: LifeOpsDatabase
    private val now = LocalDateTime.of(2027, 1, 4, 12, 0)

    private val elsewhere = object : RoutineTaskCreator {
        override fun hasOpenTask(title: String, marker: String) = false
        override fun create(body: Map<String, Any?>) = Unit
    }

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private suspend fun tick(gymPlanned: Boolean = false, flowSavvy: RoutineTaskCreator? = null) =
        runRoutineOnDue(context, db, now, gymPlanned = gymPlanned, flowSavvy = flowSavvy)

    private suspend fun ownTime(id: String) =
        db.ownedTaskDao().getAll().single { it.id == "routine:$id" }.noOwnWork.not()

    private suspend fun save(id: String) = db.saveRoutine(
        RoutineEntity(id, id, 1, 7, RoutineEntity.ANCHOR_WINDOW, RoutineEntity.ON_DUE_SCHEDULE_TASK), now.toLocalDate(),
    )

    @Test fun theGymPlannerBooksGymInstead() = runBlocking {
        save("gym")
        save("car")
        tick(gymPlanned = true)
        assertFalse(ownTime("gym"))
        assertTrue(ownTime("car"))
        tick()
        assertTrue(ownTime("gym"))
    }

    @Test fun aTaskSentToFlowSavvyIsBookedThereOnly() = runBlocking {
        save("car")
        tick(flowSavvy = elsewhere)
        assertFalse(ownTime("car"))
        tick()
        assertTrue(ownTime("car"))
    }
}
