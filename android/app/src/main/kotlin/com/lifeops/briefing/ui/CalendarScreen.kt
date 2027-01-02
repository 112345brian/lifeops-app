package com.lifeops.briefing.ui

import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.ownedFits
import com.lifeops.briefing.data.ownedLimits
import com.lifeops.briefing.scheduling.Limit
import java.time.Instant
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.TaskDeletion
import com.lifeops.briefing.calendar.CalEvent
import com.lifeops.briefing.calendar.CopyMarker
import com.lifeops.briefing.calendar.CalFilter
import com.lifeops.briefing.calendar.CalView
import com.lifeops.briefing.calendar.storedStart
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
            tags = saved.getStringSet("hiddenLists", emptySet()).orEmpty().toSet(),
            calendars = saved.getStringSet("hiddenCalendars", emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.toSet(),
            showDone = saved.getBoolean("showDone", true),
        ),
    )
}

private fun save(context: Context, settings: CalendarSettings) = prefs(context).edit()
    .putString("view", settings.view.name)
    .putStringSet("hiddenLists", settings.filter.tags)
    .putStringSet("hiddenCalendars", settings.filter.calendars.map { it.toString() }.toSet())
    .putBoolean("showDone", settings.filter.showDone)
    .apply()

@Composable
fun CalendarScreen(onOpenLimit: (Limit) -> Unit = {}) {
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    val db = remember(context) { LifeOpsDatabase.getInstance(context) }
    val repository = remember(db) { OwnedTaskRepository(db) }
    val rows by db.ownedTaskDao().observeAll().collectAsState(initial = emptyList())
    val hours = rememberPlanningHours()
    var settings by remember { mutableStateOf(loadSettings(context)) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    // Deleting is offered back; the task is off the calendar meanwhile.
    val partsAsk = remember { PartsAsk() }
    val everyTask by rememberUpdatedState(rows)
    val deletion = remember {
        DeleteOffer(snackbar, scope, ask = { ids, go ->
            partsAsk.before(ids, everyTask.map { it.toSync() }, "Delete", go)
        }) { id ->
            try {
                TaskDeletion.delete(context, db, id)
                localTasksChanged(context)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message = e.message ?: "Couldn't delete the task." }
        }
    }
    val tasks = remember(rows, deletion.hidden) { rows.filter { it.id !in deletion.hidden }.map { it.toSync() } }
    // The editor opens over the calendar: a task as it was opened, or a new item at the time picked.
    var editing by rememberSaveable(stateSaver = TaskSaver) { mutableStateOf<OwnedTaskEntity?>(null) }
    var newAt by rememberSaveable(stateSaver = SpanSaver) { mutableStateOf<TimeSpan?>(null) }
    var after by rememberSaveable { mutableStateOf<String?>(null) }
    // A new item with no time picked.
    var adding by rememberSaveable { mutableStateOf(false) }
    // The newest event there was when the form for a new item opened; -1 when none is open.
    var lastEvent by rememberSaveable { mutableStateOf(-1L) }
    var jump by remember { mutableStateOf<CalendarJump?>(null) }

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

    fun markDone(id: String, done: Boolean) {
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
    }
    PartsAskDialog(partsAsk)

    val host = CalendarHost(
        changeTask = { id, edit -> command { repository.change(id, edit) } },
        setDone = { id, done ->
            if (!done) markDone(id, false)
            else partsAsk.before(listOf(id), rows.map { it.toSync() }, "Finish") { markDone(id, true) }
        },
        newItem = {
            lastEvent = if (on) newestEvent(context) else -1L
            editing = null; after = null; newAt = it; adding = it == null
        },
        openTask = { id -> editing = rows.find { it.id == id } },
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
            tag = { event: CalEvent, tags: List<String> ->
                PhoneCalendar.setTags(context, event, tags)
                changed++
                scope.launch { localTasksChanged(context) }
            },
        ).takeIf { on },
        deleteTask = { id -> tasks.find { it.id == id }?.let { deletion.offer(id, deletedWords(it)) } },
        showDeviceCalendar = if (on) null else ({
            ask.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
        }),
    )

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 12.dp)) }
        CalendarBoard(
            tasks, events, hours, calendars, host, settings,
            onSettings = { settings = it; save(context, it) },
            onShown = { from, to -> shown = from to to },
            touch = true,
            jump = jump,
        )
    }
    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    if (editing != null || newAt != null || after != null || adding) {
        val close = {
            // The form may have made an event, which can be far from what is on screen.
            if (lastEvent >= 0) addedSince(context, lastEvent, zone)?.let { jump = it }
            lastEvent = -1L
            editing = null; newAt = null; after = null; adding = false
        }
        val now = Instant.now()
        val lastDeadline = rows.filter { !it.completed }.mapNotNull { it.deadlineEpochMillis }.maxOrNull()
        val busyTime by produceState(emptyList<TimeSpan>(), lastDeadline) {
            value = withContext(Dispatchers.IO) {
                val endOfToday = LocalDate.now().plusDays(1).atStartOfDay(zone).toInstant()
                PhoneCalendar.busy(context, now, maxOf(endOfToday, lastDeadline?.let(Instant::ofEpochMilli) ?: endOfToday))
            }
        }
        val minute = now.epochSecond / 60
        val verdicts by computed(rows, hours, busyTime, minute, initial = emptyMap()) {
            ownedFits(rows, hours, now, zone, busyTime)
        }
        val limits by computed(rows, hours, busyTime, verdicts, initial = emptyMap()) {
            ownedLimits(rows, hours, now, zone, busyTime, verdicts)
        }
        TaskEditorHost(editing, rows, now, verdicts, limits, follows = rows.find { it.id == after }, at = newAt,
            onAddNext = { after = it; editing = null; newAt = null; adding = false },
            onOpenLimit = { close(); onOpenLimit(it) }, onClose = close,
            onDelete = { deletion.offer(it.id, deletedWords(it.toSync())) })
    }
}

/** The highest event id on the device, 0 with no events, -1 when it cannot be read. */
private fun newestEvent(context: Context): Long = runCatching {
    context.contentResolver.query(
        CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events._ID), null, null,
        "${CalendarContract.Events._ID} DESC",
    )?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: -1L
}.getOrDefault(-1L)

/** The event made on this device after [last]; ones synced in meanwhile are not "dirty". */
private fun addedSince(context: Context, last: Long, zone: ZoneId): CalendarJump? = runCatching {
    context.contentResolver.query(
        CalendarContract.Events.CONTENT_URI,
        arrayOf(CalendarContract.Events.DTSTART, CalendarContract.Events.ALL_DAY),
        "${CalendarContract.Events._ID} > ? AND ${CalendarContract.Events.DIRTY} = 1 AND " +
            // Copies of tasks written meanwhile are not what was just added.
            "(${CalendarContract.Events.DESCRIPTION} IS NULL OR ${CalendarContract.Events.DESCRIPTION} NOT LIKE ?)",
        arrayOf(last.toString(), "%${CopyMarker.TAG}%"),
        "${CalendarContract.Events._ID} DESC",
    )?.use {
        if (!it.moveToFirst()) null
        else it.getInt(1).let { allDay -> CalendarJump(storedStart(it.getLong(0), allDay == 1, zone), allDay == 1) }
    }
}.getOrNull()

private val SpanSaver = Saver<TimeSpan?, String>(
    save = { it?.let { span -> "${span.start.toEpochMilli()} ${span.end.toEpochMilli()}" }.orEmpty() },
    restore = { text ->
        text.split(" ").takeIf { it.size == 2 }?.let { (start, end) ->
            TimeSpan(Instant.ofEpochMilli(start.toLong()), Instant.ofEpochMilli(end.toLong()))
        }
    },
)
