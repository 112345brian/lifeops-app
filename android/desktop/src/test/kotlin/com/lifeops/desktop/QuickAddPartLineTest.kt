package com.lifeops.desktop

import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.tasks.partIds
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class QuickAddPartLineTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun `a line sent by a tool names a whole and makes one task`() {
        val now = Instant.parse("2027-01-04T09:00:00Z")
        val zone = ZoneId.of("UTC")
        var clock = now.toEpochMilli() - 3_600_000
        val store = TaskStore(folder.root, { clock++ }, zone)
        val server = McpServer(store, { WorkHours(Duration.ofHours(3)) }, { now }, zone)
        val whole = store.add("Move", 30)
        store.add("Boxes", 30, extras = TaskExtras(partOf = whole.id))

        fun add(line: String): String {
            val call = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", JSONObject().put("name", "add_task").put("arguments", JSONObject().put("line", line)))
            val result = JSONObject(server.handle(call.toString())!!).getJSONObject("result")
            return JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text")).getString("id")
        }

        val made = add("pack +move")
        assertEquals(3, store.list().tasks.size)
        assertEquals("pack", store.list().tasks.single { it.id == made }.title)
        assertEquals(2, store.list().tasks.single { it.id == whole.id }.partIds.size)

        val plain = add("C++ +1 review")
        assertEquals(4, store.list().tasks.size)
        assertEquals("C++ +1 review", store.list().tasks.single { it.id == plain }.title)
    }
}
