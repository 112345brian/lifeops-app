package com.lifeops.briefing.sync

import com.lifeops.briefing.PlatformTest
import com.lifeops.briefing.tasks.completedWithRepeat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** Two devices finishing and undoing one repeating task without hearing of each other. */
class OfflineRepeatTest : PlatformTest() {
    private fun at(day: Int) = LocalDate.of(2027, 1, day).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
    private val gym = SyncTask("local:gym", "Gym", 60_000, earliestStartEpochMillis = 0,
        recurrenceJson = """{"every":7,"unit":"day","from":"done","times":4}""")

    private inner class Device(val cloud: MutableMap<String, String>, val name: String) {
        var state = TaskSyncState(name)
        val tasks get() = materialize(state.log)
        fun edit(now: Long, change: (List<SyncTask>) -> List<SyncTask>) {
            state = state.merge(changes(state.log, tasks, change(tasks), name, now))
        }
        fun tick(day: Int, done: Boolean = true) = edit(at(day)) { list ->
            completedWithRepeat(list, list.first { it.title == "Gym" && it.completed != done }.id, done, at(day), ZoneOffset.UTC)
        }
        fun sync() {
            val ops = cloud.mapNotNull { (id, line) -> TaskOp.parse(line)?.let { id to it } }
            state = state.received("cloud", Fetched(ops.map { it.second }, ops.map { it.first }.toSet(), null))
            val unsent = state.unsent("cloud")
            unsent.forEach { cloud[opId(it)] = it.toLine() }
            if (unsent.isNotEmpty()) state = state.sent("cloud", unsent)
        }
    }

    private fun pair(): Pair<Device, Device> {
        val cloud = mutableMapOf<String, String>()
        val phone = Device(cloud, "phone")
        val desk = Device(cloud, "desk")
        phone.edit(at(1)) { listOf(gym) }
        phone.sync(); desk.sync()
        return phone to desk
    }

    private fun settle(a: Device, b: Device) = repeat(2) { a.sync(); b.sync() }

    @Test
    fun `two days ticked on two devices are two sessions`() {
        val (phone, desk) = pair()
        phone.tick(4)
        desk.tick(5)
        settle(phone, desk)
        val all = phone.tasks.joinToString { it.recurrenceJson.orEmpty() + it.toString() }
        assertTrue(all, "2027-01-04" in all && "2027-01-05" in all)
    }

    @Test
    fun `an undo on one device does not end the series`() {
        val (phone, desk) = pair()
        phone.tick(4)
        phone.tick(4, done = false)
        desk.tick(5)
        settle(phone, desk)
        assertTrue(phone.tasks.toString(), phone.tasks.any { it.title == "Gym" && !it.completed })
    }
}
