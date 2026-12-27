package com.lifeops.briefing

import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneBreakdownsTest {
    private val link = Attachment("aaaaaaaaaaaa", "t1", 1, Kind.LINK, url = "https://example.com")

    @Test
    fun `an attachment is shown as waiting until the computer has it`() {
        var r = Resources().with(link)
        assertEquals("Uploading", r.rows("t1").single().note)
        r = r.sent(link.id)
        assertEquals("Waiting for the computer", r.rows("t1").single().note)
        r = r.received(listOf(link), emptyList())
        assertEquals(null, r.rows("t1").single().note)
        assertTrue(r.mine.isEmpty())
    }

    @Test
    fun `what was removed here stays away, and the lines survive a restart`() {
        var r = Resources().received(listOf(link), emptyList())
        r = r.with(Attachment("bbbbbbbbbbbb", "t1", 2, Kind.REMOVE, ref = link.id))
        assertTrue(r.rows("t1").isEmpty())
        assertEquals(r, Resources.fromJson(r.toJson()))
        r = r.sent("bbbbbbbbbbbb").received(listOf(link), emptyList())
        assertTrue(r.rows("t1").isEmpty())
        assertTrue(Resources.fromJson("junk").mine.isEmpty())
    }
}
