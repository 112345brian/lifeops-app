package com.lifeops.desktop

import com.lifeops.briefing.availability.partLinks
import com.lifeops.briefing.tasks.stamped
import com.lifeops.briefing.daily.NewsFile
import com.lifeops.briefing.board.readBoards
import com.lifeops.briefing.daily.syncNews
import com.lifeops.briefing.sync.boardsOp
import com.lifeops.briefing.sync.boardsValue
import com.lifeops.briefing.tasks.splitSteps
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.tags.PRIORITY_AUTO
import com.lifeops.briefing.tags.PRIORITY_PICKED
import com.lifeops.briefing.tags.allTags
import com.lifeops.briefing.tags.applyTagDefaults
import com.lifeops.briefing.tags.matchTags
import com.lifeops.briefing.tags.ownPriority
import com.lifeops.briefing.sync.costOp
import com.lifeops.briefing.sync.costValues
import com.lifeops.briefing.withTotal
import com.lifeops.briefing.scheduling.ESTIMATE_KEY
import com.lifeops.briefing.tasks.cleanTitle
import com.lifeops.briefing.tasks.completedWithRepeat
import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.tasks.settled
import com.lifeops.briefing.tasks.withSubtask
import com.lifeops.briefing.tasks.newSubtask
import com.lifeops.briefing.tasks.parseDueAt
import com.lifeops.briefing.defaultEstimateMillis
import com.lifeops.briefing.MAX_LOG_MILLIS
import com.lifeops.briefing.availability.RoutineGate
import com.lifeops.briefing.availability.checkedDependencies
import com.lifeops.briefing.availability.dependencyLinks
import com.lifeops.briefing.availability.requireCanFinish
import com.lifeops.briefing.data.withLead
import com.lifeops.briefing.addLogEntry
import com.lifeops.briefing.cleanKind
import com.lifeops.briefing.cleanNotes
import com.lifeops.briefing.cleanPart
import com.lifeops.briefing.lastSession
import com.lifeops.briefing.items
import com.lifeops.briefing.replan
import com.lifeops.briefing.toPastTask
import com.lifeops.briefing.suggestDuration
import com.lifeops.briefing.withItem
import com.lifeops.briefing.withDetails
import com.lifeops.briefing.logEntries
import com.lifeops.briefing.logJson
import com.lifeops.briefing.partMarks
import com.lifeops.briefing.Learning
import com.lifeops.briefing.partsJson
import com.lifeops.briefing.sync.estimateBeforeBreakdown
import com.lifeops.briefing.unbreak
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.data.reanchored
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.ui.savedIgnore
import com.lifeops.briefing.data.SNAPSHOT_FILE_NAME
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.tasks.duplicated
import com.lifeops.briefing.ui.scheduledSpans
import com.lifeops.briefing.sync.Ask
import com.lifeops.briefing.sync.OpsRemote
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.hourSets as setsFromValues
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.sessionOp
import com.lifeops.briefing.sync.shareOps
import com.lifeops.briefing.sync.wasRolled
import com.lifeops.briefing.sync.parseOps
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

/** The tasks shared with the phone. [problem] says why the last change may be missing. */
data class TaskList(
    val tasks: List<SyncTask> = emptyList(),
    val problem: String? = null,
    /** Running timers, task id to start. */
    val timers: Map<String, Long> = emptyMap(),
    /** The named scheduling hours shared with the phone. */
    val hourSets: HourSets = HourSets(),
    /** The synced settings as stored; the taste choices are among them. */
    val stored: Map<String, String> = emptyMap(),
    /** Planned costs shared with the phone, as stored. */
    val costs: Map<String, String> = emptyMap(),
)

/**
 * The computer's side of task sync, used by the window and by the MCP server.
 * Changes are kept here and work offline; [sync] shares them. A file lock keeps
 * the two processes from overwriting each other's changes. Nothing here reaches
 * FlowSavvy.
 */
/** The scheduled widgets' file, beside the tasks; edited by hand. */
internal const val WIDGETS_FILE = "widgets.yaml"

class TaskStore(
    private val stateDir: File = defaultStateDir(),
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** Only the window has these to share; the others leave them in the log for it. */
    private val news: NewsFile? = null,
) {
    private val stateFile = File(stateDir, "tasks-state.jsonl")

    /** A request made on this computer, for the watcher to act on. */
    fun ask(task: String?, at: Long, breakdown: Boolean = false, estimate: Boolean = false) =
        locked { appendAsks(stateDir, listOf(Ask.new(task, at, breakdown, estimate))) }

    fun list(): TaskList = change { it }.copy(timers = timers())

    fun hourSets(): HourSets = locked { setsOf(TaskSyncState.load(stateFile)) }

    /** The stored keys, as [hourSets] reads them. */
    fun storedHours(): Map<String, String> =
        locked { hourValues(TaskSyncState.load(stateFile).log).mapValues { it.value.value } }

    private fun setsOf(state: TaskSyncState) = setsFromValues(hourValues(state.log).mapValues { it.value.value })

    /** A change to the named scheduling hours; only what differs is written. [at] stamps what was
     * moved from elsewhere, so that any real change since wins over it. */
    fun changeHours(changes: Map<String, String>, at: Long? = null) {
        locked {
            val state = TaskSyncState.load(stateFile)
            val known = hourValues(state.log)
            val ops = changes.filter { (key, value) -> (known[key]?.value ?: "") != value }.map { (key, value) ->
                hourOp(state.device, maxOf(at ?: now(), (known[key]?.at ?: 0) + 1), key, value)
            }
            if (ops.isNotEmpty()) state.merge(ops).save(stateFile)
        }
        // Estimates the app filled in follow a new default at once.
        // What tags give follows their settings at once too.
        if (ESTIMATE_KEY in changes || changes.keys.any { it.startsWith("tag") }) list()
    }

    /**
     * Takes what is new from [remote] and sends what it lacks; returns how many
     * changes it sent. Not locked while on the network.
     */
    fun sync(remote: OpsRemote): Int {
        // Saved once, so the device keeps one name.
        val stored = locked {
            TaskSyncState.load(stateFile).also { if (!stateFile.exists()) it.save(stateFile) }
        }
        val since = stored.since(remote.id)
        return shareOps(remote, since, take = { fetched ->
            val unsent = locked {
                // Before the cursor moves past them, so a crash cannot lose a request.
                appendAsks(stateDir, fetched.asks)
                AttachmentStore(stateDir, now).receive(fetched.notes)
                fetched.pushToken?.let { writeAtomically(File(stateDir, PUSH_TOKEN_FILE), it) }
                var state = TaskSyncState.load(stateFile).received(remote.id, fetched)
                news?.update { settings ->
                    val synced = syncNews(settings, state.log, state.device)
                    state = state.merge(synced.ops)
                    synced.settings
                }
                widgetsOp(state)?.let { state = state.merge(listOf(it)) }
                state.save(stateFile)
                state.unsent(remote.id)
            }
            stopRolled()
            unsent
        }, sent = { ops -> locked { TaskSyncState.load(stateFile).sent(remote.id, ops).save(stateFile) } },
            reread = stored.reread)
    }

    /** widgets.yaml when it has changed and reads; a file with a mistake leaves the phone as it was. */
    internal fun widgetsOp(state: TaskSyncState): TaskOp? {
        val file = File(stateDir, WIDGETS_FILE)
        if (!file.isFile) return null
        val sent = boardsValue(state.log)
        val value = try {
            val text = file.readText()
            if (readBoards(text).isEmpty()) "" else text
        } catch (e: IllegalArgumentException) {
            return null
        } catch (e: IOException) {
            return null
        }
        if (value == (sent?.value ?: "")) return null
        return boardsOp(state.device, maxOf(now(), (sent?.at ?: 0) + 1), value)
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

    /** [due] is "2027-01-04" (end of that day) or "2027-01-04 17:00"; blank for none.
     * With no [minutes] the estimate is learned; with no [kind] one is suggested. */
    fun add(
        title: String, minutes: Long?, due: String? = null, priority: Int = 0, kind: String? = null,
        recurrenceJson: String? = null, availableFrom: String? = null, tags: List<String> = emptyList(), hours: String? = null,
        extras: TaskExtras = TaskExtras(),
        waitsFor: List<String> = emptyList(),
        id: String = "local:${UUID.randomUUID()}",
        notes: String? = null,
    ): SyncTask {
        val name = cleanTitle(title)
        val from = parseAvailable(availableFrom, zone)
        val deadline = parseDue(due, zone)
        val repeat = extras.repeat.let { if (it == null) recurrenceJson else repeatFor(it, null, null, deadline, zone) }
        val task = SyncTask(
            id = id,
            title = name,
            estimatedDurationMillis = minutes?.let(::millisFor) ?: hourSets().defaultEstimate,
            earliestStartEpochMillis = from ?: now(),
            deadlineEpochMillis = deadline,
            priority = checkedPriority(priority),
            recurrenceJson = if (from == null) repeat else withLead(repeat, from, deadline, zone),
            tags = spelled(tags),
            prioritySource = if (extras.priorityPicked) PRIORITY_PICKED else PRIORITY_AUTO,
            hoursSpec = hourSets().spec(extras.hours ?: hours),
            estimateGuessed = minutes == null,
            bufferBeforeMinutes = hourSets().bufferMinutes,
            bufferAfterMinutes = hourSets().bufferMinutes,
            notes = cleanNotes(notes),
        ).withExtras(extras)
        val saved = change { tasks ->
            val past = tasks.map { it.toPastTask() }
            val sort = if (kind == null) suggestKind(name, past)?.kind else cleanKind(kind)
            // A new task can make no loop, so no rule is asked before linking it.
            val whole = extras.partOf?.takeIf { at -> tasks.any { it.id == at } }
            tasks.map { if (it.id == whole) it.withPart(id) else it } + task.copy(
                parentId = whole, freshEachRepeat = whole != null,
                kind = sort,
                estimatedDurationMillis = if (minutes == null) suggestDuration(name, sort, past).millis
                    else task.estimatedDurationMillis,
                // The new task is in its whole's parts by then, so waiting for that would loop.
                dependenciesJson = checkedDependencies(id, (waitsFor + extras.waitsFor.orEmpty()).distinct(), dependencyLinks(tasks),
                    partLinks(tasks.map { if (it.id == whole) it.withPart(id) else it } + task.copy(parentId = whole))),
            )
        }
        return saved.tasks.first { it.id == id }
    }

    /** Whether [id] was ever deleted; such an id cannot be added again. */
    fun wasDeleted(id: String): Boolean =
        locked { TaskSyncState.load(stateFile).log.any { it.id == id && it.set == null } }

    /** Null leaves a field as it is; a blank [due] or [kind] removes it. */
    fun edit(
        id: String, title: String? = null, minutes: Long? = null, due: String? = null, priority: Int? = null,
        kind: String? = null, availableFrom: String? = null, tags: List<String>? = null, hours: String? = null,
        extras: TaskExtras = TaskExtras(), waitsFor: List<String>? = null,
    ): SyncTask {
        when (extras.action) {
            FormAction.DELETE -> {
                val gone = requireNotNull(list().tasks.find { it.id == id }) { "No such task" }
                delete(id)
                return gone
            }
            FormAction.DUPLICATE -> return duplicate(id)
            // What was typed is saved first.
            FormAction.COMPLETE, FormAction.REOPEN -> {
                edit(id, title, minutes, due, priority, kind, availableFrom, tags, hours, extras.copy(action = null), waitsFor)
                return setCompleted(id, extras.action == FormAction.COMPLETE)
            }
            null -> Unit
        }
        // A form hands back every field. Only what differs from what it opened with is
        // written, so what arrived while it was open stays.
        extras.opened?.let { was ->
            return edit(
                id, title.takeIf { it != was.title }, minutes.takeIf { it != was.minutes }, due.takeIf { it != was.due },
                priority.takeIf { it != was.priority }, kind.takeIf { it != was.kind }, availableFrom,
                tags.takeIf { it != was.tags }, hours,
                extras.changedFrom(was.extras, list().tasks.find { it.id == id }), waitsFor,
            )
        }
        val sets = hourSets()
        val named = tags?.let(::spelled)
        val waits = waitsFor ?: extras.waitsFor
        return editOne(id) { task, all ->
        val deadline = if (due == null) task.deadlineEpochMillis else parseDue(due, zone)
        // Blank makes it available now.
        val from = availableFrom?.let { parseAvailable(it, zone) ?: minOf(now(), task.earliestStartEpochMillis) }
        val rule = extras.repeat.let {
            if (it == null) reanchored(task.recurrenceJson, task.deadlineEpochMillis, deadline, zone)
            else repeatFor(it, task.recurrenceJson, task.deadlineEpochMillis, deadline, zone)
        }
        val newHours = extras.hours ?: hours
        task.copy(
            earliestStartEpochMillis = from ?: task.earliestStartEpochMillis,
            tags = named ?: task.tags,
            hoursSpec = if (newHours == null) task.hoursSpec else sets.spec(newHours),
            title = title?.let(::cleanTitle) ?: task.title,
            estimatedDurationMillis = minutes?.let(::millisFor) ?: task.estimatedDurationMillis,
            estimateGuessed = task.estimateGuessed && minutes == null,
            deadlineEpochMillis = deadline,
            recurrenceJson = if (availableFrom == null) rule else withLead(rule, parseAvailable(availableFrom, zone), deadline, zone),
            priority = priority?.let(::checkedPriority) ?: task.priority,
            // A newer choice of priority replaces where it was dragged.
            placedAfter = task.placedAfter.takeIf { priority == null || priority == task.priority },
            kind = if (kind == null) task.kind else cleanKind(kind),
            dependenciesJson = if (waits == null) task.dependenciesJson
                else checkedDependencies(task.id, waits, dependencyLinks(all), partLinks(all)),
        ).withExtras(extras).let {
            // A repeat taken off or turned to after-completion takes auto-ignore with it.
            if (extras.repeat == null) it else it.copy(
                dropIfMissed = savedIgnore(
                    extras.dropIfMissed, Recurrence.parse(it.recurrenceJson), task.recurrenceJson, task.dropIfMissed,
                ),
            )
        }
        }
    }

    /** [tags] as the tags already here spell them. */
    private fun spelled(tags: List<String>): List<String> {
        if (tags.isEmpty()) return tags
        val here = list()
        return matchTags(tags, allTags(here.stored, here.tasks.flatMap { it.tags }).map { it.name })
    }

    private fun SyncTask.withExtras(extras: TaskExtras): SyncTask {
        require(extras.minimumBlockMillis == null || extras.minimumBlockMillis > 0) { "Shortest block must be positive" }
        val task = copy(
            wholeBlock = extras.wholeBlock ?: wholeBlock,
            dropIfMissed = extras.dropIfMissed ?: dropIfMissed,
            minimumBlockMillis = extras.minimumBlockMillis ?: minimumBlockMillis,
            pinnedBlocksJson = extras.pins ?: pinnedBlocksJson,
        )
        return extras.details?.let(task::withDetails) ?: task
    }

    /** A copy of [id] as new work; attachments stay with the original. */
    fun duplicate(id: String): SyncTask {
        val copyId = "local:${UUID.randomUUID()}"
        val saved = change { tasks ->
            tasks + duplicated(requireNotNull(tasks.find { it.id == id }) { "No such task" }, copyId)
        }
        return saved.tasks.first { it.id == copyId }
    }

    /** Where the calendar has [id] now, around the phone's events as it last sent them. */
    fun scheduled(id: String, local: WorkHours): List<TimeSpan> {
        val list = list()
        val snapshot = runCatching { PhoneSnapshot.fromJson(File(stateDir, SNAPSHOT_FILE_NAME).readText()) }.getOrNull()
        return scheduledSpans(
            id, list.tasks, snapshotEvents(snapshot), local.including(list.hourSets), Instant.ofEpochMilli(now()), zone,
        )
    }

    /** Same effect as the phone: time spent is kept either way, finishing a repeating
     * task makes the next one, and reopening takes back a next one nobody touched. */
    fun setCompleted(id: String, completed: Boolean): SyncTask {
        // Refused before the timer is touched.
        if (completed) {
            val all = list().tasks
            requireCanFinish(requireNotNull(all.find { it.id == id }) { "No such task" }, now(), all)
        }
        if (completed) stopTimer(id)
        var result: SyncTask? = null
        change { tasks ->
            completedWithRepeat(tasks, id, completed, now(), zone).also { after -> result = after.first { it.id == id } }
        }
        return result!!
    }

    /** Deletes [id] and, unless [below] is false, every subtask under it. */
    fun delete(id: String, below: Boolean = true) {
        var gone = setOf(id)
        change { tasks ->
            require(tasks.any { it.id == id }) { "No such task" }
            if (below) gone = gone + taskTree(tasks).descendants(id)
            tasks.filter { it.id !in gone }
        }
        locked { saveTimers(timersUnlocked() - gone) }
    }

    /** Several at once, in one change: a subtask may go with its parent and be named too. */
    fun deleteAll(ids: List<String>) {
        var gone = emptySet<String>()
        change { tasks ->
            val tree = taskTree(tasks)
            gone = ids.flatMapTo(HashSet()) { tree.descendants(it) + it }
            tasks.filter { it.id !in gone }
        }
        locked { saveTimers(timersUnlocked() - gone) }
    }

    fun logTime(id: String, minutes: Long): SyncTask = editOne(id) { it, _ ->
        it.copy(spentJson = addLogEntry(it.spentJson, "log:${now()}:${UUID.randomUUID().toString().take(8)}", millisFor(minutes)))
    }

    /** Running timers, task id to start; kept on disk so closing the window loses nothing. */
    fun timers(): Map<String, Long> = locked { timersUnlocked() }

    fun startTimer(id: String) {
        require(list().tasks.any { it.id == id }) { "No such task" }
        locked { timersUnlocked().let { if (id !in it) saveTimers(it + (id to now())) } }
    }

    /** Adds the session to the task. The same session counts once however often this
     * runs. A [part], named or "", marks a portion done; [minutes] replaces what the
     * clock says, for a timer left running. */
    fun stopTimer(id: String, part: String? = null, minutes: Long? = null) {
        val started = timers()[id] ?: return
        // 0 throws the session away.
        val elapsed = minutes?.let { if (it == 0L) 0 else millisFor(it) } ?: (now() - started)
        if (elapsed > 0) {
            val entry = "timer:$started"
            // The phone may have rolled a missed repeat on while this ran: the time brings it back.
            locked {
                val state = TaskSyncState.load(stateFile)
                if (wasRolled(state.log, id)) {
                    val at = maxOf(now(), state.log.maxOf { it.at } + 1)
                    state.merge(listOf(sessionOp(state.device, at, id, entry, elapsed, part?.let(::cleanPart)))).save(stateFile)
                }
            }
            change { tasks ->
                tasks.map {
                    if (it.id != id) {
                        it
                    } else {
                        val marks = partMarks(it.partsJson)
                        it.copy(
                            spentJson = addLogEntry(it.spentJson, entry, elapsed),
                            partsJson = if (part == null) it.partsJson else partsJson(marks + (entry to cleanPart(part))),
                        )
                    }
                }
            }
        }
        locked { saveTimers(timersUnlocked() - id) }
    }

    /** A timer whose task is no longer listed could never be stopped by hand. */
    private fun stopRolled() {
        val running = timers()
        if (running.isEmpty()) return
        val log = locked { TaskSyncState.load(stateFile).log }
        running.keys.filter { wasRolled(log, it) }.forEach { stopTimer(it) }
    }

    /** Corrects the session recorded last; 0 takes it back. */
    fun fixLast(id: String, minutes: Long): SyncTask = editOne(id) { it, _ ->
        val last = requireNotNull(lastSession(it.spentJson)) { "No session to fix" }
        require(minutes in 0..MAX_LOG_MILLIS / 60_000) { "Minutes must be 0 to ${MAX_LOG_MILLIS / 60_000}" }
        it.copy(spentJson = logJson(logEntries(it.spentJson) + (last.first to minutes * 60_000)))
    }

    private val timerFile get() = File(stateDir, "timers.json")

    private fun timersUnlocked(): Map<String, Long> = try {
        val json = JSONObject(if (timerFile.isFile) timerFile.readText() else "{}")
        json.keys().asSequence().associateWith { json.getLong(it) }
    } catch (e: JSONException) {
        emptyMap()
    }

    private fun saveTimers(timers: Map<String, Long>) = writeAtomically(timerFile, JSONObject(timers).toString())

    /** [edit] also gets every task, for checks across them. */
    private fun editOne(id: String, edit: (SyncTask, List<SyncTask>) -> SyncTask): SyncTask {
        var result: SyncTask? = null
        val saved = change { tasks ->
            val task = requireNotNull(tasks.find { it.id == id }) { "No such task" }
            val changed = edit(task, tasks).also { result = it }
            tasks.map { if (it.id == id) changed else it }
        }
        // As stored, with what its tags give it.
        return saved.tasks.find { it.id == id } ?: result!!
    }

    private fun change(edit: (List<SyncTask>) -> List<SyncTask>): TaskList = locked {
        val loaded = TaskSyncState.load(stateFile)
        val before = materialize(loaded.log)
        defaultEstimateMillis = setsOf(loaded).defaultEstimate
        val held = before.associateBy { it.id }
        // A priority changed here is the user's, and no tag writes over it.
        val edited = edit(before).map { task -> held[task.id]?.let { ownPriority(it, task) } ?: task }
        val worked = applyTagDefaults(replan(splitSteps(edited)), hourValues(loaded.log).mapValues { it.value.value })
        val after = stamped(before, worked, now())
        val state = loaded.merge(changes(loaded.log, before, after, loaded.device, now()))
        // Reading is not a reason to rewrite the only copy.
        if (state != loaded || !stateFile.exists()) state.save(stateFile)
        TaskList(materialize(state.log), hourSets = setsOf(state),
            stored = hourValues(state.log).mapValues { it.value.value },
            costs = costValues(state.log).mapValues { it.value.value })
    }

    /** A change to the planned costs; only what differs is written. */
    fun changeCosts(changes: Map<String, String>) {
        locked {
            val state = TaskSyncState.load(stateFile)
            val known = costValues(state.log)
            val ops = changes.filter { (key, value) -> (known[key]?.value ?: "") != value }.map { (key, value) ->
                costOp(state.device, maxOf(now(), (known[key]?.at ?: 0) + 1), key, value)
            }
            if (ops.isNotEmpty()) state.merge(ops).save(stateFile)
        }
    }

    /** A change across several tasks, such as a subtask moved or added. */
    fun editTree(edit: (List<SyncTask>) -> List<SyncTask>) {
        change { stamped(it, settled(edit(it)), now()) }
    }

    /** A new task titled [title] as the last subtask of [parentId]. */
    fun addSubtask(parentId: String, title: String) {
        val estimate = hourSets().defaultEstimate
        editTree { tasks ->
            val parent = tasks.find { it.id == parentId } ?: return@editTree tasks
            withSubtask(tasks, parentId, newSubtask(parent, "local:${UUID.randomUUID()}", title, estimate, now()))
        }
    }
    }

    /** A change to the steps, items or whose estimate counts. */
    fun update(id: String, edit: (SyncTask) -> SyncTask): SyncTask {
        editOne(id) { task, _ -> edit(task) }
        return requireNotNull(list().tasks.find { it.id == id }) { "No such task" }
    }

    /** Back to the one plain task [id] was before it was broken down; see [com.lifeops.briefing.unbreak]. */
    fun unbreak(id: String): SyncTask {
        editOne(id) { task, all ->
            val recovered = estimateBeforeBreakdown(TaskSyncState.load(stateFile).log, id)
            unbreak(task, Learning(all).plan(task), recovered)
        }
        return requireNotNull(list().tasks.find { it.id == id }) { "No such task" }
    }

    /** An item is finished: with a timer running its session ends on the item and the
     * next starts; [minutes] says what it took; otherwise it is only ticked. */
    fun finishItem(id: String, item: String, minutes: Long? = null): SyncTask {
        val task = requireNotNull(list().tasks.find { it.id == id }) { "No such task" }
        require(items(task).any { it.id == item }) { "No such item" }
        require(minutes == null || minutes > 0) { "Minutes must be between 1 and 525600" }
        val running = id in timers()
        if (running) {
            stopTimer(id, "#$item", minutes)
            startTimer(id)
        }
        return update(id) {
            val timed = if (running || minutes == null) {
                it
            } else {
                val entry = "log:${now()}:${UUID.randomUUID().toString().take(8)}"
                it.copy(
                    spentJson = addLogEntry(it.spentJson, entry, millisFor(minutes)),
                    partsJson = partsJson(partMarks(it.partsJson) + (entry to "#$item")),
                )
            }
            timed.withItem(item, "done" to true)
        }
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

private fun millisFor(minutes: Long): Long {
    require(minutes in 1..525_600) { "Minutes must be between 1 and 525600" }
    return minutes * 60_000
}

private fun checkedPriority(priority: Int) =
    priority.also { require(it in -1..2) { "Priority is -1 (low), 0 (normal), 1 (high) or 2 (ASAP)" } }

fun parseDue(due: String?, zone: ZoneId = ZoneId.systemDefault()): Long? =
    due?.trim().orEmpty().takeIf { it.isNotEmpty() }?.let { parseDueAt(it).atZone(zone).toInstant().toEpochMilli() }

/** "2027-01-04" (start of that day) or "2027-01-04 18:00"; null when blank. */
fun parseAvailable(text: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
    if (text.isNullOrBlank()) return null
    val at = requireNotNull(RoutineGate.parseTime(text.trim())) { "Available from must look like 2027-01-04 or 2027-01-04 18:00" }
    return at.atZone(zone).toInstant().toEpochMilli()
}

/** A deadline back in the form [parseDue] reads. */
fun dueText(epochMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDateTime().toString().take(16).replace('T', ' ')

/** A local date and time in the form [parseDue] reads. */
fun dueInput(at: LocalDateTime): String = at.toString().take(16).replace('T', ' ')
