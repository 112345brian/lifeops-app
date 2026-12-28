package com.lifeops.briefing

import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.SnapshotEvent
import com.lifeops.briefing.data.SnapshotRule
import com.lifeops.briefing.sync.CompletionMove
import com.lifeops.briefing.sync.moveOf
import com.lifeops.briefing.sync.withMoves
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class CompletionDayTest {
    private val zone = ZoneId.of("America/New_York")
    private val today = LocalDate.of(2026, 12, 28)
    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `days are named from today back`() {
        assertEquals("Done today", doneText(today, today))
        assertEquals("Done yesterday", doneText(today.minusDays(1), today))
        assertEquals("Done Tue", doneText(today.minusDays(6), today))
        assertEquals("Done 21 Dec", doneText(today.minusDays(7), today))
        assertEquals("Done 28 Dec 2025", doneText(today.minusYears(1), today))
    }

    @Test
    fun `the picker starts today, has no later day and reaches an old completion`() {
        val days = pickerDays(today, today)
        assertEquals(today, days.first())
        assertEquals(today.minusDays(EARLIER_DAYS), days.last())
        assertEquals(today.minusDays(200), pickerDays(today.minusDays(200), today).last())
    }

    @Test
    fun `a move keeps the time of day and never lands after now`() {
        val late = at("2026-12-27T23:59:00")
        assertEquals(at("2026-12-26T23:59:00"), movedMillis(late, today.minusDays(2), at("2026-12-28T10:00:00"), zone))
        // 23:59 moved to today at 10:00 would be in the future.
        assertEquals(at("2026-12-28T10:00:00"), movedMillis(late, today, at("2026-12-28T10:00:00"), zone))
        // Across the clocks going forward, the wall time stays.
        assertEquals(at("2027-03-13T09:00:00"), movedMillis(at("2027-03-14T09:00:00"), LocalDate.of(2027, 3, 13), at("2027-03-20T00:00:00"), zone))
    }

    private fun snapshot(vararg done: Long) = PhoneSnapshot(
        exportedAtEpochMillis = at("2026-12-28T08:00:00"), briefing = BriefingState.empty(),
        nextTasks = NextTasksState(tasks = emptyList()), routines = emptyList(),
        history = done.map { SnapshotEvent("partner", it) }, rules = mapOf("partner" to SnapshotRule(false, false)),
    )

    @Test
    fun `the computer's move shows until the phone's copy is newer`() {
        val now = at("2026-12-28T12:00:00")
        val before = snapshot(at("2026-12-20T19:00:00"), at("2026-12-28T07:00:00"))
        val move = before.moveOf("partner", today, today.minusDays(1), now, zone)!!
        val after = before.withMoves(listOf(move, move))
        assertEquals(listOf(before.history[0].timestampEpochMillis, at("2026-12-27T07:00:00")), after.history.map { it.timestampEpochMillis })
        assertEquals(emptyMap<String, SnapshotRule>(), after.rules)
        // Back again, on top of the first move.
        val back = after.moveOf("partner", today.minusDays(1), today, now + 1, zone)!!
        assertEquals(before.history, before.withMoves(listOf(move, back)).history)
        // A newer snapshot is taken as it is.
        val newer = before.copy(exportedAtEpochMillis = now + 10)
        assertEquals(newer, newer.withMoves(listOf(move)))
        assertNull(before.moveOf("partner", today.minusDays(3), today, now, zone))
        assertNull(before.moveOf("partner", today, today, now, zone))
    }

    @Test
    fun `a move reads back, and a broken line does not`() {
        val move = CompletionMove.new("partner", 5, 3, at = 10)
        assertEquals(move, CompletionMove.parse(move.toLine()))
        for (line in listOf("", "x", "{}", """{"v":"moved","id":"a","t":1,"routine":"p","from":5,"to":9}""")) {
            assertNull(line, CompletionMove.parse(line))
        }
    }
}
