package com.lifeops.briefing.scheduling

import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.calendar.calendarPlan
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

/** Every way into a set's hours has to go through its script. */
class HoursScriptTest {
    // January 2027 starts on a Friday; its third is the 15th.
    private val first = LocalDate.parse("2027-01-01")
    private val third = LocalDate.parse("2027-01-15")
    private val fourth = LocalDate.parse("2027-01-22")

    private val fridays = nameChange("f", "Fridays") + scriptChange("f", EXAMPLE_HOURS_SCRIPT) + defaultChange("f")
    private val sets = hourSets(fridays)

    private fun at(text: String) = Instant.parse("${text}:00Z")

    private fun open(sets: HourSets, date: LocalDate): String {
        val day = date.atStartOfDay().toInstant(ZoneOffset.UTC)
        return sets.windowsFor(null, null)!!.spans(ZoneOffset.UTC, day, day.plus(Duration.ofDays(1)))
            .joinToString { "${it.start.atZone(ZoneOffset.UTC).toLocalTime()}-${it.end.atZone(ZoneOffset.UTC).toLocalTime()}" }
    }

    private fun preview(script: String, extra: Map<String, String> = emptyMap()) = hoursPreview(
        hourSets(nameChange("f", "F") + weekChange("f", "fri 12:00-13:00") + scriptChange("f", script) + extra).byId("f")!!,
        emptySet(), first, 31,
    )

    private fun HoursPreview.on(date: LocalDate) = rangesText(days.first { it.date == date }.ranges)

    @Test
    fun theExampleIsEveryFridayButTheThird() {
        assertEquals("07:00-10:00", open(sets, first))
        assertEquals("07:00-10:00", open(sets, first.plusWeeks(1)))
        assertEquals("", open(sets, third))
        assertEquals("07:00-10:00", open(sets, fourth))
        assertEquals("07:00-10:00", open(sets, first.plusWeeks(4)))
        assertEquals("", open(sets, first.plusDays(1)))
        // Next month's third Friday is the 19th.
        assertEquals("", open(sets, LocalDate.parse("2027-02-19")))
        assertEquals("07:00-10:00", open(sets, LocalDate.parse("2027-02-12")))
        assertNull(hoursPreview(sets.byId("f")!!, emptySet(), first).error)
    }

    @Test
    fun aScriptSeesTheDateAndTheNormalHours() {
        val shown = preview(
            """function hours(day) {
              if (day.weekday === "fri" && day.last) return "08:00-09:00";
              if (day.weekday === "fri" && day.nth === 2) return "off";
              if (day.date === "2027-01-02" && day.day === 2 && day.month === 1 && day.year === 2027) return [addDays(day.date, 1) > day.date ? "10:00-11:00" : "01:00-02:00"];
              if (day.weekday === "fri") return day.normal;
            }""",
        )
        assertNull(shown.error)
        assertEquals("12:00-13:00", shown.on(first))
        assertEquals("", shown.on(first.plusWeeks(1)))
        assertEquals("08:00-09:00", shown.on(LocalDate.parse("2027-01-29")))
        assertEquals("10:00-11:00", shown.on(first.plusDays(1)))
        assertEquals("", shown.on(first.plusDays(2)))
    }

    @Test
    fun changesOnADateAndDaysOffStillWin() {
        val all = hourSets(fridays + dateChange("f", first, "15:00-16:00") + dateChange("f", third, "20:00-21:00") +
            dateChange("f", fourth, "off"))
        assertEquals("15:00-16:00", open(all, first))
        assertEquals("20:00-21:00", open(all, third))
        assertEquals("", open(all, fourth))
        val set = all.byId("f")!!
        assertEquals("", rangesText(hoursPreview(set, setOf(first), first, 1).days.single().ranges))
        // A day off takes a routine's window and the planned time with it.
        val off = hourSets(fridays + daysOffChanges(emptySet(), setOf(first)))
        assertTrue(!RoutineGate("@f", null, off).openAt(LocalDateTime.parse("2027-01-01T08:00")))
        val plan = dayPlan(
            listOf(Due("t", Duration.ofHours(1), Instant.MAX)),
            TimeSpan(at("2027-01-01T00:00"), at("2027-01-02T00:00")), at("2027-01-01T00:00"),
            zone = ZoneOffset.UTC, sets = off, limit = WorkHours(Duration.ofHours(8)).including(off).on(first),
        )
        assertEquals(emptyList<Pair<String, TimeSpan>>(), plan)
    }

    @Test
    fun aRoutineWindowFollowsTheScript() {
        val gate = RoutineGate("@f", null, sets)
        assertTrue(gate.openAt(LocalDateTime.parse("2027-01-08T08:00")))
        assertTrue(!gate.openAt(LocalDateTime.parse("2027-01-15T08:00")))
        assertEquals(LocalDateTime.parse("2027-01-22T07:00"), gate.opensAt(LocalDateTime.parse("2027-01-15T08:00")))
    }

    @Test
    fun theDayPlanAndTheDeadlineCheckFollowTheScript() {
        val task = Due("t", Duration.ofHours(4), at("2027-01-22T00:00"))
        val window = TimeSpan(at("2027-01-15T00:00"), at("2027-01-16T00:00"))
        assertEquals(emptyList<Pair<String, TimeSpan>>(), dayPlan(listOf(task), window, window.start, zone = ZoneOffset.UTC, sets = sets))
        val hours = WorkHours(Duration.ofHours(8)).including(sets)
        // Fridays the 8th give three hours before the 22nd; the 15th gives none.
        val fit = fits(listOf(task), at("2027-01-08T00:00"), hours, ZoneOffset.UTC).getValue("t")
        assertEquals(Duration.ofHours(-1), fit.spare)
    }

    @Test
    fun theCalendarPutsNothingOnTheSkippedFriday() {
        val task = SyncTask(
            id = "t", title = "Read", estimatedDurationMillis = Duration.ofHours(9).toMillis(),
            earliestStartEpochMillis = 0, splittable = true,
        )
        val plan = calendarPlan(
            listOf(task), emptyList(), WorkHours(Duration.ofHours(8)).including(sets), at("2027-01-01T00:00"),
            first.plusDays(30), ZoneOffset.UTC,
        )
        assertEquals(
            listOf(first, first.plusWeeks(1), fourth),
            plan.items.map { it.span.start.atZone(ZoneOffset.UTC).toLocalDate() },
        )
    }

    @Test
    fun aScriptThatFailsLeavesTheNormalHoursAndSaysWhy() {
        for (script in listOf(
            "function hours(day) { throw new Error(\"boom\"); }",
            "function hours(day) {",
            "function other() {}",
            "function hours(day) { return 7; }",
            "function hours(day) { return [\"7 to 10\"]; }",
            "function hours(day) { return Math.random() < 2 ? [] : []; }",
            "function hours(day) { return new Date() ? [] : []; }",
            "function hours(day) { while (true) {} }",
            "function hours(day) { try { while (true) {} } catch (e) { return []; } }",
            "function hours(day) { const all = []; while (true) all.push(new Array(100000).fill(1)); }",
        )) {
            val shown = preview(script)
            assertNotNull(script, shown.error)
            assertEquals(script, "12:00-13:00", shown.on(first))
            assertTrue(script, shown.error!!.length <= 130)
        }
    }

    @Test
    fun oneBadDateLeavesTheOthersToTheScript() {
        val shown = preview("function hours(day) { if (day.day === 8) throw new Error(\"boom\"); return []; }")
        assertEquals("", shown.on(first))
        assertEquals("12:00-13:00", shown.on(first.plusWeeks(1)))
        assertEquals("Jan 8: boom", shown.error)
    }

    @Test
    fun anEndlessScriptIsNotRunAgainForEveryMonth() {
        val set = HourSet("f", "F", script = "function hours(day) { for (;;) {} /* months */ }")
        val started = System.nanoTime()
        hoursPreview(set, emptySet(), first, 400)
        assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(4))
    }

    @Test
    fun theSameDateComesOutTheSameWhateverWasAskedFirst() {
        // A counter would tell how much had been run before.
        val script = HoursScript("let n = 0; function hours(day) { n++; return n === 1 ? [\"01:00-02:00\"] : []; }")
        val later = script.on(LocalDate.parse("2027-03-10"))
        assertEquals(1, script.on(LocalDate.parse("2027-04-01"))!!.size)
        assertEquals(emptyList<DailyHours>(), later)
        assertEquals(1, script.on(LocalDate.parse("2027-03-01"))!!.size)
    }

    @Test
    fun aScriptIsKeptAndSyncedWithTheRestOfTheHours() {
        assertEquals(EXAMPLE_HOURS_SCRIPT, sets.byId("f")!!.script)
        val ops = fridays.map { (key, value) -> hourOp("phone", 1, key, value) }
        val there = hourSets(hourValues(ops).mapValues { it.value.value })
        assertEquals(sets, there)
        val removed = ops + scriptChange("f", " ").map { (key, value) -> hourOp("desk", 2, key, value) }
        assertNull(hourSets(hourValues(removed).mapValues { it.value.value }).byId("f")!!.script)
        // Setting the default hours anew does not bring an old script back.
        assertEquals("", availableStart()["set:$AVAILABLE:script"])
    }

    /**
     * A set's week is only what its script starts from, so reading it for
     * anything but editing those normal ranges gets the hours wrong.
     */
    @Test
    fun nothingElseReadsASetsWeek() {
        val allowed = setOf("HourSets.kt", "HoursScript.kt", "HoursFields.kt", "McpServer.kt")
        val android = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val found = listOf("app", "desktop", "shared").flatMap { module ->
            File(android, "$module/src").walk().filter {
                it.extension == "kt" && !it.path.replace('\\', '/').contains(Regex("/src/\\w*[tT]est/"))
            }.toList()
        }
        assertTrue(found.size > 50)
        // `.week` on a set or a pool; `.weekly` and other names are not it.
        val reads = Regex("""(set|pool|it)\??\.week\b""")
        assertEquals(emptyList<String>(), found.filter { it.name !in allowed && reads.containsMatchIn(it.readText()) }.map { it.name })
    }
}
