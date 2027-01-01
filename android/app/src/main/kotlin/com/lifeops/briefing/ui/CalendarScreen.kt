package com.lifeops.briefing.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.TaskDeletion
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CalFilter
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.calendar.locked as lockedTo
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.toSync
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How far ahead events are read, so tasks are planned around them. */
private const val PLANNING_DAYS = 120L

private fun prefs(context: Context) = context.getSharedPreferences("calendar_tab", Context.MODE_PRIVATE)

private fun loadSettings(context: Context): CalendarSettings {
    val saved = prefs(context)
    return CalendarSettings(
        CalView.entries.firstOrNull { it.name == saved.getString("view", null) } ?: CalView.THREE_DAYS,
        CalFilter(
            lists = saved.getStringSet("hiddenLists", emptySet()).orEmpty().toSet(),
            calendars = saved.getStringSet("hiddenCalendars", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
            showDone = saved.getBoolean("showDone", true),
        ),
    )
}

private fun save(context: Context, settings: CalendarSettings) = prefs(context).edit()
    .putString("view", settings.view.name)
    .putStringSet("hiddenLists", settings.filter.lists)
    .putStringSet("hiddenCalendars", settings.filter.calendars.map { it.toString() }.toSet())
    .putBoolean("showDone", settings.filter.showDone)
    .apply()

@Composable
fun CalendarScreen(onOpenTask: (String) -> Unit) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val repository = remember(db) { OwnedTaskRepository(db) }
    val rows by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
    val tasks = remember(rows) { rows.map { it.toSync() } }
    val hours = rememberPlanningHours()
    var settings by remember { mutableStateOf(loadSettings(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var on by remember { mutableStateOf(PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)) }
    var changed by remember { mutableStateOf(0) }
    var shown by remember { mutableStateOf(LocalDate.now() to LocalDate.now()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (PhoneCalendar.hasPermission(context)) PhoneCalendar.setOn(context, true)
        on = PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)
        changed++
    }
    DisposableEffect(on) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { changed++ }
        }
        if (on) context.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    val read by produceState(emptyList<CalEvent>() to emptyList<com.lifeops.briefing.calendar.CalCalendar>(), shown, on, changed) {
        value = withContext(Dispatchers.IO) {
            val today = LocalDate.now()
            val from = minOf(shown.first, today)
            val to = maxOf(shown.second.plusDays(1), today.plusDays(PLANNING_DAYS))
            PhoneCalendar.occurrences(context, from.atStartOfDay(zone).toInstant(), to.atStartOfDay(zone).toInstant(), zone) to
                PhoneCalendar.counted(context)
        }
    }
    val (events, calendars) = read

    fun command(block: suspend () -> Unit) {
        scope.launch {
            try { block(); message = null; localTasksChanged(context) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "Couldn't save the task." }
        }
    }

    fun deviceWrite(block: () -> Boolean) {
        val permitted = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!permitted) {
            // Asked for at the first change; the change is then made again by the user.
            ask.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
            return
        }
        scope.launch {
            val saved = withContext(Dispatchers.IO) { block() }
            message = if (saved) null else "Couldn't change the calendar."
            changed++
        }
    }

    val host = CalendarHost(
        changeTask = { id, edit -> command { repository.change(id, edit) } },
        setDone = { id, done ->
            command {
                TaskCompletion.set(context, db, id, done)
                val title = tasks.find { it.id == id }?.title
                if (done && title != null) scope.launch {
                    snackbar.offerUndo(title) {
                        TaskCompletion.set(context, db, id, false)
                        localTasksChanged(context)
                    }
                }
            }
        },
        addTask = { title, minutes, locked ->
            command {
                val task = repository.create(title, minutes * 60_000, System.currentTimeMillis())
                if (locked != null) repository.change(task.id) { lockedTo(it, locked) }
            }
        },
        openTask = onOpenTask,
        openEvent = { event ->
            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, PhoneCalendar.viewUri(event))) }
                .onFailure { message = "No app to open the event." }
        },
        events = EventWrites(
            calendars,
            move = { event: CalEvent, to: TimeSpan -> deviceWrite { PhoneCalendar.move(context, event, to) } },
            add = { calendarId, event -> deviceWrite { PhoneCalendar.add(context, calendarId, event) } },
            travel = { event, before, after ->
                PhoneCalendar.setTravel(context, event, before, after)
                changed++
                scope.launch { localTasksChanged(context) }
            },
            delete = { event: CalEvent -> deviceWrite { PhoneCalendar.delete(context, event) } },
        ).takeIf { on },
        deleteTask = { id ->
            command {
                TaskDeletion.delete(context, db, id)
            }
        },
    )

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 12.dp)) }
        if (!on) TextButton(onClick = {
            ask.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
        }) { Text("Show phone calendar") }
        CalendarBoard(
            tasks, events, hours, calendars, host, settings,
            onSettings = { settings = it; save(context, it) },
            onShown = { from, to -> shown = from to to },
            touch = true,
        )
    }
    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}
