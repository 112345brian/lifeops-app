package com.lifeops.briefing.ui

import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposedStep
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.snapshots.Snapshot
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
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TaskPanelTest {
    private val now = Instant.parse("2027-01-04T12:00:00Z")
    private val millis = now.toEpochMilli()
    private val task = OwnedTaskEntity("local:1", "Laundry", 30 * 60_000L, earliestStartEpochMillis = 0)
    private val other = OwnedTaskEntity("local:2", "Buy soap", 15 * 60_000L, earliestStartEpochMillis = 0)

    private val calls = mutableListOf<String>()
    private val actions = object : TaskPanelActions {
        override fun setDone(done: Boolean) { calls += "completed $done" }
        override fun start() { calls += "start" }
        override fun stop() { calls += "stop" }
        override fun partDone() { calls += "part" }
        override fun fixTime() { calls += "fix" }
        override fun log15() { calls += "log" }
        override fun delete() { calls += "delete" }
        override fun nextBlock() { calls += "next" }
        override fun setDependencies(ids: List<String>) { calls += "waits $ids" }
        override fun addNext() { calls += "add next" }
        override fun change(edit: (SyncTask) -> SyncTask) { calls += "change" }
        override fun finishItem(item: String) { calls += "item $item" }
        override fun undoBreakdown() { calls += "unbreak" }
    }

    /** An open menu asks for a frame constantly; without a delay the clock never gets past it. */
    @Before
    fun pacedFrames() = org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))

    private fun idle() {
        // Earlier tests can leave Compose's own notifier asleep, and a press then changes nothing.
        Snapshot.sendApplyNotifications()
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
        val window = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!
        root(window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .first { it.says(label) && it.config.getOrNull(SemanticsActions.OnClick) != null }
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    /** Opens the menu, a window of its own, and presses [label] there. */
    private fun FormHost.menu(label: String) {
        nodes().first { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("More") == true }
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
        android.view.inspector.WindowInspector.getGlobalWindowViews().reversed()
            .firstNotNullOf { view -> root(view)?.semanticsOwner?.getAllSemanticsNodes(mergingEnabled = true)
                ?.firstOrNull { it.says(label) && it.config.getOrNull(SemanticsActions.OnClick) != null } }
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    @Test
    fun `an open task can be worked on`() {
        val screen = show(task)
        for (label in listOf("Done", "Start")) screen.press(label)
        screen.menu("Log 15 min")
        screen.menu("Delete")
        assertEquals(listOf("completed true", "start", "log", "delete"), calls)
        for (label in listOf("Waits for", "Steps", "Attachments")) assertTrue(label, screen.has(label))
        assertFalse(screen.has("Edit"))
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
        screen.press("Claude 12 h")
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
    fun `a session's time can be fixed and a break cut short`() {
        val screen = show(
            task.copy(spentJson = """{"log:1:a":60000}"""),
            block = Pomodoro.Block(task.id, working = false, endsAt = millis + 60_000),
        )
        screen.menu("Fix time")
        screen.press("Start now")
        assertEquals(listOf("fix", "next"), calls)
    }

    @Test
    fun `a finished task can be reopened or deleted`() {
        val screen = show(task.copy(completed = true))
        screen.press("Undo done")
        screen.menu("Delete")
        assertEquals(listOf("completed false", "delete"), calls)
        assertFalse(screen.has("Start"))
        assertFalse(screen.has("Attachments"))
    }

    @Test
    fun `a task not yet available is not worked on`() {
        val screen = show(task.copy(earliestStartEpochMillis = millis + 86_400_000))
        assertFalse(screen.has("Done"))
        assertFalse(screen.has("Start"))
        screen.menu("Delete")
        assertEquals(listOf("delete"), calls)
    }

    /** What only a device would show. */
    @Test
    fun `tapping a task opens the editor, which has what the phone adds`() {
        val screen = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .resolve("com/lifeops/briefing/ui/LocalTasksScreen.kt").readText()
        for (part in listOf("onOpen = { editing = task }", "clickable { editing = task }", "PhoneBreakdown(current.toSync(), repository)", "SwipeRow(handle, onDone")) {
            assertTrue(part, part in screen)
        }
        assertFalse("Text(\"Edit\")" in screen)
    }
}
