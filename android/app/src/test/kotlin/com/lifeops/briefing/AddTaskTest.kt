package com.lifeops.briefing

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasText
import org.robolectric.RuntimeEnvironment
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.ui.ShareActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Its own Robolectric sandbox (the made-up package): work left on Compose's
// main-thread dispatcher by another screen test would stall this one.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], instrumentedPackages = ["sandbox.addtask"])
class AddTaskTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun theTileAndTheShortcutAreDeclared() {
        val tiles = context.packageManager.queryIntentServices(
            Intent("android.service.quicksettings.action.QS_TILE").setPackage(context.packageName), 0,
        )
        assertEquals(AddTaskTile::class.java.name, tiles.single().serviceInfo.name)
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", tiles.single().serviceInfo.permission)
        val main = context.packageManager.getActivityInfo(
            ComponentName(context, com.lifeops.briefing.ui.MainActivity::class.java), PackageManager.GET_META_DATA,
        )
        assertTrue(main.metaData.getInt("android.app.shortcuts") != 0)
    }

    @Test
    fun theAddActionOpensAFormWithNothingShared() {
        val add = Robolectric.buildActivity(ShareActivity::class.java, addTaskIntent(context)).create().get()
        assertFalse(add.isFinishing)
        val bare = Robolectric.buildActivity(ShareActivity::class.java, Intent(context, ShareActivity::class.java))
            .create().get()
        assertTrue(bare.isFinishing)
    }

    @Test
    fun theWidgetsSignHasAPlus() = runGlanceAppWidgetUnitTest {
        provideComposable {
            GlanceTheme {
                BriefingContent(
                    state = BriefingState(date = "2026-07-12", text = null, attentionState = "watch"),
                    nextTasks = NextTasksState.empty(),
                )
            }
        }
        onNode(hasText("+")).assertExists()
    }

    @Test
    fun theWidgetHasAPlusBeforeThereIsASign() = runGlanceAppWidgetUnitTest {
        provideComposable {
            GlanceTheme {
                BriefingContent(state = BriefingState.empty(), nextTasks = NextTasksState.empty())
            }
        }
        onNode(hasText("+")).assertExists()
    }
}
