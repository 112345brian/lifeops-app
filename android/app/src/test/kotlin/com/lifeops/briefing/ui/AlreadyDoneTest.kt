package com.lifeops.briefing.ui

import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.status
import com.lifeops.briefing.data.toRoutine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import com.lifeops.briefing.routines.RoutineView

class AlreadyDoneTest {
    private val today = LocalDate.of(2026, 12, 27)

    private fun view(times: Int, done: Set<LocalDate>): RoutineView {
        val routine = RoutineEntity("plants", "Plants", times, 7, RoutineEntity.ANCHOR_WINDOW, RoutineEntity.ON_DUE_NOTIFY)
        return RoutineView(
            routine = routine,
            status = status(routine.toRoutine(), emptyList(), LocalDateTime.of(2026, 12, 27, 12, 0)),
            skipped = false,
            skippedOn = null,
            doneDays = done,
        )
    }

    @Test
    fun `only a once-a-period routine done today refuses another done`() {
        assertTrue(view(1, setOf(today)).alreadyDone(today))
        assertFalse(view(1, setOf(today.minusDays(1))).alreadyDone(today))
        assertFalse(view(4, setOf(today)).alreadyDone(today))
    }
}
