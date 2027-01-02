package com.lifeops.briefing.tasks

import com.lifeops.briefing.voice.VoiceCommand
import com.lifeops.briefing.voice.parseVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class QuickAddPartTest {
    private val now = LocalDateTime.parse("2027-01-01T09:00")
    private val wholes = listOf(
        QuickWhole("m", "Move house"), QuickWhole("t", "Term paper"), QuickWhole("e", "Essay"),
        QuickWhole("e2", "Essay two"),
    )

    private fun read(line: String) = parseQuickAdd(line, now, wholes)

    @Test fun `a name or an unambiguous start of it names the whole`() {
        listOf("pack +move", "pack +Mov", "+move pack", "pack +move-house", "pack +movehouse").forEach {
            assertEquals(it, "m", read(it).partOf)
            assertEquals(it, "pack", read(it).title)
        }
        assertEquals("t", read("outline +term_paper").partOf)
        // The whole title wins over a longer one it starts.
        assertEquals("e", read("intro +essay").partOf)
        assertEquals("e2", read("intro +essayt").partOf)
    }

    @Test fun `what names nothing stays in the title`() {
        listOf("C++ +1 review", "learn C++", "ask about +garden", "intro +es", "say \"+move\"", "a + b", "+move",
            "pack+move").forEach {
            assertNull(it, read(it).partOf)
            assertEquals(it, read(it).title)
        }
        assertNull(parseQuickAdd("pack +move", now).partOf)
    }

    @Test fun `one whole is named and the rest of the line is still read`() {
        val found = read("pack +move 2h friday")
        assertEquals("pack", found.title)
        assertEquals("m", found.partOf)
        assertEquals("Move house", found.partOfTitle)
        assertEquals(120L, found.minutes)
        assertTrue(found.summary(), found.summary().endsWith("Part of Move house"))
        assertEquals("pack +term", read("pack +move +term").title)
        assertTrue(read("pack +move").understoodSomething)
    }

    @Test fun `a spoken line names a whole too`() {
        val added = parseVoice("add task pack +move for 2 hours", now, wholes) as VoiceCommand.Add
        assertEquals("pack", added.task.title)
        assertEquals("m", added.task.partOf)
    }

    @Test fun `start with a date is when it can be started`() {
        val found = parseQuickAdd("essay start monday", now)
        assertEquals("essay", found.title)
        assertEquals("2027-01-04T00:00", found.startAt.toString())
        assertNull(found.deadline)
        listOf("start the essay", "jump start", "start monday").forEach {
            assertEquals(it, parseQuickAdd(it, now).title)
            assertNull(it, parseQuickAdd(it, now).startAt)
        }
    }
}
