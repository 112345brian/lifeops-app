package com.lifeops.briefing

import com.lifeops.briefing.ui.detail
import com.lifeops.briefing.ui.mustStart
import com.lifeops.briefing.ui.overviewEvents
import com.lifeops.briefing.ui.overviewTasks
import com.lifeops.briefing.ui.pressingForOverview
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.comingUp
import com.lifeops.briefing.scheduling.mergeCalendar
import com.lifeops.briefing.ui.MissingSource
import com.lifeops.briefing.ui.RoutineLane
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ai.Suggestion
import com.lifeops.briefing.ui.allCaughtUp
import com.lifeops.briefing.ui.reasonTaskId
import com.lifeops.briefing.ui.TaskNote
import com.lifeops.briefing.ui.rankSign
import com.lifeops.briefing.ai.pressedTasks
import com.lifeops.briefing.data.TodayEvent
import com.lifeops.briefing.scheduling.howShort
import com.lifeops.briefing.ui.taskNotes
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.syncFits
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TodayLogicTest {
    @Test
    fun `a reason says a fact under its title, never advice`() {
        fun line(words: String) = AttentionReason("gym", "watch", "Gym behind", words).detail()
        assertEquals(null, line("Go next chance"))
        assertEquals("Due today", line("Due today"))
    }

    private val zone = ZoneId.of("UTC")
    private val now = LocalDateTime.parse("2026-12-27T12:00:00")

    private fun at(text: String) = LocalDateTime.parse(text).atZone(zone).toInstant()
    private fun event(title: String, start: String, allDay: Boolean = false) =
        CalendarEvent(title, TimeSpan(at(start), at(start).plusSeconds(3600)), allDay, true)

    @Test
    fun comingUpListsLaterDaysSoonestFirstAndARepeatOnce() {
        val coming = comingUp(
            listOf(
                event("Class", "2027-01-05T18:00:00"),
                event("Today", "2026-12-27T18:00:00"),
                event("Class", "2026-12-29T18:00:00"),
                event("Trip", "2026-12-28T00:00:00", allDay = true),
                event("Far off", "2027-02-01T10:00:00"),
            ),
            at("2026-12-27T12:00:00"), zone,
        )
        assertEquals(listOf("Trip", "Class"), coming.map { it.title })
        assertEquals("2026-12-29", coming[1].date)
        assertEquals("Tuesday", coming[1].weekday)
        assertEquals("2026-12-29T18:00:00", coming[1].start)
        assertNull(coming[0].start)
    }

    @Test
    fun comingUpCoversTheNextSevenDaysUnlessToldOtherwise() {
        val events = listOf(
            event("Seventh", "2027-01-03T23:00:00"),
            event("Eighth", "2027-01-04T00:00:00", allDay = true),
        )
        val now = at("2026-12-27T12:00:00")
        assertEquals(listOf("Seventh"), comingUp(events, now, zone).map { it.title })
        assertEquals(listOf("Seventh", "Eighth"), comingUp(events, now, zone, days = 8).map { it.title })
        assertEquals(emptyList<String>(), comingUp(events, now, zone, days = 1).map { it.title })
    }

    @Test
    fun anEventBothSourcesHaveIsOneEvent() {
        val merged = mergeCalendar(
            listOf(event("Dentist", "2026-12-29T09:00:00")),
            listOf(event(" dentist ", "2026-12-29T09:00:00"), event("Dinner", "2026-12-29T19:00:00")),
        )
        assertEquals(listOf("Dentist", "Dinner"), merged.map { it.title })
    }

    @Test
    fun flowSavvysFutureEventsAreKept() {
        fun item(type: String, title: String, start: String, end: String? = null, allDay: Boolean = false) =
            parseScheduleItem(JSONObject().put("itemType", type).put("title", title).put("startTime", start)
                .putOpt("endTime", end).put("allDay", allDay))
        val events = upcomingEventsFromSchedule(
            listOf(
                item("event", "Yesterday", "2026-12-26T10:00:00"),
                item("task", "A task", "2026-12-28T10:00:00"),
                item("event", "Exam", "2026-12-30T10:00:00", "2026-12-30T12:00:00"),
                item("event", "No end", "2026-12-28T10:00:00", "2026-12-28T10:00:00"),
                item("event", "Holiday", "2026-12-31T00:00:00", allDay = true),
            ),
            now, zone,
        )
        assertEquals(listOf("No end", "Exam", "Holiday"), events.map { it.title })
        assertEquals(at("2026-12-28T11:00:00"), events[0].span.end)
        assertEquals(at("2026-12-30T12:00:00"), events[1].span.end)
        assertEquals(at("2027-01-01T00:00:00"), events[2].span.end)

        val state = NextTasksState(tasks = emptyList(), upcoming = events)
        assertEquals(events, NextTasksState.fromJson(state.toJson()).upcoming)
    }

    @Test
    fun aTaskSplitIntoPartsIsListedOnce() {
        val parts = listOf("10", "14").map {
            parseScheduleItem(JSONObject().put("itemId", "7").put("itemType", "task").put("title", "Essay")
                .put("startTime", "2026-12-28T$it:00:00"))
        }
        assertEquals(listOf("7"), nextTasksFromSchedule(parts, now, n = 8).map { it.id })
    }

    @Test
    fun theSnapshotSaysWhetherThePhoneCalendarCouldBeRead() {
        val snapshot = PhoneSnapshot(1, BriefingState.empty(), NextTasksState.empty(), emptyList(), emptyList(), calendarOn = false)
        assertFalse(PhoneSnapshot.fromJson(snapshot.toJson()).calendarOn)
        val older = JSONObject(snapshot.toJson()).apply { remove("calendarOn") }
        assertTrue(PhoneSnapshot.fromJson(older.toString()).calendarOn)
    }

    @Test
    fun aLineLivesOnlyAsLongAsItsReason() {
        val said = at("2026-12-27T09:00:00").toEpochMilli()
        fun millis(text: String) = at(text).toEpochMilli()
        val both = mapOf<String, Long?>("a" to millis("2026-12-27T18:00:00"), "b" to null)
        val about = Suggestion("s", said, "Move it.", listOf("a", "b"))
        fun current(pressed: Map<String, Long?>, time: String, line: Suggestion = about) =
            line.current(pressed, millis(time), zone)
        assertTrue(current(both, "2026-12-27T12:00:00"))
        // One done, deleted or with time again is enough.
        assertFalse(current(both - "b", "2026-12-27T12:00:00"))
        // Its deadline passed since it was said.
        assertFalse(current(both, "2026-12-27T19:00:00"))
        // Already overdue when it was said.
        assertTrue(current(both + ("a" to millis("2026-12-26T12:00:00")), "2026-12-27T19:00:00"))
        // Gone at midnight, even one about the plan.
        assertTrue(current(emptyMap(), "2026-12-27T23:59:00", about.copy(tasks = emptyList())))
        assertFalse(current(emptyMap(), "2026-12-28T00:00:00", about.copy(tasks = emptyList())))
        assertFalse(current(both, "2026-12-27T12:00:00", about.copy(text = "  ")))
        assertEquals(about, Suggestion.parse(about.toJson()))
        assertNull(Suggestion.parse(JSONObject().put("asks", org.json.JSONArray()).toString()))
    }

    @Test
    fun onlyShortAndTightTasksCanStillBeTalkedAbout() {
        val tight = task("tight", 6, "2026-12-29T00:00:00")
        val easy = task("easy", 1, "2027-02-01T12:00:00")
        val done = tight.copy(id = "done", completed = true)
        assertEquals(setOf("tight"), pressedTasks(listOf(tight, easy, done), fits(tight, easy, done)).keys)
    }

    @Test
    fun aReasonFindsItsTask() {
        val tasks = listOf("1" to "Essay", "2" to "Essay draft", "3" to "")
        assertEquals("2", reasonTaskId("Overdue: Essay draft", tasks))
        assertEquals("1", reasonTaskId("Deadline risk: Essay (2h late)", tasks))
        assertEquals("1", reasonTaskId("Essay", tasks))
        assertNull(reasonTaskId("Essays", tasks))
        assertNull(reasonTaskId("3 tasks due today", tasks))
        assertNull(reasonTaskId("", tasks))
    }

    private fun task(id: String, hours: Long, due: String?, title: String = id) = SyncTask(
        id, title, hours * 3_600_000L, earliestStartEpochMillis = 0,
        deadlineEpochMillis = due?.let { at(it).toEpochMilli() },
    )

    private fun fits(vararg tasks: SyncTask) =
        syncFits(tasks.toList(), WorkHours(Duration.ofHours(3)), at("2026-12-27T12:00:00"), zone)

    @Test
    fun rowsSayWhenAndHowMuchAndAreRedWhenShort() {
        val essay = task("essay", 9, "2026-12-29T00:00:00")
        val laundry = task("laundry", 1, null)
        val notes = taskNotes(listOf(essay, laundry), fits(essay, laundry), now.toLocalDate(), zone, WorkHours(Duration.ofHours(3)))
        // Midnight ends the 28th.
        val short = fits(essay, laundry).getValue("essay").howShort()
        assertEquals(TaskNote("Due tomorrow \u00b7 9 h", true, short), notes["essay"])
        assertEquals(TaskNote("1 h", false), notes["laundry"])
    }

    @Test
    fun theSignLeadsWithWhatCanStillBeActedOn() {
        val essay = task("essay", 9, "2026-12-29T00:00:00", "Essay")
        val bank = task("bank", 1, "2026-12-26T12:00:00", "Call the bank")
        val ancient = task("ancient", 1, "2026-12-22T12:00:00", "Ancient")
        val gone = task("gone", 1, "2026-12-01T12:00:00", "Gone")
        val tonight = task("tonight", 1, "2026-12-27T23:00:00", "Tonight")
        val easy = task("easy", 1, "2027-02-01T12:00:00", "Easy")
        val tasks = listOf(easy, tonight, ancient, essay, bank, gone)
        val verdicts = fits(easy, tonight, ancient, essay, bank, gone)
        fun stored(domain: String, title: String) = AttentionReason(domain, "risk", title, "x")
        val summary = listOf(
            stored("money", "Money low after plans"), stored("coursework", "Overdue: Easy"),
            stored("coursework", "3 tasks due today"), stored("coursework", "Overdue: Theirs"),
        )
        val events = listOf(
            TodayEvent("Later", "2026-12-27T14:00:00"), TodayEvent("Class", "2026-12-27T12:30:00"),
            TodayEvent("Started", "2026-12-27T11:00:00"), TodayEvent("All day", null),
        )
        val sign = rankSign(summary, tasks, verdicts, events, remote = true, at("2026-12-27T12:00:00"), zone)
        assertEquals(
            listOf("Essay", "Call the bank", "Overdue: Theirs", "Class", "Tonight", "Money low after plans"),
            sign.items.map { it.title },
        )
        assertEquals(1, sign.oldOverdue)
        assertEquals(7, sign.count)
        assertEquals("Overdue", sign.items[1].recommendedAction)
        assertEquals("essay", sign.items[0].taskId)
        // Every task the list calls short is in the count, but for what was missed over a week ago.
        assertEquals(verdicts.values.count { it.short && !it.released }, sign.items.count { it.taskId in setOf("bank", "essay") } + sign.oldOverdue)
        // Without FlowSavvy, the stored summary's task reasons are only old news.
        val own = rankSign(summary, tasks, verdicts, emptyList(), remote = false, at("2026-12-27T12:00:00"), zone)
        assertEquals(listOf("Essay", "Call the bank", "Tonight", "Money low after plans"), own.items.map { it.title })
        // With nothing kept here, FlowSavvy's are all there is, still ahead of money.
        val theirs = rankSign(summary, emptyList(), emptyMap(), emptyList(), remote = true, at("2026-12-27T12:00:00"), zone)
        assertEquals("Money low after plans", theirs.items.last().title)
        assertEquals(4, theirs.count)
    }

    @Test
    fun allCaughtUpOnlyWhenEverythingWasSeenAndNothingIsLeft() {
        val none = BriefingState.empty()
        fun caught(
            loading: Boolean = false, notice: String? = null, missing: List<MissingSource> = emptyList(),
            briefing: BriefingState = none, routines: List<RoutineLane> = emptyList(),
        ) = allCaughtUp(loading, notice, missing, briefing, routines)
        assertTrue(caught())
        assertTrue(caught(routines = listOf(RoutineLane("gym", "Gym", "Done", due = false))))
        assertFalse(caught(loading = true))
        assertFalse(caught(notice = "No summary yet."))
        assertFalse(caught(missing = listOf(MissingSource("Allow calendar", null))))
        assertFalse(caught(briefing = none.copy(reasons = listOf(AttentionReason("money", "watch", "Low", null, null)))))
        assertFalse(caught(routines = listOf(RoutineLane("gym", "Gym", "Due", RowActions(), due = true))))
    }

    private fun work(id: String, minutes: Long, days: Long) = SyncTask(
        id, id, minutes * 60_000, earliestStartEpochMillis = 0,
        deadlineEpochMillis = LocalDateTime.parse("2027-01-04T23:00").plusDays(days)
            .atZone(ZoneId.of("UTC")).toInstant().toEpochMilli(),
    )

    @Test
    fun aLongTaskShowsOnceItHasToBeStarted() {
        val utc = ZoneId.of("UTC")
        val now = LocalDateTime.parse("2027-01-04T09:00").atZone(utc).toInstant()
        val hours = WorkHours(Duration.ofHours(8))
        // Ten hours at two a day is five days, and one to spare.
        assertTrue(mustStart(work("essay", 600, 6), hours, now, utc))
        assertFalse(mustStart(work("essay", 600, 7), hours, now, utc))
        assertFalse(mustStart(work("form", 30, 6), hours, now, utc))
        assertTrue(mustStart(work("form", 30, 2), hours, now, utc))
        // A lower daily maximum starts it sooner.
        assertTrue(mustStart(work("essay", 600, 10), WorkHours(Duration.ofHours(1)), now, utc))
        assertFalse(mustStart(work("done", 600, 1).copy(completed = true), hours, now, utc))
        assertFalse(mustStart(work("none", 600, 1).copy(deadlineEpochMillis = null), hours, now, utc))
        assertEquals(
            setOf("essay", "planned"),
            pressingForOverview(
                listOf(work("essay", 600, 6), work("form", 30, 6)), emptyMap(), setOf("planned"), hours, now, utc,
            ),
        )
    }

    @Test
    fun theOverviewKeepsTheNextTaskAndWhatMatters() {
        val now = LocalDateTime.parse("2027-01-04T09:00").atZone(ZoneId.of("UTC")).toInstant()
        val tasks = listOf(
            NextTask("later", "Later", null), NextTask("next", "Next", null), NextTask("other", "Other", null),
            NextTask("essay", "Essay", null), NextTask("high", "High", null, priority = 1),
        )
        fun ids(list: List<NextTask>, pressing: Set<String> = emptySet()) =
            overviewTasks(list, setOf("later"), pressing, now).map { it.id }
        assertEquals(listOf("essay", "high"), ids(tasks, setOf("essay")))
        assertEquals(listOf("next"), ids(tasks.take(4)))
        assertEquals(listOf("later"), ids(tasks.take(1)))
        assertTrue(ids(emptyList()).isEmpty())
    }

    @Test
    fun theOverviewKeepsTheNextEventAndImportantOnes() {
        val events = listOf(
            TodayEvent("All day", null), TodayEvent("Lunch", "2027-01-04T12:00:00"),
            TodayEvent("Class", "2027-01-04T10:00:00"), TodayEvent("Exam", "2027-01-04T15:00:00", priority = 1),
        )
        assertEquals(listOf("Class", "Exam"), overviewEvents(events).map { it.title })
        assertEquals(listOf("All day"), overviewEvents(events.take(1)).map { it.title })
    }
}
