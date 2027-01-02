package com.lifeops.briefing.sync

import com.lifeops.briefing.PlatformTest
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.isUntouchedSuccessor
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.tasks.duplicated
import com.lifeops.briefing.tasks.partIds
import com.lifeops.briefing.tasks.partOrder
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.tasks.withoutPart
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NewAttributesTest : PlatformTest() {
    private val plain = SyncTask("local:w", "Move house", 60_000, earliestStartEpochMillis = 0)

    private val full = plain.copy(
        partsInOrder = true, noOwnWork = true, waitingOn = "the landlord \"Bo\"\nor \u0000", checkAgainEpochMillis = 5,
        createdAtEpochMillis = 6, completedAtEpochMillis = 7, remindersJson = "[{\"before\":1440}]",
    ).withPart("local:a").withPart("flowsavvy:b:c").withPart("local:gone").withoutPart("local:gone")

    private fun made(vararg tasks: SyncTask, device: String = "phone", now: Long = 10) =
        changes(emptyList(), emptyList(), tasks.toList(), device, now)

    @Test
    fun `every new field survives a line, the log and a form`() {
        assertEquals(full, decodeTask(full.encode()))
        assertEquals(listOf(full), materialize(made(full).flatMap { parseOps(it.toLine()) }))
        assertEquals(full, plain.withChanges(plain, full))
        assertEquals(plain.partOrderJson, plain.withChanges(plain, plain).partOrderJson)
    }

    @Test
    fun `parts keep their order, and a removed one stays removed after sync`() {
        assertEquals(listOf("local:a", "flowsavvy:b:c"), full.partIds)
        val moved = full.withPart("flowsavvy:b:c", order = 0).withoutPart("local:a")
        val log = made(full)
        val next = log + changes(log, listOf(full), listOf(moved), "phone", 20)
        assertEquals(listOf("flowsavvy:b:c"), materialize(next).single().partIds)
        // Added back, it goes last.
        assertEquals(listOf("flowsavvy:b:c", "local:a"), moved.withPart("local:a").partIds)
    }

    @Test
    fun `parts added on two devices are both kept`() {
        val log = made(plain)
        val phone = changes(log, listOf(plain), listOf(plain.withPart("p")), "phone", 20)
        val desk = changes(log, listOf(plain), listOf(plain.withPart("d")), "desk", 21)
        assertEquals(setOf("p", "d"), materialize(log + phone + desk).single().partIds.toSet())
    }

    @Test
    fun `unreadable links and values of the wrong kind are dropped, not the task`() {
        assertTrue(partOrder("").isEmpty())
        assertTrue(partOrder("not json").isEmpty())
        assertTrue(partOrder("{\"a\":\"x\",\"\":1}").isEmpty())
        val line = """{"v":1,"d":"x","t":1,"id":"i","set":{"title":"T","estimatedDurationMillis":1,""" +
            """"earliestStartEpochMillis":0,"has:":1,"has:a":-2,"has:b":"1","noOwnWork":"yes","waitingOn":3,""" +
            """"createdAtEpochMillis":"now","remindersJson":null}}"""
        assertEquals(SyncTask("i", "T", 1, earliestStartEpochMillis = 0), decodeTask(line))
    }

    /** What a build from before these fields does with a line: it drops what it does not know. */
    private fun asOlder(op: TaskOp): TaskOp {
        val unknown = setOf(
            "partsInOrder", "noOwnWork", "waitingOn", "checkAgainEpochMillis", "createdAtEpochMillis",
            "completedAtEpochMillis", "remindersJson",
        )
        val line = JSONObject(op.toLine())
        line.optJSONObject("set")?.let { set ->
            set.keys().asSequence().toList().filter { it in unknown || it.startsWith("has:") }.forEach(set::remove)
        }
        return TaskOp.parse(line.toString())!!
    }

    @Test
    fun `an older build loses no new field and keeps showing a container task`() {
        val log = made(full)
        val old = log.map(::asOlder)
        val shown = materialize(old).single()
        assertEquals("Move house", shown.title)
        assertTrue(shown.estimatedDurationMillis > 0)
        assertFalse(shown.completed)
        val renamed = changes(old, listOf(shown), listOf(shown.copy(title = "Move flat")), "old", 30)
        assertEquals(listOf(full.copy(title = "Move flat")), materialize(log + renamed))
    }

    @Test
    fun `each kind of thing is only a mix of attributes`() {
        val todo = plain
        assertTrue(todo.partIds.isEmpty() && todo.recurrenceJson == null && todo.deadlineEpochMillis == null)
        val project = plain.copy(noOwnWork = true).withPart("local:a")
        val routine = plain.copy(recurrenceJson = Recurrence(1, Recurrence.Unit.DAY, afterDone = true).toJson())
        val milestone = plain.copy(noOwnWork = true, deadlineEpochMillis = 99, dependenciesJson = "[\"local:a\"]")
        val event = plain.copy(pinnedBlocksJson = "[{\"start\":0,\"end\":60000}]")
        listOf(todo, project, routine, milestone, event).forEach {
            assertEquals(it, decodeTask(it.encode()))
            assertNull(it.kind)
        }
    }

    @Test
    fun `a copy and the next repeat are new work that waits on nothing`() {
        val done = full.copy(
            completed = true, recurrenceJson = Recurrence(1, Recurrence.Unit.DAY).toJson(), deadlineEpochMillis = 1_000,
        )
        val next = nextInstance(done, 2_000)!!
        for (copy in listOf(duplicated(done, "local:copy"), next)) {
            assertNull(copy.waitingOn)
            assertNull(copy.checkAgainEpochMillis)
            assertNull(copy.createdAtEpochMillis)
            assertNull(copy.completedAtEpochMillis)
        }
        // A duplicate is new work with no parts of its own; a repeat is the same whole again.
        assertEquals("{}", duplicated(done, "local:copy").partOrderJson)
        assertFalse(duplicated(done, "local:copy").noOwnWork)
        assertEquals(done.partOrderJson, next.partOrderJson)
        assertTrue(isUntouchedSuccessor(done, next))
        assertFalse(isUntouchedSuccessor(done, next.copy(waitingOn = "post")))
        assertFalse(isUntouchedSuccessor(done, next.withPart("local:new")))
    }

    private fun stateFile(format: Int, extra: String = "") =
        File.createTempFile("state", ".jsonl").apply {
            deleteOnExit()
            writeText("""{"device":"a","fmt":$format,"remote":"r","cursor":"9"$extra}""")
        }

    @Test
    fun `after updating, operations are read again once and the cursor stays`() {
        val file = stateFile(5)
        val loaded = TaskSyncState.load(file)
        assertTrue(loaded.reread)
        assertEquals("9", loaded.since("r"))
        // Saved by a local change before the exchange: still to be done.
        loaded.save(file)
        assertTrue(TaskSyncState.load(file).reread)
        loaded.received("r", Fetched(emptyList(), emptySet(), "10")).save(file)
        assertFalse(TaskSyncState.load(file).reread)
        assertFalse(TaskSyncState.load(stateFile(11)).reread)
        // 10 did not know parentId.
        assertTrue(TaskSyncState.load(stateFile(10)).reread)
        // 9 dropped a task's assessment.
        assertTrue(TaskSyncState.load(stateFile(9)).reread)
        // 7 dropped a task's calendar.
        assertTrue(TaskSyncState.load(stateFile(8)).reread)
        // 6 was both the News build, without parts, and the parts build, without news.
        assertTrue(TaskSyncState.load(stateFile(6)).reread)
        // Older still starts over, as before; there is nothing more to ask for.
        assertFalse(TaskSyncState.load(stateFile(4)).reread)
    }

    @Test
    fun `reading again takes operations and ids only, so nothing is acted on twice`() {
        val old = made(plain).single()
        val fresh = made(plain.copy(id = "local:n")).single()
        val asked = Ask.new(null, 1, false, false)
        val seen = mutableListOf<String?>()
        val remote = object : OpsRemote {
            override val id = "r"
            override fun paired() = true
            override fun fetch(since: String?): Fetched {
                seen += since
                return if (since == null) Fetched(listOf(old, fresh), setOf("o", "f"), "3", listOf(asked, asked), "token")
                else Fetched(listOf(fresh), setOf("f"), "10", listOf(asked))
            }
            override fun create(ops: List<TaskOp>) = error("nothing to send")
        }
        var taken: Fetched? = null
        shareOps(remote, "9", take = { taken = it; emptyList() }, sent = {}, reread = true)
        assertEquals(listOf("9", null), seen)
        assertEquals(setOf(old, fresh), taken!!.ops.toSet())
        assertEquals(setOf("o", "f"), taken!!.ids)
        assertEquals("10", taken!!.cursor)
        assertEquals(1, taken!!.asks.size)
        assertNull(taken!!.pushToken)
    }

    @Test
    fun `a second exchange that fails leaves the reading to do`() {
        val remote = object : OpsRemote {
            override val id = "r"
            override fun paired() = true
            override fun fetch(since: String?) =
                if (since == null) throw SyncException("offline") else Fetched(emptyList(), emptySet(), "10")
            override fun create(ops: List<TaskOp>) = Unit
        }
        var took = false
        val failed = runCatching { shareOps(remote, "9", take = { took = true; emptyList() }, sent = {}, reread = true) }
        assertTrue(failed.isFailure)
        assertFalse(took)
    }
}
