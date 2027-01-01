package com.lifeops.briefing

import com.lifeops.briefing.scheduling.HourSets
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class SuggestionsTest : PlatformTest() {
    private val zone = ZoneOffset.UTC
    /** A Monday. */
    private val now = LocalDateTime.parse("2027-01-04T09:00")

    private fun task(title: String, list: String? = null, place: String? = null, due: String? = null) = PastTask(
        title, null, 1, 0, completed = false, tags = listOfNotNull(list), location = place,
        deadlineMillis = due?.let { LocalDateTime.parse(it).toInstant(zone).toEpochMilli() },
    )

    private fun offers(title: String, past: List<PastTask> = emptyList(), minutes: Long = 30, filled: Filled = Filled()) =
        suggestDetails(title, past, minutes, filled, HourSets(), now, zone).associate { it.field to it.value }

    @Test
    fun `nothing is offered without evidence`() {
        listOf("call mom", "", "  ", "\u0000", "by the way", "due diligence").forEach {
            assertEquals(it, emptyMap<Field, String>(), offers(it))
        }
    }

    @Test
    fun `list and place come from similar tasks that mostly agree`() {
        val past = listOf(task("calculus homework", "Course", "Library"), task("calculus homework", "Course"))
        assertEquals(mapOf(Field.TAG to "Course"), offers("calculus homework", past))
        assertEquals(
            mapOf(Field.PLACE to "Luigi's"),
            offers("dinner at Luigi's", listOf(task("birthday", place = "Luigi's"))),
        )
        // What is already filled is left alone.
        assertEquals(emptyMap<Field, String>(), offers("calculus homework", past, filled = Filled(tags = listOf("Home"))))
    }

    @Test
    fun `a due date comes from the words or the same weekday each time`() {
        assertEquals("2027-01-08T23:59", offers("essay due friday for Kim")[Field.DUE])
        val weekly = listOf(
            task("calculus homework", due = "2026-12-18T17:00"), task("calculus homework", due = "2026-12-25T17:00"),
        )
        assertEquals("2027-01-08T17:00", offers("calculus homework", weekly)[Field.DUE])
        assertEquals(null, offers("calculus homework", weekly.take(1))[Field.DUE])
        assertEquals(null, offers("calculus homework", weekly, filled = Filled(due = true))[Field.DUE])
    }

    @Test
    fun `large or counted work is worth breaking down`() {
        assertEquals(setOf(Field.BREAKDOWN), offers("15 page essay", minutes = 900).keys)
        assertEquals(setOf(Field.BREAKDOWN), offers("20 problems", minutes = 200).keys)
        assertEquals(setOf(Field.BREAKDOWN), offers("garage", minutes = 240).keys)
        assertEquals(emptySet<Field>(), offers("read 3 pages", minutes = 10).keys)
    }
}
