package com.lifeops.briefing.daily

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RefreshProblemTest {
    @Test
    fun saysTheKindOfFailure() {
        assertEquals("Couldn't refresh: a file or the network could not be read", refreshProblem(IOException()))
        assertEquals("Couldn't refresh: permission was refused", refreshProblem(SecurityException()))
        assertEquals("Couldn't refresh: unexpected error (IllegalStateException)", refreshProblem(IllegalStateException()))
    }

    /** A message can quote a feed address with a key in it. */
    @Test
    fun neverQuotesTheMessage() {
        val address = "https://example.com/feed?api-key=invented"
        listOf(IOException(address), SecurityException(address), RuntimeException(address))
            .forEach { assertFalse(address in refreshProblem(it)) }
    }
}
