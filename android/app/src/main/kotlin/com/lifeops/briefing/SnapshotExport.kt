package com.lifeops.briefing

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kotlin.coroutines.cancellation.CancellationException
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.data.SNAPSHOT_FILE_NAME
import com.lifeops.briefing.data.SnapshotEvent
import com.lifeops.briefing.data.SnapshotRoutine
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.ui.TodayRepository
import java.time.LocalDateTime

/**
 * Writes the desktop app's [PhoneSnapshot] into a folder the user picked in
 * Settings (one that MEGA or another sync app carries to the computer). Off
 * until a folder is chosen.
 */
object SnapshotExport {
    private const val PREFS = "snapshot_export"
    private const val KEY_FOLDER = "folder_uri"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun folder(context: Context): Uri? = prefs(context).getString(KEY_FOLDER, null)?.let(Uri::parse)

    fun setFolder(context: Context, uri: Uri?) {
        prefs(context).edit().apply { if (uri == null) remove(KEY_FOLDER) else putString(KEY_FOLDER, uri.toString()) }.apply()
    }

    /** Never throws: a failed export must not fail or retry the compute tick. */
    suspend fun exportIfConfigured(context: Context) {
        val folder = folder(context) ?: return
        try {
            val today = TodayRepository.load(context)
            // Without a placed widget there is no computed state, and writing an
            // empty one would read as "nothing is due" on the computer.
            if (today.noWidgetPlaced) return
            val db = LifeOpsDatabase.getInstance(context)
            val snapshot = PhoneSnapshot(
                exportedAtEpochMillis = System.currentTimeMillis(),
                briefing = today.briefing,
                nextTasks = today.nextTasks,
                routines = db.routineDao().getAll().map {
                    SnapshotRoutine(it.id, it.title, it.timesPerWindow, it.perDays, it.anchor)
                },
                history = db.historyEventDao().getAll().map { SnapshotEvent(it.domain, it.timestampEpochMillis) },
                rules = RoutineRules.current(context, db, LocalDateTime.now()).forSnapshot(),
            )
            write(context, folder, snapshot.toJson())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("SnapshotExport", "could not write the desktop snapshot", e)
        }
    }

    private fun write(context: Context, folder: Uri, json: String) {
        val resolver = context.contentResolver
        val folderId = DocumentsContract.getTreeDocumentId(folder)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, folderId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        val existing = resolver.query(children, columns, null, null, null)?.use { cursor ->
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) to cursor.getString(1) else null }
                .firstOrNull { it.second == SNAPSHOT_FILE_NAME }?.first
        }
        val target = if (existing != null) {
            DocumentsContract.buildDocumentUriUsingTree(folder, existing)
        } else {
            DocumentsContract.createDocument(
                resolver,
                DocumentsContract.buildDocumentUriUsingTree(folder, folderId),
                "application/json",
                SNAPSHOT_FILE_NAME,
            ) ?: error("could not create $SNAPSHOT_FILE_NAME")
        }
        resolver.openOutputStream(target, "wt")?.use { it.write(json.toByteArray()) }
            ?: error("could not open $SNAPSHOT_FILE_NAME for writing")
    }
}
