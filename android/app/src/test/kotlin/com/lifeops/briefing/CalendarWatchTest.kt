package com.lifeops.briefing

import android.provider.CalendarContract
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CalendarWatchTest {
    @Test
    fun `the watch waits on the calendar and everything under it`() {
        val constraints = CalendarWatch.request().workSpec.constraints
        val trigger = constraints.contentUriTriggers.single()
        assertEquals(CalendarContract.CONTENT_URI, trigger.uri)
        assertEquals(true, trigger.isTriggeredForDescendants)
        assertEquals(5_000L, constraints.contentTriggerUpdateDelayMillis)
        assertEquals(60_000L, constraints.contentTriggerMaxDelayMillis)
    }
}
