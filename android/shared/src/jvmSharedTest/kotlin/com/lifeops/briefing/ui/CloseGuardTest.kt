package com.lifeops.briefing.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Closing the editor with typed changes asks instead of dropping them. */
class CloseGuardTest {
    private var closed = 0
    private val guard = CloseGuard { closed++ }

    @Test
    fun `an untouched editor closes at once`() {
        guard.request()
        assertEquals(1, closed)
    }

    @Test
    fun `a changed one asks first`() {
        guard.dirty = true
        guard.request()
        assertEquals(0, closed)
        assertTrue(guard.asking)
    }
}
