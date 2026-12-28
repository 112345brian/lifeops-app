package com.lifeops.briefing

import org.junit.Assert.assertEquals
import org.junit.Test

class DeadlineRiskTest {
    private fun assignment(title: String, dueInHours: Double, remainingMin: Double, progress: Double = 0.0) =
        Assignment(title = title, dueInHours = dueInHours, remainingMin = remainingMin, progress = progress)

    @Test
    fun heavyAndSoonAndNotStartedIsAtRisk() {
        val heavy = assignment("Exam prep", 24.0, 240.0)
        val others = listOf(
            assignment("Reading quiz", 24.0, 60.0),
            assignment("Started", 24.0, 180.0, progress = 60.0),
            assignment("Far off", 72.0, 300.0),
            Assignment(),
        )
        assertEquals(listOf(heavy), atRiskAssignments(others + heavy))
    }
}
