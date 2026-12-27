package com.lifeops.briefing.scheduling

import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.parseOps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class HourSetsTest {
    // Monday 08:00.
    private val now = Instant.parse("2027-01-04T08:00:00Z")
    private val monday = LocalDate.parse("2027-01-04")
    private val values = nameChange("w", "Work") + weekChange("w", "mon-fri 09:00-11:00") +
        nameChange("e", "Evenings") + weekChange("e", "daily 18:00-19:00")
    private val sets = hourSets(values)

    private fun hours(sets: HourSets) = WorkHours(Duration.ofHours(8)).including(sets)

    private fun due(id: String, hours: Long, at: String, spec: String? = null, list: String? = null) =
        Due(id, Duration.ofHours(hours), Instant.parse(at), hours = spec, list = list)

    private fun fit(sets: HourSets, vararg tasks: Due) = fits(tasks.toList(), now, hours(sets), ZoneOffset.UTC)

    @Test
    fun aTaskTakesItsOwnHoursThenItsListsThenTheDefault() {
        val all = hourSets(values + defaultChange("w") + listChange("Home", "e") + listChange("Free", ANY_TIME))
        assertEquals("@w", all.windowsFor(null, null)?.key)
        assertEquals("@e", all.windowsFor(null, "Home")?.key)
        assertNull(all.windowsFor(null, "Free"))
        assertEquals("@w", all.windowsFor("@w", "Home")?.key)
        assertNull(all.windowsFor(ANY_TIME, "Home"))
        // Weekly text kept on a task still works, and a deleted set falls back.
        assertEquals("mon 09:00-10:00", all.windowsFor("mon 09:00-10:00", "Home")?.key)
        assertEquals("@w", all.windowsFor("@gone", null)?.key)
        val deleted = hourSets(values + defaultChange("w") + deleteChange("w"))
        assertNull(deleted.windowsFor(null, null))
    }

    @Test
    fun typedHoursAreANameOrAnyOrWeeklyText() {
        assertEquals("@w", sets.spec(" work "))
        assertEquals(ANY_TIME, sets.spec("Any time"))
        assertNull(sets.spec("  "))
        assertEquals("mon 09:00-10:00", sets.spec("Mon 9:00-10:00"))
        assertThrows(IllegalArgumentException::class.java) { sets.spec("Gym") }
        assertEquals("Work", sets.label("@w"))
        assertThrows(IllegalArgumentException::class.java) { dayChange("w", DayOfWeek.MONDAY, "25:00-26:00") }
        assertThrows(IllegalArgumentException::class.java) { dayChange("w", DayOfWeek.MONDAY, "soon") }
    }

    @Test
    fun theDefaultSetLimitsWhatFitsAndSaysHowLate() {
        val task = due("a", 5, "2027-01-06T00:00:00Z")
        assertTrue(!fit(sets, task).getValue("a").short)
        // Two hours Monday and Tuesday: the fifth is done on Wednesday.
        val late = fit(hourSets(values + defaultChange("w")), task).getValue("a")
        assertEquals(Duration.ofHours(-1), late.spare)
        assertEquals(1L, late.lateDays)
        assertEquals("a", late.move)
    }

    @Test
    fun tasksSharingASetShareItsTime() {
        val at = "2027-01-05T00:00:00Z"
        val found = fit(sets, due("a", 1, at, "@w"), due("b", 2, at, list = "Job"))
        assertTrue(!found.getValue("b").short)
        val shared = fit(hourSets(values + listChange("Job", "w")), due("a", 1, at, "@w"), due("b", 2, at, list = "Job"))
        assertTrue(shared.getValue("b").short)
    }

    @Test
    fun aChangeOnADateReplacesThatDay() {
        val task = due("a", 3, "2027-01-05T00:00:00Z", "@w")
        assertTrue(fit(sets, task).getValue("a").short)
        val longer = hourSets(values + dateChange("w", monday, "09:00-12:00"))
        assertTrue(!fit(longer, task).getValue("a").short)
        val off = hourSets(values + dateChange("w", monday, "off"))
        assertEquals(Duration.ofHours(-3), fit(off, task).getValue("a").spare)
        assertEquals(sets, hourSets(values + dateChange("w", monday, "off") + dateChange("w", monday, null)))
    }

    @Test
    fun aDayOffHasNoTimeInAnySet() {
        val off = hourSets(values + daysOffChanges(emptySet(), setOf(monday)))
        assertEquals(setOf(monday), hours(off).daysOff)
        assertTrue(fit(off, due("a", 1, "2027-01-05T00:00:00Z")).getValue("a").short)
        assertEquals(emptySet<LocalDate>(), hourSets(daysOffChanges(setOf(monday), emptySet())).daysOff)
    }

    @Test
    fun theDayScheduleKeepsTasksToTheirSets() {
        val day = TimeSpan(Instant.parse("2027-01-04T08:00:00Z"), Instant.parse("2027-01-04T22:00:00Z"))
        val task = Due("a", Duration.ofHours(1), Instant.MAX, list = "Home")
        val plan = dayPlan(listOf(task), day, now, zone = ZoneOffset.UTC, sets = hourSets(values + listChange("Home", "e")))
        assertEquals(Instant.parse("2027-01-04T18:00:00Z"), plan.single().second.start)
    }

    @Test
    fun hoursTravelInTheOperationLogAndNeverBecomeTasks() {
        val older = hourOp("phone", 5, "default", "w")
        val newer = hourOp("desk", 6, "default", "e")
        val removed = hourOp("desk", 7, "list:a:b", "")
        val read = parseOps(listOf(newer, older, removed).joinToString("\n") { it.toLine() })
        assertEquals("e", hourValues(read).getValue("default").value)
        assertEquals("", hourValues(read).getValue("list:a:b").value)
        assertTrue(materialize(read).isEmpty())
    }

    @Test
    fun anOlderStateReadsEverythingAgain() {
        val file = File.createTempFile("state", "")
        file.writeText("""{"device":"d","fmt":2,"remote":"r","cursor":"c"}""")
        assertNull(TaskSyncState.load(file).since("r"))
        TaskSyncState("d", remote = "r", cursor = "c").save(file)
        assertEquals("c", TaskSyncState.load(file).since("r"))
        file.delete()
    }
}
