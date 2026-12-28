package com.lifeops.briefing

import com.lifeops.briefing.ui.RoutineLog
import com.lifeops.briefing.data.everyRoutine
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
import com.lifeops.briefing.sync.hourOp
import com.lifeops.briefing.sync.hourValues
import com.lifeops.briefing.sync.materialize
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
            return
        }
        try {
            // Tasks from the computer reach widgets and alerts now, not at the next tick.
            syncAndTell(LifeOpsDatabase.getInstance(context), remote, stateFile(context)) {
                localTasksChanged(context)
            }
            PhoneCloud.succeeded(context)
            withContext(Dispatchers.IO) { PushToken.share(context, remote) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TaskSync", "could not sync tasks", e)
            PhoneCloud.failed(context, e)
        }
    }

    /** [tell] is called when the phone's side changed, also when the upload then failed. */
    internal suspend fun syncAndTell(
        db: LifeOpsDatabase,
        remote: OpsRemote,
        stateFile: File,
        now: Long = System.currentTimeMillis(),
        tell: suspend () -> Unit,
    ) {
        var changed = false
        try {
            withContext(Dispatchers.IO) { sync(db, remote, stateFile, now) { changed = true } }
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

    /** True when the sync changed the phone's tasks or routine windows; [onChange] says
     * so as soon as it does, which an upload failing afterwards cannot lose. */
    internal suspend fun sync(
        db: LifeOpsDatabase,
        remote: OpsRemote,
        stateFile: File,
        now: Long = System.currentTimeMillis(),
        onChange: () -> Unit = {},
    ): Boolean = mutex.withLock {
        var changed = false
        val table = tableStamp(db)
        val since = TaskSyncState.load(stateFile).since(remote.id)
        // The network stays outside the transaction.
        val fetched = try {
            if (since == null && !remote.paired()) {
                throw SyncException("Wrong sync key, or the computer has not synced yet")
            }
            remote.fetch(since)
        } catch (e: IOException) {
            record(db, stateFile, now)
            throw e
        }
        // Before the cursor is saved, so a crash fetches them again; applying twice does nothing.
        fetched.routineEdits.sortedBy { it.at }.forEach { edit ->
            // Off ones too: the edit is kept for when it is on again.
            val routine = db.routineDao().everyRoutine().find { it.id == edit.routine } ?: return@forEach
            val constraints = edit.applyTo(routine.constraintsJson) ?: return@forEach
            db.routineDao().upsert(routine.copy(constraintsJson = constraints))
            changed = true
        }
        fetched.completionMoves.sortedBy { it.at }.forEach { move ->
            if (RoutineLog.moveTo(db, move.routine, move.from, move.to)) changed = true
        }
        // In one transaction, so an edit made meanwhile cannot be written over.
        val state = db.withTransaction {
            val dao = db.ownedTaskDao()
            val current = dao.getAll().associateBy { it.id }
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
            val merged = before.merge(mine + myHours).received(remote.id, fetched).copy(table = table)
            // Saved before the table changes, so a delete is never forgotten.
            merged.save(stateFile)
            val tasks = materialize(merged.log)
            tasks.forEach { task ->
                val entity = task.toEntity()
                val old = current[task.id]
                if (old != entity) {
                    if (old == null) dao.insert(entity) else dao.update(entity)
                    changed = true
                }
            }
            val kept = tasks.mapTo(mutableSetOf()) { it.id }
            // Only what a delete names: a half-arrived task stays where it is.
            val deleted = merged.log.filter { it.set == null }.mapTo(mutableSetOf()) { it.id }
            current.keys.filter { it !in kept && it in deleted }.forEach {
                dao.deleteById(it)
                changed = true
            }
            val newHours = hourValues(merged.log).map { (key, it) -> HourSettingEntity(key, it.value, it.at) }
                .filter { it != hours[it.key] }
            if (newHours.isNotEmpty()) {
                hourDao.put(newHours)
                if (newHours.any { it.value != hours[it.key]?.value }) changed = true
            }
            merged.copy(base = tasks)
        }
        state.save(stateFile)
        if (changed) onChange()
        val unsent = state.unsent(remote.id)
        if (unsent.isNotEmpty()) {
            remote.create(unsent)
            state.sent(remote.id, unsent).save(stateFile)
        }
        changed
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
    id, title, estimatedDurationMillis, completedDurationMillis, earliestStartEpochMillis, deadlineEpochMillis,
    priority, completed, splittable, minimumBlockMillis, dependenciesJson, pinnedBlocksJson, recurrenceJson,
    sourceProvider, sourceId, sourceJson, spentJson, partsJson, kind, estimateGuessed, shape, itemsJson, claudeMillis, claudeWhy, sheet,
    listName, hoursSpec, wholeBlock, dropIfMissed, notes, location, colour, bufferBeforeMinutes, bufferAfterMinutes,
)

internal fun SyncTask.toEntity() = OwnedTaskEntity(
    id, title, estimatedDurationMillis, completedDurationMillis, earliestStartEpochMillis, deadlineEpochMillis,
    priority, completed, splittable, minimumBlockMillis, dependenciesJson, pinnedBlocksJson, recurrenceJson,
    sourceProvider, sourceId, sourceJson, spentJson, partsJson, kind, estimateGuessed, shape, itemsJson, claudeMillis, claudeWhy, sheet,
    listName, hoursSpec, wholeBlock, dropIfMissed, notes, location, colour, bufferBeforeMinutes, bufferAfterMinutes,
)
