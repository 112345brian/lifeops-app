package com.lifeops.briefing.ui

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.navigation.compose.rememberNavController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.Duration

/** Voice is asked for by holding an add button; the bottom bar holds only the tabs. */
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

    private fun nodes(): List<SemanticsNode> {
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()
        return root(host.window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
    }

    private fun SemanticsNode.described() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    @Test
    fun `the bar has a gear for Settings and no mic`() {
        FormHost.content = { LifeOpsBottomBar(rememberNavController()) {} }
        val bar = nodes()
        assertTrue(bar.none { "Speak" in it.described() })
        val gear = bar.single { "Settings" in it.described() }
        assertTrue(gear.config.contains(SemanticsActions.OnClick))
        assertTrue(bar.none { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Settings" } })
    }

    @Test
    fun `a tap on add adds, and holding it asks for a voice command with a buzz`() {
        var added = 0
        var asked = 0
        val felt = mutableListOf<HapticFeedbackType>()
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) { felt += hapticFeedbackType }
        }
        FormHost.content = {
            CompositionLocalProvider(LocalVoiceCommand provides { asked++ }, LocalHapticFeedback provides haptics) {
                AddFab("Add a task", { added++ })
            }
        }
        val add = nodes().single { "Add a task" in it.described() }
        add.config[SemanticsActions.OnClick].action!!.invoke()
        assertEquals(1 to 0, added to asked)
        assertTrue(felt.isEmpty())

        val hold = add.config[SemanticsActions.OnLongClick]
        assertEquals("Voice command", hold.label)
        hold.action!!.invoke()
        assertEquals(1 to 1, added to asked)
        assertEquals(listOf(HapticFeedbackType.LongPress), felt.toList())
    }

    @Test
    fun `with no voice there is nothing to hold for`() {
        FormHost.content = { AddFab("Add a task", {}) }
        val add = nodes().single { "Add a task" in it.described() }
        assertTrue(!add.config.contains(SemanticsActions.OnLongClick))
    }

    @Test
    fun `every add button on the phone takes the long press`() {
        val phone = listOf("src/main/kotlin/com/lifeops/briefing/ui", "../shared/src/jvmSharedMain/kotlin/com/lifeops/briefing/ui")
            .flatMap { File(it).walk().filter { file -> file.extension == "kt" }.toList() }
        assertTrue(phone.isNotEmpty())
        // A plain Material button would add but never listen.
        assertEquals(emptyList<String>(), phone.filter { Regex("\\bFloatingActionButton\\(").containsMatchIn(it.readText()) }.map { it.name })
        val main = File("src/main/kotlin/com/lifeops/briefing/ui/MainActivity.kt").readText()
        assertTrue("LocalVoiceCommand provides" in main)
    }

    @Test
    fun `the app has one launcher icon`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        // The one in <queries> is about other apps, not an icon of ours.
        val own = manifest.substringAfter("<application")
        assertEquals(1, Regex("android.intent.category.LAUNCHER").findAll(own).count())
        val voice = manifest.substringAfter("android:name=\".ui.VoiceActivity\"").substringBefore("</activity>")
        assertTrue("android.intent.action.ASSIST" in voice && "android.intent.action.VOICE_COMMAND" in voice)
        assertTrue("android:exported=\"true\"" in voice)
    }
}
