package com.lifeops.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.ui.LifeOpsTheme
import com.lifeops.briefing.ui.MissingSource
import com.lifeops.briefing.ui.RoutineLane
import com.lifeops.briefing.ui.RowActions
import com.lifeops.briefing.ui.TodaySummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

private const val WIDE = 400
private const val TALL = 1100

/** Real pointer events on the drawn screen: taps and swipes, at 1 px to the dp. */
class TodayGestureTest {
    private class Screen(content: @Composable () -> Unit) {
        private var time = 0L
        private val scene = ImageComposeScene(width = WIDE, height = TALL, density = Density(1f)) { LifeOpsTheme { content() } }

        init {
            frame()
        }

        private fun frame() {
            time += 16_000_000
            scene.render(time)
        }

        private fun pointer(type: PointerEventType, x: Float, y: Float) {
            scene.sendPointerEvent(type, Offset(x, y), timeMillis = time / 1_000_000)
            frame()
        }

        fun tap(x: Float, y: Float) {
            pointer(PointerEventType.Press, x, y)
            pointer(PointerEventType.Release, x, y)
            repeat(5) { frame() }
        }

        fun swipe(from: Float, to: Float, y: Float) {
            pointer(PointerEventType.Press, from, y)
            for (step in 1..8) pointer(PointerEventType.Move, from + (to - from) * step / 8, y)
            pointer(PointerEventType.Release, to, y)
            repeat(120) { frame() }
        }

        fun close() = scene.close()
    }

    /** What the screen reports after [gesture], on a screen fresh each time. */
    private fun report(content: @Composable (MutableList<String>) -> Unit, gesture: Screen.() -> Unit): List<String> {
        val said = mutableListOf<String>()
        val screen = Screen { content(said) }
        try {
            screen.gesture()
        } finally {
            screen.close()
        }
        return said
    }

    /** The first height, a little way into the row, where [gesture] makes the screen say [word]. */
    private fun find(content: @Composable (MutableList<String>) -> Unit, word: String, gesture: Screen.(Float) -> Unit): Float? =
        (0 until TALL step 6).firstOrNull { y -> word in report(content) { gesture(y.toFloat()) } }?.let { it + 10f }

    private fun actions(said: MutableList<String>) = RowActions(
        onDone = { said += "done" }, onSkip = { said += "skip" }, onOpen = { said += "open" },
    )

    private fun rowDoesAll(content: @Composable (MutableList<String>) -> Unit, check: Float, skips: Boolean = true) {
        val y = find(content, "done") { tap(check, it) }
        assertNotNull("no round check", y)
        assertEquals(listOf("done"), report(content) { tap(check, y!!) })
        assertEquals(listOf("open"), report(content) { tap(120f, y!!) })
        assertEquals(listOf("done"), report(content) { swipe(40f, 340f, y!!) })
        if (skips) assertEquals(listOf("skip"), report(content) { swipe(340f, 40f, y!!) })
    }

    @Test
    fun `a task is ticked, opened and swiped done`() = rowDoesAll({ said ->
        TodaySummary(
            BriefingState.empty(), NextTasksState(listOf(NextTask("t", "Essay", null))),
            onComplete = { said += "done" }, onOpenTask = { said += "open" },
        )
    }, check = 364f, skips = false)

    @Test
    fun `a routine is ticked, opened and swiped both ways`() = rowDoesAll({ said ->
        TodaySummary(
            BriefingState.empty(), NextTasksState.empty(), loading = true,
            routines = listOf(RoutineLane("meal", "Meal prep", "Due", actions(said), due = true)),
        )
    }, check = 374f)

    private val reasons = BriefingState.empty().copy(
        reasons = listOf(AttentionReason("coursework", "watch", "Essay", "Due today", null)),
    )

    @Test
    fun `a reason on the sign is ticked, opened and swiped both ways`() = rowDoesAll({ said ->
        TodaySummary(reasons, NextTasksState.empty(), reasonActions = { actions(said) })
    }, check = 360f)

    @Test
    fun `being behind at the gym is not ticked off like a task`() {
        val behind = BriefingState.empty().copy(reasons = listOf(AttentionReason("gym", "watch", "Gym behind", "Go next chance", null)))
        val content: @Composable (MutableList<String>) -> Unit = { said ->
            TodaySummary(behind, NextTasksState.empty(), reasonActions = { actions(said) })
        }
        assertEquals(null, find(content, "done") { tap(360f, it) })
    }

    @Test
    fun `the gym card is ticked and opened`() {
        val content: @Composable (MutableList<String>) -> Unit = { said ->
            TodaySummary(
                BriefingState.empty().copy(gymLast7d = 1, gymTarget = 4), NextTasksState.empty(), loading = true,
                gym = actions(said),
            )
        }
        val y = find(content, "done") { tap(364f, it) }
        assertNotNull(y)
        assertEquals(listOf("open"), report(content) { tap(60f, y!!) })
    }

    @Test
    fun `a missing source is a row to tap`() {
        val content: @Composable (MutableList<String>) -> Unit = { said ->
            TodaySummary(
                BriefingState.empty(), NextTasksState.empty(),
                missing = listOf(MissingSource("Connect FlowSavvy") { said += "connect" }),
            )
        }
        assertNotNull(find(content, "connect") { tap(120f, it) })
    }

    @Test
    fun `the update comes first and a swipe turns to the list, where rows still swipe`() {
        val content: @Composable (MutableList<String>) -> Unit = { said ->
            TodaySummary(
                reasons, NextTasksState.empty(), reasonActions = { actions(said) },
                update = "**Do the essay first.**",
            )
        }
        // No row to act on while the update is showing.
        assertNull(find(content, "done") { swipe(40f, 340f, it) })
        // Swiped to the second page by its date line, the reason is there to swipe.
        val y = find(content, "done") {
            swipe(340f, 40f, 20f)
            swipe(40f, 340f, it)
        }
        assertNotNull(y)
        assertEquals(listOf("skip"), report(content) { swipe(340f, 40f, 20f); swipe(340f, 40f, y!!) })
    }

    @Test
    fun `a FlowSavvy tick waits to be sent and can be taken back`() {
        val sent = mutableListOf<String>()
        val ticks = Ticks(CoroutineScope(Dispatchers.Unconfined), wait = 100)
        ticks.later("a", "Essay") { sent += "a" }
        assertEquals(setOf("a"), ticks.sending)
        ticks.undo()
        Thread.sleep(300)
        assertEquals(emptyList<String>(), sent)
        assertEquals(emptySet<String>(), ticks.sending)

        ticks.later("b", "Laundry") { sent += "b" }
        // The next tick sends the one still waiting.
        ticks.later("c", "Bank") { sent += "c" }
        assertEquals(listOf("b"), sent)
        Thread.sleep(300)
        assertEquals(listOf("b", "c"), sent)
        assertNull(ticks.title)
    }

    @Test
    fun `a shared task is ticked at once and undo reopens it`() {
        val said = mutableListOf<String>()
        val ticks = Ticks(CoroutineScope(Dispatchers.Unconfined), wait = 60_000)
        ticks.done("Essay", undo = { said += "open" }) { said += "done" }
        ticks.undo()
        ticks.undo()
        assertEquals(listOf("done", "open"), said)
    }
}
