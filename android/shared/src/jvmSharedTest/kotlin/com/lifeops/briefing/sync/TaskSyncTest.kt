package com.lifeops.briefing.sync

import com.lifeops.briefing.PlatformTest
import com.lifeops.briefing.data.nextInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TaskSyncTest : PlatformTest() {
    private fun task(id: String, title: String = "Essay") =
        SyncTask(id, title, 60_000, earliestStartEpochMillis = 0)

    /** Everything ever sent, as the cloud holds it: added to, never changed. */
    private class Cloud(val docs: MutableMap<String, String> = mutableMapOf()) {
        var creates = 0
    }

    /** A device that edits its list directly, as the desktop does. */
    private inner class Device(val cloud: Cloud, name: String) {
        var state = TaskSyncState(name)
        val tasks get() = materialize(state.log)

        fun edit(now: Long, change: (List<SyncTask>) -> List<SyncTask>) {
            state = state.merge(changes(state.log, tasks, change(tasks), state.device, now))
        }

        fun sync() {
            val ops = cloud.docs.mapNotNull { (id, line) -> TaskOp.parse(line)?.let { id to it } }
            state = state.received("cloud", Fetched(ops.map { it.second }, ops.map { it.first }.toSet(), null))
            val unsent = state.unsent("cloud")
            if (unsent.isEmpty()) return
            cloud.creates++
            unsent.forEach { cloud.docs[opId(it)] = it.toLine() }
            state = state.sent("cloud", unsent)
        }
    }

    private fun pair(): Pair<Device, Device> {
        val cloud = Cloud()
        return Device(cloud, "phone") to Device(cloud, "desk")
    }

    @Test
    fun `an op survives the round trip`() {
        val full = task("local:1", "a \"quoted\"\nline").copy(
            deadlineEpochMillis = 5, priority = 2, sourceProvider = "routine", sourceId = "meal",
        )
        val ops = changes(emptyList(), emptyList(), listOf(full), "phone", 10)
        val back = ops.flatMap { parseOps(it.toLine()) }
        assertEquals(ops, back)
        assertEquals(listOf(full), materialize(back))
        val delete = TaskOp("phone", 11, "local:1", null)
        assertEquals(delete, TaskOp.parse(delete.toLine()))
    }

    @Test
    fun `edits to different fields both survive`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(task("a")) }
        phone.sync()
        desk.sync()
        phone.edit(20) { list -> list.map { it.copy(title = "Essay draft") } }
        desk.edit(30) { list -> list.map { it.copy(priority = 2) } }
        repeat(2) { phone.sync(); desk.sync() }
        assertEquals(listOf(task("a", "Essay draft").copy(priority = 2)), phone.tasks)
        assertEquals(phone.tasks, desk.tasks)
    }

    @Test
    fun `the later edit of one field wins, ties go by device`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(task("a")) }
        phone.sync()
        desk.sync()
        desk.edit(30) { list -> list.map { it.copy(title = "desk") } }
        phone.edit(20) { list -> list.map { it.copy(title = "phone") } }
        repeat(2) { phone.sync(); desk.sync() }
        assertEquals("desk", phone.tasks.single().title)
        assertEquals("desk", desk.tasks.single().title)

        val create = TaskOp("z", 1, "b", task("b").fields())
        val tie = listOf(TaskOp("a", 5, "b", mapOf("title" to "A")), TaskOp("b", 5, "b", mapOf("title" to "B")), create)
        assertEquals("B", materialize(tie).single().title)
        assertEquals("B", materialize(tie.reversed()).single().title)
    }

    @Test
    fun `a change made after seeing another wins even from a slow clock`() {
        val (phone, desk) = pair()
        phone.edit(1_000_000) { listOf(task("a")) }
        phone.sync()
        desk.sync()
        desk.edit(5) { list -> list.map { it.copy(title = "seen it") } }
        desk.sync()
        phone.sync()
        assertEquals("seen it", phone.tasks.single().title)
    }

    @Test
    fun `a delete is final, whatever arrives afterwards`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(task("a")) }
        phone.sync()
        desk.sync()
        phone.edit(20) { emptyList() }
        // Edited on the desktop later, without having seen the delete.
        desk.edit(99) { list -> list.map { it.copy(title = "still here?") } }
        desk.sync()
        phone.sync()
        desk.sync()
        assertTrue(phone.tasks.isEmpty())
        assertTrue(desk.tasks.isEmpty())
    }

    @Test
    fun `a cloud that loses a delete neither resurrects nor forgets`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(task("a"), task("b")) }
        phone.sync()
        desk.sync()
        phone.edit(20) { list -> list.filter { it.id != "a" } }
        phone.sync()
        desk.sync()
        phone.cloud.docs.entries.removeAll { TaskOp.parse(it.value)?.set == null }
        desk.sync()
        assertEquals(listOf("b"), desk.tasks.map { it.id })
        assertEquals(listOf("b"), phone.tasks.map { it.id })
    }

    @Test
    fun `repeated and damaged deliveries are harmless`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(task("a"), task("b")) }
        phone.sync()
        phone.cloud.docs["junk"] = "\u0000\u0000 not json"
        phone.cloud.docs["half"] = phone.cloud.docs.values.first().dropLast(20)
        desk.sync()
        assertEquals(listOf("a", "b"), desk.tasks.map { it.id })
        val once = desk.state
        desk.sync()
        assertEquals(once, desk.state)
    }

    @Test
    fun `another remote is sent everything again`() {
        val (phone, _) = pair()
        phone.edit(10) { listOf(task("a")) }
        phone.sync()
        assertTrue(phone.state.unsent("cloud").isEmpty())
        assertEquals(1, phone.state.unsent("other").size)
        assertNull(phone.state.since("other"))
    }

    @Test
    fun `an operation has one id however its fields are ordered`() {
        val one = TaskOp("d", 1, "t", linkedMapOf("title" to "A", "priority" to 1L))
        val two = TaskOp("d", 1, "t", linkedMapOf("priority" to 1L, "title" to "A"))
        assertEquals(opId(one), opId(two))
        assertEquals(opId(one), opId(TaskOp.parse(one.toLine())!!))
        assertTrue(opId(one) != opId(one.copy(set = null)))
    }

    @Test
    fun `bad field values are dropped without losing the task`() {
        val create = TaskOp("a", 1, "t", task("t").fields())
        val bad = TaskOp.parse(
            "{\"v\":1,\"d\":\"b\",\"t\":9,\"id\":\"t\",\"set\":{\"title\":\"  \",\"estimatedDurationMillis\":0," +
                "\"completed\":\"yes\",\"completedDurationMillis\":999999999,\"deadlineEpochMillis\":\"soon\"}}",
        )!!
        assertEquals(task("t").copy(completedDurationMillis = 999_999_999), materialize(listOf(create, bad)).single())
        assertNull(TaskOp.parse("{\"v\":1,\"d\":\"b\",\"t\":-1,\"id\":\"t\",\"del\":true}"))
    }

    @Test
    fun `an edit that arrives before its task waits for it`() {
        val edit = TaskOp("desk", 20, "a", mapOf("title" to "Later"))
        assertTrue(materialize(listOf(edit)).isEmpty())
        val create = TaskOp("phone", 10, "a", task("a").fields())
        assertEquals("Later", materialize(listOf(edit, create)).single().title)
    }

    @Test
    fun `nothing is sent when nothing changed`() {
        val (phone, desk) = pair()
        desk.sync()
        assertEquals(0, phone.cloud.creates)
        phone.edit(10) { listOf(task("a")) }
        phone.sync()
        phone.sync()
        desk.sync()
        assertEquals(1, phone.cloud.creates)
    }

    @Test
    fun `state survives saving, and a damaged one is set aside`() {
        val dir = File.createTempFile("sync", "").also { it.delete(); it.mkdirs() }
        try {
            val file = File(dir, "state.jsonl")
            val state = TaskSyncState("me", changes(emptyList(), emptyList(), listOf(task("a")), "me", 5).toSet(), listOf(task("a")))
            state.save(file)
            assertEquals(state, TaskSyncState.load(file))
            val synced = state.copy(remote = "r", cursor = "2027-01-04T09:00:00Z", onRemote = setOf("x", "y"))
            synced.save(file)
            assertEquals(synced, TaskSyncState.load(file))
            file.writeText("\u0000\u0000\u0000")
            val fresh = TaskSyncState.load(file)
            assertTrue(fresh.log.isEmpty() && fresh.device != "me")
            assertTrue(dir.list()!!.any { "corrupt" in it })
        } finally {
            dir.deleteRecursively()
        }
    }

    private val repeating = SyncTask(
        "local:r", "Water", 60_000, earliestStartEpochMillis = 0, deadlineEpochMillis = 1_000_000,
        recurrenceJson = "{\"every\":1,\"unit\":\"day\"}",
    )

    /** Finishes [id] the way either device does: the next instance comes with it. */
    private fun Device.finish(id: String, at: Long) = edit(at) { tasks ->
        val done = tasks.single { it.id == id }.copy(completed = true)
        val next = nextInstance(done, at)!!
        tasks.map { if (it.id == id) done else it } + listOfNotNull(next.takeIf { n -> tasks.none { it.id == n.id } })
    }

    @Test
    fun `both devices finishing a repeat make one next instance, and later work on it stays`() {
        val (phone, desk) = pair()
        desk.edit(10) { listOf(repeating) }
        desk.sync()
        phone.sync()
        desk.finish("local:r", 20)
        desk.finish("local:r~1", 30)
        // The phone, offline, finishes the first one much later.
        phone.finish("local:r", 5_000)
        phone.sync()
        desk.sync()
        phone.sync()
        assertEquals(phone.tasks, desk.tasks)
        assertEquals(listOf("local:r", "local:r~1", "local:r~2"), desk.tasks.map { it.id })
        assertEquals(listOf("local:r~2"), desk.tasks.filter { !it.completed }.map { it.id })
    }

    @Test
    fun `a repeat undone and finished again comes back on both devices`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(repeating) }
        phone.finish("local:r", 20)
        phone.sync()
        desk.sync()
        desk.edit(30) { tasks -> tasks.filter { it.id == "local:r" }.map { it.copy(completed = false) } }
        desk.finish("local:r", 40)
        desk.sync()
        phone.sync()
        assertEquals(desk.tasks, phone.tasks)
        assertEquals(listOf("local:r", "local:r~1"), phone.tasks.map { it.id })
        // Deleting it still ends it.
        phone.edit(50) { tasks -> tasks.filter { it.id != "local:r~1" } }
        phone.sync()
        desk.sync()
        assertEquals(listOf("local:r"), desk.tasks.map { it.id })
    }

    @Test
    fun `a learned estimate does not beat a number the user just gave`() {
        val guessed = task("a").copy(estimateGuessed = true, estimatedDurationMillis = 100)
        val start = changes(emptyList(), emptyList(), listOf(guessed), "phone", 10)
        val desk = changes(start, listOf(guessed),
            listOf(guessed.copy(estimatedDurationMillis = 500, estimateGuessed = false)), "desk", 20)
        // The phone learns a new figure later, without having seen the computer's.
        val phone = changes(start, listOf(guessed), listOf(guessed.copy(estimatedDurationMillis = 200)), "phone", 30)
        val merged = materialize(start + desk + phone).single()
        assertEquals(500L, merged.estimatedDurationMillis)
        // With nothing from the user, the learned figure is shared as before.
        assertEquals(200L, materialize(start + phone).single().estimatedDurationMillis)
    }

    /** An older build may have saved operations without the fields it did not know. */
    @Test
    fun `a state written by an earlier version reads the remote from the start`() {
        val file = File.createTempFile("state", "")
        try {
            file.writeText("""{"device":"a","fmt":4,"remote":"r","cursor":"9"}""")
            assertEquals(null, TaskSyncState.load(file).since("r"))
            // From 5 on the cursor stays and only the operations are read again.
            for (format in 5..6) {
                file.writeText("""{"device":"a","fmt":$format,"remote":"r","cursor":"9"}""")
                assertEquals("9", TaskSyncState.load(file).since("r"))
                assertTrue(TaskSyncState.load(file).reread)
            }
        } finally {
            file.delete()
        }
    }
}
