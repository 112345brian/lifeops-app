package com.lifeops.desktop

import com.lifeops.briefing.sync.newsOp
import com.lifeops.briefing.MoneyReading
import com.lifeops.briefing.data.AttentionReason
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTasksState
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.YnabCategoryBalance
import com.lifeops.briefing.sync.FirebaseProject
import com.lifeops.briefing.sync.Firestore
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.isEncryptedSyncKey
import com.lifeops.briefing.sync.isSyncKey
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.newPairingCode
import com.lifeops.briefing.sync.newSyncKey
import com.lifeops.briefing.withMoney
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Base64
import java.util.zip.GZIPInputStream

class EncryptedSyncTest {
    private val root = File.createTempFile("sealed", "").also { it.delete(); it.mkdirs() }
    private val fake = FakeFirestore()
    private val project = FirebaseProject("demo", "api-key")
    private var clock = 1_000_000L

    private val cipher = object : SecretCipher {
        override fun encrypt(plain: String) = plain.reversed()
        override fun decrypt(stored: String) = stored.reversed()
    }

    private fun remote(code: String) = Firestore(project, code, fake.url, pageSize = 2)

    private fun store(name: String) = TaskStore(File(root, name), { clock++ })

    /** An operation that makes a task: those need an estimate and a start. */
    private fun task(id: String, title: String, at: Long = 1, more: Map<String, Any?> = emptyMap()) = TaskOp(
        "desk", at, id,
        mapOf("title" to title, "estimatedDurationMillis" to 60_000L, "earliestStartEpochMillis" to 0L) + more,
    )

    @After
    fun tearDown() {
        fake.stop()
        root.deleteRecursively()
    }

    private val money = BriefingState.empty()
        .copy(reasons = listOf(AttentionReason("money", "high", "Overspent"), AttentionReason("gym", "low", "Gym")))
        .withMoney(MoneyReading(listOf(YnabCategoryBalance("Secretfund", 918273)), 9), setOf("secretfund"))

    private val snapshot = PhoneSnapshot(5, money, NextTasksState(emptyList()), emptyList(), emptyList())
    private val outbox = """{"money":{"note":"Secretfund 918273"},"asks":[]}"""

    /** Everything the server holds, unpacked where it can be without the secret. */
    private fun serverSees(): String = fake.docs.entries.joinToString("\n") { (name, doc) ->
        val bytes = listOf("gz", "data").mapNotNull { doc.optJSONObject(it)?.getString("bytesValue") }
            .map { Base64.getDecoder().decode(it) }
            .joinToString("") { raw ->
                runCatching { GZIPInputStream(ByteArrayInputStream(raw)).readBytes() }.getOrDefault(raw).decodeToString()
            }
        "$name $doc $bytes"
    }

    private fun sendEverything(code: String) {
        val phone = remote(code)
        phone.announce(outbox)
        phone.putSnapshot(snapshot.toJson())
        phone.create(listOf(task("t1", "Secretfund task")))
        phone.putFile("0123456789abcdef", "Secretfund statement".toByteArray())
    }

    @Test
    fun `under a key with no secret no feed address is uploaded`() {
        remote(newSyncKey()).create(
            listOf(
                newsOp("desk", 1, "mute:golf", "1"),
                newsOp("desk", 2, "feed:https://private.test/token", "Mine"),
                newsOp("desk", 3, "on:added:https://private.test/token", "0"),
                newsOp("desk", 4, "widgets", "=added:https://private.test/token"),
            ),
        )
        assertTrue("golf" in serverSees())
        assertFalse("private.test" in serverSees())
    }

    @Test
    fun `a pairing code is a key and a secret, and old keys still count`() {
        val code = newPairingCode()
        assertTrue(isSyncKey(code))
        assertTrue(isEncryptedSyncKey(code))
        assertTrue(isSyncKey(newSyncKey()))
        assertFalse(isEncryptedSyncKey(newSyncKey()))
        listOf("", ".", "$code.", ".$code", "${newSyncKey()}.short", "$code.${newSyncKey()}").forEach {
            assertFalse(it, isSyncKey(it))
        }
    }

    @Test
    fun `the server sees neither the secret nor anything written with it`() {
        val code = newPairingCode()
        sendEverything(code)
        val seen = serverSees()
        assertFalse("Secretfund" in seen)
        assertFalse("918273" in seen)
        assertFalse(code.substringAfter('.') in seen)

        val computer = remote(code)
        assertTrue(computer.paired())
        assertEquals(money, PhoneSnapshot.fromJson(computer.getSnapshot()!!).briefing)
        assertEquals(outbox, computer.getSuggestion())
        assertEquals("Secretfund task", materialize(computer.fetch(null).ops).single().title)
        assertArrayEquals("Secretfund statement".toByteArray(), computer.getFile("0123456789abcdef", 1))
    }

    @Test
    fun `under an old key tasks still sync but money is left out`() {
        val old = newSyncKey()
        remote(old).announce(outbox)
        remote(old).putSnapshot(snapshot.toJson())
        val seen = serverSees()
        assertFalse("Secretfund" in seen)
        assertFalse("918273" in seen)
        val sent = PhoneSnapshot.fromJson(remote(old).getSnapshot()!!).briefing
        assertEquals(listOf("gym"), sent.reasons.map { it.domain })
        assertFalse(JSONObject(remote(old).getSuggestion()!!).has("money"))
    }

    @Test
    fun `planned costs are uploaded only encrypted`() {
        val cost = TaskOp("desk", 1, "costs", mapOf("m:e1" to "Secretfund 918273"))
        val task = task("t1", "Mine", at = 2)
        remote(newSyncKey()).create(listOf(cost, task))
        assertEquals(1, fake.docs.size)
        assertFalse("Secretfund" in serverSees())
        remote(newPairingCode()).create(listOf(cost, task))
        assertEquals(3, fake.docs.size)
        assertFalse("Secretfund" in serverSees())
    }

    @Test
    fun `a wrong or missing secret fails loudly and takes nothing`() {
        val code = newPairingCode()
        sendEverything(code)
        val wrong = "${code.substringBefore('.')}.${newSyncKey()}"
        listOf<() -> Unit>(
            { remote(wrong).paired() }, { remote(wrong).fetch(null) }, { remote(wrong).getSnapshot() },
            { remote(wrong).getFile("0123456789abcdef", 1) },
        ).forEach { assertEquals("Wrong sync key", runCatching(it).exceptionOrNull()?.message) }
        // Only the first half pasted: nothing would be readable, so it does not pair.
        assertEquals(
            "Paste the whole sync key",
            runCatching { remote(code.substringBefore('.')).paired() }.exceptionOrNull()?.message,
        )
    }

    @Test
    fun `a line the server slips in unencrypted is ignored`() {
        val code = newPairingCode()
        remote(code).create(listOf(task("t1", "Mine")))
        remote(code.substringBefore('.')).create(listOf(task("t2", "Planted", at = 2)))
        assertEquals(listOf("t1"), remote(code).fetch(null).ops.map { it.id })
    }

    @Test
    fun `encrypted content cannot be moved from one place to another`() {
        val code = newPairingCode()
        val phone = remote(code)
        phone.announce(outbox)
        phone.putSnapshot(snapshot.toJson())
        val latest = fake.docs.keys.single { it.endsWith("/snapshot/latest") }
        val desktop = fake.docs.keys.single { it.endsWith("/snapshot/desktop") }
        fake.docs.getValue(latest).put("gz", fake.docs.getValue(desktop).getJSONObject("gz"))
        assertTrue(runCatching { phone.getSnapshot() }.exceptionOrNull() is SyncException)
    }

    @Test
    fun `changes too big to store encrypted are cut to fit`() {
        val code = newPairingCode()
        val notes = "n".repeat(800_000)
        remote(code).create(listOf(task("t1", "Big", more = mapOf("notes" to notes, "location" to notes))))
        assertTrue(fake.docs.values.all { it.getJSONObject("line").getString("stringValue").length <= 900_000 })
        assertEquals("Big", materialize(remote(code).fetch(null).ops).single().title)
    }

    @Test
    fun `changing to an encrypted key keeps every task and deletes the readable copies`() {
        val dir = File(root, "desk").apply { mkdirs() }
        val old = newSyncKey()
        File(dir, "sync-key").writeText(cipher.encrypt(old))
        val cloud = DesktopCloud(dir, cipher, project, fake.url)
        val desk = store("desk")
        desk.add("Mine", 30)
        assertNull(cloud.sync(desk))
        val phone = store("phone")
        phone.add("Unread", 30)
        phone.sync(remote(old))

        // The server fails half way: the old key and its data stay, and nothing is lost.
        fake.failDeletes = true
        assertTrue(cloud.newKey(desk) != null)
        assertEquals(old, cloud.key())
        fake.failDeletes = false
        assertNull(cloud.newKey(desk))

        val new = cloud.key()
        assertTrue(isEncryptedSyncKey(new))
        assertFalse("Mine" in serverSees())
        assertFalse("Unread" in serverSees())
        phone.sync(remote(new))
        assertEquals(setOf("Mine", "Unread"), phone.list().tasks.map { it.title }.toSet())
        val fresh = store("fresh")
        fresh.sync(remote(new))
        assertEquals(setOf("Mine", "Unread"), fresh.list().tasks.map { it.title }.toSet())
    }

    @Test
    fun `a lost key is replaced from what the devices still hold`() {
        val dir = File(root, "desk")
        val desk = store("desk")
        desk.add("Mine", 30)
        assertNull(DesktopCloud(dir, cipher, project, fake.url).sync(desk))
        assertTrue(File(dir, "sync-key").delete())

        val cloud = DesktopCloud(dir, cipher, project, fake.url)
        assertNull(cloud.sync(desk))
        val phone = store("phone")
        phone.sync(remote(cloud.key()))
        assertEquals(setOf("Mine"), phone.list().tasks.map { it.title }.toSet())
    }

    @Test
    fun `money files left readable are sealed in place and stay readable to the app`() {
        val file = File(root, "money.json")
        file.writeText("""{"balance":918273}""")
        // Sealing that fails leaves the file as it was.
        sealFile(file, object : SecretCipher {
            override fun encrypt(plain: String) = error("no DPAPI")
            override fun decrypt(stored: String) = error("no DPAPI")
        })
        assertEquals("""{"balance":918273}""", file.readText())
        sealFile(file, cipher)
        assertFalse("918273" in file.readText())
        sealFile(file, cipher)
        assertEquals("""{"balance":918273}""", readSealed(file, cipher))
        // Another user or machine cannot read it, which reads as missing.
        val other = object : SecretCipher {
            override fun encrypt(plain: String) = plain
            override fun decrypt(stored: String) = error("wrong user")
        }
        assertTrue(runCatching { readSealed(file, other) }.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun `the computer says when money is held back from the phone`() {
        val dir = File(root, "desk").apply { mkdirs() }
        File(dir, "sync-key").writeText(cipher.encrypt(newSyncKey()))
        assertTrue("New key" in DesktopCloud(dir, cipher, project, fake.url).moneyHeld()!!)
        File(dir, "sync-key").writeText(cipher.encrypt(newPairingCode()))
        assertNull(DesktopCloud(dir, cipher, project, fake.url).moneyHeld())
    }

    @Test
    fun `the computer keeps the phone's snapshot sealed`() {
        val dir = File(root, "desk")
        val cloud = DesktopCloud(dir, cipher, project, fake.url)
        remote(cloud.key()).also { it.announce() }.putSnapshot(snapshot.toJson())
        assertNull(cloud.sync(store("desk"), freshSnapshot = true))
        assertFalse("Secretfund" in cloud.snapshotFile.readText())
        assertEquals(money, cloud.snapshot()?.briefing)
        // One an earlier version wrote.
        cloud.snapshotFile.writeText(snapshot.toJson())
        assertNull(cloud.sync(store("desk")))
        assertFalse("Secretfund" in cloud.snapshotFile.readText())
    }
}
