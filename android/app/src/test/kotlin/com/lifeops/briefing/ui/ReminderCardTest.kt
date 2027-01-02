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
import com.lifeops.briefing.taskReminders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, instrumentedPackages = ["sandbox.remindercard"])
class ReminderCardTest {
    private val zone = ZoneId.of("UTC")
    private val day = 24 * 60L

    private fun specs(json: String) = listedReminders(json).map { it.spec }

    @Test fun offsetsAreSaidInTheLargestWholeUnit() {
        assertEquals("At the due time", beforeWords(0))
        assertEquals("1 minute before", beforeWords(1))
        assertEquals("90 minutes before", beforeWords(90))
        assertEquals("1 hour before", beforeWords(60))
        assertEquals("1 day before", beforeWords(day))
        assertEquals("2 weeks before", beforeWords(14 * day))
    }

    @Test fun remindersWaitingForADueDateAreListedAndSaidSo() {
        val json = "[{\"before\":1440},{\"at\":1000}]"
        val listed = listedReminders(json)

        assertEquals(listOf("before1440", "at1000"), listed.map { it.spec })
        assertEquals("1 day before", reminderWords(listed[0], true, zone))
        assertEquals("1 day before (needs a due date)", reminderWords(listed[0], false, zone))
        assertEquals(
            DateTimeFormatter.ofPattern("EEE MMM d, h:mm a").format(Instant.ofEpochMilli(1000).atZone(zone)),
            reminderWords(listed[1], false, zone),
        )
    }

    @Test fun whatIsAddedIsWhatDeliveryReads() {
        val json = withReminderAt(withReminderBefore("[]", day), 5_000_000)

        assertEquals(listOf("before1440", "at5000000"), taskReminders(json, 100_000_000).map { it.spec })
    }

    @Test fun addingTwiceOrSomethingUnusableChangesNothing() {
        val json = withReminderBefore("[]", 60)

        assertEquals(json, withReminderBefore(json, 60))
        assertEquals(json, withReminderBefore(json, -1))
        assertEquals(json, withReminderAt(json, 0))
    }

    @Test fun unreadableTextIsReplacedOnAddAndLeftOnRemove() {
        for (text in listOf("", "  ", "nonsense", "{}", "\u0000")) {
            assertEquals(listOf("before0"), specs(withReminderBefore(text, 0)))
            assertEquals(text, withoutReminder(text, "before0"))
        }
    }

    @Test fun removingKeepsTheOthersAndWhatItCannotRead() {
        val json = "[{\"before\":60},7,{\"later\":true},{\"at\":9},{\"before\":60}]"
        val left = withoutReminder(json, "before60")

        assertEquals(listOf("at9"), specs(left))
        assertTrue(left, "7" in left && "later" in left)
        assertTrue("60" !in left)
    }

    @Test fun onlyOffsetsNotYetHeldAreOfferedAndNoneWithoutADueDate() {
        val all = offeredOffsets("[]", true)

        assertTrue(day in all)
        assertEquals(all - day, offeredOffsets("[{\"before\":1440}]", true))
        assertEquals(emptyList<Long>(), offeredOffsets("[]", false))
    }

    private fun root(view: View): RootForTest? = view as? RootForTest
        ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun idle() {
        wakeCompose()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    @Test fun theCrossOnARowRemovesThatReminderOnly() {
        var json = "[{\"before\":60},{\"before\":1440}]"
        FormHost.content = {
            ReminderCard(json, hasDeadline = true, now = Instant.EPOCH, enabled = true, zone = zone) { json = it(json) }
        }
        val host = Robolectric.buildActivity(FormHost::class.java).setup().get()
        idle()

        root(host.window.decorView)!!.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).first { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Remove reminder: 1 hour before") == true
        }.config[SemanticsActions.OnClick].action!!.invoke()
        idle()

        assertEquals(listOf("before1440"), specs(json))
    }
}
