package com.lifeops.briefing.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteFormatTest {
    /** The text with the selection in brackets, or a bar at the cursor. */
    private fun NoteEdit.shown() = if (start == end) text.substring(0, start) + "|" + text.substring(start)
    else text.substring(0, start) + "<" + text.substring(start, end) + ">" + text.substring(end)

    private fun marked(text: String, from: Int, to: Int, format: NoteFormat) = formatNotes(text, from, to, format).shown()

    @Test
    fun `a mark goes round the selection and comes off again`() {
        assertEquals("a **<bc>** d", marked("a bc d", 2, 4, NoteFormat.BOLD))
        assertEquals("a <bc> d", marked("a **bc** d", 4, 6, NoteFormat.BOLD))
        assertEquals("~~<a>~~", marked("a", 0, 1, NoteFormat.STRIKE))
        assertEquals("**|**", marked("", 0, 0, NoteFormat.BOLD))
    }

    @Test
    fun `italic and bold do not eat each other's stars`() {
        assertEquals("***<a>***", marked("**a**", 2, 3, NoteFormat.ITALIC))
        assertEquals("**<a>**", marked("***a***", 3, 4, NoteFormat.ITALIC))
        assertEquals("*<a>*", marked("***a***", 3, 4, NoteFormat.BOLD))
    }

    @Test
    fun `a selection from end to start or past the text is taken as it lies`() {
        assertEquals("*<ab>*", marked("ab", 2, 0, NoteFormat.ITALIC))
        assertEquals("ab*|*", marked("ab", 9, 9, NoteFormat.ITALIC))
    }

    @Test
    fun `list marks go before every selected line`() {
        assertEquals("<1. one\n2. two>\nthree", marked("one\ntwo\nthree", 0, 8, NoteFormat.NUMBERED))
        assertEquals("<- [ ] one\n- [ ] two>", marked("- one\n2. two", 0, 12, NoteFormat.CHECKLIST))
        assertEquals("<one\ntwo>", marked("- one\n- two", 0, 11, NoteFormat.BULLET))
        assertEquals("- one|", marked("one", 3, 3, NoteFormat.BULLET))
        assertEquals("one|", marked("- [x] one", 9, 9, NoteFormat.CHECKLIST))
        assertEquals("- |", marked("", 0, 0, NoteFormat.BULLET))
        assertEquals("- |\ntwo", marked("\ntwo", 0, 0, NoteFormat.BULLET))
    }

    @Test
    fun `a link leaves what is still to be typed selected`() {
        assertEquals("[site](<url>)", marked("site", 0, 4, NoteFormat.LINK))
        assertEquals("go [<text>](url)", marked("go ", 3, 3, NoteFormat.LINK))
    }
}
