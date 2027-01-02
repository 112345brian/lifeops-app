package com.lifeops.briefing

import com.lifeops.briefing.ai.SUMMARY_MAX
import com.lifeops.briefing.ai.Suggestion
import com.lifeops.briefing.ai.Person
import com.lifeops.briefing.ai.askSummary
import com.lifeops.briefing.ai.competingTasks
import com.lifeops.briefing.ai.summaryLine
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class SummaryLineTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2027-01-04T08:00:00Z")

    private fun task(id: String, minutes: Int, dueInHours: Long?, completed: Boolean = false) = SyncTask(
        id, id, minutes * 60_000L, earliestStartEpochMillis = 0, completed = completed,
        deadlineEpochMillis = dueInHours?.let { now.toEpochMilli() + it * 3_600_000 },
    )

    private fun fits(tasks: List<SyncTask>) = syncFits(tasks, WorkHours(Duration.ofHours(3)), now, zone, emptyList())

    @Test
    fun `a line is one line of at most forty characters, or nothing`() {
        assertEquals("Memo first, then rent.", summaryLine("  Memo first, then rent.\n"))
        assertEquals("Memo first.", summaryLine("**Memo first.**"))
        assertEquals("Memo first.", summaryLine("\"Memo first.\""))
        assertEquals("a".repeat(SUMMARY_MAX), summaryLine("a".repeat(SUMMARY_MAX)))
        for (bad in listOf("", "  ", "**", "NONE", "none.", "a".repeat(SUMMARY_MAX + 1), "One.\nTwo.", "a\u0000b", "a\u2028b")) {
            assertNull(bad, summaryLine(bad))
        }
    }

    private fun competing(tasks: List<SyncTask>, events: List<CalendarEvent> = emptyList()) =
        competingTasks(tasks, events, fits(tasks), now, zone)

    @Test
    fun `tasks compete when one is pressed and something could give way`() {
        // Undated, so it is squeezed by nothing itself.
        val easy = task("easy", 30, null)
        // Short or tight, with another task to put off.
        assertEquals(listOf("paper"), competing(listOf(task("paper", 1200, 40), easy)))
        assertEquals(listOf("paper"), competing(listOf(task("paper", 160, 12), easy)))
        // Or with a calendar event before the deadline.
        val gym = CalendarEvent("Gym", TimeSpan(now.plusSeconds(3600), now.plusSeconds(7200)), false, true)
        assertEquals(listOf("paper"), competing(listOf(task("paper", 1200, 40)), listOf(gym)))
    }

    @Test
    fun `nothing competes when all fits or there is nothing to put off`() {
        assertEquals(emptyList<String>(), competing(emptyList()))
        assertEquals(emptyList<String>(), competing(listOf(task("a", 30, 10), task("b", 30, 72), task("c", 30, null))))
        assertEquals(emptyList<String>(), competing(listOf(task("alone", 1200, 40))))
        assertEquals(emptyList<String>(), competing(listOf(task("alone", 1200, 40), task("done", 30, 10, completed = true))))
    }

    @Test
    fun `no call to make means no call to the model`() {
        val hours = WorkHours(Duration.ofHours(3))
        val easy = listOf(task("a", 30, 72), task("b", 30, 72))
        assertNull(askSummary(easy, emptyList(), fits(easy), hours, now, zone, Person()) { error("asked") }.reply)
        val tasks = listOf(task("paper", 1200, 30), task("gym", 60, null))
        var prompt = ""
        val answer = askSummary(tasks, emptyList(), fits(tasks), hours, now, zone, Person()) { prompt = it; "Paper first. Gym can wait." }
        assertEquals("Paper first. Gym can wait.", answer.reply)
        assertEquals(listOf("paper"), answer.tasks)
        for (needed in listOf("40 characters", "| SHORT: ", "Working hours per day: Mon 3.0, Tue 3.0", "due ", "min left")) {
            assertTrue(needed, needed in prompt)
        }
    }

    @Test
    fun `a stored text over the limit is not shown`() {
        fun shows(text: String) = Suggestion("s", 1, text).current(emptyMap(), 1)
        assertTrue(shows("Memo first."))
        assertFalse(shows("Your plan is empty: no tasks, no deadlines, and no calendar events."))
        assertFalse(shows("Memo first.\nThen rent."))
        assertFalse(shows(""))
    }

    /** The computer's text can be an older, long one: whatever reads it has to check. */
    @Test
    fun `every reader of the computer's text checks the limit`() {
        val readers = listOf("../app/src/main", "../desktop/src/main").flatMap { File(it).walk().toList() }
            .filter { it.extension == "kt" }
            .filter { file -> file.readText().let { ("getString(\"text\")" in it || "suggestion.text" in it) && "uggestion" in it } }
        assertTrue(readers.isNotEmpty())
        readers.forEach { assertTrue(it.name, "summaryLine(" in it.readText()) }
    }
}
