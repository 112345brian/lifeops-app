package com.lifeops.desktop

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.ui.PartsAsk
import java.lang.reflect.Proxy
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalTestApi::class)
class OpenPartsTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("UTC")
    private val at = Instant.parse("2027-01-04T12:00:00Z")
    private val store by lazy { TaskStore(folder.root, { at.toEpochMilli() }, zone) }
    private val server by lazy { McpServer(store, { WorkHours(Duration.ofHours(2)) }, { at }, zone) }

    private fun call(name: String, args: String): Pair<String, Boolean> {
        val request = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
            .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args)))
        val result = JSONObject(server.handle(request.toString())!!).getJSONObject("result")
        return result.getJSONArray("content").getJSONObject(0).getString("text") to result.getBoolean("isError")
    }

    private fun task(id: String) = store.list().tasks.single { it.id == id }

    private fun wholeAndPart(): Pair<String, String> {
        val whole = store.add("Move", 30).id
        return whole to store.add("Pack", 30, extras = TaskExtras(partOf = whole)).id
    }

    @Test
    fun `an agent finishes a task with open parts only with the user's word`() {
        val (whole, _) = wholeAndPart()
        val (words, failed) = call("complete_task", """{"id":"$whole"}""")
        assertTrue(words, failed && "Pack" in words)
        assertTrue(!task(whole).completed)
        assertTrue(!call("complete_task", """{"id":"$whole","with_open_parts":true}""").second)
        assertTrue(task(whole).completed)
    }

    @Test
    fun `a wait that loops through parts is refused, for a new task and an old one`() {
        val (whole, part) = wholeAndPart()
        assertThrows(IllegalArgumentException::class.java) {
            store.add("Tape", 30, extras = TaskExtras(partOf = whole), waitsFor = listOf(whole))
        }
        assertThrows(IllegalArgumentException::class.java) { store.edit(part, waitsFor = listOf(whole)) }
    }

    @Test
    fun `the store notes when a task was made and finished`() {
        val id = store.add("Move", 30).id
        assertEquals(at.toEpochMilli(), task(id).createdAtEpochMillis)
        assertNull(task(id).completedAtEpochMillis)
        store.setCompleted(id, true)
        assertNotNull(task(id).completedAtEpochMillis)
        store.setCompleted(id, false)
        assertNull(task(id).completedAtEpochMillis)
    }

    @Test
    fun `the window asks before it finishes, and reopens without asking`() {
        val calls = mutableListOf<Pair<Any?, Any?>>()
        val commands = Proxy.newProxyInstance(
            TaskCommands::class.java.classLoader, arrayOf(TaskCommands::class.java),
        ) { _, method, args -> if (method.name == "setCompleted") calls += args[0] to args[1]; null } as TaskCommands
        val tasks = listOf(
            SyncTask("w", "Move", 0, earliestStartEpochMillis = 0).withPart("p"),
            SyncTask("p", "Pack", 0, earliestStartEpochMillis = 0),
        )
        val ask = PartsAsk()
        val asking = askingParts(commands, { tasks }, ask)
        asking.setCompleted("w", true)
        assertTrue(calls.isEmpty())
        ask.answer(true)
        asking.setCompleted("w", false)
        assertEquals(listOf<Pair<Any?, Any?>>("w" to true, "w" to false), calls)
    }

    @Test
    fun `the form says which task a plus name makes this part of`() = runComposeUiTest {
        val whole = SyncTask("w", "Move", 60_000, earliestStartEpochMillis = 0).withPart("p")
        val tasks = listOf(whole, SyncTask("p", "Box", 60_000, earliestStartEpochMillis = 0))
        setContent {
            MaterialTheme { TaskForm(null, emptyList(), HourSets(), emptyList(), {}, tasks = tasks) {} }
        }
        onNode(hasSetTextAction() and hasContentDescription("Task name")).performTextInput("Pack +Move")
        onNode(hasText("Move waits for this")).assertExists()
    }
}
