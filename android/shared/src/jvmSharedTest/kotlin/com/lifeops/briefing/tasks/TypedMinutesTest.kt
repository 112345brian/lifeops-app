package com.lifeops.briefing.tasks

import com.lifeops.briefing.ui.typedMinutes
import org.junit.Assert.assertEquals
import org.junit.Test

class TypedMinutesTest {
    @Test fun lengths() {
        assertEquals(90L, typedMinutes("1", " 30 "))
        assertEquals(5L, typedMinutes("", "5"))
        assertEquals(525_600L, typedMinutes("8760", ""))
        for ((h, m) in listOf("" to "", "0" to "0", "x" to "1", "-1" to "90", "1" to "-30", "8760" to "1", "99999999999999999" to "0")) {
            assertEquals("$h:$m", null, typedMinutes(h, m))
        }
    }
}
