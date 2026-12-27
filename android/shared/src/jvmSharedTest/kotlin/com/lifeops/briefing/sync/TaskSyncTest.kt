package com.lifeops.briefing.sync

import com.lifeops.briefing.PlatformTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TaskSyncTest : PlatformTest() {
    private fun task(id: String, title: String = "Essay") =
        SyncTask(id, title, 60_000, earliestStartEpochMillis = 0)

    private class Folder(val files: MutableMap<String, String> = mutableMapOf()) : SyncFolder {
        var writes = 0
        override fun read() = files.toMap()
        override fun write(name: String, content: String) {
            writes++
            files[name] = content
        }
    }

    /** A device that edits its list directly, as the desktop does. */
    private inner class Device(val folder: Folder, name: String) {
        var state = TaskSyncState(name)
        val tasks get() = materialize(state.log)

        fun edit(now: Long, change: (List<SyncTask>) -> List<SyncTask>) {
            state = state.merge(changes(state.log, tasks, change(tasks), state.device, now))
        }

        fun sync() {
            state = state.pull(folder)
            state.publish(folder)
        }
    }

    private fun pair(): Pair<Device, Device> {
        val folder = Folder()
        return Device(folder, "phone") to Device(folder, "desk")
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
    fun `a lost or rolled back file neither resurrects nor forgets`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(task("a"), task("b")) }
        phone.sync()
        desk.sync()
        val beforeDelete = phone.folder.files.getValue("tasks-ops-phone.jsonl")
        phone.edit(20) { list -> list.filter { it.id != "a" } }
        phone.sync()
        desk.sync()
        phone.folder.files["tasks-ops-phone.jsonl"] = beforeDelete
        desk.sync()
        assertEquals(listOf("b"), desk.tasks.map { it.id })
        phone.sync()
        assertEquals(listOf("b"), materialize(parseOps(phone.folder.files.getValue("tasks-ops-phone.jsonl"))).map { it.id })
    }

    @Test
    fun `duplicated, truncated and garbage files are harmless`() {
        val (phone, desk) = pair()
        phone.edit(10) { listOf(task("a"), task("b")) }
        phone.sync()
        val whole = phone.folder.files.getValue("tasks-ops-phone.jsonl")
        phone.folder.files["tasks-ops-phone (1).jsonl"] = whole + whole
        phone.folder.files["tasks-ops-phone.jsonl"] = whole.dropLast(20)
        phone.folder.files["tasks-ops-x.jsonl"] = "\u0000\u0000\nnot json\n{\"v\":1}\n{\"v\":2,\"d\":\"x\",\"t\":1,\"id\":\"q\",\"del\":true}\n{}\n"
        desk.sync()
        assertEquals(listOf("a", "b"), desk.tasks.map { it.id })
        val once = desk.state
        desk.sync()
        assertEquals(once, desk.state)
        phone.sync()
        assertEquals(whole, phone.folder.files.getValue("tasks-ops-phone.jsonl"))
    }

    @Test
    fun `bad field values are dropped without losing the task`() {
        val create = TaskOp("a", 1, "t", task("t").fields())
        val bad = TaskOp.parse(
            "{\"v\":1,\"d\":\"b\",\"t\":9,\"id\":\"t\",\"set\":{\"title\":\"  \",\"estimatedDurationMillis\":0," +
                "\"completed\":\"yes\",\"completedDurationMillis\":999999999,\"deadlineEpochMillis\":\"soon\"}}",
        )!!
        assertEquals(task("t").copy(completedDurationMillis = 60_000), materialize(listOf(create, bad)).single())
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
    fun `nothing is written when nothing changed`() {
        val (phone, desk) = pair()
        desk.sync()
        assertEquals(0, desk.folder.writes)
        phone.edit(10) { listOf(task("a")) }
        phone.sync()
        phone.sync()
        assertEquals(1, phone.folder.writes)
    }

    @Test
    fun `state survives saving, and a damaged one is set aside`() {
        val dir = File.createTempFile("sync", "").also { it.delete(); it.mkdirs() }
        try {
            val file = File(dir, "state.jsonl")
            val state = TaskSyncState("me", changes(emptyList(), emptyList(), listOf(task("a")), "me", 5).toSet(), listOf(task("a")))
            state.save(file)
            assertEquals(state, TaskSyncState.load(file))
            file.writeText("\u0000\u0000\u0000")
            val fresh = TaskSyncState.load(file)
            assertTrue(fresh.log.isEmpty() && fresh.device != "me")
            assertTrue(dir.list()!!.any { "corrupt" in it })
        } finally {
            dir.deleteRecursively()
        }
    }
}
