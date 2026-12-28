package com.lifeops.briefing.ui

import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class TaskFormTest {
    private val zone = ZoneOffset.UTC
    private val min = 60_000L
    private val task = OwnedTaskEntity("t", "Essay", 90 * min, earliestStartEpochMillis = 0, estimateGuessed = true)

    private fun millis(at: String) = LocalDateTime.parse(at).toInstant(zone).toEpochMilli()

    @Test
    fun `editing keeps the task's estimate until its kind changes`() {
        assertEquals(90, startingMinutes(task, "", 30 * min))
        assertEquals(30, startingMinutes(task, "essay", 30 * min))
        assertEquals(30, startingMinutes(null, "", 30 * min))
        assertEquals(1, startingMinutes(task.copy(estimatedDurationMillis = 1), "", 30 * min))
    }

    @Test
    fun `an untouched minimum block is not rewritten`() {
        val odd = task.copy(minimumBlockMillis = 20 * min + 500)
        assertEquals(odd.minimumBlockMillis, minimumBlockMillis(blockMinutes(odd), odd))
        // Whole-block work keeps the length it had for if it is split again.
        assertEquals(odd.minimumBlockMillis, minimumBlockMillis(0, odd.copy(wholeBlock = true)))
        assertEquals(1, blockMinutes(task.copy(minimumBlockMillis = 30_000)))
        assertEquals(60 * min, minimumBlockMillis(60, odd))
        assertEquals(15 * min, minimumBlockMillis(0, null))
    }

    @Test
    fun `a monthly repeat on the 31st survives an edit in a short month`() {
        val rule = Recurrence(1, Recurrence.Unit.MONTH, 31)
        val monthly = task.copy(recurrenceJson = rule.toJson(), deadlineEpochMillis = millis("2027-02-28T17:00"))
        val same = LocalDateTime.parse("2027-02-28T09:00")
        assertEquals(31, savedRule(rule, same, monthly, zone)?.dayOfMonth)
        // Picked anew, but the date did not move.
        assertEquals(31, savedRule(rule.copy(dayOfMonth = null), same, monthly, zone)?.dayOfMonth)
        assertEquals(12, savedRule(rule, LocalDateTime.parse("2027-03-12T09:00"), monthly, zone)?.dayOfMonth)
        assertEquals(28, savedRule(rule.copy(dayOfMonth = null), same, null, zone)?.dayOfMonth)
    }

    @Test
    fun `drop if missed stays on a rule the form cannot show`() {
        val unread = task.copy(recurrenceJson = "{\"every\":1,\"unit\":\"hour\"}")
        assertTrue(keepsRule(null, unread))
        assertFalse(keepsRule(null, task.copy(recurrenceJson = Recurrence(1, Recurrence.Unit.DAY).toJson())))
        assertFalse(keepsRule(null, null))
    }

    private fun source(name: String): String {
        val root = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
        return File(root, "com/lifeops/briefing/$name.kt").readText()
    }

    /** What only a device would show. */
    @Test
    fun `the screen has one set of verdicts and the form never clears itself`() {
        val screen = source("ui/LocalTasksScreen")
        // A second call once left out the calendar.
        assertEquals(1, Regex("ownedFits\\(").findAll(screen).count())
        assertFalse("title = \"\"" in source("ui/TaskEditor"))
    }
}
