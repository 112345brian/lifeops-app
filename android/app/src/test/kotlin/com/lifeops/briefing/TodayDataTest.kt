package com.lifeops.briefing

import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.ai.Suggestion
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TodayDataTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private val dinner = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.HOURS).let {
        CalendarEvent("Dinner", TimeSpan(it, it.plusSeconds(3600)), allDay = false, busy = true)
    }

    @Test
    fun aPanelAnswerKeepsWhatIsComing() = runBlocking {
        BriefingStore.persistNextTasks(context, NextTasksState(tasks = emptyList(), upcoming = listOf(dinner)))
        BriefingStore.persistNextTasks(context, NextTasksState(tasks = listOf(NextTask("a", "A", null))))
        val stored = BriefingStore.read(context).nextTasks!!
        assertEquals(listOf("a"), stored.tasks.map { it.id })
        assertEquals(listOf("Dinner"), stored.upcoming.map { it.title })
    }

    @Test
    fun theComputersSuggestionIsKeptForTheSign() {
        val outbox = JSONObject(Suggestion("s1", 5, "Do the essay.", listOf("a")).toJson()).put("asks", JSONArray())
        PhoneAsks.received(context, outbox)
        // A document with statuses alone does not wipe it.
        PhoneAsks.received(context, JSONObject().put("asks", JSONArray()))
        assertEquals("Do the essay.", PhoneAsks.update(context).value?.text)
    }
}
