package com.lifeops.briefing.scheduling

import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.availability.Span
import com.lifeops.briefing.sync.RoutineEdit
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
import java.time.LocalDateTime
import java.time.LocalTime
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

    // "School" overlaps "Work" from 10:00 to 11:00 on weekdays.
    private val school = values + nameChange("s", "School") + weekChange("s", "mon-fri 10:00-12:00")
    private val three = hourSets(school)
    private val tuesday = "2027-01-05T00:00:00Z"

    @Test
    fun severalSetsAllowTheUnionOfTheirHoursCountedOnce() {
        val windows = three.windowsFor("@w,@s", null)!!
        val spans = windows.spans(ZoneOffset.UTC, now, Instant.parse(tuesday))
        assertEquals(listOf(TimeSpan(Instant.parse("2027-01-04T09:00:00Z"), Instant.parse("2027-01-04T12:00:00Z"))), spans)
        assertEquals(Duration.ZERO, fit(three, due("a", 3, tuesday, "@w,@s")).getValue("a").spare)
        assertEquals(Duration.ofHours(-1), fit(three, due("a", 4, tuesday, "@w,@s")).getValue("a").spare)
        val day = TimeSpan(now, Instant.parse("2027-01-04T22:00:00Z"))
        val plan = dayPlan(listOf(Due("a", Duration.ofHours(3), Instant.MAX, hours = "@w,@s")), day, now,
            zone = ZoneOffset.UTC, sets = three)
        assertEquals(listOf("a" to spans.single()), plan)
    }

    @Test
    fun tasksSharingPartOfASetCompeteForIt() {
        // One hour is shared: three hours in all for four hours of work.
        val crossed = fit(three, due("a", 2, tuesday, "@s"), due("b", 2, tuesday, "@w"))
        assertEquals(Duration.ofHours(-1), crossed.getValue("b").spare)
        // A task of one set and one of that set and another.
        val nested = fit(three, due("a", 2, tuesday, "@w"), due("b", 2, tuesday, "@w,@s"))
        assertTrue(!nested.getValue("a").short)
        assertEquals(Duration.ofHours(-1), nested.getValue("b").spare)
        assertEquals("b", nested.getValue("b").move)
        assertTrue(fit(three, due("a", 2, tuesday, "@w"), due("b", 1, tuesday, "@w,@s")).values.none { it.short })
    }

    @Test
    fun anOverfullSetCostsOthersOnlyWhatTheyShare() {
        // School is three hours over; it still leaves Work the 09:00 to 10:00 it does not share.
        val overlapping = fit(three, due("a", 5, tuesday, "@s"), due("b", 1, tuesday, "@w"))
        assertEquals(Duration.ofHours(-3), overlapping.getValue("a").spare)
        assertEquals(Duration.ZERO, overlapping.getValue("b").spare)
        // Sets with nothing in common do not touch each other, though a task takes both.
        val apart = fit(three, due("a", 5, tuesday, "@e"), due("b", 1, tuesday, "@w"),
            due("c", 0, tuesday, "@e,@w"))
        assertEquals(Duration.ofHours(1), apart.getValue("b").spare)
    }

    @Test
    fun theDailyMaximumCoversAllSetsTogether() {
        // School and Work have four hours between them on Monday; the day allows three.
        val apart = hourSets(nameChange("w", "Work") + weekChange("w", "mon 13:00-15:00") +
            nameChange("s", "School") + weekChange("s", "mon 09:00-11:00"))
        val day = WorkHours(Duration.ofHours(3)).including(apart)
        fun judged(vararg tasks: Due) = fits(tasks.toList(), now, day, ZoneOffset.UTC)
        val two = judged(due("a", 2, tuesday, "@s"), due("b", 2, tuesday, "@w"))
        assertTrue(!two.getValue("a").short)
        assertEquals(Duration.ofHours(-1), two.getValue("b").spare)
        // The same with a task that may use either.
        val either = judged(due("a", 2, tuesday, "@s,@w"), due("b", 2, tuesday, "@w"))
        assertEquals(Duration.ofHours(-1), either.getValue("b").spare)

        val window = TimeSpan(now, Instant.parse("2027-01-04T22:00:00Z"))
        val plan = dayPlan(listOf(Due("a", Duration.ofHours(2), Instant.MAX, hours = "@s"),
            Due("b", Duration.ofHours(2), Instant.MAX, hours = "@w")), window, now,
            zone = ZoneOffset.UTC, sets = apart, limit = day.on(monday))
        assertEquals(Duration.ofHours(3), plan.fold(Duration.ZERO) { sum, it -> sum + it.second.duration })
        assertEquals(listOf("a", "b"), plan.map { it.first })
        // A task to be done in one piece is left out, not cut.
        val whole = dayPlan(listOf(Due("a", Duration.ofHours(2), Instant.MAX, hours = "@s"),
            Due("b", Duration.ofHours(2), Instant.MAX, hours = "@w", whole = true)), window, now,
            zone = ZoneOffset.UTC, sets = apart, limit = day.on(monday))
        assertEquals(listOf("a"), whole.map { it.first })
    }

    @Test
    fun theEveryDayMaximumLeavesDaysThatDiffer() {
        val hours = WorkHours(Duration.ofHours(3)).withDay(DayOfWeek.MONDAY, Duration.ofHours(5))
            .withDay(DayOfWeek.TUESDAY, Duration.ofHours(1)).withEveryDay(Duration.ofHours(5))
        assertEquals(mapOf(DayOfWeek.TUESDAY to Duration.ofHours(1)), hours.weekly)
        assertEquals(Duration.ofHours(5), hours.on(monday))
    }

    // Default hours: Monday and Tuesday 06:00 to 08:00, and 09:00 to 17:00.
    private val mine = hourSets(availableStart() + weekChange(AVAILABLE, "mon,tue 06:00-08:00; mon,tue 09:00-17:00"))
    private val before = Instant.parse("2027-01-04T05:00:00Z")

    private fun span(from: String, to: String) =
        TimeSpan(Instant.parse("2027-01-04T$from:00Z"), Instant.parse("2027-01-04T$to:00Z"))

    private fun spare(sets: HourSets, busy: List<TimeSpan>, hours: Long, spec: String? = null) =
        fits(listOf(due("a", hours, tuesday, spec)), before,
            WorkHours(Duration.ofHours(12)).including(sets), ZoneOffset.UTC, busy).getValue("a").spare

    @Test
    fun anEventDuringSetHoursTakesThatTimeFromTheDeadline() {
        assertEquals(Duration.ofHours(10), spare(mine, emptyList(), 0))
        assertEquals(Duration.ofHours(7), spare(mine, listOf(span("10:00", "13:00")), 0))
        // Events outside the hours take nothing.
        assertEquals(Duration.ofHours(10), spare(mine, listOf(span("18:00", "21:00")), 0))
        // The early hours are still there when the rest of the day is booked.
        assertEquals(Duration.ofHours(2), spare(mine, listOf(span("08:00", "22:00")), 0))
    }

    @Test
    fun anAllDayEventTakesTheWholeDayUnlessItIsMarkedFree() {
        val start = Instant.parse("2027-01-04T00:00:00Z").toEpochMilli()
        fun allDay(availability: Int) = busySpans(listOfNotNull(
            calendarEvent("Trip", start, start + 86_400_000, true, availability, 0, 0, ZoneOffset.UTC),
        ))
        assertEquals(Duration.ZERO, spare(mine, allDay(0), 0))
        assertEquals(Duration.ofHours(10), spare(mine, allDay(1), 0))
    }

    @Test
    fun anEventIsTakenOnceFromOverlappingSets() {
        val windows = listOf(span("09:30", "10:30"))
        val found = fits(listOf(due("a", 0, tuesday, "@w,@s")), now, hours(three), ZoneOffset.UTC, windows)
        assertEquals(Duration.ofHours(2), found.getValue("a").spare)
    }

    @Test
    fun theDayPlanKeepsToSetHoursAroundEvents() {
        val tasks = listOf(Due("a", Duration.ofHours(4), Instant.MAX),
            Due("b", Duration.ofHours(1), Instant.MAX, hours = ANY_TIME))
        val (kept, window) = planningDay(tasks, mine, monday, ZoneOffset.UTC, LocalTime.of(8, 0), LocalTime.of(22, 0))
        val plan = dayPlan(kept, window, before, listOf(span("07:00", "12:00")), ZoneOffset.UTC, mine)
        assertEquals(listOf("a" to span("06:00", "07:00"), "a" to span("12:00", "15:00"), "b" to span("15:00", "16:00")),
            plan)
        // Without default hours the given day stands.
        assertEquals(tasks to span("08:00", "22:00"),
            planningDay(tasks, sets, monday, ZoneOffset.UTC, LocalTime.of(8, 0), LocalTime.of(22, 0)))
    }

    @Test
    fun defaultHoursStartAsWeekdaysAndCanBeTakenBack() {
        val started = hourSets(availableStart())
        assertEquals(AVAILABLE, started.defaultId)
        assertEquals(emptyList<HourSet>(), started.pools)
        assertEquals("@$AVAILABLE", started.windowsFor(null, null)?.key)
        assertNull(hourSets(availableStart() + availableClear(AVAILABLE)).windowsFor(null, null))
        // A set the user named is kept.
        assertEquals("Work", hourSets(values + defaultChange("w") + availableClear("w")).sets.last().name)
    }

    @Test
    fun anotherRangeFollowsTheLast() {
        val first = nextRange(emptyList())!!
        assertEquals("09:00-17:00", rangesText(listOf(first)))
        assertEquals("18:00-19:00", rangesText(listOf(nextRange(listOf(first))!!)))
        assertNull(nextRange(parseRanges("09:00-23:00")))
        assertNull(nextRange(parseRanges("22:00-02:00")))
    }

    @Test
    fun severalSetsAreTypedShownAndToggled() {
        assertEquals("@s,@w", three.spec("school, work"))
        assertEquals("@s,@w", three.spec("@s, @w"))
        assertEquals("School, Work", three.label("@s,@w"))
        assertEquals(ANY_TIME, three.spec("work, Any time"))
        assertEquals("sat,sun 10:00-14:00", three.spec("sat,sun 10:00-14:00"))
        assertThrows(IllegalArgumentException::class.java) { three.spec("Work, Gym") }
        assertEquals("@w", three.toggled(null, "w"))
        assertEquals("@s,@w", three.toggled("@w", "s"))
        assertEquals("@s", three.toggled("@s,@w", "w"))
        assertEquals("", three.toggled("@s", "s"))
        assertEquals("@w", three.toggled(ANY_TIME, "w"))
        assertEquals(ANY_TIME, three.toggled("@w", ANY_TIME))
        assertEquals("", three.toggled("@w", null))
        assertEquals("Work and play", nameChange("x", "Work, and play").values.single())
    }

    @Test
    fun aDeletedSetIsDroppedFromTheSelection() {
        val without = hourSets(school + deleteChange("w") + defaultChange("e"))
        assertEquals("@s", without.windowsFor("@w,@s", null)?.key)
        assertEquals("School", without.label("@s,@w"))
        assertEquals("@e", without.windowsFor("@w,@gone", null)?.key)
    }

    @Test
    fun aListTakesSeveralSets() {
        val change = listChange("Job", "@s,@w")
        assertEquals(mapOf("list:Job" to "s,w"), change)
        assertEquals("@s|@w", hourSets(school + change).windowsFor(null, "Job")?.key)
        assertEquals("@w", hourSets(school + listChange("Job", "w")).windowsFor(null, "Job")?.key)
    }

    @Test
    fun severalSetsTravelAsOneValueThatAnOlderDeviceKeeps() {
        val op = TaskOp("phone", 5, "local:x", mapOf("hoursSpec" to "@s,@w"))
        assertEquals("@s,@w", parseOps(op.toLine()).single().set?.get("hoursSpec"))
        // An older device knows no set "s,@w": it keeps the value it cannot read.
        assertNull(three.byId("s,@w"))
    }

    @Test
    fun aRoutineIsOpenInAnyOfItsSets() {
        fun at(text: String) = LocalDateTime.parse("2027-01-$text")
        val gate = RoutineGate("@s,@w", null, three)
        assertTrue(gate.windowed)
        assertTrue(!gate.openAt(at("04T08:00")))
        assertEquals(at("04T09:00"), gate.opensAt(at("04T08:00")))
        assertEquals(Span(at("04T09:00"), at("04T12:00")), gate.span(at("04T10:30")))
        assertEquals(at("04T12:01"), gate.nextChange(at("04T10:30")))
        assertEquals(at("11T09:00"), gate.opensAt(at("09T12:00")))
        assertTrue(gate.answered(listOf("2027-01-04T09:15"), at("04T11:00")))
        val off = RoutineGate("@w", null, hourSets(school + daysOffChanges(emptySet(), setOf(monday))))
        assertEquals(at("05T09:00"), off.opensAt(at("04T10:00")))
        // With every set gone nothing restricts it.
        val gone = RoutineGate("@w", null, hourSets(school + deleteChange("w")))
        assertTrue(!gone.windowed)
        assertTrue(gone.openAt(at("04T03:00")))
    }

    @Test
    fun aRoutinesSetsCanBePickedOnTheComputer() {
        val edit = RoutineEdit.parse(RoutineEdit.new("gym", "@s,@w", "").toLine())!!
        assertEquals("@s,@w", edit.window)
        assertEquals("@s,@w", RoutineGate.of(edit.applyTo(null), three).window)
        assertThrows(IllegalArgumentException::class.java) { RoutineEdit.new("gym", "@s,", "") }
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
