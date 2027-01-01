package com.lifeops.briefing.ui

import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.data.TaskOptions
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class AddOutsideTest {
    // A Friday.
    private val now = Instant.parse("2027-01-01T09:00:00Z")

    @Test
    fun `the notice says when the task landed`() {
        assertEquals("Added", addedText(null, now, ZoneOffset.UTC))
        assertEquals("Added · Thu 3:00 PM", addedText(Instant.parse("2027-01-07T15:00:00Z"), now, ZoneOffset.UTC))
        assertEquals("Added · Fri Jan 8, 3:00 PM",
            addedText(Instant.parse("2027-01-08T15:00:00Z"), now, ZoneOffset.UTC))
    }

    @Test
    fun `shared notes follow typed ones`() {
        val draft = TaskDraft("Read", 30, null, 0, null, "", true)
        assertEquals(draft, draft.withNotes(""))
        assertEquals("https://x.test/a", draft.withNotes("https://x.test/a").options.details?.notes)
        val typed = draft.copy(options = TaskOptions(details = TaskDetails(notes = "Mine")))
        assertEquals("Mine\n\nTheirs", typed.withNotes("Theirs").options.details?.notes)
    }
}
