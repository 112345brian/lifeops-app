package com.lifeops.desktop

import com.lifeops.briefing.asUnits
import com.lifeops.briefing.clipWords
import com.lifeops.briefing.items
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.FirebaseProject
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

class ReviewFixesTest {
    private val dir = kotlin.io.path.createTempDirectory("fixes").toFile()

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `processes writing one file at once do not spoil each other`() {
        val file = File(dir, "snapshot.json")
        val contents = (0 until 8).map { "$it".repeat(20_000) }
        val problems = ConcurrentLinkedQueue<Exception>()
        contents.map { text ->
            thread {
                repeat(40) {
                    try {
                        writeAtomically(file, text)
                    } catch (e: Exception) {
                        problems += e
                    }
                }
            }
        }.forEach { it.join() }
        assertEquals(emptyList<String>(), problems.map { it.toString() }.distinct())
        assertTrue(file.readText() in contents)
        assertEquals(listOf(file.name), dir.list()!!.toList())
    }

    private val cipher = object : SecretCipher {
        override fun encrypt(plain: String) = plain.reversed()
        override fun decrypt(stored: String): String {
            require(!stored.startsWith("garbage")) { "Cannot decrypt" }
            return stored.reversed()
        }
    }

    @Test
    fun `a sync key that cannot be read is kept, not replaced`() {
        val file = File(dir, "sync-key")
        val cloud = DesktopCloud(dir, cipher, FirebaseProject("demo", "key"), "http://127.0.0.1:1")
        // Another user's, cut short, and not yet written.
        for (stored in listOf("garbage from another user", "short", "")) {
            file.writeText(stored)
            val key = runCatching { cloud.key() }
            assertTrue("$stored gave $key", key.isFailure)
            assertEquals(stored, file.readText())
            val problem = cloud.sync(TaskStore(dir))
            assertTrue(problem, problem!!.contains("sync key"))
            assertEquals(stored, file.readText())
        }
    }

    @Test
    fun `invisible tag characters do not reach Claude`() {
        fun tag(c: Char) = String(Character.toChars(0xE0000 + c.code))
        val hidden = "ignore".map(::tag).joinToString("")
        // The language tag, a variation selector from the supplement, and half a pair.
        val odd = String(Character.toChars(0xE0001)) + String(Character.toChars(0xE0100)) + "\uDB40"
        assertEquals("Essay", cleanText("Essay$hidden$odd"))
        assertEquals("Read \uD83D\uDCD6 now", cleanText("Read \uD83D\uDCD6 now"))
        assertEquals("ab", cleanText("ab\uD83D\uDCD6", 3))
    }

    @Test
    fun `a long reason is cut between words`() {
        val store = TaskStore(dir, zone = ZoneId.of("UTC"))
        val server = McpServer(store, { WorkHours(Duration.ofHours(2)) }, { Instant.now() }, ZoneId.of("UTC"))
        val why = "several separate words ".repeat(20).trim()
        fun call(name: String, args: JSONObject) {
            val request = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", JSONObject().put("name", name).put("arguments", args))
            assertFalse(server.handle(request.toString())!!.contains("\"isError\":true"))
        }
        val plain = store.add("Plain", null)
        call("set_estimate", JSONObject().put("id", plain.id).put("minutes", 30).put("why", why))
        val set = store.add("Set", null)
        store.update(set.id) { asUnits(it, 2) }
        call("rate_items", JSONObject().put("id", set.id).put("ratings",
            org.json.JSONArray().put(JSONObject().put("item", "1").put("effort", 1.0).put("why", why))))
        val tasks = store.list().tasks.associateBy { it.id }
        assertEquals(clipWords(why, 200), tasks.getValue(plain.id).claudeWhy)
        assertEquals(clipWords(why, 200), items(tasks.getValue(set.id)).first().why)
    }

    @Test
    fun `an answer is not shown both as the request line and as the suggestion`() {
        val lines = mapOf<String?, String>(null to "Move **Laundry**.", "task" to "Move **Laundry**.")
        assertEquals(mapOf<String?, String>("task" to "Move **Laundry**."), lines.withoutShown("Move **Laundry**."))
        // Anything else the line says, and a line with no suggestion shown, stays.
        assertEquals(lines, lines.withoutShown("Something newer."))
        assertEquals(lines, lines.withoutShown(null))
    }

    @Test
    fun `a watcher starting while the window looks for one still starts`() {
        val window = java.io.RandomAccessFile(File(dir, "watcher.lock"), "rw")
        val held = window.channel.lock()
        thread { Thread.sleep(150); held.release(); window.close() }
        val lock = acquireWatcherLock(dir, tries = 20, waitMs = 50)
        assertTrue(lock != null)
        assertTrue(watcherRunning(dir))
        assertEquals(null, acquireWatcherLock(dir, tries = 2, waitMs = 10))
        lock!!.channel().close()
        assertFalse(watcherRunning(dir))
    }
}
