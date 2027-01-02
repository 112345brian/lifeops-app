package com.lifeops.briefing

import android.app.Application
import android.content.Context
import androidx.room.Room
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.routines.RoutineLog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UnskipTest {
    private lateinit var db: LifeOpsDatabase
    private val now = LocalDateTime.of(2027, 1, 6, 12, 0)

    @Before fun open() {
        val context: Context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, LifeOpsDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun close() = db.close()

    private fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private suspend fun gym() = RoutineLog.load(db, now).first { it.routine.id == "gym" }

    @Test fun unskippingTakesBackEverySkipStillInForceAndNothingElse() = runBlocking {
        RoutineLog.load(db, now)
        RoutineLog.record(db, "gym", skipped = false, atEpochMillis = millis(now.minusDays(30)))
        RoutineLog.record(db, "gym", skipped = true, atEpochMillis = millis(now.minusHours(2)))
        RoutineLog.record(db, "gym", skipped = true, atEpochMillis = millis(now.minusHours(1)))
        assertTrue(gym().skipped)

        RoutineLog.unskip(db, "gym", now)

        assertFalse(gym().skipped)
        assertTrue(db.doneMillis("gym").size == 1)
        assertTrue(db.skipCount("gym") == 0)
    }

    @Test fun unskippingARoutineThatWasNeverSkippedDoesNothing() = runBlocking {
        RoutineLog.load(db, now)
        RoutineLog.unskip(db, "gym", now)
        assertFalse(gym().skipped)
    }
}
