package com.lifeops.briefing.sync

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** The synced folder. A platform supplies the file access. */
interface SyncFolder {
    /** Contents of every operations file, by name. Throws if the folder cannot be listed. */
    fun read(): Map<String, String>

    fun write(name: String, content: String)
}

/** Operations files, including the copies a sync app makes on a conflict. */
fun isOpsFile(name: String): Boolean =
    name.startsWith("tasks-ops-") && ".jsonl" in name && !name.endsWith(".tmp")

/**
 * What one device remembers, kept outside the synced folder so a file that goes
 * missing there cannot bring a deleted task back.
 *
 * [base] is what this device's task table held after its last sync; the phone
 * compares its table with it to find its own changes.
 */
data class TaskSyncState(
    val device: String,
    val log: Set<TaskOp> = emptySet(),
    val base: List<SyncTask> = emptyList(),
) {
    val ownFileName: String get() = "tasks-ops-$device.jsonl"

    fun merge(ops: Collection<TaskOp>): TaskSyncState = copy(log = log + ops)

    /** Everything in the folder, including this device's own earlier lines. */
    fun pull(folder: SyncFolder): TaskSyncState = merge(folder.read().values.flatMap(::parseOps))

    /** Rewrites this device's file from the log, only when it differs. */
    fun publish(folder: SyncFolder) {
        val own = log.filter { it.device == device }.sortedWith(compareBy<TaskOp> { it.at }.thenBy { it.id })
        if (own.isEmpty()) return
        val content = own.joinToString("") { it.toLine() + "\n" }
        val there = folder.read()[ownFileName]
        if (there == null || parseOps(there).toSet() != own.toSet()) folder.write(ownFileName, content)
    }

    fun save(file: File) {
        val header = JSONObject().put("device", device)
        // The base is stored as operations too, so there is one format to read.
        val content = buildString {
            appendLine(header.toString())
            base.forEach { appendLine("base " + TaskOp(device, 1, it.id, it.fields()).toLine()) }
            log.forEach { appendLine(it.toLine()) }
        }
        writeAtomically(file, content)
    }

    companion object {
        fun fresh() = TaskSyncState(UUID.randomUUID().toString().take(12))

        /** A damaged state file is set aside, never overwritten, and the tasks
         * come back from the synced folder. */
        fun load(file: File): TaskSyncState {
            if (!file.exists()) return fresh()
            val lines = file.readText().lineSequence().filter { it.isNotBlank() }.toList()
            val device = try {
                JSONObject(lines.firstOrNull().orEmpty()).optString("device")
            } catch (e: JSONException) {
                ""
            }
            if (device.isBlank()) {
                val aside = File(file.path + ".corrupt-" + System.currentTimeMillis())
                if (!file.renameTo(aside)) throw IOException("Cannot set aside ${file.path}")
                return fresh()
            }
            val base = lines.drop(1).filter { it.startsWith("base ") }.mapNotNull { TaskOp.parse(it.removePrefix("base ")) }
            val log = lines.drop(1).filter { !it.startsWith("base ") }.mapNotNull(TaskOp::parse).toSet()
            return TaskSyncState(device, log, materialize(base))
        }
    }
}

/** Readers see the old file or the new one, never half of either. */
fun writeAtomically(file: File, content: String) {
    val dir = file.absoluteFile.parentFile
    dir.mkdirs()
    val temp = File(dir, file.name + ".tmp")
    temp.writeText(content)
    try {
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } catch (e: IOException) {
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
