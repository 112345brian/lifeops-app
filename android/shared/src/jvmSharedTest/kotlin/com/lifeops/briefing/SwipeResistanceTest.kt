package com.lifeops.briefing

import com.lifeops.briefing.ui.resisted
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class SwipeResistanceTest {
    @Test fun theRowFollowsLessAndLessAndNeverReachesTheLimit() {
        assertEquals(0f, resisted(0f, 100f), 0.001f)
        assertEquals(50f, resisted(100f, 100f), 0.001f)
        assertEquals(-50f, resisted(-100f, 100f), 0.001f)
        assertTrue(resisted(200f, 100f) - resisted(100f, 100f) < 50f)
        assertTrue(resisted(1_000_000f, 100f) < 100f)
    }
}
