package com.lifeops.briefing.scheduling

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class HoursPaintTest {
    private fun at(hour: Int, minute: Int = 0) = (hour * 60 + minute).toFloat()

    private fun drag(before: String, from: Float, to: Float, reach: Float = 20f): String {
        val ranges = parseRanges(before)
        return rangesText(dragged(ranges, grabAt(ranges, from, reach), to))
    }

    @Test
    fun `a drag lands on a quarter hour within the day`() {
        assertEquals(555, snapMinute(at(9, 12)))
        assertEquals(540, snapMinute(at(9, 7)))
        assertEquals(0, snapMinute(-40f))
        assertEquals(DAY_MINUTES, snapMinute(1500f))
    }

    @Test
    fun `a drag on an empty day makes a range, either way round`() {
        assertEquals("09:00-12:00", drag("", at(9, 2), at(11, 55)))
        assertEquals("09:00-12:00", drag("", at(12), at(9)))
    }

    @Test
    fun `a drag that does not leave its quarter hour makes nothing`() {
        assertEquals("", drag("", at(9), at(9, 6)))
    }

    @Test
    fun `a second drag adds a second range`() {
        assertEquals("09:00-12:00, 14:00-15:00", drag("09:00-12:00", at(14), at(15)))
    }

    @Test
    fun `ranges drawn into each other are one`() {
        assertEquals("09:00-15:00", drag("09:00-12:00, 14:00-15:00", at(11), at(14), reach = 5f))
    }

    @Test
    fun `a drag from an edge resizes that edge`() {
        assertEquals("09:00-19:00", drag("09:00-17:00", at(17, 10), at(19)))
        assertEquals("09:00-13:00", drag("09:00-17:00", at(17), at(13)))
        assertEquals("07:30-17:00", drag("09:00-17:00", at(8, 50), at(7, 30)))
    }

    @Test
    fun `a resized range keeps a quarter hour`() {
        assertEquals("09:00-09:15", drag("09:00-17:00", at(17), at(3)))
        assertEquals("16:45-17:00", drag("09:00-17:00", at(9), at(23)))
    }

    @Test
    fun `the nearer edge of a short range is taken`() {
        val ranges = parseRanges("09:00-09:30")
        assertEquals(Grab.Start(ranges.single()), grabAt(ranges, at(9, 5), 60f))
        assertEquals(Grab.End(ranges.single()), grabAt(ranges, at(9, 25), 60f))
    }

    @Test
    fun `midnight ends a day`() {
        assertEquals("22:00-00:00", drag("", at(22), at(24)))
        assertEquals("21:00-00:00", drag("22:00-00:00", at(22), at(21)))
        assertEquals("22:00-23:00", drag("22:00-00:00", at(24), at(23)))
        // The whole day is kept the way the same start and end always has been.
        assertEquals("00:00-23:59", drag("", 0f, at(24)))
    }

    @Test
    fun `an overnight range stays overnight when its start moves`() {
        assertEquals("21:00-02:00", drag("22:00-02:00", at(22), at(21)))
        assertEquals("02:15-02:00", drag("22:00-02:00", at(22), at(1)))
        // Its end is on the next day, so there is none to take hold of here.
        val ranges = parseRanges("22:00-02:00")
        assertEquals(Grab.Paint(at(2).toInt()), grabAt(ranges, at(2), 20f))
    }

    @Test
    fun `the range being made is the one said`() {
        val ranges = parseRanges("09:00-10:00")
        val grab = grabAt(ranges, at(14), 20f)
        assertEquals(parseRanges("14:00-15:00").single(), touched(dragged(ranges, grab, at(15)), grab))
    }

    private val set = hourSets(nameChange("w", "Work") + weekChange("w", "weekdays 09:00-17:00") +
        dateChange("w", LocalDate.parse("2027-01-11"), "off")).byId("w")!!

    @Test
    fun `a draft shows on the set and only its differences are saved`() {
        val draft = daysChange("w", setOf(DayOfWeek.MONDAY, DayOfWeek.SATURDAY), parseRanges("09:00-17:00")) +
            mapOf("set:w:name" to "Office", "set:other:day:1" to "")
        assertEquals("Office", set.withDraft(draft).name)
        assertEquals(parseRanges("09:00-17:00"), set.withDraft(draft).week[DayOfWeek.SATURDAY])
        assertEquals(mapOf("set:w:day:6" to "09:00-17:00", "set:w:name" to "Office"), set.unsaved(draft))
        assertEquals(mapOf("set:other:day:1" to ""), withoutSet(draft, "w"))
    }

    @Test
    fun `a blank name is never saved, since it would delete the set`() {
        for (typed in listOf("", "  ", ",")) {
            val draft = mapOf("set:w:name" to typed)
            assertEquals(emptyMap<String, String>(), set.unsaved(draft))
        }
        assertEquals(mapOf("set:w:name" to ""), set.pruned(mapOf("set:w:name" to "")))
    }

    @Test
    fun `dates are drafted too`() {
        val held = LocalDate.parse("2027-01-11")
        val new = LocalDate.parse("2027-02-01")
        val draft = dateChange("w", held, null) + dateChange("w", new, "off")
        assertEquals(setOf(new), set.withDraft(draft).dates.keys)
        assertEquals(draft, set.unsaved(draft))
        assertEquals(emptyMap<String, String>(), set.unsaved(dateChange("w", held, "off") + dateChange("w", new, null)))
    }

    @Test
    fun `what has been stored is no longer held`() {
        val draft = daysChange("w", setOf(DayOfWeek.MONDAY), parseRanges("09:00-17:00")) + mapOf("set:x:day:1" to "")
        assertEquals(mapOf("set:x:day:1" to ""), set.pruned(draft))
    }
}
