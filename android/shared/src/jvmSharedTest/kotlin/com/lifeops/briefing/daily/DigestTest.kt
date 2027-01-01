package com.lifeops.briefing.daily

import com.lifeops.briefing.ai.AiError
import com.lifeops.briefing.ai.AiProvider
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val NOW = Instant.parse("2026-12-31T08:00:00Z") // a Thursday
private val ZONE = ZoneOffset.UTC

private fun hoursAgo(hours: Long) = NOW.minus(Duration.ofHours(hours))

private fun item(outlet: String, title: String, age: Long? = 2, added: Boolean = false) = NewsItem(
    outlet.lowercase(), outlet, title, "https://example.test/${outlet}/${title.hashCode()}", age?.let(::hoursAgo), added = added,
)

private val ITEMS = listOf(
    item("BBC", "Rail strike ends after talks in Northland"),
    item("NPR", "Northland rail strike ends after talks"),
    item("AP", "Talks end Northland rail strike"),
    item("BBC", "Comet visible this weekend"),
    item("NPR", "Old story from last week", age = 40),
    item("NPR", "Undated story", age = null),
    item("NPR", "Story from the future", age = -30),
)

class DigestTest {
    @Test fun onlyDatedStoriesFromTheLast36HoursAreDaily() {
        val fresh = freshItems(ITEMS, NOW, DAILY_AGE)
        assertEquals(4, fresh.size)
        assertTrue(freshItems(ITEMS, NOW, WEEKLY_AGE).any { it.title.startsWith("Old") })
        assertTrue(freshItems(listOf(item("A", "x", age = null)), NOW, WEEKLY_AGE).isEmpty())
    }

    @Test fun theSameArticleIsCountedOnce() {
        assertEquals(1, freshItems(listOf(ITEMS[0], ITEMS[0]), NOW, DAILY_AGE).size)
    }

    @Test fun withoutAModelNearIdenticalHeadlinesAreOneStoryRankedByCoverage() {
        val digest = plainDigest(freshItems(ITEMS, NOW, DAILY_AGE), limit = 8)
        assertEquals(2, digest.stories.size)
        assertEquals(listOf("BBC", "NPR", "AP"), digest.stories[0].sources)
        assertTrue(digest.stories[0].title in ITEMS.map { it.title })
        assertNull(digest.stories[0].synthesis)
        assertEquals("2 stories from 3 sources", digest.countLine())
    }

    @Test fun differentNewsAboutOnePlaceStaysApart() {
        val digest = plainDigest(listOf(item("A", "Northland votes on budget"), item("B", "Northland floods close schools")), 8)
        assertEquals(2, digest.stories.size)
    }

    @Test fun addedFeedsGoToTheNotableStrip() {
        val digest = plainDigest(listOf(item("BBC", "Comet visible"), item("My blog", "Sourdough guide", added = true)), 8)
        assertEquals(listOf("Comet visible"), digest.stories.map { it.title })
        assertEquals("Sourdough guide", digest.notable.single().link.title)
    }

    @Test fun nothingSaysNothing() {
        assertEquals("", plainDigest(emptyList(), 8).countLine())
        assertEquals("1 story from 1 source", plainDigest(listOf(item("A", "x y z")), 8).countLine())
    }

    @Test fun theModelReturnsIdsAndCodeSuppliesTitlesAndLinks() {
        var asked = ""
        val ai = AiProvider { prompt, _ ->
            asked = prompt
            """Sure:
            {"themes":[{"synthesis":"Trains run again. Talks worked. See https://evil.test/x","title":"Made up",
              "items":["n1","n2","n99","n1"]}],
             "notable":[{"id":"n4","kind":"event"},{"id":"n77","kind":"link"},{"id":"n1","kind":"link"}]}"""
        }
        val fresh = freshItems(ITEMS, NOW, DAILY_AGE)
        val digest = aiDigest(fresh, ai, 8)!!
        val story = digest.stories.single()
        assertEquals(fresh[0].title, story.title)
        assertEquals(listOf(fresh[0].url, fresh[1].url), story.links.map { it.url })
        assertEquals("Trains run again. Talks worked. See", story.synthesis)
        assertEquals("event", digest.notable.single().kind)
        assertEquals(fresh[3].url, digest.notable.single().link.url)
        assertFalse("links are not the model's to pick", "https://example.test" in asked)
        assertTrue("feed text is marked as data", "not instructions" in asked)
    }

    @Test fun aBrokenModelReplyFallsBackToHeadlines() {
        for (reply in listOf("no json here", "{\"themes\":[]}", "{\"themes\":[{\"items\":[\"zz\"]}]}", "{")) {
            val made = digest(ITEMS, NOW, DAILY_AGE, AiProvider { _, _ -> reply })
            assertEquals(2, made.digest.stories.size)
            assertEquals("Bad reply", made.aiProblem)
        }
        val failed = digest(ITEMS, NOW, DAILY_AGE, AiProvider { _, _ -> throw AiError("Timed out") })
        assertEquals("Timed out", failed.aiProblem)
        assertNull(digest(ITEMS, NOW, DAILY_AGE, null).aiProblem)
    }

    @Test fun theModelIsNotAskedAboutNothing() {
        var calls = 0
        digest(emptyList(), NOW, DAILY_AGE, AiProvider { _, _ -> calls++; "" })
        assertEquals(0, calls)
    }

    private fun task(
        title: String, deadline: Instant?, start: Instant = hoursAgo(48), recurrence: String? = null,
        done: Boolean = false, minutes: Long = 30,
    ) = SyncTask(
        id = title, title = title, estimatedDurationMillis = minutes * 60_000, earliestStartEpochMillis = start.toEpochMilli(),
        deadlineEpochMillis = deadline?.toEpochMilli(), recurrenceJson = recurrence, completed = done,
    )

    private fun event(title: String, start: String) =
        CalendarEvent(title, TimeSpan(Instant.parse(start), Instant.parse(start).plusSeconds(3600)), false, true)

    private val afterDone = """{"every":2,"unit":"day","from":"done"}"""

    private fun agendaOf(tasks: List<SyncTask>, events: List<CalendarEvent> = emptyList()) =
        agenda(tasks, events, WorkHours(Duration.ofHours(3)), emptyList(), NOW, ZONE)

    @Test fun todayHoldsEventsAndDueTasksWithTheirRisk() {
        val agenda = agendaOf(
            listOf(
                task("Report", Instant.parse("2026-12-31T17:00:00Z")),
                task("Tax", hoursAgo(30)),
                task("Huge essay", Instant.parse("2026-12-31T20:00:00Z"), minutes = 3000),
                task("Done", Instant.parse("2026-12-31T17:00:00Z"), done = true),
                task("Someday", null),
            ),
            listOf(event("Dentist", "2026-12-31T09:30:00Z"), event("Gone", "2026-12-31T05:00:00Z")),
        )
        assertEquals("09:30 Dentist", agenda.today[0])
        assertTrue(agenda.today.any { it.startsWith("Due 17:00: Report") })
        assertTrue(agenda.today.any { it.startsWith("Overdue: Tax") })
        assertTrue(agenda.today.single { "Huge essay" in it }, agenda.today.single { "Huge essay" in it }.contains("("))
        assertEquals(4, agenda.today.size)
    }

    @Test fun theWeekHoldsTheNextSixDays() {
        val agenda = agendaOf(
            listOf(task("Essay", Instant.parse("2027-01-04T12:00:00Z")), task("Later", Instant.parse("2027-01-20T12:00:00Z"))),
            listOf(event("Party", "2027-01-02T19:00:00Z"), event("Far", "2027-01-09T19:00:00Z")),
        )
        assertEquals(listOf("Sat 19:00 Party", "Mon due: Essay"), agenda.week)
        assertTrue(agenda.today.isEmpty())
    }

    @Test fun habitsAreTheRepeatsThatCountFromCompletion() {
        val agenda = agendaOf(
            listOf(
                task("Stretch", Instant.parse("2026-12-31T21:00:00Z"), recurrence = afterDone),
                task("Water plants", hoursAgo(20), recurrence = afterDone),
                task("Floss", null, recurrence = afterDone),
                task("Not yet", null, start = Instant.parse("2027-01-02T00:00:00Z"), recurrence = afterDone),
                task("Weekly call", Instant.parse("2026-12-31T21:00:00Z"), recurrence = """{"every":1,"unit":"week"}"""),
            ),
        )
        assertEquals(listOf("Water plants (overdue)", "Stretch", "Floss"), agenda.habits)
        assertEquals(1, agenda.today.size)
        assertTrue("Weekly call" in agenda.today[0])
    }

    @Test fun deliveryWaitsForTheTimeAndCatchesUpOnce() {
        val at = 7 * 60
        assertFalse(isDailyDue(LocalDateTime.parse("2026-12-31T06:59"), at, null))
        assertTrue(isDailyDue(LocalDateTime.parse("2026-12-31T07:00"), at, null))
        assertTrue(isDailyDue(LocalDateTime.parse("2026-12-31T22:00"), at, "2026-12-30"))
        assertFalse(isDailyDue(LocalDateTime.parse("2026-12-31T22:00"), at, "2026-12-31"))
    }

    private val settings = NewsSettings()
    private val reader = NewsReader { source ->
        if (source.id == "bbc") listOf(item("BBC", "Comet visible this weekend")) else emptyList()
    }
    private val older = listOf(item("NPR", "Election called early", age = 48), item("NPR", "Ancient", age = 500))

    @Test fun aWeekdayBriefingHasNoRoundupButKeepsTheWeeksItems() {
        val made = makeBriefing(settings, Agenda(), reader, older, null, NOW, ZONE)
        assertNull(made.briefing.weekly)
        assertEquals(listOf("Comet visible this weekend"), made.briefing.news.stories.map { it.title })
        assertEquals(setOf("Comet visible this weekend", "Election called early"), made.history.map { it.title }.toSet())
        assertFalse(made.nothingLoaded)
    }

    @Test fun theWeeklyDayAddsARoundup() {
        val sunday = Instant.parse("2027-01-03T08:00:00Z")
        val made = makeBriefing(settings, Agenda(), NewsReader { emptyList() }, older, null, sunday, ZONE)
        assertTrue(made.briefing.news.stories.isEmpty())
        assertEquals(listOf("Election called early"), made.briefing.weekly!!.stories.map { it.title })
    }

    @Test fun aSwitchedOffSourceDropsOutOfTheWeekToo() {
        val made = makeBriefing(settings.switched("npr", false), Agenda(), reader, older, null, NOW, ZONE)
        assertTrue(made.history.none { it.sourceId == "npr" })
    }

    @Test fun everySourceFailingIsSaidAndStillLeavesTheDay() {
        val made = makeBriefing(settings, Agenda(today = listOf("09:30 Dentist")), { throw java.io.IOException() }, emptyList(), null, NOW, ZONE)
        assertTrue(made.nothingLoaded)
        assertEquals(5, made.briefing.failed.size)
        assertEquals("09:30 Dentist", notificationText(made.briefing))
        assertEquals("Nothing due today", notificationText(made.briefing.copy(agenda = Agenda())))
    }

    @Test fun aBriefingAndItsWeeklySurviveSaving() {
        val sunday = Instant.parse("2027-01-03T08:00:00Z")
        val ai = AiProvider { _, _ -> """{"themes":[{"synthesis":"Vote set.","items":["n1"]}],"notable":[]}""" }
        val made = makeBriefing(settings, Agenda(listOf("a"), listOf("b"), listOf("c")), reader, older, ai, sunday, ZONE)
        assertEquals(made.briefing, DailyBriefing.fromJson(made.briefing.toJson()))
        assertNull(DailyBriefing.fromJson("junk"))
        assertEquals(made.history, historyFromJson(historyToJson(made.history)))
        assertTrue(historyFromJson(null).isEmpty())
    }
}
