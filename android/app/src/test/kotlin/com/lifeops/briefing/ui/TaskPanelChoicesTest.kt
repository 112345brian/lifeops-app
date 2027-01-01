package com.lifeops.briefing.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.lifeops.briefing.calendar.pins
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** What the panel saves for the choices it adds: auto-schedule, auto-ignore and when a habit opens. */
// Its own Robolectric sandbox (the made-up package): work left on Compose's
// main-thread dispatcher by another screen test would stall this one.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["sandbox.panelchoices"])
class TaskPanelChoicesTest {
    private val zone = ZoneId.systemDefault()
    private var saved: TaskDraft? = null

    private fun idle() {
        // An earlier test can leave Compose's own notifier on a looper that no longer runs.
        wakeCompose()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun FormHost.nodes() =
        root(window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun FormHost.press(label: String) {
        val button = nodes().first { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true &&
                node.config.getOrNull(SemanticsActions.OnClick) != null
        }
        button.config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    private fun form(task: OwnedTaskEntity?): FormHost {
        FormHost.content = { TaskEditor(task, busy = false, onBadInput = {}, onClose = {}) { saved = it } }
        return Robolectric.buildActivity(FormHost::class.java).setup().get().also { idle() }
    }

    private fun typed(line: String): TaskDraft {
        val host = form(null)
        host.nodes().first { it.config.getOrNull(SemanticsActions.SetText) != null }
            .config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(line))
        idle()
        host.press("Add")
        return saved!!
    }

    private fun millis(at: LocalDateTime) = at.atZone(zone).toInstant().toEpochMilli()

    private val due = LocalDate.now().plusDays(3).atTime(17, 0)
    private val habit = OwnedTaskEntity(
        "local:h", "Water plants", 30 * 60_000L, earliestStartEpochMillis = 0, deadlineEpochMillis = millis(due),
        recurrenceJson = Recurrence(2, Recurrence.Unit.DAY, afterDone = true).toJson(),
    )

    @Test
    fun `a new fixed-schedule repeat gets a due date and auto-ignore`() {
        val draft = typed("water plants every week")
        assertTrue(draft.options.dropIfMissed)
        assertEquals(millis(LocalDate.now().atTime(23, 59)), draft.deadlineEpochMillis)
    }

    @Test
    fun `a new habit is not ignored when missed`() {
        val draft = typed("water plants every 2 days after done")
        assertTrue(draft.toString(), draft.recurrence?.afterDone == true)
        assertFalse(draft.options.dropIfMissed)
    }

    @Test
    fun `not before opens at the start of the due day`() {
        val host = form(habit)
        host.press("Not before 2 days have passed")
        host.press("Save")
        assertEquals(millis(due.toLocalDate().atStartOfDay()), saved!!.options.availableFrom)
    }

    @Test
    fun `an untouched panel leaves the locked times`() {
        form(habit).press("Save")
        assertNull(saved!!.options.pins)
        assertNull(saved!!.options.availableFrom)
    }

    @Test
    fun `saving a one-off keeps it ignored`() {
        form(OwnedTaskEntity("local:i", "Late", 60_000L, earliestStartEpochMillis = 0, dropIfMissed = true,
            deadlineEpochMillis = millis(due))).press("Save")
        assertTrue(saved!!.options.dropIfMissed)
    }

    @Test
    fun `done with something wrong in the form neither finishes nor closes`() {
        val dao = LifeOpsDatabase.getInstance(RuntimeEnvironment.getApplication()).ownedTaskDao()
        val bad = OwnedTaskEntity("local:bad", "Essay", 60_000L, earliestStartEpochMillis = 0, hoursSpec = "nonsense")
        runBlocking { dao.insert(bad) }
        var closed = false
        FormHost.content = { TaskEditor(bad, busy = false, onBadInput = {}, onClose = { closed = true }) { saved = it } }
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get().also { idle() }
        host.nodes().first { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Done") == true }
            .config[SemanticsActions.OnClick].action!!.invoke()
        // The write, if there were one, happens off the main thread.
        repeat(20) { Thread.sleep(50); idle() }
        assertFalse(runBlocking { dao.getById(bad.id)!!.completed })
        assertFalse(closed)
    }

    @Test
    fun `turning auto-schedule off locks a time of the task's length`() {
        val host = form(OwnedTaskEntity("local:t", "Essay", 90 * 60_000L, earliestStartEpochMillis = 0))
        host.press("Auto-schedule")
        host.press("Save")
        val spans = pins(saved!!.options.pins!!)
        assertEquals(90, saved!!.minutes)
        assertEquals(Duration.ofMinutes(90), spans.single().duration)
    }
}
