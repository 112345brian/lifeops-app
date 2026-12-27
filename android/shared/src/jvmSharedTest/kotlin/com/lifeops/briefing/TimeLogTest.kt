package com.lifeops.briefing

import com.lifeops.briefing.sync.Fetched
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.opId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class TimeLogTest : PlatformTest() {
    private val task = SyncTask("a", "Essay", 3_600_000, earliestStartEpochMillis = 0)
    private fun SyncTask.log(id: String, millis: Long) = copy(spentJson = addLogEntry(spentJson, id, millis))

    @Test
    fun `both devices logging adds up`() {
        val start = changes(emptyList(), emptyList(), listOf(task), "phone", 10)
        val phone = changes(start, materialize(start), listOf(task.log("p", 600_000)), "phone", 20)
        val desk = changes(start, materialize(start), listOf(task.log("d", 900_000)), "desk", 20)
        val both = materialize(start + phone + desk).single()
        assertEquals(1_500_000L, both.spentDurationMillis)
        assertEquals(2_100_000L, both.remainingDurationMillis)
        // Through the wire and back, in any order.
        val lines = (desk + phone + start).map { TaskOp.parse(it.toLine())!! }
        assertEquals(both, materialize(lines).single())
        assertEquals((desk + phone + start).map(::opId), lines.map(::opId))
    }

    @Test
    fun `overruns survive and remaining is never negative`() {
        val over = materialize(changes(emptyList(), emptyList(), listOf(task.log("x", 7_200_000)), "d", 10)).single()
        assertEquals(7_200_000L, over.spentDurationMillis)
        assertEquals(900_000L, over.remainingDurationMillis)
        assertEquals(0L, over.copy(completed = true).remainingDurationMillis)
        assertEquals("Over by 1 h, 15 min left", leftLabel(3_600_000, 7_200_000, 900_000))
        val legacy = materialize(listOf(TaskOp.parse("{\"v\":1,\"d\":\"d\",\"t\":1,\"id\":\"a\",\"set\":{\"title\":\"E\"," +
            "\"estimatedDurationMillis\":60000,\"earliestStartEpochMillis\":0,\"completedDurationMillis\":90000}}")!!)).single()
        assertEquals(90_000L, legacy.spentDurationMillis)
        assertEquals("{}", legacy.spentJson)
    }

    @Test
    fun `bad entries are dropped and repeats count once`() {
        assertEquals(emptyMap<String, Long>(), logEntries("not json"))
        assertEquals(mapOf("ok" to 5L), logEntries("{\"ok\":5,\"neg\":-1,\"text\":\"x\",\"huge\":999999999999}"))
        assertEquals("{\"s\":10}", addLogEntry(addLogEntry("{}", "s", 10), "s", 99))
        assertEquals(MAX_LOG_MILLIS, spentMillis(0, addLogEntry("{}", "s", Long.MAX_VALUE)))
    }

    @Test
    fun `time logged on a task the log already knows is still sent`() {
        val log = changes(emptyList(), emptyList(), listOf(task), "desk", 10)
        val sent = changes(log, emptyList(), listOf(task.copy(title = "Old name").log("p", 60_000)), "phone", 20)
        val merged = materialize(log + sent).single()
        assertEquals("Essay", merged.title)
        assertEquals(60_000L, merged.spentDurationMillis)
    }

    @Test
    fun `a state file from before sessions reads the cloud again`() {
        val file = File.createTempFile("state", ".jsonl")
        TaskSyncState("me").received("r", Fetched(emptyList(), emptySet(), "c1")).save(file)
        assertEquals("c1", TaskSyncState.load(file).since("r"))
        file.writeText(file.readText().replace("\"fmt\":2,", "").replace(",\"fmt\":2", ""))
        assertNull(TaskSyncState.load(file).since("r"))
        file.delete()
    }

    @Test
    fun `parts and fixes merge between devices`() {
        val start = changes(emptyList(), emptyList(), listOf(task), "phone", 10)
        val timed = task.copy(kind = "essay").log("timer:1", 600_000).log("timer:2", 300_000)
            .copy(partsJson = partsJson(mapOf("timer:2" to "Outline")))
        val phone = changes(start, materialize(start), listOf(timed), "phone", 20)
        val merged = materialize(start + phone.map { TaskOp.parse(it.toLine())!! }).single()
        assertEquals(timed, merged)
        assertEquals(listOf("outline" to 900_000L), partDurations(merged.spentJson, merged.partsJson))
        val fixed = merged.copy(spentJson = logJson(logEntries(merged.spentJson) + ("timer:2" to 0L)))
        val fix = changes(start + phone, listOf(merged), listOf(fixed), "desk", 30)
        assertEquals(600_000L, materialize(start + phone + fix).single().spentDurationMillis)
    }

    @Test
    fun `kinds are suggested from titles and learned after three`() {
        fun past(title: String, minutes: Long) =
            PastTask(title, "essay", 1, minutes * 60_000, true, "{\"a\":${minutes * 60_000}}")
        val two = listOf(past("History essay draft", 100), past("Policy essay", 130))
        assertNull(kindTypical("essay", two))
        assertEquals("essay", suggestKind("Essay on rivers", two)?.kind)
        assertEquals("like \"History essay draft\"", suggestKind("History draft", two)?.why)
        assertNull(suggestKind("Laundry", two))
        val three = two + past("Third", 160)
        assertEquals(Typical(130 * 60_000L, 100 * 60_000L, 160 * 60_000L, 3), kindTypical("Essay", three))
        assertEquals(DEFAULT_ESTIMATE_MILLIS, learnedEstimate("other", emptyList()).millis)
    }

    @Test
    fun `usual factor needs five finished tasks`() {
        val four = List(4) { 100L to 140L }
        assertNull(usualFactor(four))
        assertEquals(1.4, usualFactor(four + (100L to 900L))!!, 1e-9)
        assertEquals("usually 1.4x", usualLabel(1.4))
        assertNull(usualLabel(1.02))
        assertNull(usualLabel(null))
    }
}
