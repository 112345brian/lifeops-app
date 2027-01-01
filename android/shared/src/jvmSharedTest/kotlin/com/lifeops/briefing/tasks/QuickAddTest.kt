package com.lifeops.briefing.tasks

import com.lifeops.briefing.PlatformTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class QuickAddTest : PlatformTest() {
    // A Sunday afternoon.
    private val now = LocalDateTime.parse("2026-12-27T14:00")

    private fun parse(line: String) = parseQuickAdd(line, now)
    private fun due(line: String) = parse(line).deadline?.toString()

    @Test fun `a full line`() {
        val task = parse("essay 2h @friday !high every week")
        assertEquals(
            QuickAdd("essay", 120, LocalDateTime.parse("2027-01-01T23:59"), 1, QuickRepeat(1, "week")),
            task,
        )
        assertEquals("2 h · Due Fri Jan 1, 11:59 PM · High · Every week", task.summary())
    }

    @Test fun durations() {
        val cases = mapOf("30m" to 30L, "45min" to 45L, "90mins" to 90L, "1.5h" to 90L, "1h30" to 90L, "2hrs" to 120L,
            "for 3h" to 180L)
        cases.forEach { (text, minutes) ->
            assertEquals(text, QuickAdd("read", minutes), parse("read $text"))
        }
    }

    @Test fun deadlines() {
        assertEquals("2026-12-27T23:59", due("x today"))
        assertEquals("2026-12-28T23:59", due("x tomorrow"))
        assertEquals("2026-12-28T23:59", due("x monday"))
        assertEquals("2026-12-27T23:59", due("x sunday"))
        assertEquals("2027-01-03T23:59", due("x next sunday"))
        assertEquals("2027-01-03T09:00", due("x sunday 9am"))
        assertEquals("2027-01-01T17:00", due("x friday 17:00"))
        assertEquals("2027-01-01T17:30", due("x by friday at 5:30pm"))
        assertEquals("2027-01-01T23:59", due("x due fri"))
        assertEquals("2027-01-04T23:59", due("x 2027-01-04"))
        assertEquals("2027-01-04T23:59", due("x jan 4"))
        assertEquals("2027-01-04T23:59", due("x 4th January"))
        assertEquals("2027-01-04T23:59", due("x @1/4"))
        assertEquals("2027-12-20T23:59", due("x dec 20"))
        assertEquals("2026-12-27T17:00", due("x 5pm"))
        assertEquals("2026-12-28T09:00", due("x at 9:00"))
        assertEquals("2026-12-28T12:00", due("x @noon"))
        assertEquals("2026-12-27T00:30", due("x today 12:30am"))
    }

    @Test fun `priority and repeats`() {
        assertEquals(2, parse("x !asap").priority)
        assertEquals("ASAP", parse("x !asap").summary())
        assertEquals(2, parse("x !highest").priority)
        assertEquals(-1, parse("x !low").priority)
        assertEquals("Low", parse("x !low").summary())
        assertEquals(2, parse("x !URGENT").priority)
        assertEquals(0, parse("x !normal").priority)
        assertEquals(QuickRepeat(1, "day"), parse("x daily").repeat)
        assertEquals(QuickRepeat(2, "week"), parse("x every 2 weeks").repeat)
        assertEquals(QuickRepeat(3, "month"), parse("x every 3 months").repeat)
        val weekly = parse("trash every friday")
        assertEquals(QuickAdd("trash", deadline = LocalDateTime.parse("2027-01-01T23:59"), repeat = QuickRepeat(1, "week")), weekly)
    }

    @Test fun `markers count in the middle, plain words only at the end`() {
        val task = parse("call @friday the bank !high about fees")
        assertEquals("call the bank about fees", task.title)
        assertEquals(1, task.priority)
        assertEquals("2027-01-01T23:59", task.deadline.toString())
        assertEquals("2027-01-01T17:00", due("send @friday 5pm the slides"))
    }

    @Test fun `ordinary titles survive intact`() {
        listOf(
            "Email bob@example.com about the invoice",
            "Meet @john for lunch",
            "Yahoo! mail cleanup",
            "Fix the !important rule in style.css",
            "Buy 2 tickets",
            "Read pages 30-45 of chapter 3",
            "Memorise John 3:16",
            "Review section 1/4",
            "Order iPhone 15",
            "Watch Friday Night Lights",
            "Plan tomorrow's meeting",
            "Ask why the sun",
            "Take the SAT",
            "Call 911",
            "Renew passport by mail",
            "Room 101 @ 5",
            "Buy  milk,   eggs!",
            "Figure out every year",
            "Version 2.0.1 release notes",
            "Feb 30",
            "Pay $5,000 (50%) #taxes",
            "Read \"Come Monday\"",
            "Drive 500000000h",
            "",
        ).forEach {
            val task = parse(it)
            assertFalse("read something from: $it", task.understoodSomething)
            assertEquals(it, task.title)
        }
    }

    @Test fun `quotes keep text out of the reading`() {
        assertEquals(QuickAdd("watch \"Freaky Friday\"", 120), parse("watch \"Freaky Friday\" 2h"))
    }

    @Test fun `a line that is only details is a title`() {
        listOf("tomorrow", "2h", "friday !high").forEach { assertEquals(QuickAdd(it), parse(it)) }
    }

    @Test fun `a second value of a kind stays in the title`() {
        val task = parse("move friday meeting notes monday")
        assertEquals("move friday meeting notes", task.title)
        assertEquals("2026-12-28T23:59", task.deadline.toString())
        assertEquals("compare 1h 2h", parse("compare 1h 2h 3h").title)
    }

    @Test fun `empty, blank, NUL and very long input`() {
        assertEquals(QuickAdd(""), parse("   "))
        assertEquals("ab", parse("a\u0000b").title)
        val long = "word ".repeat(100_000).trim() + " friday"
        assertEquals(long, parse(long).title)
        assertNull(parse(long).deadline)
        assertTrue(parse("@".repeat(999)).title.startsWith("@"))
    }

    @Test fun `the recurrence form`() {
        val weekly = org.json.JSONObject(QuickRepeat(2, "week").toJson(null))
        assertEquals(listOf(2, "week", 2), listOf(weekly.getInt("every"), weekly.getString("unit"), weekly.length()))
        assertTrue(QuickRepeat(1, "month").toJson(LocalDateTime.parse("2027-01-31T23:59")).contains("\"day\":31"))
    }

    private fun start(line: String) = parse(line).startAt?.toString()

    @Test fun `when it can be started`() {
        val task = parse("essay 2h from friday")
        assertEquals(QuickAdd("essay", 120, startAt = LocalDateTime.parse("2027-01-01T00:00")), task)
        assertTrue(task.understoodSomething)
        assertEquals("2 h · From Fri Jan 1", task.summary())
        assertEquals("2026-12-28T00:00", start("essay starting tomorrow"))
        assertEquals("2027-01-05T00:00", start("essay not before jan 5"))
        assertEquals("2026-12-28T09:00", start("essay from monday 9am"))
        // Today has started; a time today that has passed means next week.
        assertEquals("2026-12-27T00:00", start("essay from sunday"))
        assertEquals("2027-01-03T09:00", start("essay from sunday 9am"))
    }

    @Test fun `a due weekday follows the start`() {
        val task = parse("essay from jan 10 due friday")
        assertEquals("2027-01-10T00:00", task.startAt?.toString())
        assertEquals("2027-01-15T23:59", task.deadline?.toString())
        assertEquals("essay", task.title)
    }

    @Test fun `from without a date stays in the title`() {
        listOf("call mum from work", "a letter from", "from friday",
            "bread not before noon", "pick up \"from friday\"").forEach {
            assertNull(it, parse(it).startAt)
            assertEquals(it, parse(it).title)
        }
        assertNull(parse("essay from feb 30").startAt)
    }
}
