package com.lifeops.briefing.ui

import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.time.ZoneId

class FormHost : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { content() }
    }

    companion object {
        var content: @Composable () -> Unit = {}
    }
}

// Its own Robolectric sandbox (the made-up package): work left on Compose's
// main-thread dispatcher by another screen test would stall this one.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["sandbox.editorstate"])
class TaskEditorStateTest {
    private fun idle() {
        // An earlier test can leave Compose's own notifier on a looper that no longer runs.
        wakeCompose()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        // Again: what the idle just scheduled can be stuck on the same dead message.
        wakeCompose()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun nodes(activity: FormHost): List<SemanticsNode> =
        root(activity.window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun FormHost.field() = nodes(this).first { it.config.getOrNull(SemanticsActions.SetText) != null }

    private fun FormHost.press(label: String) {
        val button = nodes(this).first { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true &&
                node.config.getOrNull(SemanticsActions.OnClick) != null
        }
        button.config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    /** Presses a section's icon. */
    private fun FormHost.open(part: String) {
        nodes(this).first { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(part) == true }
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    @Test
    fun `the round button asks for another, the bar does not`() {
        val asked = mutableListOf<Boolean>()
        var saved = 0
        FormHost.content = { TaskEditor(null, busy = false, onBadInput = {}, onClose = {}, another = { asked += it }) { saved++ } }
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()
        host.field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Essay"))
        idle()
        host.open("Save and add another")
        host.press("Add")
        assertEquals(listOf(true, false), asked)
        assertEquals(2, saved)
    }

    @Test
    fun `what is typed survives a rotation`() {
        FormHost.content = { TaskEditor(null, busy = false, onBadInput = {}, onClose = {}) {} }
        val host = Robolectric.buildActivity(FormHost::class.java).setup()
        idle()
        host.get().field().config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("Essay"))
        idle()

        host.recreate()
        idle()

        assertEquals("Essay", host.get().field().config[SemanticsProperties.EditableText].text)
    }

    @Test
    fun `an untouched form saves what it is compared with`() {
        val task = OwnedTaskEntity(
            "local:t", "Essay", 90 * 60_000L, earliestStartEpochMillis = 0, deadlineEpochMillis = 5_000_000_000_000,
            priority = 2, kind = "essay", tags = listOf("Course"), notes = "Draft",
            recurrenceJson = Recurrence(2, Recurrence.Unit.MONTH, 31).toJson(),
        )
        var saved: TaskDraft? = null
        FormHost.content = { TaskEditor(task, busy = false, onBadInput = {}, onClose = {}) { saved = it } }
        val host = Robolectric.buildActivity(FormHost::class.java).setup()
        idle()
        host.get().press("Save")

        val opened = openedForm(task, ZoneId.systemDefault())
        val draft = saved!!
        assertEquals(opened.title, draft.title)
        assertEquals(opened.durationMillis, draft.minutes * 60_000)
        assertEquals(opened.deadlineEpochMillis, draft.deadlineEpochMillis)
        assertEquals(opened.priority, draft.priority)
        assertEquals(opened.recurrence, draft.recurrence)
        assertEquals(opened.kind, draft.kind)
        assertEquals(opened.estimateGuessed, draft.estimateGuessed)
        assertEquals(opened.options, draft.options.copy(hours = opened.options!!.hours))
    }

    private fun FormHost.has(label: String) =
        nodes(this).any { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }

    private fun FormHost.described(label: String) =
        nodes(this).any { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }

    /** Focus and opening come from Compose's shared dispatcher, which one [idle] does not always drain. */
    private fun await(done: () -> Boolean) {
        var tries = 0
        while (!done() && tries++ < 10) idle()
    }

    @Test
    fun `a new task is ready to type, with the rest folded away`() {
        FormHost.content = { TaskEditor(null, busy = false, onBadInput = {}, onClose = {}) {} }
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()
        await { host.field().config.getOrNull(SemanticsProperties.Focused) == true }
        assertEquals("the name has focus", true, host.field().config.getOrNull(SemanticsProperties.Focused))
        for (shown in listOf("I need", "during", "Due by", "Normal priority", "Auto-schedule", "Tags", "Colour", "Add")) {
            assertTrue(shown, host.has(shown))
        }
        assertTrue(host.described("Task name"))
        assertTrue(host.described("Notes"))
        val folded = listOf("Repeat", "Splittable", "Buffer before", "Can be started", "Waits for", "Kind")
        for (label in folded) assertTrue(label, !host.has(label))
        assertTrue(!host.described("Location"))
        host.press("More options")
        await { host.has("Splittable") }
        for (label in folded - "Kind") assertTrue(label, host.has(label))
        assertTrue(host.described("Location"))
        assertTrue(!host.has("Kind"))
    }

    @Test
    fun `a saved task shows everything without being asked`() {
        val task = OwnedTaskEntity("local:n", "Essay", 60_000L, earliestStartEpochMillis = 0, notes = "Draft")
        FormHost.content = { TaskEditor(task, busy = false, onBadInput = {}, onClose = {}) {} }
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()
        for (shown in listOf("Repeat", "Splittable", "Buffer before", "Can be started", "Waits for", "Colour")) {
            assertTrue(shown, host.has(shown))
        }
        assertTrue(!host.has("More options"))
    }

    @Test
    fun `shared text is read before the keyboard comes up`() {
        FormHost.content = { TaskEditor(null, busy = false, initialText = "A page", onBadInput = {}, onClose = {}) {} }
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()
        assertEquals(false, host.field().config.getOrNull(SemanticsProperties.Focused))
    }

    /** Composition must not wait for the database. */
    @Test
    fun `no screen reads planning hours while composing`() {
        val ui = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .resolve("com/lifeops/briefing/ui")
        for (name in listOf("LocalTasksScreen", "TaskEditor", "TodayScreen")) {
            assertTrue(name, Regex("(?<![A-Za-z])planningHours\\(").find(ui.resolve("$name.kt").readText()) == null)
        }
    }
}
