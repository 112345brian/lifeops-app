package com.lifeops.desktop

import com.lifeops.briefing.sync.SyncFolder
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.isOpsFile
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.writeAtomically
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID

/** The tasks shared with the phone. [problem] says why they may be out of step. */
data class TaskList(val tasks: List<SyncTask> = emptyList(), val problem: String? = null)

/**
 * The computer's side of task sync, used by the window and by the MCP server.
 * Every call reads the synced folder first; a file lock keeps the two processes
 * from overwriting each other's changes. Nothing here reaches FlowSavvy.
 */
class TaskStore(
    private val syncDir: () -> File,
    private val stateDir: File = defaultStateDir(),
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    fun list(): TaskList = change { it }

    /** [due] is "2027-01-04" (end of that day) or "2027-01-04 17:00"; blank for none. */
    fun add(title: String, minutes: Long, due: String? = null, priority: Int = 0): SyncTask {
        val task = SyncTask(
            id = "local:${UUID.randomUUID()}",
            title = cleanTitle(title),
            estimatedDurationMillis = millisFor(minutes),
            earliestStartEpochMillis = now(),
            deadlineEpochMillis = parseDue(due, zone),
            priority = checkedPriority(priority),
        )
        change { it + task }
        return task
    }

    /** Null leaves a field as it is; a blank [due] removes the deadline. */
    fun edit(id: String, title: String? = null, minutes: Long? = null, due: String? = null, priority: Int? = null): SyncTask =
        editOne(id) { task ->
            val estimate = minutes?.let(::millisFor) ?: task.estimatedDurationMillis
            task.copy(
                title = title?.let(::cleanTitle) ?: task.title,
                estimatedDurationMillis = estimate,
                completedDurationMillis = minOf(task.completedDurationMillis, estimate),
                deadlineEpochMillis = if (due == null) task.deadlineEpochMillis else parseDue(due, zone),
                priority = priority?.let(::checkedPriority) ?: task.priority,
            )
        }

    /** Same effect as the phone: reopening a fully worked task clears its progress. */
    fun setCompleted(id: String, completed: Boolean): SyncTask = editOne(id) { task ->
        task.copy(
            completed = completed,
            completedDurationMillis = if (!completed && task.completedDurationMillis == task.estimatedDurationMillis) {
                0
            } else {
                task.completedDurationMillis
            },
        )
    }

    fun delete(id: String) {
        change { tasks ->
            require(tasks.any { it.id == id }) { "No such task" }
            tasks.filter { it.id != id }
        }
    }

    private fun editOne(id: String, edit: (SyncTask) -> SyncTask): SyncTask {
        var result: SyncTask? = null
        change { tasks ->
            val task = requireNotNull(tasks.find { it.id == id }) { "No such task" }
            val changed = edit(task).also { result = it }
            tasks.map { if (it.id == id) changed else it }
        }
        return result!!
    }

    private fun change(edit: (List<SyncTask>) -> List<SyncTask>): TaskList = locked {
        val stateFile = File(stateDir, "tasks-state.jsonl")
        val dir = syncDir()
        val folder = DiskFolder(dir)
        var problem: String? = null
        var state = TaskSyncState.load(stateFile)
        if (!dir.isDirectory) {
            problem = "No sync folder at ${dir.path}."
        } else {
            try {
                state = state.pull(folder)
            } catch (e: IOException) {
                problem = "Could not read the sync folder: ${e.message}"
            }
        }
        val before = materialize(state.log)
        state = state.merge(changes(state.log, before, edit(before), state.device, now()))
        // Saved here first; the synced file is rebuilt from it if this publish fails.
        state.save(stateFile)
        if (problem == null) {
            try {
                state.publish(folder)
            } catch (e: IOException) {
                problem = "Saved here, not yet in the sync folder: ${e.message}"
            }
        }
        TaskList(materialize(state.log), problem)
    }

    private fun <T> locked(block: () -> T): T = synchronized(LOCK) {
        stateDir.mkdirs()
        RandomAccessFile(File(stateDir, "tasks.lock"), "rw").use { file ->
            file.channel.lock().use { block() }
        }
    }

    private class DiskFolder(private val dir: File) : SyncFolder {
        override fun read(): Map<String, String> {
            val files = dir.listFiles() ?: throw IOException("cannot list ${dir.path}")
            return files.filter { it.isFile && isOpsFile(it.name) }.mapNotNull { file ->
                // One locked or half-downloaded file must not stop the others.
                try {
                    file.name to file.readText()
                } catch (e: IOException) {
                    null
                }
            }.toMap()
        }

        override fun write(name: String, content: String) = writeAtomically(File(dir, name), content)
    }

    companion object {
        private val LOCK = Any()

        fun defaultStateDir() = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "LifeOps/tasks")
    }
}

private fun cleanTitle(title: String) =
    title.trim().also { require(it.isNotEmpty()) { "A title is needed" } }

private fun millisFor(minutes: Long): Long {
    require(minutes in 1..525_600) { "Minutes must be between 1 and 525600" }
    return minutes * 60_000
}

private fun checkedPriority(priority: Int) =
    priority.also { require(it in 0..2) { "Priority is 0 (normal), 1 (high) or 2 (highest)" } }

fun parseDue(due: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val text = due?.trim().orEmpty()
    if (text.isEmpty()) return null
    val at = try {
        if (text.length == 10) LocalDate.parse(text).atTime(23, 59) else LocalDateTime.parse(text.replace(' ', 'T'))
    } catch (e: DateTimeParseException) {
        throw IllegalArgumentException("Due must look like 2027-01-04 or 2027-01-04 17:00")
    }
    return at.atZone(zone).toInstant().toEpochMilli()
}

/** A deadline back in the form [parseDue] reads. */
fun dueText(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime().toString().take(16).replace('T', ' ')
