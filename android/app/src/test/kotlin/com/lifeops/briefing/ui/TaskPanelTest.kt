package com.lifeops.briefing.ui

import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposedStep
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.lifeops.briefing.Pomodoro
import com.lifeops.briefing.data.OwnedTaskEntity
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
import java.io.File
import java.time.Duration
import java.time.Instant

/** Everything that can be done with a task is on its screen. */
// Its own Robolectric sandbox (the made-up package): work left on Compose's
// main-thread dispatcher by another screen test would stall this one.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["sandbox.panel"])
class TaskPanelTest {
    private val now = Instant.parse("2027-01-04T12:00:00Z")
    private val millis = now.toEpochMilli()
    private val task = OwnedTaskEntity("local:1", "Laundry", 30 * 60_000L, earliestStartEpochMillis = 0)
    private val other = OwnedTaskEntity("local:2", "Buy soap", 15 * 60_000L, earliestStartEpochMillis = 0)

    private val calls = mutableListOf<String>()
    private val actions = object : TaskPanelActions {
        override fun changeOther(id: String, edit: (SyncTask) -> SyncTask) { calls += "change $id" }
        override fun start() { calls += "start" }
        override fun stop() { calls += "stop" }
        override fun partDone() { calls += "part" }
        override fun nextBlock() { calls += "next" }
        override fun finish(edit: (SyncTask) -> SyncTask) { calls += "finish" }
        override fun change(edit: (SyncTask) -> SyncTask) { calls += "change" }
        override fun finishItem(item: String) { calls += "item $item" }
        override fun undoBreakdown() { calls += "unbreak" }
    }

    /** An open menu asks for a frame constantly; without a delay the clock never gets past it. */
    @Before
    fun pacedFrames() = org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))

    private fun idle() {
        // An earlier test can leave Compose's own notifier on a looper that no longer runs.
        wakeCompose()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun show(shown: OwnedTaskEntity, started: Long? = null, block: Pomodoro.Block? = null): FormHost {
        FormHost.content = {
            // Scrolled, as on its screen.
            Column(Modifier.verticalScroll(rememberScrollState())) {
                TaskPanel(shown, listOf(shown, other), now, null, started, block, busy = false, actions = actions) {
                    Text("Attachments")
                }
            }
        }
        val host = Robolectric.buildActivity(FormHost::class.java).setup()
        idle()
        return host.get()
    }

    private fun FormHost.nodes(): List<SemanticsNode> =
        root(window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun SemanticsNode.says(label: String) =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true

    private fun FormHost.has(label: String) = nodes().any { it.says(label) }

    private fun FormHost.press(label: String) {
        nodes().first { it.says(label) && it.config.getOrNull(SemanticsActions.OnClick) != null }
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    /** Presses [label] in the dialog on top, which is a window of its own. */
    private fun confirm(label: String) {
        // In a long run the dialog can take a few more turns to appear.
        repeat(20) { if (org.robolectric.shadows.ShadowDialog.getLatestDialog() == null) idle() }
        val window = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!
        root(window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .first { it.says(label) && it.config.getOrNull(SemanticsActions.OnClick) != null }
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    @Test
    fun `the assessment is closed until asked for and can be cleared`() {
        val screen = show(task.copy(assessment = "{\"text\":\"Two loads\"}"))
        assertTrue(screen.has("Assessment"))
        assertTrue(!screen.has("Clear"))
        screen.press("Assessment")
        screen.press("Clear")
        assertEquals(listOf("change local:1"), calls)
    }

    @Test
    fun `an open task is timed from its menu, not from buttons on the panel`() {
        val menu = timingMenu(task, later = false, started = null, actions = actions)
        assertEquals(listOf("Start timer"), menu.map { it.first })
        menu.forEach { it.second() }
        assertEquals(listOf("start"), calls)
        assertTrue(timingMenu(task, later = true, started = null, actions = actions).isEmpty())
        val screen = show(task)
        for (label in listOf("Start", "Log 15 min", "Add next", "Done", "Delete", "Edit")) assertFalse(label, screen.has(label))
        assertTrue(screen.has("Attachments"))
    }

    @Test
    fun `a broken down task can be turned back, finished or not, after a confirmation`() {
        val broken = task.copy(shape = "steps", itemsJson = """{"a":{"name":"Sort","order":1,"done":true}}""")
        for (shown in listOf(broken, broken.copy(completed = true))) {
            calls.clear()
            val screen = show(shown)
            screen.press("Undo breakdown")
            assertTrue(calls.isEmpty())
            confirm("Undo")
            assertEquals(listOf("unbreak"), calls)
        }
        assertFalse(show(task).has("Undo breakdown"))
    }

    @Test
    fun `a proposal keeps the total the user gave unless Claude's is picked`() {
        val own = SyncTask("t", "Problem set", 600 * 60_000L, earliestStartEpochMillis = 0)
        val proposal = Proposal("p", "t", 1, "steps", listOf(ProposedStep("Q1", 60), ProposedStep("Q2", 660)))
        val accepted = mutableListOf<Boolean>()
        val breakdown = object : BreakdownActions {
            override fun breakDown() = Unit
            override fun pickFiles() = Unit
            override fun addLink(url: String) = Unit
            override fun addNote(text: String) = Unit
            override fun remove(id: String) = Unit
            override fun accept(proposal: Proposal, kept: List<ProposedStep>, keepTotal: Boolean) { accepted += keepTotal }
            override fun askTotal() = Unit
            override fun reject(proposal: Proposal) = Unit
        }
        FormHost.content = { BreakdownPanel(own, emptyList(), proposal, null, null, breakdown) }
        val screen = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()
        assertTrue(screen.has("Yours 10 h"))
        assertTrue(screen.has("→ 50 min"))
        screen.press("Accept")
        screen.press("Claude ~12 h")
        screen.press("Accept")
        assertEquals(listOf(true, false), accepted)
    }

    @Test
    fun `a running timer can be stopped or counted as a part`() {
        val screen = show(task, started = millis - 60_000)
        screen.press("Stop")
        screen.press("Part done")
        assertEquals(listOf("stop", "part"), calls)
    }

    @Test
    fun `a break can be cut short`() {
        val screen = show(
            task.copy(spentJson = """{"log:1:a":60000}"""),
            block = Pomodoro.Block(task.id, working = false, endsAt = millis + 60_000),
        )
        screen.press("Start now")
        assertEquals(listOf("next"), calls)
    }

    @Test
    fun `a finished task has nothing to work on`() {
        val screen = show(task.copy(completed = true))
        assertFalse(screen.has("Undo done"))
        assertFalse(screen.has("Delete"))
        assertFalse(screen.has("Start"))
        assertFalse(screen.has("Attachments"))
    }

    @Test
    fun `a task not yet available is not worked on`() {
        val screen = show(task.copy(earliestStartEpochMillis = millis + 86_400_000))
        assertFalse(screen.has("Done"))
        assertFalse(screen.has("Start"))
    }

    /** What only a device would show. */
    @Test
    fun `tapping a task opens the editor, which has what the phone adds`() {
        val screenDir = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .resolve("com/lifeops/briefing/ui")
        val screen = File(screenDir, "LocalTasksScreen.kt").readText()
        for (part in listOf("onOpen = { editing = task }", "row(it, later = true)", "SwipeRow(handle, onDone")) {
            assertTrue(part, part in screen)
        }
        assertTrue("PhoneBreakdown(current.toSync(), repository)" in
            File(screenDir, "TaskEditorHost.kt").readText())
        assertFalse("Text(\"Edit\")" in screen)
    }
}
