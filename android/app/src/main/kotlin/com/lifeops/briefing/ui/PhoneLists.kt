package com.lifeops.briefing.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.applyList
import com.lifeops.briefing.data.toSync
import com.lifeops.briefing.lists.ListAction
import com.lifeops.briefing.lists.ListInfo
import com.lifeops.briefing.lists.taskLists
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.sync.SyncTask
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Outlives the lists window, which carries out a delete as it closes. */
private val listScope = MainScope()

private fun runList(context: Context, action: ListAction) {
    listScope.launch {
        try {
            if (applyList(context, LifeOpsDatabase.getInstance(context), action)) localTasksChanged(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, e.message ?: "Couldn't save the list.", Toast.LENGTH_LONG).show()
        }
    }
}

internal class PhoneLists(
    val lists: List<ListInfo>,
    private val tasks: List<SyncTask>,
    private val stored: Map<String, String>,
    private val context: Context,
) {
    @Composable
    fun Dialog(onChange: (ListAction) -> Unit, onDismiss: () -> Unit) =
        ListsDialog(lists, tasks, hourSets(stored), { onChange(it); runList(context, it) }, onDismiss)
}

@Composable
internal fun rememberPhoneLists(): PhoneLists {
    val context = LocalContext.current.applicationContext
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    // Null until read, so that nothing is recorded from half of the data.
    val tasks by remember(db) { db.ownedTaskDao().observeAll().map { rows -> rows.map { it.toSync() } } }
        .collectAsState(initial = null)
    val stored by remember(db) { db.hourSettingDao().observeAll().map { rows -> rows.associate { it.key to it.value } } }
        .collectAsState(initial = null)
    val lists = taskLists(stored.orEmpty(), tasks.orEmpty().map { it.listName })
    LaunchedEffect(lists, stored == null, tasks == null) {
        if (stored != null && tasks != null) runList(context, ListAction.Record)
    }
    return PhoneLists(lists, tasks.orEmpty(), stored.orEmpty(), context)
}
