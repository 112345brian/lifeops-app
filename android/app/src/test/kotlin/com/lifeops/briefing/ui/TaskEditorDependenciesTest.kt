package com.lifeops.briefing.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.lifeops.briefing.data.OwnedTaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** What the phone's form saves about what a task waits for. */
// Its own Robolectric sandbox, as the other screen tests have.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["sandbox.editordependencies"])
class TaskEditorDependenciesTest {
    private var saved: TaskDraft? = null

    private val first = OwnedTaskEntity("a", "Buy paint", 60_000L, earliestStartEpochMillis = 0)
    private val second = OwnedTaskEntity("b", "Paint fence", 60_000L, earliestStartEpochMillis = 0,
        dependenciesJson = """["a"]""")

    private fun idle() {
        wakeCompose()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun FormHost.nodes() =
        root(window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

    private fun SemanticsNode.says(label: String) =
        config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true ||
            config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true

    private fun FormHost.press(label: String) {
        nodes().first { it.says(label) && it.config.getOrNull(SemanticsActions.OnClick) != null }
            .config[SemanticsActions.OnClick].action!!.invoke()
        idle()
    }

    private fun form(task: OwnedTaskEntity): FormHost {
        FormHost.content = {
            TaskEditor(task, busy = false, onBadInput = {}, onClose = {}, tasks = listOf(first, second), events = null) { saved = it }
        }
        return Robolectric.buildActivity(FormHost::class.java).setup().get().also { idle() }
    }

    // One test: a second form in the same sandbox never redraws, so the one that needs a redraw
    // comes first.
    @Test
    fun `a removed one is saved, and an untouched choice is left as stored`() {
        val host = form(second)
        host.press("Stop waiting for Buy paint")
        host.press("Save")
        assertEquals(emptyList<String>(), saved!!.waitsFor)

        form(second).press("Save")
        assertNull(saved!!.waitsFor)
    }
}
