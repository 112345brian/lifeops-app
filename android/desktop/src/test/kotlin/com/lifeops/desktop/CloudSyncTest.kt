package com.lifeops.desktop

import com.lifeops.briefing.ai.SUGGESTION_FILE_NAME
import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.CHUNK_BYTES
import com.lifeops.briefing.attach.Kind
import com.lifeops.briefing.attach.sha256Hex
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.Ask
import com.lifeops.briefing.sync.AskState
import com.lifeops.briefing.sync.AskStatus
import com.lifeops.briefing.sync.askStatuses
import com.lifeops.briefing.sync.FirebaseProject
import com.lifeops.briefing.sync.Firestore
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.newSyncKey
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.Base64
import java.util.zip.GZIPOutputStream
import java.io.ByteArrayOutputStream

/** Enough of the Firestore REST API and of firestore.rules, on loopback. */
internal class FakeFirestore {
    val docs = sortedMapOf<String, JSONObject>()
    var time: Instant = Instant.parse("2027-01-04T09:00:00Z")
    var served = 0
    var writes = 0
    /** Carries out commits, then hangs up without answering. */
    var loseReply = false
    var cutNextReply = false
    var failDeletes = false
    var noDatabase = false
    var duplicateStatus = 409

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
        createContext("/", ::handle)
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}"

    fun stop() = server.stop(0)

    private fun stamp(doc: JSONObject) = Instant.parse(doc.getJSONObject("u").getString("timestampValue"))

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path.removePrefix("/v1/")
        val body = exchange.requestBody.readBytes().decodeToString()
        if (exchange.requestHeaders.getFirst("x-goog-api-key") != "api-key") {
            return reply(exchange, 400, """{"error":{"message":"API key not valid."}}""")
        }
        when {
            path.endsWith(":commit") -> commit(exchange, JSONObject(body).getJSONArray("writes"))
            path.endsWith(":runQuery") -> query(exchange, path.removeSuffix(":runQuery"), JSONObject(body))
            noDatabase -> reply(exchange, 404, """{"error":{"message":"The database (default) does not exist for project p","status":"NOT_FOUND"}}""")
            else -> docs[path]?.let { reply(exchange, 200, JSONObject().put("name", path).put("fields", it).toString()) }
                ?: reply(exchange, 404, """{"error":{"message":"Document \\"projects/p/databases/(default)/documents/$path\\" not found.","status":"NOT_FOUND"}}""")
        }
    }

    private fun revoked(name: String) = name.replace(Regex("/(ops|snapshot|files)/[^/]+$"), "/revoked/mark") in docs

    private fun commit(exchange: HttpExchange, all: JSONArray) {
        time = time.plusMillis(1)
        val list = (0 until all.length()).map { all.getJSONObject(it) }
        if (list.all { it.has("delete") }) {
            val names = list.map { it.getString("delete") }
            // Only file chunks, and what a revoked key holds, can be deleted.
            if (failDeletes || !names.all { "/files/" in it || revoked(it) }) return reply(exchange, 403, """{"error":{"status":"PERMISSION_DENIED"}}""")
            names.forEach(docs::remove)
            return reply(exchange, 200, "{}")
        }
        if (list.any { val name = it.getJSONObject("update").getString("name"); "/revoked/" !in name && revoked(name) }) {
            return reply(exchange, 403, """{"error":{"status":"PERMISSION_DENIED"}}""")
        }
        for (write in list) {
            val name = write.getJSONObject("update").getString("name")
            val isOp = "/ops/" in name || "/revoked/" in name || "/files/" in name
            val exists = name in docs
            // The rules: operations are created once; only the two marks are overwritten.
            val allowed = if (isOp) !exists else name.substringAfterLast('/') in setOf("latest", "desktop")
            if (!allowed && loseReply) return exchange.close()
            if (!allowed) return reply(exchange, duplicateStatus, """{"error":{"status":"ALREADY_EXISTS"}}""")
        }
        list.forEach { write ->
            val update = write.getJSONObject("update")
            assertEquals("u", write.getJSONArray("updateTransforms").getJSONObject(0).getString("fieldPath"))
            docs[update.getString("name")] = JSONObject(update.getJSONObject("fields").toString())
                .put("u", JSONObject().put("timestampValue", time.toString()))
            writes++
        }
        // Every time: the HTTP stack may itself retry a request that got no answer.
        if (loseReply) return exchange.close()
        reply(exchange, 200, "{}")
    }

    private fun query(exchange: HttpExchange, parent: String, body: JSONObject) {
        val query = body.getJSONObject("structuredQuery")
        val since = query.optJSONObject("where")?.getJSONObject("fieldFilter")?.getJSONObject("value")
            ?.getString("timestampValue")?.let(Instant::parse)
        val after = query.optJSONObject("startAt")?.getJSONArray("values")?.let {
            Instant.parse(it.getJSONObject(0).getString("timestampValue")) to it.getJSONObject(1).getString("referenceValue")
        }
        val collection = query.getJSONArray("from").getJSONObject(0).getString("collectionId")
        val rows = docs.entries.filter { it.key.startsWith("$parent/$collection/") }
            .sortedWith(compareBy<Map.Entry<String, JSONObject>> { stamp(it.value) }.thenBy { it.key })
            .filter { since == null || stamp(it.value) > since }
            .filter { after == null || stamp(it.value) > after.first || (stamp(it.value) == after.first && it.key > after.second) }
            .take(query.getInt("limit"))
        served += rows.size
        val result = JSONArray()
        rows.forEach {
            result.put(
                JSONObject().put("readTime", time.toString())
                    .put("document", JSONObject().put("name", it.key).put("fields", it.value)),
            )
        }
        if (rows.isEmpty()) result.put(JSONObject().put("readTime", time.toString()))
        reply(exchange, 200, result.toString())
    }

    private fun reply(exchange: HttpExchange, code: Int, text: String) {
        val bytes = text.toByteArray()
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        if (cutNextReply && code == 200) {
            cutNextReply = false
            exchange.responseBody.write(bytes, 0, bytes.size / 2)
            exchange.responseBody.flush()
        } else {
            exchange.responseBody.write(bytes)
        }
        exchange.close()
    }
}

class CloudSyncTest {
    private val root = File.createTempFile("cloud", "").also { it.delete(); it.mkdirs() }
    private val fake = FakeFirestore()
    private val project = FirebaseProject("demo", "api-key")
    private val key = newSyncKey()
    private var clock = 1_000_000L

    private fun remote(syncKey: String = key, apiKey: String = "api-key", url: String = fake.url) =
        Firestore(FirebaseProject("demo", apiKey), syncKey, url, pageSize = 2)

    private fun store(name: String) = TaskStore(File(root, name), { clock++ })

    private fun TaskStore.titles() = list().tasks.map { it.title }.toSet()

    @After
    fun tearDown() {
        fake.stop()
        root.deleteRecursively()
    }

    @Test
    fun `a snapshot that unpacks to too much is refused, not loaded`() {
        val phone = remote()
        // 64 MiB of zeros is about 64 KiB packed.
        val bomb = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { gzip -> repeat(1024) { gzip.write(ByteArray(64 * 1024)) } }
        }.toByteArray()
        phone.putSnapshot("{}")
        val name = fake.docs.keys.single { it.endsWith("/snapshot/latest") }
        fake.docs.getValue(name).put("gz", JSONObject().put("bytesValue", Base64.getEncoder().encodeToString(bomb)))
        assertEquals("Sync failed: data too large", runCatching { phone.getSnapshot() }.exceptionOrNull()?.message)
        // Nor is one sent that the other side would refuse.
        assertEquals(
            "Phone data is too large to sync",
            runCatching { phone.putSnapshot(" ".repeat(33 * 1024 * 1024)) }.exceptionOrNull()?.message,
        )
    }

    @Test
    fun `the rules allow what the app may send and no more`() {
        val rules = File("../firestore.rules").readText()
        assertTrue("request.resource.data.line.size() <= 900000" in rules)
        assertTrue("request.resource.data.gz.size() <= 716800" in rules)
    }

    @Test
    fun `a file travels in chunks, is deleted once here, and a revoked key keeps none`() {
        val phone = remote()
        val computer = remote()
        val bytes = ByteArray(CHUNK_BYTES * 2 + 5) { (it % 251).toByte() }
        val id = "0123456789abcdef"
        phone.putFile(id, bytes)
        phone.putFile(id, bytes)
        assertEquals(3, fake.docs.keys.count { "/files/" in it })
        phone.note(Attachment(id, "t1", 5, Kind.FILE, "a.pdf", size = bytes.size.toLong(), chunks = 3, sha = sha256Hex(bytes)))
        val fetched = computer.fetch(null)
        assertTrue(fetched.ops.isEmpty())
        assertEquals("a.pdf", fetched.notes.single().name)
        val store = AttachmentStore(File(root, "files")) { 10 }
        store.receive(fetched.notes)
        assertTrue(store.pending("t1"))
        assertTrue(store.pull(computer))
        assertArrayEquals(bytes, store.localFiles("t1").single().second.readBytes())
        assertEquals(0, fake.docs.keys.count { "/files/" in it })
        phone.putFile("fedcba9876543210", bytes)
        phone.revoke()
        assertEquals(0, fake.docs.keys.count { "/files/" in it })
    }

    @Test
    fun `changes travel both ways, pages and all, and repeating costs no writes`() {
        val phone = store("phone")
        val desk = store("desk")
        val tasks = (1..5).map { phone.add("t$it", 30) }
        phone.sync(remote())
        desk.sync(remote())
        assertEquals(tasks.map { it.title }.toSet(), desk.titles())
        desk.setCompleted(tasks[0].id, true)
        desk.delete(tasks[1].id)
        desk.sync(remote())
        phone.sync(remote())
        assertTrue(phone.list().tasks.first { it.id == tasks[0].id }.completed)
        assertEquals(setOf("t1", "t3", "t4", "t5"), phone.titles())
        val writes = fake.writes
        repeat(3) { phone.sync(remote()); desk.sync(remote()) }
        assertEquals(writes, fake.writes)
        assertEquals(7, fake.docs.size)
    }

    @Test
    fun `once settled, only what is new is read`() {
        val desk = store("desk")
        val phone = store("phone")
        repeat(5) { desk.add("t$it", 30) }
        desk.sync(remote())
        fake.time = fake.time.plusSeconds(600)
        phone.sync(remote())
        assertEquals(5, fake.served)
        phone.sync(remote())
        phone.sync(remote())
        assertEquals(5, fake.served)
        desk.sync(remote())
        fake.served = 0
        desk.add("new", 30)
        desk.sync(remote())
        fake.time = fake.time.plusSeconds(600)
        phone.sync(remote())
        assertTrue("new" in phone.titles())
        assertEquals(1, fake.served)
    }

    @Test
    fun `offline work is kept and sent later`() {
        val desk = store("desk")
        desk.add("Offline", 30)
        val error = runCatching { desk.sync(remote(url = "http://127.0.0.1:1")) }.exceptionOrNull()
        assertEquals("Offline", error?.message)
        assertEquals(setOf("Offline"), desk.titles())
        desk.sync(remote())
        assertEquals(setOf("Offline"), store("phone").also { it.sync(remote()) }.titles())
    }

    @Test
    fun `a lost reply or a cut answer is retried without duplicates`() {
        val desk = store("desk")
        desk.add("Once", 30)
        fake.loseReply = true
        assertTrue(runCatching { desk.sync(remote()) }.exceptionOrNull() is SyncException)
        assertEquals(1, fake.docs.size)
        fake.loseReply = false
        desk.sync(remote())
        assertEquals(1, fake.docs.size)

        val phone = store("phone")
        fake.cutNextReply = true
        assertTrue(runCatching { phone.sync(remote()) }.exceptionOrNull() is SyncException)
        assertTrue(phone.titles().isEmpty())
        phone.sync(remote())
        assertEquals(setOf("Once"), phone.titles())
    }

    @Test
    fun `sending what is already there succeeds, whichever way it is refused`() {
        fun op(n: Int) = TaskOp("d", n.toLong(), "t$n", mapOf("title" to "t$n"))
        listOf(409, 403).forEach { status ->
            fake.docs.clear()
            fake.duplicateStatus = status
            remote().create(listOf(op(1)))
            remote().create(listOf(op(1), op(2), op(3)))
            assertEquals(3, fake.docs.size)
        }
    }

    @Test
    fun `a request travels with the task changes and reaches only the computer's list`() {
        val phone = remote()
        val asked = Ask("a1", 5, "task-1")
        phone.ask(asked)
        phone.ask(asked)
        val desk = store("desk")
        desk.sync(remote())
        // The cursor rewinds a little, so the same one can arrive again.
        desk.sync(remote())
        assertEquals(listOf(asked), readAsks(File(root, "desk")))
        assertTrue(desk.titles().isEmpty())
        val other = store("phone")
        other.sync(remote())
        assertTrue(other.titles().isEmpty())
    }

    @Test
    fun `routines made on the computer reach the phone's sync in order`() {
        val shape = com.lifeops.briefing.sync.RoutineShape("Water", 1, 3, "window", "notify")
        val made = com.lifeops.briefing.sync.RoutineDef.new("water-1", null, shape, at = 5)
        val changed = com.lifeops.briefing.sync.RoutineDef.new("water-1", shape, shape.copy(times = 2), at = 6)
        val computer = DesktopCloud(File(root, "desk"), project = project)
        computer.defineRoutine(made)
        computer.defineRoutine(changed)
        assertEquals(listOf(made, changed), computer.routineDefs())
        remote().routineDef(made)
        // Sent again after a lost answer.
        remote().routineDef(made)
        remote().routineDef(changed)
        assertEquals(setOf(made, changed), remote().fetch(null).routineDefs.toSet())
    }

    @Test
    fun `computer changes and answers are pushed to the phone, work in progress is not`() {
        val pushes = mutableListOf<Boolean>()
        var key = true
        // Push itself is covered in PushTest; here only when it is asked for.
        val push = object : Pusher {
            override fun send(deviceToken: String, urgent: Boolean): Push.Outcome {
                assertEquals("device-1", deviceToken)
                if (key) pushes += urgent
                return if (key) Push.Outcome.SENT else Push.Outcome.GONE
            }
        }
        val dir = File(root, "desk")
        val cloud = DesktopCloud(dir, cipher, project, fake.url, push = push)
        val phone = remote(syncKey = cloud.key())
        val desk = store("desk")
        desk.add("Before the phone said where", 30)
        assertNull(cloud.sync(desk))
        phone.pushToken("device-0", 1)
        phone.pushToken("device-1", 2)
        assertNull(cloud.sync(desk))
        assertTrue(pushes.isEmpty())
        desk.add("From Claude", 30)
        assertNull(cloud.sync(desk))
        assertNull(cloud.sync(desk))
        assertEquals(listOf(false), pushes)

        saveStatus(dir, AskStatus("a1", AskState.WORKING, 6))
        assertNull(cloud.publishSuggestion())
        assertEquals(listOf(false), pushes)
        File(dir, SUGGESTION_FILE_NAME).writeText(Suggestion("s1", 7, "Move it.").toJson())
        saveStatus(dir, AskStatus("a1", AskState.ANSWERED, 7, "Move it."))
        assertNull(cloud.publishSuggestion())
        assertNull(cloud.publishSuggestion())
        assertEquals(listOf(false, true), pushes)
        saveStatus(dir, AskStatus("a2", AskState.FAILED, 8, "Limit"))
        assertNull(cloud.publishSuggestion())
        assertEquals(listOf(false, true, false), pushes)

        // An address that no longer works is dropped.
        key = false
        desk.add("Later", 30)
        assertNull(cloud.sync(desk))
        assertTrue(!File(dir, "phone-push-token").exists())
    }

    @Test
    fun `an operation too big for one document is split, and nothing is stuck behind it`() {
        val items = (1..40).associate { "item:$it:name" to "x".repeat(30_000) }
        val base = mapOf("estimatedDurationMillis" to 60_000L, "earliestStartEpochMillis" to 0L)
        val many = TaskOp("desk", 5, "local:many", base + ("title" to "Many") + items)
        val long = TaskOp("desk", 6, "local:long", base + ("title" to "y".repeat(1_000_000)))
        remote().create(listOf(many, long))
        assertTrue(fake.docs.values.all { it.getJSONObject("line").getString("stringValue").length <= 900_000 })
        val there = remote().fetch(null).ops
        assertEquals(materialize(listOf(many)), materialize(there.filter { it.id == many.id }))
        assertEquals("y".repeat(10_000), materialize(there).single { it.id == long.id }.title)
        // Where the whole title still is, it wins over the cut one.
        assertEquals(1_000_000, materialize(there + long).single { it.id == long.id }.title.length)
    }

    @Test
    fun `revoking ends a key and empties it`() {
        val old = remote()
        old.announce()
        old.putSnapshot("{}")
        old.create((1..5).map { TaskOp("desk", it.toLong(), "t$it", null) })
        old.revoke()
        assertEquals(listOf("mark"), fake.docs.keys.map { it.substringAfterLast('/') })
        old.revoke()
        val refused = listOf<() -> Unit>(
            { old.fetch(null) }, { old.announce() }, { old.create(listOf(TaskOp("x", 9, "t", null))) },
        )
        refused.forEach { assertEquals("Sync key revoked", runCatching(it).exceptionOrNull()?.message) }
        assertEquals(1, fake.docs.size)
    }

    @Test
    fun `a new key revokes the old one and takes the tasks along`() {
        val dir = File(root, "desk")
        val cloud = DesktopCloud(dir, cipher, project, fake.url)
        val desk = store("desk")
        desk.add("Mine", 30)
        assertNull(cloud.sync(desk))
        val first = cloud.key()
        val phone = store("phone")
        phone.add("Unread", 30)
        phone.sync(remote(syncKey = first))

        fake.failDeletes = true
        assertTrue(cloud.newKey(desk) != null)
        // Kept until the old one is surely revoked and emptied.
        assertEquals(first, cloud.key())
        fake.failDeletes = false

        assertNull(cloud.newKey(desk))
        val second = cloud.key()
        assertTrue(first != second)
        assertEquals(listOf("mark"), fake.docs.keys.filter { first.substringBefore('.') in it }.map { it.substringAfterLast('/') })
        val fresh = store("fresh")
        fresh.sync(remote(syncKey = second))
        assertEquals(setOf("Mine", "Unread"), fresh.titles())
        assertTrue(remote(syncKey = second).paired())
        assertEquals("Sync key revoked", runCatching { phone.sync(remote(syncKey = first)) }.exceptionOrNull()?.message)
    }

    @Test
    fun `a missing database is not read as a missing document`() {
        fake.noDatabase = true
        assertTrue(runCatching { remote().paired() }.isFailure)
    }

    @Test
    fun `wrong keys say so`() {
        remote().announce()
        assertTrue(remote().paired())
        assertTrue(!remote(syncKey = newSyncKey()).paired())
        assertEquals(
            "Firebase rejected the API key",
            runCatching { remote(apiKey = "nope").fetch(null) }.exceptionOrNull()?.message,
        )
        assertTrue(runCatching { remote(syncKey = "short") }.isFailure)
        assertTrue(runCatching { remote(syncKey = "a/".repeat(20)) }.isFailure)
    }

    private val cipher = object : SecretCipher {
        override fun encrypt(plain: String) = plain.reversed()
        override fun decrypt(stored: String) = stored.reversed()
    }

    @Test
    fun `the computer makes one key and receives the phone's snapshot`() {
        var time = 0L
        val cloud = DesktopCloud(File(root, "desk"), cipher, project, fake.url) { time }
        val made = cloud.key()
        assertEquals(made, DesktopCloud(File(root, "desk"), cipher, project, fake.url).key())
        assertEquals(made.reversed(), File(root, "desk/sync-key").readText())
        assertTrue(made.length >= 32)

        val desk = store("desk")
        assertNull(cloud.sync(desk))
        assertNull(cloud.snapshot())
        val event = CalendarEvent("Exam", TimeSpan(Instant.ofEpochSecond(60), Instant.ofEpochSecond(120)), false, true)
        val sent = PhoneSnapshot(
            5, BriefingState.empty(), NextTasksState(emptyList()), emptyList(), emptyList(), calendar = listOf(event),
        )
        val phone = remote(syncKey = made)
        assertTrue(phone.paired())
        phone.putSnapshot(sent.toJson())
        assertNull(cloud.sync(desk))
        // Not fetched again straight away.
        assertNull(cloud.snapshot())
        assertNull(cloud.sync(desk, freshSnapshot = true))
        assertEquals(listOf(event), cloud.snapshot()?.calendar)

        phone.putSnapshot(sent.copy(calendar = emptyList()).toJson())
        time += 6 * 60_000
        assertNull(cloud.sync(desk))
        assertTrue(cloud.snapshot()!!.calendar.isEmpty())

        // A damaged one is reported and the last good one stays.
        phone.putSnapshot("{}")
        assertTrue(cloud.sync(desk, freshSnapshot = true)!!.startsWith("Sync failed"))
        assertEquals(5L, cloud.snapshot()?.exportedAtEpochMillis)
    }

    @Test
    fun `a suggestion reaches the phone and survives the computer's mark being rewritten`() {
        val dir = File(root, "desk")
        val cloud = DesktopCloud(dir, cipher, project, fake.url)
        val phone = remote(syncKey = cloud.key())
        assertNull(phone.getSuggestion())
        assertNull(cloud.sync(store("desk")))
        assertNull(phone.getSuggestion())
        File(dir, SUGGESTION_FILE_NAME).writeText(Suggestion("s1", 5, "Move Laundry.").toJson())
        assertNull(cloud.publishSuggestion())
        assertTrue(phone.getSuggestion()!!.contains("Move Laundry."))
        // Another process announcing itself writes the same mark again.
        assertNull(DesktopCloud(dir, cipher, project, fake.url).sync(store("desk")))
        assertTrue(phone.getSuggestion()!!.contains("Move Laundry."))
        saveStatus(dir, AskStatus("a1", AskState.WORKING, 6))
        assertNull(cloud.publishSuggestion())
        assertEquals(AskState.WORKING, askStatuses(JSONObject(phone.getSuggestion()!!).getJSONArray("asks")).single().state)
        assertTrue(phone.paired())
    }

    @Test
    fun `a build without a Firebase project says so and sends nothing`() {
        val cloud = DesktopCloud(File(root, "desk"), cipher, null, fake.url)
        assertTrue(cloud.sync(store("desk"))!!.startsWith("Sync is off"))
        assertTrue(fake.docs.isEmpty())
    }
}
