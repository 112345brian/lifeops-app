package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.decodeTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreshEachRepeatTest {
    private fun task(id: String, waits: String = "[]", fresh: Boolean = false, done: Boolean = false) =
        SyncTask(id, id, 60_000, earliestStartEpochMillis = 0, dependenciesJson = waits,
            freshEachRepeat = fresh, completed = done)

    private val passport = task("local:passport", done = true)
    private val pack = task("local:pack", """["local:socks"]""", fresh = true, done = true)
    private val socks = task("local:socks", fresh = true, done = true)
    private val trip = task("local:trip", """["local:passport","local:pack","local:socks"]""")
        .copy(recurrenceJson = "{}")
    private val all = listOf(trip, passport, pack, socks)

    @Test fun `any task marked fresh is copied, however it was linked, and only once`() {
        val next = trip.copy(id = "local:trip~1")
        val renewed = freshSubtasks(all, trip, next)
        assertEquals(setOf("local:pack", "local:socks"), renewed.old)
        assertEquals(2, renewed.made.size)
        assertTrue(renewed.made.all { !it.completed && it.freshEachRepeat })
        // The plain one stays linked, and done.
        assertTrue(renewed.next.dependenciesJson.contains("local:passport"))
        assertFalse(renewed.next.dependenciesJson.contains("\"local:pack\""))
        assertEquals(renewed.made.map { it.id }.toSet(), untouchedSubtasks(all + renewed.made, renewed.next))
    }

    @Test fun `the switch is offered only under a repeating task`() {
        assertTrue(repeatsWaitFor("local:socks", all))
        assertFalse(repeatsWaitFor("local:trip", all))
        // One that repeats by itself comes round on its own.
        assertFalse(repeatsWaitFor("local:socks", listOf(trip, socks.copy(recurrenceJson = "{}"))))
        assertFalse(repeatsWaitFor("local:socks", listOf(pack.copy(completed = false), socks)))
    }

    @Test fun `it is kept across devices, and a subtask from before has it on`() {
        assertTrue(task("local:a", fresh = true).fields()["freshEachRepeat"] == true)
        val old = """{"v":1,"d":"d","t":1,"id":"local:sub-a-b","set":{"title":"b","estimatedDurationMillis":60000,"earliestStartEpochMillis":0}}"""
        assertTrue(decodeTask(old)!!.freshEachRepeat)
        assertFalse(decodeTask(old.replace("local:sub-a-b", "local:b"))!!.freshEachRepeat)
    }
}
