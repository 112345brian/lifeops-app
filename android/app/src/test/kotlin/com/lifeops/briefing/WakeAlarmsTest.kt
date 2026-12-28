package com.lifeops.briefing

import com.lifeops.briefing.scheduling.defaultChange
import com.lifeops.briefing.scheduling.nameChange
import android.app.AlarmManager
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.weekChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WakeAlarmsTest {
    private val zone = ZoneOffset.UTC
    private val now = Instant.parse("2027-01-04T09:00:00Z")
    private val hours = WorkHours(Duration.ofHours(3))

    private fun task(workHours: Long, due: Instant?, earliest: Long = 0) = OwnedTaskEntity(
        "t", "Essay", workHours * 3_600_000, 0, earliest, due?.toEpochMilli(),
    )

    private fun short(task: OwnedTaskEntity, at: Instant) = ownedFits(listOf(task), hours, at, zone).getValue("t").let { it.short || it.tight }

    /** Reminders and LifeOps calendar entries both come from these moments. */
    @Test
    fun `an event during the set hours makes a task short`() {
        val set = WorkHours(Duration.ofHours(8)).including(
            hourSets(nameChange("main", "Hours") + weekChange("main", "mon 09:00-12:00") + defaultChange("main")),
        )
        val due = task(2, Instant.parse("2027-01-04T22:00:00Z"))
        val start = now.minusSeconds(3600)
        val event = listOf(TimeSpan(Instant.parse("2027-01-04T10:00:00Z"), Instant.parse("2027-01-04T12:00:00Z")))
        // Without the event the warning lies ahead. With it too little is left already, so it has no later time.
        fun shortAt(busy: List<TimeSpan>) =
            taskMoments(listOf(due), set, start, zone, busy).single { it.key == "short:t" }.start
        assertFalse(ownedFits(listOf(due), set, start, zone).getValue("t").short)
        assertTrue(shortAt(emptyList())!! > start)
        assertEquals(null, shortAt(event))
        assertTrue(ownedFits(listOf(due), set, start, zone, event).getValue("t").short)
    }

    @Test
    fun `with nothing coming the alarm is the next morning`() {
        assertEquals(Instant.parse("2027-01-05T08:00:00Z"), nextMoment(emptyList(), hours, now, zone))
        assertEquals(Instant.parse("2027-01-04T08:00:00Z"), nextMoment(emptyList(), hours, now.minusSeconds(7200), zone))
    }

    @Test
    fun `the alarm is at the moment a task stops fitting comfortably`() {
        val task = task(5, Instant.parse("2027-01-06T12:00:00Z"))
        var from = now
        // Walk the alarms forward, as the phone would, until the verdict changes.
        while (!short(task, from)) {
            val next = nextMoment(listOf(task), hours, from, zone)
            assertTrue(next > from)
            // Nothing is missed between two alarms.
            assertFalse(short(task, next.minusSeconds(120)))
            from = next
        }
        assertTrue(from < Instant.parse("2027-01-06T12:00:00Z"))
    }

    @Test
    fun `deadlines, the day before and later starts are moments too`() {
        val due = Instant.parse("2027-01-04T20:00:00Z")
        assertTrue(nextMoment(listOf(task(1, due)), hours, now, zone) <= due)
        val tomorrow = Instant.parse("2027-01-05T15:00:00Z")
        assertEquals(tomorrow.minus(Duration.ofDays(1)),
            nextMoment(listOf(task(1, tomorrow)), WorkHours(Duration.ofHours(12)), now, zone))
        val start = now.plusSeconds(600)
        assertEquals(start, nextMoment(listOf(task(1, null, start.toEpochMilli())), hours, now, zone))
    }

    @Test
    fun `setting the alarm again leaves one`() {
        val context = RuntimeEnvironment.getApplication()
        WakeAlarms.schedule(context, now.plusSeconds(100))
        WakeAlarms.schedule(context, now.plusSeconds(200))
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertEquals(1, alarms.size)
        assertEquals(now.plusSeconds(200).toEpochMilli(), alarms.single().triggerAtTime)
    }

    @Test
    fun `the push address is sent when new, and again after a week`() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue(PushToken.due(context, "a", 1000))
        context.getSharedPreferences("cloud_sync", 0).edit().putString("push_token", "a").putLong("push_token_at", 1000).commit()
        assertFalse(PushToken.due(context, "a", 2000))
        assertTrue(PushToken.due(context, "b", 2000))
        assertTrue(PushToken.due(context, "a", 1000 + 8 * 24 * 60 * 60 * 1000L))
    }
}
