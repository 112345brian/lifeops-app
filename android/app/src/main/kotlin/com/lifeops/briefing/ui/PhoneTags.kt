package com.lifeops.briefing.ui

import androidx.compose.runtime.CompositionLocalProvider
import com.lifeops.briefing.data.setHourSettings
import com.lifeops.briefing.pins.tagShown
import com.lifeops.briefing.pins.showTag
import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.applyTag
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.scheduling.hourSets
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tags.TagAction
import com.lifeops.briefing.tags.TagInfo
import com.lifeops.briefing.tags.allTags
import com.lifeops.briefing.toSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Outlives the tags window, which carries out a delete as it closes. */
private val tagScope = MainScope()

private fun runTag(context: Context, action: TagAction) {
    tagScope.launch {
        try {
            if (applyTag(context, LifeOpsDatabase.getInstance(context), action)) localTasksChanged(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, e.message ?: "Couldn't save the tag.", Toast.LENGTH_LONG).show()
        }
    }
}

private fun setShown(context: Context, name: String, shown: Boolean) {
    tagScope.launch {
        try {
            LifeOpsDatabase.getInstance(context).setHourSettings(showTag(name, shown))
            localTasksChanged(context)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(context, e.message ?: "Couldn't save the tag.", Toast.LENGTH_LONG).show()
        }
    }
}

internal class PhoneTags(
    val tags: List<TagInfo>,
    private val tasks: List<SyncTask>,
    private val stored: Map<String, String>,
    private val context: Context,
) {
    @Composable
    fun Dialog(onChange: (TagAction) -> Unit, onDismiss: () -> Unit) {
        val showing = TagShowing({ tagShown(stored, it) }) { name, shown -> setShown(context, name, shown) }
        CompositionLocalProvider(LocalTagShowing provides showing) {
            TagsDialog(tags, tasks, hourSets(stored), { onChange(it); runTag(context, it) }, onDismiss)
        }
    }
}

@Composable
internal fun rememberPhoneTags(): PhoneTags {
    val context = LocalContext.current.applicationContext
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    // Null until read, so that nothing is recorded from half of the data.
    val tasks by remember(db) { db.ownedTaskDao().observeAll().map { rows -> rows.map { it.toSync() } } }
        .collectAsState(initial = null)
    val stored by remember(db) { db.hourSettingDao().observeAll().map { rows -> rows.associate { it.key to it.value } } }
        .collectAsState(initial = null)
    val tags = allTags(stored.orEmpty(), tasks.orEmpty().flatMap { it.tags })
    LaunchedEffect(tags, stored == null, tasks == null) {
        if (stored != null && tasks != null) runTag(context, TagAction.Record)
    }
    return PhoneTags(tags, tasks.orEmpty(), stored.orEmpty(), context)
}
