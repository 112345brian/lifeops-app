package com.lifeops.briefing.voice

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandTest {
    /** A Tuesday. */
    private val now = LocalDateTime.of(2026, 12, 29, 9, 0)
    private fun parse(said: String) = parseVoice(said, now)

    private fun added(said: String) = (parse(said) as VoiceCommand.Add).task

    @Test
    fun aSpokenTaskKeepsItsTitleDurationAndDeadline() {
        val task = added("Add task essay draft for 2 hours due Friday")
        assertEquals("essay draft", task.title)
        assertEquals(120L, task.minutes)
        assertEquals(LocalDateTime.of(2027, 1, 1, 23, 59), task.deadline)
    }

    @Test
    fun spokenDurationsAndTimes() {
        assertEquals(30L, added("add reading half an hour").minutes)
        assertEquals(90L, added("add reading an hour and a half").minutes)
        assertEquals(150L, added("add reading two and a half hours").minutes)
        assertEquals(80L, added("add reading 1 hour and 20 minutes").minutes)
        assertEquals(45L, added("add reading, forty five minutes.").minutes)
        assertEquals("reading", added("add reading, forty five minutes.").title)
        assertEquals(LocalDateTime.of(2027, 1, 1, 17, 0), added("add reading due Friday at 5 p.m.").deadline)
        assertEquals(LocalDateTime.of(2026, 12, 30, 23, 59), added("add reading deadline tomorrow").deadline)
        assertEquals(1, added("add reading high priority").priority)
    }

    @Test
    fun waysToAdd() {
        assertEquals("call mom", added("add a task to call mom").title)
        assertEquals("call mom", added("new task call mom").title)
        assertEquals("call mom", added("Remind me to call mom").title)
        assertEquals("milk", added("please add milk").title)
    }

    @Test
    fun aNumberThatIsNotAtTheEndStaysAsSaid() {
        val task = added("add buy 2 hours of parking")
        assertEquals("buy 2 hours of parking", task.title)
        assertEquals(null, task.minutes)
        assertEquals("watch one hour photo", added("add watch one hour photo").title)
    }

    @Test
    fun actions() {
        assertEquals(VoiceCommand.Now, parse("What matters now?"))
        assertEquals(VoiceCommand.Now, parse("what's next"))
        assertEquals(VoiceCommand.Done("gym"), parse("done gym"))
        assertEquals(VoiceCommand.Done("essay draft"), parse("Mark essay draft as done."))
        assertEquals(VoiceCommand.Done("laundry"), parse("I finished laundry"))
        assertEquals(VoiceCommand.Done("laundry"), parse("laundry is done"))
        assertEquals(VoiceCommand.Skip("gym"), parse("skip gym"))
        assertEquals(VoiceCommand.Start("essay"), parse("start the timer for essay"))
        assertEquals(VoiceCommand.Start("essay"), parse("start essay"))
        assertEquals(VoiceCommand.Stop(null), parse("stop timer"))
        assertEquals(VoiceCommand.Stop(null), parse("Stop."))
        assertEquals(VoiceCommand.Stop("essay"), parse("stop the timer for essay"))
        assertEquals(VoiceCommand.Undo, parse("undo that"))
    }

    @Test
    fun breakingDownIsAskedAloneOrAfterAnAdd() {
        val add = parse("add essay for 2 hours and break it down.") as VoiceCommand.Add
        assertEquals("essay", add.task.title)
        assertEquals(120L, add.task.minutes)
        assertEquals(true, add.breakDown)
        assertEquals(false, (parse("add essay") as VoiceCommand.Add).breakDown)
        assertEquals(VoiceCommand.BreakDown(null), parse("Break it down"))
        assertEquals(VoiceCommand.BreakDown("essay"), parse("break down essay"))
        assertEquals(VoiceCommand.BreakDown("the essay"), parse("break the essay down"))
    }

    @Test
    fun addWinsOverTheWordsInsideIt() {
        assertEquals("skip the line tickets", added("add skip the line tickets").title)
    }

    @Test
    fun whatIsNotUnderstoodIsNotGuessed() {
        assertEquals(VoiceCommand.Unknown("laundry"), parse("laundry"))
        assertEquals(VoiceCommand.Unknown(""), parse("  "))
        assertEquals(VoiceCommand.Unknown("add"), parse("add"))
        assertEquals(VoiceCommand.Unknown("add a task"), parse("add a task"))
        assertEquals(VoiceCommand.Unknown("done"), parse("done"))
        assertEquals(VoiceCommand.Unknown("x".repeat(2000)), parse("x".repeat(2000)))
        assertEquals(VoiceCommand.Done("a b"), parse("done a\u0000 b"))
    }

    private val titles = listOf("Essay", "History essay", "Essay outline", "Gym", "Mom's gift", "Laundry", "Laundry")

    @Test
    fun matchingTakesAnExactTitleAndOtherwiseEveryCandidate() {
        fun match(said: String) = matchTitle(said, titles) { it }
        assertEquals(listOf("Essay"), match("essay"))
        assertEquals(listOf("History essay"), match("history"))
        assertEquals(listOf("History essay"), match("the history essay"))
        assertEquals(listOf("Mom's gift"), match("moms gift"))
        assertEquals(listOf("Laundry", "Laundry"), match("laundry"))
        assertEquals(listOf("Essay outline"), match("outline task"))
        assertEquals(listOf("Gym"), match("the gym routine"))
        assertEquals(emptyList<String>(), match("dishes"))
        // Too little to go on.
        assertEquals(emptyList<String>(), match("es"))
        assertEquals(emptyList<String>(), match(""))
    }
}
