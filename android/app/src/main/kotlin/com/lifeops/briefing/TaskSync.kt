package com.lifeops.briefing

import com.lifeops.briefing.daily.NewsFile
import com.lifeops.briefing.board.BoardStore
import com.lifeops.briefing.daily.syncNews
import com.lifeops.briefing.sync.HourValue
import com.lifeops.briefing.sync.boardsValue
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.sync.costOp
import com.lifeops.briefing.sync.costValues
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.routines.RoutineLog
import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import com.lifeops.briefing.data.HourSettingEntity
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.sync.OpsRemote
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.estimateBeforeBreakdown as estimateInLog
import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.Fetched
import com.lifeops.briefing.sync.shareOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/**
 * Two-way sync of phone-local tasks with the computer, through Firestore. It
 * compares the table with what the last sync left there, so every writer of
 * owned_tasks is covered without calling anything.
 */
object TaskSync {
    private val mutex = Mutex()

    // Not backed up: a restored copy would disagree with the restored table.
    private fun stateFile(context: Context) = File(context.noBackupFilesDir, "task-sync.jsonl")

    /** Never throws: a failed sync is shown in Settings and retried the next time. */
    suspend fun syncIfConfigured(context: Context) {
        val remote = PhoneCloud.remote(context)
        if (remote == null) {
            // Sync switched off keeps its memory, so later edits are stamped when made.
            recordQuietly(context)
            carryRoutines(context)
            return
        }
        try {
            val boards: (HourValue) -> Boolean = { BoardStore.takeSynced(context, it.value, it.at) }
            // Tasks from the computer reach widgets and alerts now, not at the next tick.
            syncAndTell(LifeOpsDatabase.getInstance(context), remote, stateFile(context),
                costs = PhoneCosts.file(context), events = EventInbox(context), news = DailyBriefingStore.news(context),
                boards = boards) {
                localTasksChanged(context)
            }
            // Only after a pull: before it, the computer's routine tasks are not known here.
            carryRoutines(context)
            PhoneCloud.succeeded(context)
            withContext(Dispatchers.IO) { PushToken.share(context, remote) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TaskSync", "could not sync tasks", e)
            PhoneCloud.failed(context, e)
        }
    }

    /** Never throws: tried again at the next sync. */
    private suspend fun carryRoutines(context: Context) {
        try {
            val changed = withContext(Dispatchers.IO) {
                mutex.withLock { RoutineCarryOver.run(context, LifeOpsDatabase.getInstance(context), stateFile(context)) }
            }
            if (changed) localTasksChanged(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TaskSync", "could not carry routines over", e)
        }
    }

    /** [tell] is called when the phone's side changed, also when the upload then failed. */
    internal suspend fun syncAndTell(
        db: LifeOpsDatabase,
        remote: OpsRemote,
        stateFile: File,
        now: Long = System.currentTimeMillis(),
        costs: CostFile? = null,
        events: EventInbox? = null,
        news: NewsFile? = null,
        boards: ((HourValue) -> Boolean)? = null,
        tell: suspend () -> Unit,
    ) {
        var changed = false
        try {
            withContext(Dispatchers.IO) { sync(db, remote, stateFile, now, { changed = true }, costs, events, news, boards) }
        } finally {
            if (changed) tell()
        }
    }

    /** Ids of tasks deleted here or on another device, which nothing should bring back. */
    suspend fun deletedIds(context: Context, db: LifeOpsDatabase): Set<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = stateFile(context)
            if (!file.exists()) return@withLock emptySet()
            record(db, file, System.currentTimeMillis())
            TaskSyncState.load(file).log.filter { it.set == null }.mapTo(mutableSetOf()) { it.id }
        }
    }

    /** For a breakdown that did not note the estimate it replaced. */
    suspend fun estimateBeforeBreakdown(context: Context, id: String): Long? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val file = stateFile(context)
            if (file.exists()) estimateInLog(TaskSyncState.load(file).log, id) else null
        }
    }

    private suspend fun recordQuietly(context: Context) {
        try {
            withContext(Dispatchers.IO) {
                val file = stateFile(context)
                if (file.exists()) {
                    mutex.withLock { record(LifeOpsDatabase.getInstance(context), file, System.currentTimeMillis()) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TaskSync", "could not note local changes", e)
        }
    }

    /** True when the sync changed the phone's tasks; [onChange] says
     * so as soon as it does, which an upload failing afterwards cannot lose. */
    internal suspend fun sync(
        db: LifeOpsDatabase,
        remote: OpsRemote,
        stateFile: File,
        now: Long = System.currentTimeMillis(),
        onChange: () -> Unit = {},
        costs: CostFile? = null,
        events: EventInbox? = null,
        news: NewsFile? = null,
        boards: ((HourValue) -> Boolean)? = null,
    ): Boolean = mutex.withLock {
        var changed = false
        val table = tableStamp(db)
        val stored = TaskSyncState.load(stateFile)
        val since = stored.since(remote.id)
        var state: TaskSyncState? = null
        // The network stays outside the transaction.
        try {
            if (since == null && !remote.paired()) {
                throw SyncException("Wrong sync key, or the computer has not synced yet")
            }
            shareOps(remote, since, take = { fetched ->
                val merged = apply(db, remote.id, fetched, stateFile, table, now, costs, events, news, boards) { changed = true }
                state = merged
                if (changed) onChange()
                merged.unsent(remote.id)
            }, sent = { ops -> state!!.sent(remote.id, ops).save(stateFile) }, reread = stored.reread)
        } catch (e: IOException) {
            // What changed here meanwhile is stamped now; after a merge there is nothing left to note.
            record(db, stateFile, now)
            throw e
        }
        changed
    }

    /** Takes [fetched] into the table and the state file; [changed] is called for any difference. */
    private suspend fun apply(
        db: LifeOpsDatabase, remoteId: String, fetched: Fetched, stateFile: File, table: Int, now: Long,
        costs: CostFile?, events: EventInbox?, news: NewsFile?, boards: ((HourValue) -> Boolean)?, changed: () -> Unit,
    ): TaskSyncState {
        // Before the cursor is saved, so a crash fetches them again; applying twice does nothing.
        // Called with nothing new too, so that waiting requests are tried again.
        if (events?.take(fetched.eventRequests) == true) changed()
        // One that finds nothing may be for a routine not carried over yet: tried again then.
        val missed = fetched.completionMoves.sortedBy { it.at }.filterNot { move ->
            RoutineLog.moveTo(db, move.routine, move.from, move.to).also { if (it) changed() }
        }
        // Applied to the routines' tasks once this pull is in them (see carryRoutines).
        RoutineCarryOver.queue(stateFile, fetched.routineDefs, fetched.routineEdits, missed)
        // In one transaction, so an edit made meanwhile cannot be written over.
        val state = db.withTransaction {
            val repository = OwnedTaskRepository(db)
            val current = db.ownedTaskDao().getAll().associateBy { it.id }
            val before = TaskSyncState.load(stateFile).against(table)
            // With nothing remembered, the other side says what is already known.
            val seen = if (before.log.isEmpty()) before.merge(fetched.ops).log else before.log
            val mine = changes(seen, before.base, current.values.map { it.toSync() }, before.device, now)
            // Scheduling hours carry their own change times, so they need no base.
            val hourDao = db.hourSettingDao()
            val hours = hourDao.getAll().associateBy { it.key }
            val theirs = hourValues(before.log + fetched.ops)
            val myHours = hours.values.filter { row -> theirs[row.key].let { it == null || row.changedAt > it.at } }
                .map { hourOp(before.device, it.changedAt, it.key, it.value) }
            // Planned costs too.
            val theirCosts = costValues(before.log + fetched.ops)
            val myCosts = costs?.load().orEmpty()
                .filter { (key, it) -> theirCosts[key].let { there -> there == null || it.at > there.at } }
                .map { (key, it) -> costOp(before.device, it.at, key, it.value) }
            // News settings, which carry their own times as well.
            var myNews = emptyList<TaskOp>()
            news?.update { settings ->
                val synced = syncNews(settings, before.log + fetched.ops, before.device)
                myNews = synced.ops
                if (synced.settings != settings) changed()
                synced.settings
            }
            val merged = before.merge(mine + myHours + myCosts + myNews).received(remoteId, fetched).copy(table = table)
            // Saved before the table changes, so a delete is never forgotten.
            merged.save(stateFile)
            val tasks = materialize(merged.log)
            // The computer's widgets.yaml, when it has one.
            boardsValue(merged.log)?.let { if (boards?.invoke(it) == true) changed() }
            tasks.forEach { task ->
                val entity = task.toEntity()
                val old = current[task.id]
                if (old != entity) {
                    if (old == null) repository.insert(entity) else repository.save(entity)
                    changed()
                }
            }
            val kept = tasks.mapTo(mutableSetOf()) { it.id }
            // Only what a delete names: a half-arrived task stays where it is.
            val deleted = merged.log.filter { it.set == null }.mapTo(mutableSetOf()) { it.id }
            current.keys.filter { it !in kept && it in deleted }.forEach {
                repository.delete(it)
                changed()
            }
            val newHours = hourValues(merged.log).map { (key, it) -> HourSettingEntity(key, it.value, it.at) }
                .filter { it != hours[it.key] }
            if (newHours.isNotEmpty()) {
                hourDao.put(newHours)
                if (newHours.any { it.value != hours[it.key]?.value }) changed()
                // A tag's settings that arrived reach the tasks here at once.
                if (newHours.any { it.key.startsWith("tag") }) repository.applyLearned()
            }
            // A list that arrived from elsewhere becomes subtasks.
            if (tasks.any { it.shape == STEPS }) repository.applyLearned()
            if (costs != null && costs.take(costValues(merged.log))) {
                PhoneCosts.changed()
                changed()
            }
            merged.copy(base = tasks)
        }
        state.save(stateFile)
        return state
    }

    /**
     * A number kept in the database file. One that was lost and made again has
     * none, and then gets another.
     */
    private fun tableStamp(db: LifeOpsDatabase): Int {
        val file = db.openHelper.writableDatabase
        fun read() = file.query("PRAGMA application_id").use { if (it.moveToFirst()) it.getInt(0) else 0 }
        read().takeIf { it != 0 }?.let { return it }
        file.execSQL("PRAGMA application_id = ${Random.nextInt(1, Int.MAX_VALUE)}")
        return read()
    }

    /** Tasks missing from another database than the one remembered were lost, not deleted. */
    private fun TaskSyncState.against(stamp: Int) =
        if (table != null && table != stamp) copy(base = emptyList()) else this

    /**
     * Stamps what changed here while offline with the time it was noticed, not
     * the time it is eventually sent. Before the first sync there is nothing to
     * compare with.
     */
    private suspend fun record(db: LifeOpsDatabase, stateFile: File, now: Long) {
        if (!stateFile.exists()) return
        val table = tableStamp(db)
        db.withTransaction {
            val before = TaskSyncState.load(stateFile).against(table)
            if (before.log.isEmpty()) return@withTransaction
            val current = db.ownedTaskDao().getAll().map { it.toSync() }
            val mine = changes(before.log, before.base, current, before.device, now)
            if (mine.isNotEmpty()) before.merge(mine).copy(base = current, table = table).save(stateFile)
        }
    }
}

internal fun OwnedTaskEntity.toSync() = SyncTask(
    id = id,
    title = title,
    estimatedDurationMillis = estimatedDurationMillis,
    completedDurationMillis = completedDurationMillis,
    earliestStartEpochMillis = earliestStartEpochMillis,
    deadlineEpochMillis = deadlineEpochMillis,
    priority = priority,
    completed = completed,
    splittable = splittable,
    minimumBlockMillis = minimumBlockMillis,
    dependenciesJson = dependenciesJson,
    pinnedBlocksJson = pinnedBlocksJson,
    recurrenceJson = recurrenceJson,
    sourceProvider = sourceProvider,
    sourceId = sourceId,
    sourceJson = sourceJson,
    spentJson = spentJson,
    partsJson = partsJson,
    kind = kind,
    estimateGuessed = estimateGuessed,
    shape = shape,
    itemsJson = itemsJson,
    claudeMillis = claudeMillis,
    claudeWhy = claudeWhy,
    sheet = sheet,
    tags = tags,
    prioritySource = prioritySource,
    hoursSpec = hoursSpec,
    wholeBlock = wholeBlock,
    dropIfMissed = dropIfMissed,
    notes = notes,
    location = location,
    colour = colour,
    bufferBeforeMinutes = bufferBeforeMinutes,
    bufferAfterMinutes = bufferAfterMinutes,
    placedAfter = placedAfter,
    freshEachRepeat = freshEachRepeat,
    syncCalendar = syncCalendar,
    partOrderJson = partOrderJson,
    parentId = parentId,
    partsInOrder = partsInOrder,
    noOwnWork = noOwnWork,
    waitingOn = waitingOn,
    checkAgainEpochMillis = checkAgainEpochMillis,
    createdAtEpochMillis = createdAtEpochMillis,
    completedAtEpochMillis = completedAtEpochMillis,
    remindersJson = remindersJson,
    assessment = assessment,
    daysJson = daysJson,
    routineJson = routineJson,
)

internal fun SyncTask.toEntity() = OwnedTaskEntity(
    id = id,
    title = title,
    estimatedDurationMillis = estimatedDurationMillis,
    completedDurationMillis = completedDurationMillis,
    earliestStartEpochMillis = earliestStartEpochMillis,
    deadlineEpochMillis = deadlineEpochMillis,
    priority = priority,
    completed = completed,
    splittable = splittable,
    minimumBlockMillis = minimumBlockMillis,
    dependenciesJson = dependenciesJson,
    pinnedBlocksJson = pinnedBlocksJson,
    recurrenceJson = recurrenceJson,
    sourceProvider = sourceProvider,
    sourceId = sourceId,
    sourceJson = sourceJson,
    spentJson = spentJson,
    partsJson = partsJson,
    kind = kind,
    estimateGuessed = estimateGuessed,
    shape = shape,
    itemsJson = itemsJson,
    claudeMillis = claudeMillis,
    claudeWhy = claudeWhy,
    sheet = sheet,
    tags = tags,
    prioritySource = prioritySource,
    hoursSpec = hoursSpec,
    wholeBlock = wholeBlock,
    dropIfMissed = dropIfMissed,
    notes = notes,
    location = location,
    colour = colour,
    bufferBeforeMinutes = bufferBeforeMinutes,
    bufferAfterMinutes = bufferAfterMinutes,
    placedAfter = placedAfter,
    freshEachRepeat = freshEachRepeat,
    syncCalendar = syncCalendar,
    partOrderJson = partOrderJson,
    parentId = parentId,
    partsInOrder = partsInOrder,
    noOwnWork = noOwnWork,
    waitingOn = waitingOn,
    checkAgainEpochMillis = checkAgainEpochMillis,
    createdAtEpochMillis = createdAtEpochMillis,
    completedAtEpochMillis = completedAtEpochMillis,
    remindersJson = remindersJson,
    assessment = assessment,
    daysJson = daysJson,
    routineJson = routineJson,
)
