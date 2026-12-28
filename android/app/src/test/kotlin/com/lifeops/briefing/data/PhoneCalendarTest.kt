package com.lifeops.briefing.data

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoneCalendarTest {
    private val context = RuntimeEnvironment.getApplication()
    private val zone = ZoneId.systemDefault()
    private val today = LocalDate.parse("2026-12-26")
    private val now = at("2026-12-26T09:00:00")

    private fun at(local: String) = LocalDateTime.parse(local).atZone(zone).toInstant()

    class Fake : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val cursor = MatrixCursor(projection!!)
            // By column name, whatever the reader asks for.
            rows.forEach { row -> cursor.addRow(projection.map { row[it] }) }
            return cursor
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri = error("read only")
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int = error("read only")

        companion object { var rows: List<Map<String, Any?>> = emptyList() }
    }

    private fun row(title: String?, from: String, to: String, calendar: Long = 1): Map<String, Any?> = mapOf(
        CalendarContract.Instances.TITLE to title, CalendarContract.Instances.BEGIN to at(from).toEpochMilli(),
        CalendarContract.Instances.END to at(to).toEpochMilli(), CalendarContract.Instances.ALL_DAY to 0,
        CalendarContract.Instances.AVAILABILITY to 0, CalendarContract.Instances.SELF_ATTENDEE_STATUS to 0,
        CalendarContract.Instances.CALENDAR_ID to calendar,
    )

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(Fake::class.java, CalendarContract.AUTHORITY)
        Fake.rows = listOf(
            row("Dinner", "2026-12-26T19:00:00", "2026-12-26T20:00:00"),
            row("Gym", "2026-12-27T19:00:00", "2026-12-27T20:00:00"),
            row(null, "2026-12-26T11:00:00", "2026-12-26T12:00:00", calendar = 2),
        )
        context.getSharedPreferences("phone_calendar", 0).edit().clear().commit()
    }

    private fun grant() = shadowOf(context).grantPermissions(Manifest.permission.READ_CALENDAR)

    private fun titles() = PhoneCalendar.addToday(context, NextTasksState(emptyList()), now).events.map { it.title }

    @Test
    fun nothingIsReadWhenOffOrDenied() {
        grant()
        assertEquals(emptyList<String>(), titles())
        shadowOf(context).denyPermissions(Manifest.permission.READ_CALENDAR)
        PhoneCalendar.setOn(context, true)
        assertEquals(emptyList<String>(), titles())
        assertEquals(emptyList<DeviceCalendar>(), PhoneCalendar.calendars(context))
        assertEquals(emptySet<LocalDate>(), PhoneCalendar.gymEvenings(context, today))
    }

    @Test
    fun untickedCalendarsDoNotCount() {
        grant()
        PhoneCalendar.setOn(context, true)
        assertEquals(listOf("Busy", "Dinner"), titles())
        PhoneCalendar.setCounted(context, 2, false)
        assertEquals(listOf("Dinner"), titles())
        PhoneCalendar.setCounted(context, 2, true)
        assertEquals(2, titles().size)
    }

    @Test
    fun gymEveningsSkipTheGymsOwnBlocks() {
        grant()
        PhoneCalendar.setOn(context, true)
        assertEquals(setOf(today), PhoneCalendar.gymEvenings(context, today))
    }

    @Test
    fun rulesGetPhoneEventsWithoutRepeats() {
        grant()
        PhoneCalendar.setOn(context, true)
        val known = JSONObject().put("date", "2026-12-26").put("title", "Dinner").put("start", "2026-12-26T19:00:00")
        val events = PhoneCalendar.addToRules(context, listOf(known), today)
        assertEquals(listOf("Dinner", "Busy", "Gym"), events.map { it.getString("title") })
    }

    @Test
    fun everyPlanningCallerPassesTheCalendar() {
        val sources = listOf(File("src/main/kotlin"), File("app/src/main/kotlin")).first { it.exists() }
            .walk().filter { it.extension == "kt" }.toList()
        val calls = Regex("""(?<![\w.])(?<!fun )(runGymPlanCycle|computeGymPlanRespectingBlocks|fits|dayPlan|todayPlan|ownedFits|ownedLimits|withLocalTasks)\(""")
        var found = 0
        for (file in sources) {
            val text = file.readLines().filterNot { it.trim().startsWith("*") || it.trim().startsWith("/") }.joinToString("\n")
            for (call in calls.findAll(text)) {
                var depth = 0
                var end = call.range.last
                do {
                    if (text[end] == '(') depth++ else if (text[end] == ')') depth--
                    end++
                } while (depth > 0)
                val body = text.substring(call.range.first, end)
                found++
                assertTrue("${file.name} leaves out the calendar: $body", "busy" in body)
            }
        }
        assertTrue(found >= 6)
    }
}
