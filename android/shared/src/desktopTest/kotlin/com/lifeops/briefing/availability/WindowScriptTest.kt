package com.lifeops.briefing.availability

import com.lifeops.briefing.Anchor
import com.lifeops.briefing.rules.JavaScriptRuntime
import com.lifeops.briefing.rules.RuleEngine
import com.lifeops.briefing.rules.RuleInput
import com.lifeops.briefing.rules.RuleRoutine
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.scheduling.weekChange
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
        val out = RuleEngine(JavaScriptRuntime()).evaluate(RuleInput(now, routines, emptyList()), script)
        assertNull(out.error, out.error)
        out.states.getValue("car")
    }

    @Test fun aScriptSetsAWindow() {
        val script = """function rules(input) { return { routines: { car: { window: "mon 18:00-07:00" } } }; }"""
        val closed = car(script, LocalDateTime.of(2027, 1, 4, 12, 0))
        assertFalse(closed.open)
        assertFalse(closed.due)
        val open = car(script, LocalDateTime.of(2027, 1, 5, 6, 0))
        assertTrue(open.open)
        assertTrue(open.due)
        assertEquals("mon 18:00-07:00", open.window)
    }

    @Test fun aWindowOfSchedulingHoursGoesThroughAScript() = runBlocking {
        val hours = hourSets(nameChange("w", "Work") + weekChange("w", "mon 09:00-10:00") +
            nameChange("s", "School") + weekChange("s", "tue 09:00-10:00"))
        val gym = listOf(RuleRoutine("car", "Move the car", 1, 7, Anchor.WINDOW, window = "@s,@w"))
        suspend fun at(day: Int) = RuleEngine(JavaScriptRuntime())
            .evaluate(RuleInput(LocalDateTime.of(2027, 1, day, 9, 30), gym, emptyList(), hours = hours), """function rules(input) { return { routines: { car: { priority: 1 } } }; }""")
        for (day in listOf(4, 5)) {
            val out = at(day)
            assertNull(out.error, out.error)
            assertTrue(out.states.getValue("car").due)
        }
        assertFalse(at(6).states.getValue("car").open)
    }

    @Test fun aScriptSetsAStartDate() {
        val script = """function rules(input) { return { routines: { car: { notBefore: "2027-02-01" } } }; }"""
        assertFalse(car(script, LocalDateTime.of(2027, 1, 4, 12, 0)).due)
        assertTrue(car(script, LocalDateTime.of(2027, 2, 1, 12, 0)).due)
    }
}
