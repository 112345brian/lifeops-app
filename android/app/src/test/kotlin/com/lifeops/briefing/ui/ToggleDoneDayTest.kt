package com.lifeops.briefing.ui

import androidx.room.Room
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.routines.RoutineLog
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ToggleDoneDayTest {
    private val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), LifeOpsDatabase::class.java)
        .allowMainThreadQueries().build()
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.of(2026, 12, 28)
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private val now = at("2026-12-28T12:00:00")

    @After
    fun close() = db.close()

    private fun times() = runBlocking { db.historyEventDao().getForDomain("gym").map { it.timestampEpochMillis }.sorted() }
    private fun set(day: LocalDate, done: Boolean) = runBlocking { RoutineLog.setDay(db, "gym", day, done, now = now) }

    @Test
    fun `a past day is ticked once, unticked, and the untick can be undone`() {
        set(today.minusDays(2), true)
        assertEquals(listOf(at("2026-12-26T12:00:00")), times())
        assertNull(set(today.minusDays(2), true))

        val change = set(today.minusDays(2), false)!!
        assertEquals(emptyList<Long>(), times())
        assertNull(set(today.minusDays(2), false))

        runBlocking { RoutineLog.undoDay(db, change) }
        assertEquals(listOf(at("2026-12-26T12:00:00")), times())
    }

    @Test
    fun `unticking a day removes all its completions and no other day's`() {
        runBlocking {
            listOf("2026-12-27T08:00:00", "2026-12-28T08:00:00", "2026-12-28T09:00:00")
                .forEach { RoutineLog.record(db, "gym", false, at(it)) }
        }
        set(today, false)
        assertEquals(listOf(at("2026-12-27T08:00:00")), times())
    }

    @Test
    fun `today is ticked at the present time, and undo takes it back`() {
        val change = set(today, true)!!
        assertEquals(listOf(now), times())
        runBlocking { RoutineLog.undoDay(db, change) }
        assertEquals(emptyList<Long>(), times())
    }
}
