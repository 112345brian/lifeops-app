package com.lifeops.briefing.data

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
        claudeMillis = 1000, claudeWhy = "why", sheet = "sheet", tags = listOf("Home", "Work"), prioritySource = 2,
        hoursSpec = "mon 09:00-10:00", wholeBlock = true, dropIfMissed = true, notes = "n", location = "l",
        colour = "#123456", bufferBeforeMinutes = 5, bufferAfterMinutes = 6, placedAfter = "x", freshEachRepeat = true,
    )

    @Test
    fun theSharedFormHoldsTheWholeRow() = assertEquals(full, full.toSync().toEntity())

    @Test
    fun aSavedLineHoldsTheWholeRow() = assertEquals(full, decodeTask(full.toSync().encode())!!.toEntity())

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
