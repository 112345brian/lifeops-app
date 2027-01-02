package com.lifeops.briefing.sync

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * What one device remembers, kept outside the cloud so a document that goes
 * missing there cannot bring a deleted task back.
 *
 * [base] is what this device's task table held after its last sync; the phone
 * compares its table with it to find its own changes.
 */
data class TaskSyncState(
    val device: String,
    val log: Set<TaskOp> = emptySet(),
    val base: List<SyncTask> = emptyList(),
    /** Which remote [cursor] and [onRemote] belong to; another one starts over. */
    val remote: String? = null,
    val cursor: String? = null,
    /** Ids of the operations the remote is known to hold. */
    val onRemote: Set<String> = emptySet(),
    /** Which database file [base] describes; only the phone has one. */
    val table: Int? = null,
    /** An earlier version dropped fields of the operations before [cursor], so the next
     * exchange reads them all once more; see [shareOps]. */
    val reread: Boolean = false,
) {
    fun since(remoteId: String): String? = cursor.takeIf { remote == remoteId }

    fun unsent(remoteId: String): List<TaskOp> {
        val there = if (remote == remoteId) onRemote else emptySet()
        return log.filter { opId(it) !in there }.sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.id })
    }

    fun received(remoteId: String, fetched: Fetched): TaskSyncState = copy(
        log = log + fetched.ops,
        remote = remoteId,
        cursor = fetched.cursor,
        onRemote = (if (remote == remoteId) onRemote else emptySet()) + fetched.ids,
        reread = false,
    )

    fun sent(remoteId: String, ops: Collection<TaskOp>): TaskSyncState = copy(
        remote = remoteId,
        cursor = since(remoteId),
        onRemote = (if (remote == remoteId) onRemote else emptySet()) + ops.map(::opId),
    )

    fun merge(ops: Collection<TaskOp>): TaskSyncState = copy(log = log + ops)

    fun save(file: File) {
        val header = JSONObject().put("device", device).put("fmt", FORMAT).putOpt("remote", remote).putOpt("cursor", cursor)
            .putOpt("table", table)
        if (reread) header.put("reread", true)
        // The base is stored as operations too, so there is one format to read.
        val content = buildString {
            appendLine(header.toString())
            base.forEach { appendLine("base " + TaskOp(device, 1, it.id, it.fields()).toLine()) }
            log.forEach { appendLine(it.toLine()) }
            onRemote.forEach { appendLine("sent $it") }
        }
        writeAtomically(file, content)
    }

    companion object {
        /** An older one reads again: earlier versions dropped scheduling hours (3), tags (4),
         * parts, waiting-on, times and reminders (5), and either news settings or those (6:
         * two builds used that number), a task's calendar (7), widgets.yaml (8), or a task's parent (11). */
        private const val FORMAT = 11

        /** From this one on the cursor stays and only operations are read again, so that
         * requests and changes already acted on are not acted on twice. */
        private const val KEEPS_CURSOR = 5

        fun fresh() = TaskSyncState(UUID.randomUUID().toString().take(12))

        /** A damaged state file is set aside, never overwritten, and the tasks
         * come back from the cloud. */
        fun load(file: File): TaskSyncState {
            if (!file.exists()) return fresh()
            val lines = file.readText().lineSequence().filter { it.isNotBlank() }.toList()
            val header = try {
                JSONObject(lines.firstOrNull().orEmpty())
            } catch (e: JSONException) {
                JSONObject()
            }
            val device = header.optString("device")
            if (device.isBlank()) {
                val aside = File(file.path + ".corrupt-" + System.currentTimeMillis())
                if (!file.renameTo(aside)) throw IOException("Cannot set aside ${file.path}")
                return fresh()
            }
            val base = lines.drop(1).filter { it.startsWith("base ") }.mapNotNull { TaskOp.parse(it.removePrefix("base ")) }
            val log = lines.drop(1).filter { !it.startsWith("base ") }.mapNotNull(TaskOp::parse).toSet()
            val sent = lines.filter { it.startsWith("sent ") }.mapTo(mutableSetOf()) { it.removePrefix("sent ") }
            val format = header.optInt("fmt")
            val cursor = header.optString("cursor").takeIf { it.isNotEmpty() && format >= KEEPS_CURSOR }
            return TaskSyncState(
                device, log, materialize(base),
                header.optString("remote").takeIf { it.isNotEmpty() },
                cursor,
                sent,
                header.optInt("table").takeIf { it != 0 },
                reread = cursor != null && (format < FORMAT || header.optBoolean("reread")),
            )
        }
    }
}

/** Readers see the old file or the new one, never half of either, also after a power cut. */
fun writeAtomically(file: File, content: String) {
    val dir = file.absoluteFile.parentFile
    dir.mkdirs()
    // A name of its own: the watcher, the window and the MCP server may write at once.
    val temp = File.createTempFile(file.name + ".", ".tmp", dir)
    try {
        // On disk before the rename, or a power cut can leave the new name empty.
        FileOutputStream(temp).use {
            it.write(content.toByteArray())
            it.fd.sync()
        }
        replace(temp, file)
    } finally {
        temp.delete()
    }
}

/** Windows refuses a rename while another process is replacing or reading the file, so it is tried again. */
private fun replace(temp: File, file: File) {
    var tries = 0
    while (true) {
        try {
            try {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            return
        } catch (e: IOException) {
            if (++tries == 50) throw e
            Thread.sleep(10)
        }
    }
}
