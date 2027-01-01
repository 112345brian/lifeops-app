package com.lifeops.briefing.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.TaskDeletion
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.planningHours
import com.lifeops.briefing.toSync
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * "Added · Thu 3:00 PM" after a new task: a snackbar with Undo in the app, a toast
 * from the add form that opens over other apps.
 */

/** Outlives the form, which closes as soon as the task is saved. */
private val noticeScope = MainScope()

private val addedSnackbar = SnackbarHostState()

private class AddedVisuals(override val message: String, val taskId: String) : SnackbarVisuals {
    override val actionLabel = "Undo"
    override val duration = SnackbarDuration.Long
    override val withDismissAction = false
}

/** [start] is where the schedule put the task, if anywhere. */
internal fun addedText(start: Instant?, now: Instant, zone: ZoneId): String {
    if (start == null) return "Added"
    val day = start.atZone(zone).toLocalDate()
    // A weekday alone is only clear within the coming week.
    val near = ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), day) in 0..6
    val pattern = if (near) "EEE h:mm a" else "EEE MMM d, h:mm a"
    return "Added · " + DateTimeFormatter.ofPattern(pattern, Locale.US).format(start.atZone(zone))
}

private suspend fun addedWords(context: Context, id: String): String = withContext(Dispatchers.IO) {
    val now = Instant.now()
    val zone = ZoneId.systemDefault()
    val start = try {
        val events = if (PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)) {
            PhoneCalendar.occurrences(context, now.minusSeconds(86_400), now.plusSeconds(120 * 86_400L), zone)
        } else {
            emptyList()
        }
        val all = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll().map { it.toSync() }
        scheduledSpans(id, all, events, planningHours(context), now, zone).firstOrNull()?.start
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // The task is saved; only its time is unknown.
        null
    }
    addedText(start, now, zone)
}

/** Shown by [AddedBar]. */
internal fun announceAdded(context: Context, id: String) {
    val app = context.applicationContext
    noticeScope.launch {
        val words = addedWords(app, id)
        addedSnackbar.currentSnackbarData?.dismiss()
        if (addedSnackbar.showSnackbar(AddedVisuals(words, id)) != SnackbarResult.ActionPerformed) return@launch
        try {
            TaskDeletion.delete(app, LifeOpsDatabase.getInstance(app), id)
            localTasksChanged(app)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Toast.makeText(app, e.message ?: "Couldn't undo.", Toast.LENGTH_LONG).show()
        }
    }
}

internal fun toastAdded(context: Context, id: String) {
    val app = context.applicationContext
    noticeScope.launch { Toast.makeText(app, addedWords(app, id), Toast.LENGTH_LONG).show() }
}

/** The app's place for the notice; a tap on it opens the task. */
@Composable
internal fun AddedBar() {
    val context = LocalContext.current
    SnackbarHost(addedSnackbar) { data ->
        Snackbar(data, Modifier.clickable {
            val id = (data.visuals as? AddedVisuals)?.taskId ?: return@clickable
            data.dismiss()
            context.startActivity(openTaskIntent(context, id))
        })
    }
}
