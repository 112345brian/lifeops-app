package com.lifeops.briefing

import com.lifeops.briefing.ui.markdownText
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    private fun plain(text: String) = markdownText(text).text

    @Test fun marksAreRemoved() {
        assertEquals("Essay: 2 h of code", plain("**Essay**: *2 h* of `code`"))
        assertEquals("Plan\n• read\n• write", plain("## Plan\n- read\n* write"))
    }

    @Test fun whatIsNotMarkdownStays() {
        assertEquals("2 * 3 * 4, a ** b, my_file_name", plain("2 * 3 * 4, a ** b, my_file_name"))
        assertEquals("", plain("  "))
    }
}
