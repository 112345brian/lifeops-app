package com.lifeops.briefing.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LeadAndRestTest {
    @Test
    fun `the first line leads and the others follow`() {
        assertEquals("One." to "Two.\nThree.", leadAndRest("One.\nTwo.\nThree."))
    }

    @Test
    fun `a single line has no rest`() {
        assertEquals("Only." to "", leadAndRest("  Only.  \n"))
    }

    @Test
    fun `blank text is blank`() {
        assertEquals("" to "", leadAndRest("   "))
    }
}
