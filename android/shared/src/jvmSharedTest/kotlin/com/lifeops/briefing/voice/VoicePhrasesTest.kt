package com.lifeops.briefing.voice

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

class VoicePhrasesTest {
    private val now = LocalDateTime.parse("2027-01-01T09:00")
    private fun parse(said: String) = parseVoice(said, now)

    @Test fun `skipped, missed and went are read`() {
        assertEquals(VoiceCommand.Skip("the gym"), parse("I skipped the gym."))
        assertEquals(VoiceCommand.Skip("the gym"), parse("I missed the gym today"))
        assertEquals(VoiceCommand.Skip("gym"), parse("I\u2019ve skipped gym"))
        assertEquals(VoiceCommand.Done("the gym"), parse("I went to the gym"))
        assertEquals(VoiceCommand.Done("the gym"), parse("I just went to the gym this morning"))
        assertEquals(VoiceCommand.Skip("gym"), parse("skip gym"))
    }

    @Test fun `remind me needs no to`() {
        val added = (parse("remind me physio friday at 3pm") as VoiceCommand.Add).task
        assertEquals("physio", added.title)
        assertEquals("2027-01-01T15:00", added.deadline.toString())
        assertEquals("call mom", (parse("remind me to call mom") as VoiceCommand.Add).task.title)
        assertEquals("the bins", (parse("remind me about the bins") as VoiceCommand.Add).task.title)
        listOf("remind me", "remind me to", "remind me what is next").forEach {
            assertEquals(VoiceCommand.Unknown(it), parse(it))
        }
    }

    @Test fun `an event is not a task`() {
        assertEquals(VoiceCommand.AddEvent("dentist friday"), parse("add event dentist friday"))
        assertEquals(VoiceCommand.AddEvent("lunch"), parse("create a new calendar event called lunch"))
        assertEquals(VoiceCommand.AddEvent("dentist"), parse("put dentist on my calendar"))
        assertEquals(VoiceCommand.AddEvent(""), parse("add an event"))
        assertEquals("events page", (parse("add events page") as VoiceCommand.Add).task.title)
        assertEquals("x to calendar", (parse("add task x to calendar") as VoiceCommand.Add).task.title)
    }
}
