package com.lifeops.briefing

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import androidx.room.withTransaction
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.sync.SyncFolder
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.isOpsFile
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.sync.parseOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

/**
 * Two-way sync of phone-local tasks through the desktop sync folder. It compares
 * the table with what the last sync left there, so every writer of owned_tasks
 * is covered without calling anything.
 */
object TaskSync {
    private val mutex = Mutex()

    /** Never throws: a failed sync is retried the next time. */
    suspend fun syncIfConfigured(context: Context) {
        val tree = SnapshotExport.folder(context) ?: return
        try {
            withContext(Dispatchers.IO) {
                // Not backed up: a restored copy would disagree with the restored table.
                sync(
                    LifeOpsDatabase.getInstance(context),
                    TreeFolder(context, tree),
                    File(context.noBackupFilesDir, "task-sync.jsonl"),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TaskSync", "could not sync tasks", e)
        }
    }

    internal suspend fun sync(
        db: LifeOpsDatabase,
        folder: SyncFolder,
        stateFile: File,
        now: Long = System.currentTimeMillis(),
    ) = mutex.withLock {
        val pulled = folder.read().values.flatMap(::parseOps)
        // In one transaction, so an edit made meanwhile cannot be written over.
        val state = db.withTransaction {
            val dao = db.ownedTaskDao()
            val current = dao.getAll().associateBy { it.id }
            val before = TaskSyncState.load(stateFile)
            // With nothing remembered, the folder says what is already known.
            val seen = if (before.log.isEmpty()) before.merge(pulled).log else before.log
            val mine = changes(seen, before.base, current.values.map { it.toSync() }, before.device, now)
            val merged = before.merge(mine).merge(pulled)
            // Saved before the table changes, so a delete is never forgotten.
            merged.save(stateFile)
            val tasks = materialize(merged.log)
            tasks.forEach { task ->
                val entity = task.toEntity()
                val old = current[task.id]
                if (old == null) dao.insert(entity) else if (old != entity) dao.update(entity)
            }
            val kept = tasks.mapTo(mutableSetOf()) { it.id }
            // Only what a delete names: a half-arrived task stays where it is.
            val deleted = merged.log.filter { it.set == null }.mapTo(mutableSetOf()) { it.id }
            current.keys.filter { it !in kept && it in deleted }.forEach { dao.deleteById(it) }
            merged.copy(base = tasks)
        }
        state.save(stateFile)
        state.publish(folder)
    }
}

internal fun OwnedTaskEntity.toSync() = SyncTask(
    id, title, estimatedDurationMillis, completedDurationMillis, earliestStartEpochMillis, deadlineEpochMillis,
    priority, completed, splittable, minimumBlockMillis, dependenciesJson, pinnedBlocksJson, recurrenceJson,
    sourceProvider, sourceId, sourceJson,
)

internal fun SyncTask.toEntity() = OwnedTaskEntity(
    id, title, estimatedDurationMillis, completedDurationMillis, earliestStartEpochMillis, deadlineEpochMillis,
    priority, completed, splittable, minimumBlockMillis, dependenciesJson, pinnedBlocksJson, recurrenceJson,
    sourceProvider, sourceId, sourceJson,
)

/** A folder picked through the system picker. */
private class TreeFolder(private val context: Context, private val tree: Uri) : SyncFolder {
    private val resolver = context.contentResolver

    private fun documents(): Map<String, Uri> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        val cursor = resolver.query(children, columns, null, null, null) ?: error("cannot list the sync folder")
        return cursor.use {
            buildMap {
                while (it.moveToNext()) {
                    val name = it.getString(1) ?: continue
                    if (isOpsFile(name)) put(name, DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)))
                }
            }
        }
    }

    override fun read(): Map<String, String> = documents().mapNotNull { (name, uri) ->
        // One unreadable file (still downloading) must not stop the others.
        runCatching { resolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }
            .getOrNull()?.let { name to it }
    }.toMap()

    override fun write(name: String, content: String) {
        val target = documents()[name] ?: DocumentsContract.createDocument(
            resolver,
            DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
            // A JSON type would make the provider add a second extension.
            "application/octet-stream",
            name,
        ) ?: error("could not create $name")
        resolver.openOutputStream(target, "wt")?.use { it.write(content.toByteArray()) }
            ?: error("could not open $name for writing")
    }
}
