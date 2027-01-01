package com.lifeops.briefing.sync

import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.CHUNK_BYTES
import com.lifeops.briefing.attach.FileRemote
import com.lifeops.briefing.attach.chunkCount
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.DateTimeException
import java.time.Instant
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** The two values of google-services.json that the REST API needs. */
class FirebaseProject(val projectId: String, val apiKey: String)

/** The document an operation lives in. The same on every device and every try. */
fun opId(op: TaskOp): String {
    val parts = JSONArray().put(op.device).put(op.at).put(op.id)
    op.set?.toSortedMap()?.forEach { (k, v) -> parts.put(k).put(v ?: JSONObject.NULL) }
    if (op.set == null) parts.put(false)
    return sha256(parts.toString())
}

private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }

/** 40 characters of a 32-letter alphabet: 200 random bits, easy to type. */
fun newSyncKey(): String {
    val random = SecureRandom()
    return (1..40).map { "abcdefghijkmnpqrstuvwxyz23456789"[random.nextInt(32)] }.joinToString("")
}

/**
 * The Firestore REST API, without an SDK and without signing in: the sync key is
 * part of every path and is what the security rules (android/firestore.rules)
 * let through. Operations are never changed once written. With a pairing code
 * that carries a secret, all content is encrypted with it, see [SyncCipher].
 */
class Firestore(
    private val project: FirebaseProject,
    code: String,
    private val endpoint: String = "https://firestore.googleapis.com",
    private val pageSize: Int = 300,
) : OpsRemote, FileRemote {
    init {
        require(isSyncKey(code)) { "That is not a sync key" }
    }

    private val key = code.substringBefore('.')
    private val cipher = code.substringAfter('.', "").takeIf { it.isNotEmpty() }?.let(::SyncCipher)

    private val documents = "projects/${project.projectId}/databases/(default)/documents"
    private val space = "$documents/lifeops/$key"

    override val id: String = sha256("${project.projectId}/$key").take(16)

    /** Fails with the wrong secret, so nothing is uploaded that the computer cannot read. */
    override fun paired(): Boolean {
        val mark = get("$space/snapshot/desktop") ?: return false
        if (mark.optJSONObject("fields")?.has("gz") != true) return cipher == null
        unpacked(mark, DESKTOP)
        return true
    }

    /**
     * The computer's mark that this key is in use; see [paired]. It also carries
     * the watcher's latest suggestion, so that writing the mark again keeps it.
     */
    fun announce(suggestion: String? = null) {
        // With a secret there is always content, which [paired] checks the secret against.
        val content = if (cipher != null) suggestion ?: EMPTY else suggestion?.let(::outboxWithoutMoney)
        overwrite("desktop", content?.let { packed(it, DESKTOP) } ?: JSONObject())
    }

    /** Null until the computer has sent one. */
    fun getSuggestion(): String? = get("$space/snapshot/desktop")?.takeIf { it.optJSONObject("fields")?.has("gz") == true }
        ?.let { unpacked(it, DESKTOP) }?.takeIf { it != EMPTY }

    /**
     * Ends this key for every device that has it: nothing can be written under it
     * again, and what was there is deleted. Safe to repeat after a failure.
     */
    fun revoke() {
        val mark = commit(listOf(
            write("$space/revoked/mark", JSONObject()).put("currentDocument", JSONObject().put("exists", false)),
        ))
        if (mark.code != 200 && !revoked()) throw failure(mark)
        val query = JSONObject()
            .put("from", JSONArray().put(JSONObject().put("collectionId", "ops")))
            .put("orderBy", JSONArray().put(order("__name__")))
            .put("limit", pageSize)
        do {
            val reply = request("POST", "$space:runQuery", JSONObject().put("structuredQuery", query))
            if (reply.code != 200) throw failure(reply)
            val names = parsing {
                val rows = JSONArray(reply.body)
                (0 until rows.length()).mapNotNull { rows.getJSONObject(it).optJSONObject("document")?.getString("name") }
            }
            if (names.isNotEmpty()) delete(names)
        } while (names.size == pageSize)
        delete(listOf("$space/snapshot/latest", "$space/snapshot/desktop"))
        deleteAllFiles()
    }

    /** Chunks the computer never took. Rules from before attachments refuse to list them: there are none. */
    private fun deleteAllFiles() {
        val query = JSONObject()
            .put("from", JSONArray().put(JSONObject().put("collectionId", "files")))
            .put("orderBy", JSONArray().put(order("__name__")))
            .put("limit", BATCH)
        do {
            val reply = request("POST", "$space:runQuery", JSONObject().put("structuredQuery", query))
            if (reply.code == 403) return
            if (reply.code != 200) throw failure(reply)
            val names = parsing {
                val rows = JSONArray(reply.body)
                (0 until rows.length()).mapNotNull { rows.getJSONObject(it).optJSONObject("document")?.getString("name") }
            }
            if (names.isNotEmpty()) delete(names)
        } while (names.size == BATCH)
    }

    override fun putFile(id: String, bytes: ByteArray) {
        // One request each, to stay well inside the size one may have.
        for (n in 0 until chunkCount(bytes.size.toLong())) {
            val chunk = bytes.copyOfRange(n * CHUNK_BYTES, minOf(bytes.size, (n + 1) * CHUNK_BYTES))
            val name = "$space/files/$id-$n"
            val stored = cipher?.seal(chunk, "files/$id-$n") ?: chunk
            val data = JSONObject().put("data", JSONObject().put("bytesValue", Base64.getEncoder().encodeToString(stored)))
            val reply = commit(listOf(write(name, data).put("currentDocument", JSONObject().put("exists", false))))
            if (reply.code == 200 || reply.code == 409) continue
            // A rule that only allows creating can answer 403 for a document that exists.
            if (reply.code != 403 || get(name) == null) throw failure(reply)
        }
    }

    override fun getFile(id: String, chunks: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        for (n in 0 until chunks) {
            val doc = get("$space/files/$id-$n") ?: return null
            val stored = parsing { Base64.getDecoder().decode(doc.getJSONObject("fields").getJSONObject("data").getString("bytesValue")) }
            out.write(cipher?.open(stored, "files/$id-$n") ?: stored)
        }
        return out.toByteArray()
    }

    override fun deleteFile(id: String, chunks: Int) {
        if (chunks > 0) delete((0 until chunks).map { "$space/files/$id-$it" })
    }

    override fun note(note: Attachment) = post("att-${note.id}", note.toLine())

    /** False too under rules that do not know about revoking. */
    private fun revoked(): Boolean = request("GET", "$space/revoked/mark", null).code == 200

    private fun delete(names: List<String>) {
        val reply = commit(names.map { JSONObject().put("delete", it) })
        if (reply.code != 200) throw failure(reply)
    }

    override fun fetch(since: String?): Fetched {
        if (revoked()) throw SyncException(REVOKED)
        val ops = mutableListOf<TaskOp>()
        val ids = mutableSetOf<String>()
        val asks = mutableListOf<Ask>()
        val routineEdits = mutableListOf<RoutineEdit>()
        val moves = mutableListOf<CompletionMove>()
        val routineDefs = mutableListOf<RoutineDef>()
        val eventRequests = mutableListOf<EventRequest>()
        var pushToken: String? = null
        val notes = mutableListOf<Attachment>()
        var newest: Instant? = null
        var readTime: Instant? = null
        var startAt: JSONObject? = null
        do {
            val query = JSONObject()
                .put("from", JSONArray().put(JSONObject().put("collectionId", "ops")))
                .put("orderBy", JSONArray().put(order("u")).put(order("__name__")))
                .put("limit", pageSize)
                .putOpt("startAt", startAt)
            if (since != null) {
                query.put(
                    "where",
                    JSONObject().put(
                        "fieldFilter",
                        JSONObject().put("field", JSONObject().put("fieldPath", "u")).put("op", "GREATER_THAN")
                            .put("value", JSONObject().put("timestampValue", since)),
                    ),
                )
            }
            val reply = request("POST", "$space:runQuery", JSONObject().put("structuredQuery", query))
            if (reply.code != 200) throw failure(reply)
            var count = 0
            parsing {
                val rows = JSONArray(reply.body)
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONObject(i)
                    if (readTime == null) readTime = row.optString("readTime").takeIf { it.isNotEmpty() }?.let(Instant::parse)
                    val doc = row.optJSONObject("document") ?: continue
                    count++
                    val name = doc.getString("name")
                    val fields = doc.getJSONObject("fields")
                    val stamp = fields.getJSONObject("u").getString("timestampValue")
                    newest = Instant.parse(stamp)
                    startAt = JSONObject().put("before", false).put(
                        "values",
                        JSONArray().put(JSONObject().put("timestampValue", stamp))
                            .put(JSONObject().put("referenceValue", name)),
                    )
                    // Null for a line nobody holding the secret wrote.
                    val line = opened(fields.getJSONObject("line").getString("stringValue"), name.substringAfterLast('/'))
                        ?: continue
                    val op = TaskOp.parse(line)
                    if (op != null) {
                        ops.add(op)
                        ids.add(name.substringAfterLast('/'))
                    } else {
                        // Rows come oldest first, so the last address wins.
                        Ask.parse(line)?.let(asks::add)
                            ?: RoutineEdit.parse(line)?.let(routineEdits::add)
                            ?: CompletionMove.parse(line)?.let(moves::add)
                            ?: RoutineDef.parse(line)?.let(routineDefs::add)
                            ?: EventRequest.parse(line)?.let(eventRequests::add)
                            ?: Attachment.parse(line)?.let(notes::add)
                            ?: parsePushToken(line)?.let { pushToken = it }
                    }
                }
            }
        } while (count == pageSize)
        return Fetched(ops, ids, cursor(since, newest, readTime), asks, pushToken, routineEdits, notes, moves, routineDefs, eventRequests)
    }

    /** Sends a request to the computer. */
    fun ask(ask: Ask) = post("ask-${ask.id}", ask.toLine())

    /** Sends a routine change to the phone. */
    fun routineEdit(edit: RoutineEdit) {
        val name = "routine-${edit.id}"
        try {
            post(name, edit.toLine())
        } catch (e: SyncException) {
            // Already there from a try whose answer was lost.
            if (get("$space/ops/$name") == null) throw e
        }
    }

    /** Sends a routine added or changed here to the phone. */
    fun routineDef(def: RoutineDef) {
        val name = "routinedef-${def.id}"
        try {
            post(name, def.toLine())
        } catch (e: SyncException) {
            // Already there from a try whose answer was lost.
            if (get("$space/ops/$name") == null) throw e
        }
    }

    /** Sends a calendar change to the phone. */
    fun eventRequest(request: EventRequest) {
        val name = "event-${request.id}"
        try {
            post(name, request.toLine())
        } catch (e: SyncException) {
            // Already there from a try whose answer was lost.
            if (get("$space/ops/$name") == null) throw e
        }
    }

    /** Sends a moved completion to the phone. */
    fun completionMove(move: CompletionMove) {
        val name = "moved-${move.id}"
        try {
            post(name, move.toLine())
        } catch (e: SyncException) {
            // Already there from a try whose answer was lost.
            if (get("$space/ops/$name") == null) throw e
        }
    }

    /** Tells the computer where to push; see [Fetched.pushToken]. */
    fun pushToken(token: String, at: Long) =
        post("push-$at-${sha256(token).take(16)}", JSONObject().put("v", "push").put("token", token).toString())

    private fun parsePushToken(line: String): String? = try {
        (JSONTokener(line).nextValue() as? JSONObject)?.takeIf { it.optString("v") == "push" }
            ?.optString("token")?.takeIf { it.length in 1..4096 }
    } catch (e: JSONException) {
        null
    }

    /** A line among the task changes that is not one. */
    private fun post(name: String, line: String) {
        val reply = commit(listOf(
            write("$space/ops/$name", JSONObject().put("line", JSONObject().put("stringValue", sealed(line, name))))
                .put("currentDocument", JSONObject().put("exists", false)),
        ))
        if (reply.code != 200 && reply.code != 409) throw failure(reply)
    }

    /**
     * Never past a minute before the query ran, so a write that was still landing
     * is picked up next time, and never backwards.
     */
    private fun cursor(since: String?, newest: Instant?, readTime: Instant?): String? {
        var next = newest ?: return since
        val settled = readTime?.minusSeconds(60)
        if (settled != null && settled < next) next = settled
        val old = since?.let(Instant::parse)
        return if (old != null && old > next) since else next.toString()
    }

    override fun create(ops: List<TaskOp>) {
        var batch = mutableListOf<Pair<TaskOp, String>>()
        var bytes = 0
        val sendable = if (cipher == null) ops.filter { it.id != MONEY_OPS_ID } else ops
        for (item in sendable.flatMap(::pieces).map { it to it.toLine() }) {
            val size = item.second.toByteArray().size
            if (batch.size == BATCH || (batch.isNotEmpty() && bytes + size > BATCH_BYTES)) {
                createBatch(batch)
                batch = mutableListOf()
                bytes = 0
            }
            batch.add(item)
            bytes += size
        }
        if (batch.isNotEmpty()) createBatch(batch)
    }

    /**
     * [op] as documents that each fit. Split by field they merge back into the same
     * thing. A single value too big for one is left out, except a title, which is
     * sent cut and stamped just before, so the whole one still wins where it is.
     */
    private fun pieces(op: TaskOp): List<TaskOp> {
        fun size(value: TaskOp) = value.toLine().toByteArray().size
        val set = op.set
        // Encrypted, a line grows by a third; the rules limit what is stored.
        val limit = if (cipher == null) MAX_FIELD else MAX_FIELD / 4 * 3 - SEAL_SPARE
        if (set == null || size(op) <= limit) return listOf(op)
        val empty = size(op.copy(set = emptyMap()))
        val out = mutableListOf<TaskOp>()
        var chunk = linkedMapOf<String, Any?>()
        var bytes = empty
        for ((key, value) in set) {
            val entry = size(op.copy(set = mapOf(key to value))) - empty + 1
            if (empty + entry > limit) {
                if (key == "title" && value is String) {
                    out += op.copy(at = maxOf(1, op.at - 1), set = mapOf(key to value.take(CUT_TITLE)))
                }
                continue
            }
            if (bytes + entry > limit) {
                out += op.copy(set = chunk)
                chunk = linkedMapOf()
                bytes = empty
            }
            chunk[key] = value
            bytes += entry
        }
        if (chunk.isNotEmpty()) out += op.copy(set = chunk)
        return out
    }

    /** One commit is all or nothing, so one duplicate means going one by one. */
    private fun createBatch(batch: List<Pair<TaskOp, String>>) {
        val reply = commit(batch.map { (op, line) ->
            val name = opId(op)
            write("$space/ops/$name", JSONObject().put("line", JSONObject().put("stringValue", sealed(line, name))))
                .put("currentDocument", JSONObject().put("exists", false))
        })
        if (reply.code == 200) return
        // A rule that only allows creating can answer 403 for a document that exists.
        if (reply.code != 409 && reply.code != 403) throw failure(reply)
        if (batch.size > 1) return batch.forEach { createBatch(listOf(it)) }
        if (reply.code == 403 && get("$space/ops/${opId(batch[0].first)}") == null) throw failure(reply)
    }

    /** The phone's read-only snapshot, compressed to stay inside one document. */
    fun putSnapshot(json: String) =
        overwrite("latest", packed(if (cipher == null) snapshotWithoutMoney(json) else json, LATEST))

    /** Null until the phone has sent one. */
    fun getSnapshot(): String? {
        return unpacked(get("$space/snapshot/latest") ?: return null, LATEST)
    }

    /** Text as the one compressed field the rules allow. */
    private fun packed(content: String, place: String): JSONObject {
        if (content.toByteArray().size > MAX_UNPACKED) throw SyncException("Phone data is too large to sync")
        val packed = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(content.toByteArray()) }
        }.toByteArray()
        val text = Base64.getEncoder().encodeToString(cipher?.seal(packed, place) ?: packed)
        if (text.length > MAX_FIELD) throw SyncException("Phone data is too large to sync")
        return JSONObject().put("gz", JSONObject().put("bytesValue", text))
    }

    private fun unpacked(doc: JSONObject, place: String): String = parsing {
        val stored = Base64.getDecoder().decode(doc.getJSONObject("fields").getJSONObject("gz").getString("bytesValue"))
        val packed = cipher?.open(stored, place) ?: stored
        // Only the key of a code that has a secret was pasted.
        if (cipher == null && !gzipped(packed)) throw SyncException("Paste the whole sync key")
        GZIPInputStream(ByteArrayInputStream(packed)).use { readCapped(it).decodeToString() }
    }

    private fun gzipped(bytes: ByteArray) =
        bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    private fun sealed(line: String, name: String): String =
        cipher?.let { SEALED + Base64.getEncoder().encodeToString(it.seal(line.toByteArray(), "ops/$name")) } ?: line

    private fun opened(stored: String, name: String): String? {
        val cipher = cipher ?: return stored
        if (!stored.startsWith(SEALED)) return null
        val bytes = parsing { Base64.getDecoder().decode(stored.removePrefix(SEALED)) }
        return cipher.open(bytes, "ops/$name").decodeToString()
    }

    /** A few hundred bytes can unpack to gigabytes, so the size is checked while reading. */
    private fun readCapped(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > MAX_UNPACKED) throw SyncException("Sync failed: data too large")
            out.write(buffer, 0, read)
        }
    }

    private fun overwrite(name: String, fields: JSONObject) {
        val reply = commit(listOf(write("$space/snapshot/$name", fields)))
        if (reply.code != 200) throw failure(reply)
    }

    /** A write stamped "u" with the server's time, whatever this device's clock says. */
    private fun write(name: String, fields: JSONObject) = JSONObject()
        .put("update", JSONObject().put("name", name).put("fields", fields))
        .put(
            "updateTransforms",
            JSONArray().put(JSONObject().put("fieldPath", "u").put("setToServerValue", "REQUEST_TIME")),
        )

    private fun commit(writes: List<JSONObject>) =
        request("POST", "$documents:commit", JSONObject().put("writes", JSONArray(writes)))

    private fun get(name: String): JSONObject? {
        val reply = request("GET", name, null)
        // A missing database is also a 404, and must not read as a missing document. Both messages say "database".
        if (reply.code == 404 && "The database " !in reply.body) return null
        if (reply.code != 200) throw failure(reply)
        return parsing { JSONObject(reply.body) }
    }

    private fun order(field: String) =
        JSONObject().put("field", JSONObject().put("fieldPath", field)).put("direction", "ASCENDING")

    private class Reply(val code: Int, val body: String)

    private fun request(method: String, path: String, body: JSONObject?): Reply = try {
        val connection = URL("$endpoint/v1/$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 5_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            // A header, so the key does not end up in a logged URL.
            connection.setRequestProperty("x-goog-api-key", project.apiKey)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = connection.responseCode
            val stream = if (code < 400) connection.inputStream else connection.errorStream
            Reply(code, stream?.use { it.readBytes().decodeToString() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    } catch (e: IOException) {
        throw SyncException("Offline", e)
    }

    /** A cut-off or unexpected answer is a failed sync, never an empty one. */
    private fun <T> parsing(block: () -> T): T = try {
        block()
    } catch (e: SyncException) {
        // Already says what went wrong; it is an IOException, caught below.
        throw e
    } catch (e: JSONException) {
        throw SyncException("Sync failed: bad answer", e)
    } catch (e: IllegalArgumentException) {
        throw SyncException("Sync failed: bad answer", e)
    } catch (e: DateTimeException) {
        throw SyncException("Sync failed: bad answer", e)
    } catch (e: IOException) {
        throw SyncException("Sync failed: bad answer", e)
    }

    private fun failure(reply: Reply): SyncException {
        val body = reply.body
        return SyncException(
            when {
                reply.code == 403 && revoked() -> REVOKED
                "API key not valid" in body -> "Firebase rejected the API key"
                "API_KEY_" in body -> "The Firebase API key does not allow Firestore"
                "SERVICE_DISABLED" in body -> "Firestore is not turned on"
                reply.code == 403 -> "Firebase refused. Check the rules"
                reply.code == 404 -> "No Firestore database yet"
                reply.code == 429 -> "Daily free limit reached"
                else -> "Sync failed (${reply.code})"
            },
        )
    }

    private companion object {
        const val REVOKED = "Sync key revoked"
        private const val SEALED = "e1:"
        private const val SEAL_SPARE = 100
        private const val DESKTOP = "snapshot/desktop"
        private const val LATEST = "snapshot/latest"
        private const val EMPTY = "{}"
        const val CUT_TITLE = 10_000
        const val BATCH = 100
        const val BATCH_BYTES = 4_000_000
        /** Under Firestore's 1 MiB a document. */
        const val MAX_FIELD = 900_000
        /** The most a snapshot may unpack to. Packed it is under 700 KB. */
        const val MAX_UNPACKED = 32 * 1024 * 1024
    }
}
