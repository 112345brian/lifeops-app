package com.lifeops.desktop

import com.lifeops.briefing.data.SNAPSHOT_FILE_NAME
import com.lifeops.briefing.sync.OpsRemote
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.parseOps
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.util.UUID

/** The tasks shared with the phone. [problem] says why the last change may be missing. */
data class TaskList(val tasks: List<SyncTask> = emptyList(), val problem: String? = null)

/**
 * The computer's side of task sync, used by the window and by the MCP server.
 * Changes are kept here and work offline; [sync] shares them. A file lock keeps
 * the two processes from overwriting each other's changes. Nothing here reaches
 * FlowSavvy.
 */
class TaskStore(
    private val stateDir: File = defaultStateDir(),
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val stateFile = File(stateDir, "tasks-state.jsonl")

    fun list(): TaskList = change { it }

    /** Takes what is new from [remote] and sends what it lacks. Not locked while on the network. */
    fun sync(remote: OpsRemote) {
        val since = locked { TaskSyncState.load(stateFile).also { it.save(stateFile) }.since(remote.id) }
        val fetched = remote.fetch(since)
        val unsent = locked {
            val state = TaskSyncState.load(stateFile).received(remote.id, fetched)
            state.save(stateFile)
            state.unsent(remote.id)
        }
        if (unsent.isEmpty()) return
        remote.create(unsent)
        locked { TaskSyncState.load(stateFile).sent(remote.id, unsent).save(stateFile) }
    }

    /**
     * Once: takes in the operations the earlier folder-based sync left in
     * [folder], so a change the phone made there that was never read here is not
     * lost. The files stay where they are.
     */
    fun importFolder(folder: File) = locked {
        val done = File(stateDir, "folder-imported")
        val files = if (done.exists()) null else folder.listFiles()
        if (files != null) {
            try {
                val ops = files.filter { it.isFile && isOpsFile(it.name) }.flatMap { parseOps(it.readText()) }
                if (ops.isNotEmpty()) TaskSyncState.load(stateFile).merge(ops).save(stateFile)
                val snapshot = File(folder, SNAPSHOT_FILE_NAME)
                val copy = File(stateDir, SNAPSHOT_FILE_NAME)
                if (snapshot.isFile && !copy.exists()) snapshot.copyTo(copy)
                done.writeText("")
            } catch (e: IOException) {
                // Still syncing or locked; tried again next start.
            }
        }
    }

    /** Operations files, including the copies a sync app makes on a conflict. */
    private fun isOpsFile(name: String): Boolean =
        name.startsWith("tasks-ops-") && ".jsonl" in name && !name.endsWith(".tmp")

    /** [due] is "2027-01-04" (end of that day) or "2027-01-04 17:00"; blank for none. */
    fun add(title: String, minutes: Long, due: String? = null, priority: Int = 0, recurrenceJson: String? = null): SyncTask {
        val task = SyncTask(
            id = "local:${UUID.randomUUID()}",
            title = cleanTitle(title),
            estimatedDurationMillis = millisFor(minutes),
            earliestStartEpochMillis = now(),
            deadlineEpochMillis = parseDue(due, zone),
            priority = checkedPriority(priority),
            recurrenceJson = recurrenceJson,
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
        var state = TaskSyncState.load(stateFile)
        val before = materialize(state.log)
        state = state.merge(changes(state.log, before, edit(before), state.device, now()))
        state.save(stateFile)
        TaskList(materialize(state.log))
    }

    private fun <T> locked(block: () -> T): T = synchronized(LOCK) {
        stateDir.mkdirs()
        RandomAccessFile(File(stateDir, "tasks.lock"), "rw").use { file ->
            file.channel.lock().use { block() }
        }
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

/** A local date and time in the form [parseDue] reads. */
fun dueInput(at: LocalDateTime): String = at.toString().take(16).replace('T', ' ')
