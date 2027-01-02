package com.lifeops.briefing.scheduling

import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

class HoursSettingsModelTest {
    private val monday = LocalDate.parse("2027-01-04")
    private val now = Instant.parse("2027-01-04T00:00:00Z")
    private val tomorrow = Instant.parse("2027-01-05T00:00:00Z")

    /** What "Set hours" wrote before there was one concept: a set nothing listed. */
    private val old = mapOf(
        "set:main:name" to "Hours", "set:main:day:1" to "09:00-17:00", "set:main:date:2027-01-11" to "off",
        "default" to "main", "list:Home" to "main", "off:2027-01-20" to "1",
    )

    @Test
    fun theOldDefaultSetIsAnOrdinarySetAndKeepsEverything() {
        val sets = hourSets(old)
        assertEquals(listOf("main"), sets.sets.map { it.id })
        assertEquals("@main", sets.windowsFor(null, emptyList())?.key)
        assertEquals("@main", sets.windowsFor("@main", emptyList())?.key)
        assertEquals("@main", sets.windowsFor(null, listOf("Home"))?.key)
        assertEquals("Mon 9 AM-5 PM", sets.byId("main")!!.summary())
        assertEquals(emptyList<DailyHours>(), sets.byId("main")!!.dates[LocalDate.parse("2027-01-11")])
        assertEquals("@main", sets.toggled("", "main"))
    }

    private fun max(hours: Long, weekly: Map<DayOfWeek, Duration> = emptyMap()) = WorkHours(Duration.ofHours(hours), weekly)

    @Test
    fun theSyncedMaximumAndItsExceptionsWinOverTheDevices() {
        val mine = max(3, mapOf(DayOfWeek.SUNDAY to Duration.ZERO))
        assertEquals(mine.weekly, mine.including(HourSets()).weekly)
        val synced = hourSets(maxChanges(max(6, mapOf(DayOfWeek.MONDAY to Duration.ofHours(1)))))
        val hours = mine.including(synced)
        assertEquals(Duration.ofHours(1), hours.on(monday))
        assertEquals(Duration.ofHours(6), hours.on(monday.plusDays(6)))
        // An exception taken away is blank, which also has to travel.
        assertEquals("", maxChanges(max(6))["max:1"])
        assertEquals(emptyMap<DayOfWeek, Duration>(), mine.including(hourSets(maxChanges(max(6)))).weekly)
    }

    @Test
    fun aDeviceOnlySeedsTheMaximumItChangedAndTheLaterStampWins() {
        assertEquals(emptyMap<String, String>(), maxSeed(emptyMap(), max(3)))
        assertEquals(emptyMap<String, String>(), maxSeed(mapOf("max" to "60"), max(5)))
        assertEquals(mapOf("max" to "300"), maxSeed(emptyMap(), max(5)))
        val computer = maxSeed(emptyMap(), max(8)).map { hourOp("z-desk", 1, it.key, it.value) }
        val phone = maxSeed(emptyMap(), max(5)).map { hourOp("a-phone", 2, it.key, it.value) }
        for (ops in listOf(computer + phone, phone + computer)) {
            assertEquals("300", hourValues(ops).getValue("max").value)
        }
    }

    @Test
    fun unreadableMaximumsAreLeftOut() {
        val sets = hourSets(mapOf("max" to "lots", "max:9" to "60", "max:x" to "60", "max:1" to "-5"))
        assertNull(sets.maxEveryDay)
        assertEquals(emptyMap<DayOfWeek, Duration>(), sets.maxByDay)
    }

    private val script = "function hours(day) { return day.normal; }"
    private fun picked(bytes: ByteArray, name: String = "gym.js") = pickedScript("a", name, bytes)

    @Test
    fun aPickedFileIsKeptWithItsName() {
        val kept = picked("\uFEFF$script\r\n".toByteArray())
        assertEquals(script, kept["set:a:script"])
        val set = hourSets(nameChange("a", "A") + kept).byId("a")!!
        assertEquals("gym.js", set.scriptName)
        assertEquals("gym.js", set.summary())
        // Removing takes both, and a name without a script means nothing.
        assertEquals(mapOf("set:a:script" to "", "set:a:file" to ""), scriptChange("a", ""))
        assertNull(hourSets(nameChange("a", "A") + ("set:a:file" to "gym.js")).byId("a")!!.scriptName)
        assertEquals("script.js", picked(script.toByteArray(), " ")["set:a:file"])
    }

    @Test
    fun aFileThatCannotBeKeptSaysWhy() {
        fun why(bytes: ByteArray) = assertThrows(IllegalArgumentException::class.java) { picked(bytes) }.message
        assertEquals("Empty file", why(ByteArray(0)))
        assertEquals("Empty file", why("  \r\n ".toByteArray()))
        assertEquals("Not a text file", why(byteArrayOf(0x50, 0x4b, 0, 4)))
        assertEquals("Not a text file", why(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x41)))
        assertEquals("Script is too long", why("x".repeat(MAX_SCRIPT_LENGTH + 1).toByteArray()))
        assertEquals("Script is too long", why(ByteArray(10_000_000).inputStream().readScript()))
        assertEquals(MAX_SCRIPT_LENGTH, picked("x".repeat(MAX_SCRIPT_LENGTH).toByteArray()).getValue("set:a:script").length)
        assertEquals(MAX_SCRIPT_BYTES + 1, ByteArrayInputStream(ByteArray(1_000_000)).readScript().size)
    }

    @Test
    fun namesThatWouldReadAsSomethingElseAreRefused() {
        val sets = hourSets(nameChange("w", "Work"))
        for (name in listOf("", " , ", "@x", "Any time", "default")) assertTrue(name, sets.nameProblem(name) != null)
        assertEquals("Name is taken", sets.nameProblem("work"))
        assertNull(sets.nameProblem("work", own = "w"))
        assertNull(sets.nameProblem("Gym"))
    }

    @Test
    fun severalWeekdaysTakeOneTime() {
        val ranges = listOf(DailyHours(LocalTime.of(7, 0), LocalTime.of(9, 0)), DailyHours(LocalTime.of(22, 0), LocalTime.of(2, 0)))
        val set = hourSets(nameChange("a", "A") + daysChange("a", setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY), ranges)).byId("a")!!
        assertEquals("Mon 7 AM-9 AM, 10 PM-2 AM · Wed 7 AM-9 AM, 10 PM-2 AM", set.summary())
    }

    @Test
    fun overlappingAndTouchingRangesAreSavedAsOne() {
        fun saved(text: String) = dayChange("a", DayOfWeek.MONDAY, text).getValue("set:a:day:1")
        assertEquals("09:00-14:00", saved("12:00-14:00, 09:00-12:00, 10:00-11:00"))
        assertEquals("22:00-03:00", saved("22:00-02:00, 23:00-03:00"))
        // The small hours of the day itself are not the night that follows it.
        assertEquals("01:00-03:00, 22:00-02:00", saved("22:00-02:00, 01:00-03:00"))
        // Over a day in all: the overnight range keeps its next morning.
        assertEquals("08:00-19:00, 19:00-09:00", saved("08:00-20:00, 19:00-09:00"))
        assertEquals("", saved(" "))
    }

    @Test
    fun settingsSaysTheActualHours() {
        val hours = max(3, mapOf(DayOfWeek.SATURDAY to Duration.ofHours(1))).including(hourSets(everyDay + defaultChange("w")))
        assertEquals("Mon-Sun 9 AM-11 AM · max 3 h, Sat 1 h", hours.summary())
        assertEquals("Any time · max 3 h", max(3).summary())
    }

    @Test
    fun deletingSaysWhatNamesTheSet() {
        val sets = hourSets(old + tagHoursChange("Chores", "@main,@x") + nameChange("x", "X"))
        assertEquals(
            listOf("Default", "#Chores", "#Home", "Task", "Routine"),
            sets.uses("main", listOf("Task" to "@x,@main", "Other" to "@x", "Typed" to "mon 09:00-10:00"),
                listOf("Routine" to "@main", "None" to null)),
        )
        assertEquals(listOf("#Chores"), sets.uses("x"))
    }

    private val everyDay = nameChange("w", "Work") + weekChange("w", "daily 09:00-11:00")

    private fun limit(
        need: Long, max: Long = 12, values: Map<String, String> = everyDay, spec: String? = "@w",
        busy: List<TimeSpan> = emptyList(), deadline: Instant = tomorrow,
    ): Limit? {
        val hours = max(max).including(hourSets(values))
        val tasks = listOf(Due("a", Duration.ofHours(need), deadline, hours = spec))
        return shortLimits(tasks, now, hours, ZoneOffset.UTC, busy, fits(tasks, now, hours, ZoneOffset.UTC, busy))["a"]
    }

    @Test
    fun aShortTaskNamesWhatKeepsItShort() {
        assertEquals(Limit.Hours(listOf("w"), "Work"), limit(need = 4))
        assertEquals(Limit.DailyMax, limit(need = 2, max = 1))
        assertEquals(Limit.DayOff, limit(need = 1, values = everyDay + ("off:$monday" to "1")))
        val meeting = TimeSpan(Instant.parse("2027-01-04T08:00:00Z"), Instant.parse("2027-01-04T21:00:00Z"))
        assertEquals(Limit.Events, limit(need = 2, max = 3, spec = ANY_TIME, busy = listOf(meeting)))
        assertEquals(Limit.Hours(emptyList(), "its hours"), limit(need = 3, spec = "daily 09:00-10:00"))
    }

    @Test
    fun nothingIsNamedWhenNoSettingIsTheCause() {
        assertNull(limit(need = 1))
        // Overdue is its own verdict.
        assertNull(limit(need = 1, deadline = now))
        assertNull(limit(need = 100, max = 24, spec = ANY_TIME))
    }
}
