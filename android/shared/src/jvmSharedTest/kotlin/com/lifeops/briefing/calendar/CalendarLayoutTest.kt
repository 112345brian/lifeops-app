package com.lifeops.briefing.calendar

import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.SyncTask
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class CalendarLayoutTest {
    private val zone = ZoneOffset.UTC
    private val day = LocalDate.parse("2026-12-28")

    private fun at(time: String, d: Int = 28) = Instant.parse("2026-12-${d}T$time:00Z")
    private fun item(key: String, from: Instant, to: Instant, allDay: Boolean = false) =
        CalItem(key, key, TimeSpan(from, to), allDay)

    private fun placed(vararg items: CalItem) =
        dayLayout(items.toList(), day, zone).associate { it.item.key to Triple(it.column, it.columns, it.span) }

    @Test
    fun `overlapping items share the width`() {
        val result = placed(
            item("a", at("09:00"), at("11:00")),
            item("b", at("10:00"), at("12:00")),
            item("c", at("13:00"), at("14:00")),
        )
        assertEquals(Triple(0, 2, 1), result["a"])
        assertEquals(Triple(1, 2, 1), result["b"])
        assertEquals(Triple(0, 1, 1), result["c"])
    }

    @Test
    fun `an item widens into free columns beside it`() {
        val result = placed(
            item("long", at("09:00"), at("17:00")),
            item("x", at("09:00"), at("10:00")),
            item("y", at("09:00"), at("10:00")),
            item("later", at("11:00"), at("12:00")),
        )
        assertEquals(Triple(0, 3, 1), result["long"])
        assertEquals(Triple(1, 3, 2), result["later"])
    }

    @Test
    fun `items that only touch do not share`() {
        val result = placed(item("a", at("09:00"), at("10:00")), item("b", at("10:00"), at("11:00")))
        assertEquals(Triple(0, 1, 1), result["b"])
    }

    @Test
    fun `past midnight is cut at the day's edge, and short items are drawn tall enough`() {
        val result = dayLayout(
            listOf(item("night", at("23:00", 27), at("01:00")), item("blip", at("23:59"), at("00:00", 29))), day, zone,
        )
        assertEquals(listOf(0 to 60, 1425 to 1440), result.map { it.start to it.end })
        assertEquals(true, result.first().fromBefore)
    }

    @Test
    fun `clocks going back do not turn a block inside out`() {
        val newYork = ZoneId.of("America/New_York")
        val item = item("x", Instant.parse("2027-11-07T05:30:00Z"), Instant.parse("2027-11-07T06:10:00Z"))
        val placed = dayLayout(listOf(item), LocalDate.parse("2027-11-07"), newYork).single()
        assertEquals(90 to 105, placed.start to placed.end)
    }

    @Test
    fun `all day bars stack across the days shown`() {
        val days = shownDays(CalView.THREE_DAYS, day)
        val bars = allDayBars(
            listOf(
                item("trip", at("00:00"), at("00:00", 30), allDay = true),
                item("holiday", at("00:00", 29), at("00:00", 30), allDay = true),
                item("after", at("00:00", 30), at("00:00", 31), allDay = true),
                item("meeting", at("09:00"), at("10:00")),
            ),
            days, zone,
        )
        assertEquals(
            listOf(listOf("trip", 0, 1, 0), listOf("holiday", 1, 1, 1), listOf("after", 2, 2, 0)),
            bars.map { listOf(it.item.key, it.first, it.last, it.row) },
        )
    }

    @Test
    fun `a week starts on its first day and arrows move a week there`() {
        assertEquals(LocalDate.parse("2026-12-27"), shownDays(CalView.WEEK, day, DayOfWeek.SUNDAY).first())
        assertEquals(day.plusDays(7), moveAnchor(CalView.WEEK, day, forward = true))
        assertEquals(day.minusDays(1), moveAnchor(CalView.SEVEN_DAYS, day, forward = false))
        assertEquals(day.plusDays(7), moveAnchor(CalView.DAY, day, forward = true, far = true))
        assertEquals(day.minusDays(4), moveAnchor(CalView.FOUR_DAYS, day, forward = false, far = true))
    }

    @Test
    fun `moving snaps to quarter hours and keeps the length`() {
        val span = TimeSpan(at("09:05"), at("10:05"))
        assertEquals(TimeSpan(at("10:00", 29), at("11:00", 29)), moved(span, 1, 50, zone))
        assertEquals(TimeSpan(at("00:00"), at("01:00")), moved(span, 0, -2000, zone))
    }

    @Test
    fun `resizing snaps and never goes under a quarter hour`() {
        val span = TimeSpan(at("09:00"), at("10:00"))
        assertEquals(TimeSpan(at("09:00"), at("10:30")), resized(span, 28, zone))
        assertEquals(TimeSpan(at("09:00"), at("09:15")), resized(span, -300, zone))
    }

    @Test
    fun `a tap makes an hour, a drag its own length`() {
        assertEquals(TimeSpan(at("09:00"), at("10:00")), drawn(day, 547, 547, zone))
        assertEquals(TimeSpan(at("09:00"), at("10:45")), drawn(day, 637, 547, zone))
    }

    private val task = SyncTask("t", "t", 3_600_000, earliestStartEpochMillis = 0)
    private val block = CalItem("a:t:1", "t", TimeSpan(at("10:00", 29), at("11:00", 29)), task = task)
    private val now = at("08:00")

    private fun choices(to: TimeSpan, item: CalItem = block) = dropOptions(item, to, now, zone).map { it.choice }

    @Test
    fun `what a drop offers depends on where it lands`() {
        assertEquals(listOf(Choice.POSTPONE_TIME, Choice.LOCK), choices(TimeSpan(at("14:00", 29), at("15:00", 29))))
        assertEquals(listOf(Choice.POSTPONE_DATE, Choice.LOCK), choices(TimeSpan(at("10:00", 30), at("11:00", 30))))
        assertEquals(listOf(Choice.BY_DATE, Choice.LOCK), choices(TimeSpan(at("10:00"), at("11:00"))))
        assertEquals(listOf(Choice.LOCK), choices(TimeSpan(at("09:00", 29), at("10:00", 29))))
        assertEquals(listOf(Choice.LOCK), choices(TimeSpan(at("07:00"), at("08:00"))))
        assertEquals(listOf(Choice.DURATION, Choice.LOCK), choices(TimeSpan(at("10:00", 29), at("12:00", 29))))
        assertEquals(listOf(Choice.MOVE), choices(TimeSpan(at("14:00", 29), at("15:00", 29)), block.copy(pinned = true)))
        assertEquals(emptyList<Choice>(), choices(block.span))
        assertEquals(emptyList<Choice>(), choices(TimeSpan(at("14:00", 29), at("15:00", 29)), block.copy(preview = true)))
    }

    @Test
    fun `each choice changes the task its own way`() {
        val to = TimeSpan(at("14:00", 29), at("15:00", 29))
        assertEquals(at("14:00", 29).toEpochMilli(), dropped(task, block, to, Choice.POSTPONE_TIME, zone).earliestStartEpochMillis)
        assertEquals(at("00:00", 29).toEpochMilli(), dropped(task, block, to, Choice.POSTPONE_DATE, zone).earliestStartEpochMillis)
        assertEquals(listOf(to), dropped(task, block, to, Choice.LOCK, zone).pinned)
        val earlier = TimeSpan(at("10:00"), at("11:00"))
        assertEquals(at("23:59").toEpochMilli(), dropped(task, block, earlier, Choice.BY_DATE, zone).deadlineEpochMillis)
        val longer = TimeSpan(at("10:00", 29), at("12:00", 29))
        assertEquals(7_200_000, dropped(task, block, longer, Choice.DURATION, zone).estimatedDurationMillis)
    }

    @Test
    fun `moving a locked block replaces only that time`() {
        val other = TimeSpan(at("15:00"), at("16:00"))
        val locked = task.copy(pinnedBlocksJson = encodePins(listOf(block.span, other)))
        val to = TimeSpan(at("12:00", 29), at("13:00", 29))
        assertEquals(listOf(other, to), dropped(locked, block.copy(pinned = true), to, Choice.MOVE, zone).pinned)
    }

    @Test
    fun `ticking off keeps the time on the calendar unless one is locked already`() {
        val ticked = keptWhereDone(task, block.span)
        assertEquals(listOf(block.span), ticked.copy(completed = true).pinned)
        // Opened again, it finds its own time.
        assertEquals(emptyList<TimeSpan>(), ticked.pinned)
        val locked = locked(task, block.span)
        assertEquals(locked, keptWhereDone(locked, TimeSpan(at("14:00"), at("15:00"))))
        assertEquals(emptyList<TimeSpan>(), unlocked(locked).pinned)
    }

    @Test
    fun `hidden lists and calendars are left out, finished tasks on request`() {
        val done = block.copy(key = "done", done = true)
        val event = CalItem("e", "e", block.span, event = CalEvent("1", 7, "e", block.span))
        val items = listOf(block, done, event)
        assertEquals(items, visible(items, CalFilter()))
        assertEquals(listOf(block, event), visible(items, CalFilter(showDone = false)))
        assertEquals(listOf(event), visible(items, CalFilter(tags = setOf(""))))
        assertEquals(listOf(block, done), visible(items, CalFilter(calendars = setOf(7))))
    }
}
