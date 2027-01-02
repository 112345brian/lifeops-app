package com.lifeops.briefing.ui

import com.lifeops.briefing.routines.RoutineLog
import androidx.room.Room
import com.lifeops.briefing.doneMillis
import com.lifeops.briefing.routines.routine
import com.lifeops.briefing.routines.saveRoutine
import com.lifeops.briefing.RoutineRemoval
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineEntity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class MoveDoneDayTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
        .allowMainThreadQueries().build()
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 28)
    private val now = LocalDateTime.parse("2026-12-28T12:00:00")
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @After
    fun close() = db.close()

    private fun weekly(endAfter: Int? = null) = runBlocking {
        db.saveRoutine(
            RoutineEntity("plants", "Plants", 1, 7, RoutineEntity.ANCHOR_SINCE_LAST, RoutineEntity.ON_DUE_NOTIFY,
                endAfter = endAfter),
            today,
        )
    }

    private fun done(text: String) = runBlocking { RoutineLog.record(db, "plants", false, at(text)) }
    private fun times() = runBlocking { db.doneMillis("plants") }
    private fun finished() = runBlocking { db.ownedTaskDao().getAll().filter { it.completed }.map { it.id } }
    private fun view() = runBlocking { RoutineLog.load(db, now).single { it.routine.id == "plants" } }
    private fun move(from: LocalDate, to: LocalDate) =
        runBlocking { RoutineLog.moveDay(db, "plants", from, to, at("2026-12-28T12:00:00")) }

    @Test
    fun `yesterday and back changes the one completion and what follows from it`() {
        weekly()
        done("2026-12-28T09:30:00")
        val instance = finished()
        assertEquals("Done today", view().summary(today).label)

        val moved = move(today, today.minusDays(1))!!
        assertEquals(listOf(at("2026-12-27T09:30:00")), times())
        // The same finished task, not a second completion.
        assertEquals(1, instance.size)
        assertEquals(instance, finished())
        assertEquals(setOf(today.minusDays(1)), view().doneDays)
        assertEquals("On track", view().summary(today).label)
        assertFalse(view().alreadyDone(today))

        move(today.minusDays(1), today)
        assertEquals(listOf(moved.from), times())
        assertTrue(view().alreadyDone(today))
    }

    @Test
    fun `an older day makes it due, and it can be moved again from there`() {
        weekly()
        done("2026-12-28T09:30:00")
        move(today, today.minusDays(10))
        assertTrue(view().status.due)
        move(today.minusDays(10), today.minusDays(2))
        assertEquals(listOf(at("2026-12-26T09:30:00")), times())
        assertFalse(view().status.due)
    }

    @Test
    fun `moving past an earlier completion leaves both, and the earlier one is then the last`() {
        weekly()
        done("2026-12-20T19:00:00")
        done("2026-12-28T09:30:00")
        move(today, today.minusDays(14))
        assertEquals(listOf(at("2026-12-14T09:30:00"), at("2026-12-20T19:00:00")), times())
        assertEquals(today.minusDays(8), view().doneDays.maxOrNull())
    }

    @Test
    fun `the day boundary, a future time and nothing to move`() {
        weekly()
        done("2026-12-27T23:59:00")
        assertNull(move(today, today.minusDays(1)))
        assertNull(move(today.minusDays(1), today.minusDays(1)))
        move(today.minusDays(1), today)
        // 23:59 has not come yet today.
        assertEquals(listOf(at("2026-12-28T12:00:00")), times())
    }

    @Test
    fun `the same move twice does nothing the second time`() {
        weekly()
        done("2026-12-28T09:30:00")
        runBlocking {
            assertTrue(RoutineLog.moveTo(db, "plants", at("2026-12-28T09:30:00"), at("2026-12-27T09:30:00")))
            assertFalse(RoutineLog.moveTo(db, "plants", at("2026-12-28T09:30:00"), at("2026-12-27T09:30:00")))
        }
        assertEquals(1, times().size)
    }

    @Test
    fun `an ending by count still counts a completion moved before the ending was set`() {
        weekly(endAfter = 1)
        done("2026-12-28T09:30:00")
        move(today, today.minusDays(1))
        val routine = runBlocking { db.routine("plants")!! }
        assertTrue(runBlocking { RoutineRemoval.countReached(db, routine) })
    }
}
