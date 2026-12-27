package com.lifeops.briefing.availability

import com.lifeops.briefing.Anchor
import com.lifeops.briefing.rules.RoutineScripts
import com.lifeops.briefing.rules.RuleEngine
import com.lifeops.briefing.rules.RuleInput
import com.lifeops.briefing.rules.RuleRoutine
import java.time.LocalDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowScriptTest {
    private val routines = listOf(RuleRoutine("car", "Move the car", 1, 7, Anchor.WINDOW))

    private fun car(script: String?, now: LocalDateTime) = runBlocking {
        val out = RuleEngine(RoutineScripts()).evaluate(RuleInput(now, routines, emptyList()), script)
        assertNull(out.error, out.error)
        out.states.getValue("car")
    }

    @Test fun luaSetsAWindow() {
        val script = """car.window = "mon 18:00-07:00""""
        val closed = car(script, LocalDateTime.of(2027, 1, 4, 12, 0))
        assertFalse(closed.open)
        assertFalse(closed.due)
        val open = car(script, LocalDateTime.of(2027, 1, 5, 6, 0))
        assertTrue(open.open)
        assertTrue(open.due)
        assertEquals("mon 18:00-07:00", open.window)
    }

    @Test fun luaSetsAStartDate() {
        val script = """car.not_before = "2027-02-01""""
        assertFalse(car(script, LocalDateTime.of(2027, 1, 4, 12, 0)).due)
        assertTrue(car(script, LocalDateTime.of(2027, 2, 1, 12, 0)).due)
    }
}
