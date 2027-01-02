package com.lifeops.briefing.ui

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Issue 12: the mic is part of the bottom bar, not a button floating over the lists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["sandbox.bottombar"])
class BottomBarMicTest {
    private fun idle() {
        wakeCompose()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        wakeCompose()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    @Test
    fun `the bar's mic starts listening`() {
        FormHost.content = { LifeOpsBottomBar(rememberNavController()) {} }
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()
        val mic = root(host.window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Speak") == true }
        mic.config[SemanticsActions.OnClick].action!!.invoke()
        idle()
        val started: Intent = shadowOf(host).nextStartedActivity
        assertEquals(VoiceActivity::class.java.name, started.component!!.className)
    }
}
