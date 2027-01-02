package com.lifeops.briefing.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.lifeops.briefing.Learning
import com.lifeops.briefing.sync.SyncTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/** "Break down" leads to the steps editor, and the task screen's wording. */
// Its own Robolectric sandbox (the made-up package): work left on Compose's
// main-thread dispatcher by another screen test would stall this one.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["sandbox.issue5"])
class Issue5And19TaskScreenTest {
    private val task = SyncTask("t", "Problem set", 90 * 60_000L, earliestStartEpochMillis = 0)

    @Before
    fun noDialogYet() {
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        ShadowDialog.reset()
    }

    private fun idle() {
        wakeCompose()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun show(content: @Composable () -> Unit): FormHost {
        FormHost.content = content
        return Robolectric.buildActivity(FormHost::class.java).setup().get().also { idle() }
    }

    private fun nodes(view: View): List<SemanticsNode> =
        root(view)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun List<SemanticsNode>.has(label: String) =
        any { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }

    private fun List<SemanticsNode>.press(label: String) {
        first { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true &&
                node.config.getOrNull(SemanticsActions.OnClick) != null
        }.config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    private fun dialog(): List<SemanticsNode> {
        repeat(20) { if (ShadowDialog.getLatestDialog() == null) idle() }
        return nodes(ShadowDialog.getLatestDialog().window!!.decorView)
    }

    @Composable
    private fun Breakdown(shown: SyncTask, ask: (() -> Unit)? = null) {
        TaskBreakdown(shown, Learning(listOf(shown)).plan(shown), change = {}, finish = {}, unbreak = {}, ask = ask)
    }

    @Test
    fun `Break down opens the steps editor, with no Claude where it cannot run`() {
        val screen = show {
            Column {
                WaysOutButtons(task.id, null, onWay = {}, onBreakDown = {})
                Breakdown(task)
            }
        }
        nodes(screen.window.decorView).press("Break down")
        assertTrue(dialog().has("Subtasks"))
        assertFalse(dialog().has("Ask Claude"))
    }

    @Test
    fun `the steps editor asks Claude where it can`() {
        var asked = 0
        // Another id: an earlier test's screen may still be composed and would answer too.
        val other = task.copy(id = "asked")
        val screen = show {
            Column {
                WaysOutButtons(other.id, null, onWay = {}, onBreakDown = {})
                Breakdown(other) { asked++ }
            }
        }
        nodes(screen.window.decorView).press("Break down")
        dialog().press("Ask Claude")
        assertEquals(1, asked)
    }

    @Test
    fun `a task opened without asking shows no editor`() {
        show { Breakdown(task) }
        assertEquals(null, ShadowDialog.getLatestDialog())
    }

    @Test
    fun `the user's own figure is not labelled`() {
        val screen = nodes(show { Breakdown(task.copy(estimateGuessed = false)) }.window.decorView)
        assertTrue(screen.has("1 h 30 min"))
        assertTrue(screen.has("Use app estimate"))
    }
}
