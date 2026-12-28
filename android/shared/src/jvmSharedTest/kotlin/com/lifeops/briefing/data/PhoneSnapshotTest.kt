package com.lifeops.briefing.data

import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant

import com.lifeops.briefing.PlatformTest
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import java.time.Instant
import org.json.JSONObject
import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class PhoneSnapshotTest : PlatformTest() {
    private val now = LocalDateTime.of(2026, 12, 26, 12, 0)
    private fun millis(at: LocalDateTime) = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    private val gym = SnapshotRoutine("gym", "Gym", 4, 7, "window")
    private val meal = SnapshotRoutine("meal", "Meal prep", 1, 6, "since_last")
    private val snapshot = PhoneSnapshot(
        exportedAtEpochMillis = millis(now),
        briefing = BriefingState.empty().copy(attentionState = "watch", discretionaryCurrentDollars = 42),
        nextTasks = NextTasksState(tasks = listOf(NextTask(id = "t1", title = "Essay \"draft\"\n2", start = null))),
        routines = listOf(gym, meal),
        history = listOf(SnapshotEvent("gym", millis(now.minusDays(1))), SnapshotEvent("meal", millis(now.minusDays(8)))),
    )

    @Test
    fun `survives a round trip`() {
        val read = PhoneSnapshot.fromJson(snapshot.toJson())
        assertEquals(snapshot.toJson(), read.toJson())
        assertEquals("watch", read.briefing.attentionState)
        assertEquals("Essay \"draft\"\n2", read.nextTasks.tasks.single().title)
        assertEquals(listOf(gym, meal), read.routines)
    }

    @Test
    fun `calendar events survive, and a snapshot without them still reads`() {
        val event = CalendarEvent("Exam", TimeSpan(Instant.ofEpochSecond(60), Instant.ofEpochSecond(120)), false, true)
        val withEvents = snapshot.copy(calendar = listOf(event))
        assertEquals(listOf(event), PhoneSnapshot.fromJson(withEvents.toJson()).calendar)
        val older = JSONObject(snapshot.toJson()).apply { remove("calendar") }.toString()
        assertEquals(emptyList<CalendarEvent>(), PhoneSnapshot.fromJson(older).calendar)
    }

    @Test
    fun `routine status uses only that routine's history`() {
        assertEquals(1, (snapshot.routineStatus(gym, now) as RoutineStatus.Window).timesThisWindow)
        assertEquals(8, (snapshot.routineStatus(meal, now) as RoutineStatus.SinceLast).daysSinceLast)
    }

    @Test
    fun `busy time further ahead travels and counts`() {
        val far = TimeSpan(Instant.parse("2027-03-01T09:00:00Z"), Instant.parse("2027-03-01T10:00:00Z"))
        val read = PhoneSnapshot.fromJson(snapshot.copy(later = listOf(far)).toJson())
        assertEquals(listOf(far), read.later)
        assertEquals(true, far in read.busyTime())
    }

    @Test
    fun `a skip or a session today quiets the reason for it`() {
        val reasons = listOf("gym", "meal", "coursework").map { AttentionReason(it, "watch", it, null, null) }
        val asked = snapshot.copy(briefing = snapshot.briefing.copy(reasons = reasons))
        fun left(vararg extra: SnapshotEvent) = asked.copy(history = asked.history + extra)
            .quietBriefing(now, HourSets()).reasons.map { it.domain }
        assertEquals(listOf("gym", "meal", "coursework"), left())
        val skip = SnapshotEvent("meal_skip", millis(now.minusDays(2)))
        assertEquals(listOf("gym", "coursework"), left(skip))
        assertEquals(now.minusDays(2).toLocalDate(), asked.copy(history = asked.history + skip).routineDay(meal, now, HourSets()).skippedOn)
        assertEquals(listOf("meal", "coursework"), left(SnapshotEvent("gym_skip", millis(now.minusHours(1)))))
        assertEquals(listOf("meal", "coursework"), left(SnapshotEvent("gym", millis(now.minusHours(1)))))
        assertEquals(listOf("gym", "meal", "coursework"), left(SnapshotEvent("gym_skip", millis(now.minusDays(1)))))
    }

    @Test
    fun `rejects empty, half-synced and newer-format files`() {
        val full = snapshot.toJson()
        for (bad in listOf("", "{}", full.dropLast(20), full.replace("\"version\":1", "\"version\":2"), "\u0000\u0000")) {
            assertThrows(JSONException::class.java) { PhoneSnapshot.fromJson(bad) }
        }
    }

    @Test
    fun `cadence labels`() {
        assertEquals("4\u00d7 a week", cadenceLabel("window", 4, 7))
        assertEquals("Every 6 days", cadenceLabel("since_last", 1, 6))
    }

    @Test
    fun `rule states travel, and a snapshot without them still reads`() {
        val ruled = snapshot.copy(rules = mapOf("gym" to SnapshotRule(due = false, skipped = false, label = "Rest day"),
            "meal" to SnapshotRule(due = true, skipped = false, next = "2027-01-02")))
        assertEquals(ruled.rules, PhoneSnapshot.fromJson(ruled.toJson()).rules)
        val old = org.json.JSONObject(ruled.toJson()).apply { remove("rules") }.toString()
        assertEquals(emptyMap<String, SnapshotRule>(), PhoneSnapshot.fromJson(old).rules)
    }
}
