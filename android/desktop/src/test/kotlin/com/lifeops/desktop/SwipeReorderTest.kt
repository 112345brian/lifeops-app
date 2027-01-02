package com.lifeops.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.RoutineLane
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ui.TodaySummary
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeReorderTest {
    /** Swipes right across height [y], reordering the list half way through if asked. */
    private fun swipe(y: Float, reorder: Boolean): List<String> {
        val done = mutableListOf<String>()
        var order by mutableStateOf(listOf("first", "second"))
        var time = 0L
        val scene = ImageComposeScene(width = 400, height = 900, density = Density(1f)) {
            LifeOpsTheme {
                TodaySummary(
                    briefing = BriefingState.empty(),
                    nextTasks = NextTasksState(tasks = emptyList()),
                    routines = order.map { id -> RoutineLane(id, id, "Due", RowActions(onDone = { done += id }), due = true) },
                )
            }
        }
        fun frame() {
            time += 16_000_000
            scene.render(time)
        }
        fun pointer(type: PointerEventType, x: Float) {
            scene.sendPointerEvent(type, Offset(x, y), timeMillis = time / 1_000_000)
            frame()
        }
        try {
            frame()
            pointer(PointerEventType.Press, 10f)
            for (x in 1..4) pointer(PointerEventType.Move, 10f + x * 40)
            if (reorder) {
                order = order.reversed()
                repeat(3) { frame() }
            }
            for (x in 5..9) pointer(PointerEventType.Move, 10f + x * 40)
            pointer(PointerEventType.Release, 370f)
            repeat(120) { frame() }
        } finally {
            scene.close()
        }
        return done
    }

    @Test
    fun `a swipe acts on the row it started on when the list re-sorts`() {
        val y = (0..900 step 4).first { swipe(it.toFloat(), reorder = false) == listOf("first") } + 12f
        assertEquals(listOf("first"), swipe(y, reorder = false))
        assertEquals(listOf("first"), swipe(y, reorder = true))
    }
}
