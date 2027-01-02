package com.lifeops.briefing.ui

import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.RoutineSwitch
import kotlinx.coroutines.withContext
import android.content.Context
import kotlinx.coroutines.Dispatchers
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.Alignment
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.RoutineRemoval
import com.lifeops.briefing.RoutineStatus
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.RoutineDefaults
import com.lifeops.briefing.data.RoutineEntity
import com.lifeops.briefing.data.cadenceLabel
import com.lifeops.briefing.data.offIds
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.status
import com.lifeops.briefing.pastDayName
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import com.lifeops.briefing.routines.RoutineView
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.routines.windowTime

/**
 * Human-readable cadence phrasing for a [RoutineEntity], replacing the old
 * "1x / 7d · since_last" raw-parameter dump. Written as a plain top-level
 * function (no Compose dependency) so it's independently unit-testable --
 * see `RoutineCadenceLabelTest.kt`.
 *
 * The two [RoutineEntity.anchor] models genuinely mean different things (see
 * [com.lifeops.briefing.Anchor]'s own kdoc), so they get different phrasing
 * rather than a single templated string:
 * - anchor=window is a quota ("N times in a rolling period") -- "4x a week"
 *   reads as a target.
 * - anchor=since_last is a cooldown ("due again N days after the last time")
 *   -- [RoutineEntity.timesPerWindow] isn't even consulted by [status] for
 *   this anchor (see `Routine.kt`'s `status()`), so surfacing it here would
 *   describe a number the due-check doesn't actually use. "Every N days"
 *   describes the real rule instead.
 */
fun RoutineEntity.cadenceLabel(): String = cadenceLabel(anchor, timesPerWindow, perDays)

/** List of every persisted [RoutineEntity] -- the "Recurring" tab. Tap one
 * to open [RoutineEditScreen]; the FAB starts a new one. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutineListScreen(onOpenRoutine: (String) -> Unit, onNewRoutine: () -> Unit, onOpenHistory: () -> Unit,
    modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var routines by remember { mutableStateOf(emptyList<RoutineView>()) }
    // Built-ins that are switched off, offered while there is nothing else.
    var offered by remember { mutableStateOf(emptyList<RoutineEntity>()) }
    var loaded by remember { mutableStateOf(false) }
    suspend fun reload() {
        withContext(Dispatchers.IO) {
            // The queued tick clears FlowSavvy.
            if (RoutineRemoval.removeEnded(context, LifeOpsDatabase.getInstance(context))) localTasksChanged(context)
        }
        routines = keepOrder(routines, withContext(Dispatchers.IO) { RoutineRules.load(context).first })
        offered = withContext(Dispatchers.IO) {
            val off = LifeOpsDatabase.getInstance(context).routineDao().offIds()
            RoutineDefaults.ALL.filter { it.id in off }
        }
        loaded = true
    }
    LaunchedEffect(Unit) { reload() }

    fun log(routine: RoutineEntity, skipped: Boolean) {
        scope.launch {
            if (!skipped && routines.any { it.routine.id == routine.id && it.alreadyDone() }) {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar("${routine.title} is already done")
                return@launch
            }
            val event = try {
                RoutineLog.mark(context, routine.id, skipped, routines.firstOrNull { it.routine.id == routine.id }?.gate)
            } catch (e: NotAvailableException) {
                reload()
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(e.message.orEmpty())
                return@launch
            }
            reload()
            snackbar.currentSnackbarData?.dismiss()
            if (skipped && routines.none { it.routine.id == routine.id && it.loggedSkip }) {
                RoutineLog.undo(context, routine.id, event)
                snackbar.showSnackbar("${routine.title} is already done")
                return@launch
            }
            val answer = snackbar.showSnackbar(
                if (skipped) "Skipped ${routine.title}" else "Done: ${routine.title}",
                actionLabel = "Undo", duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) {
                RoutineLog.undo(context, routine.id, event)
                reload()
            }
        }
    }

    fun unskip(routine: RoutineEntity) {
        scope.launch {
            RoutineLog.unskip(context, routine.id)
            reload()
        }
    }

    fun move(routine: RoutineEntity, from: LocalDate, to: LocalDate) {
        scope.launch {
            val moved = RoutineLog.move(context, routine.id, from, to) ?: return@launch
            reload()
            snackbar.currentSnackbarData?.dismiss()
            val answer = snackbar.showSnackbar(
                "Moved to ${pastDayName(to, LocalDate.now())}", actionLabel = "Undo", duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) {
                RoutineLog.moveBack(context, routine.id, moved)
                reload()
            }
        }
    }

    fun toggleDay(routine: RoutineEntity, day: LocalDate, done: Boolean) {
        scope.launch {
            val change = try {
                RoutineLog.setDay(context, routine.id, day, done, routines.firstOrNull { it.routine.id == routine.id }?.gate)
            } catch (e: NotAvailableException) {
                reload()
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(e.message.orEmpty())
                return@launch
            }
            reload()
            if (change == null) return@launch
            snackbar.currentSnackbarData?.dismiss()
            val answer = snackbar.showSnackbar(
                "${if (done) "Ticked" else "Unticked"} ${pastDayName(day, LocalDate.now())}",
                actionLabel = "Undo", duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) {
                RoutineLog.undoDay(context, routine.id, change)
                reload()
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            FloatingActionButton(onClick = onNewRoutine, containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary) {
                Icon(Icons.Default.Add, contentDescription = "New routine")
            }
        },
    ) { padding ->
        LazyColumn(modifier = modifier.fillMaxSize().padding(padding)) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ScreenTitle("Routines", Modifier.weight(1f))
                    TextButton(onClick = onOpenHistory) { Text("History") }
                }
            }
            if (loaded && routines.isEmpty()) {
                item {
                    NoRoutines(offered) { id ->
                        scope.launch {
                            // Leaving the screen must not leave it half switched.
                            withContext(NonCancellable + Dispatchers.IO) {
                                RoutineSwitch.set(context.applicationContext, LifeOpsDatabase.getInstance(context), id, on = true)
                            }
                            reload()
                        }
                    }
                }
            }
            val (open, upcoming) = routines.partition { it.isOpen() }
            items(open, key = { it.routine.id }) { view ->
                val routine = view.routine
                RoutineCard(
                    title = routine.title,
                    cadence = routine.cadenceLabel(),
                    timesPerWindow = routine.timesPerWindow,
                    perDays = routine.perDays,
                    status = view.status,
                    onEdit = { onOpenRoutine(routine.id) },
                    skipped = view.skipped,
                    doneDays = view.doneDays,
                    onDone = { log(routine, false) },
                    onSkip = { log(routine, true) },
                    onUnskip = { unskip(routine) },
                    skippedOn = view.skippedOn,
                    label = view.label,
                    next = view.next,
                    onMove = { from, to -> move(routine, from, to) },
                    onToggleDay = { day, done -> toggleDay(routine, day, done) },
                )
            }
            if (upcoming.isNotEmpty()) {
                item { Text("Upcoming", Modifier.padding(16.dp), style = MaterialTheme.typography.titleSmall) }
                items(upcoming, key = { it.routine.id }) { view ->
                    val opens = view.gate.opensAt(LocalDateTime.now())?.let { "Opens ${windowTime(it)}" }
                    TextButton(onClick = { onOpenRoutine(view.routine.id) }, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(listOfNotNull(view.routine.title, opens).joinToString(" · "))
                    }
                }
            }
            item {
                Spacer(Modifier.height(88.dp)) // room for the add button
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RoutineEditScreen(routineId: String?, onSaved: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var title by remember { mutableStateOf("") }
    var timesPerWindow by remember { mutableStateOf("1") }
    var perDays by remember { mutableStateOf("7") }
    var anchor by remember { mutableStateOf(RoutineEntity.ANCHOR_WINDOW) }
    var onDue by remember { mutableStateOf(RoutineEntity.ON_DUE_NOTIFY) }
    var endsOn by remember { mutableStateOf("") }
    var endAfter by remember { mutableStateOf("") }
    var countFrom by remember { mutableStateOf<Long?>(null) }
    var off by remember { mutableStateOf(false) }
    var savedEndAfter by remember { mutableStateOf<Int?>(null) }
    var constraintsJson by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(routineId == null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    // Errors appear under their fields once Save has been pressed.
    var tried by remember { mutableStateOf(false) }
    // Everything past the name and the count stays folded until asked for.
    var more by remember { mutableStateOf(false) }
    // A since-last routine does not ask for a number of times; it keeps the one it had.
    var sinceLastTimes by remember { mutableStateOf(1) }

    LaunchedEffect(routineId) {
        if (routineId != null) {
            val existing = LifeOpsDatabase.getInstance(context).routineDao().getById(routineId)
            if (existing != null) {
                title = existing.title
                timesPerWindow = existing.timesPerWindow.toString()
                if (existing.anchor == RoutineEntity.ANCHOR_SINCE_LAST) sinceLastTimes = existing.timesPerWindow
                perDays = existing.perDays.toString()
                anchor = existing.anchor
                onDue = existing.onDue
                endsOn = existing.endsOn.orEmpty()
                endAfter = existing.endAfter?.toString().orEmpty()
                savedEndAfter = existing.endAfter
                countFrom = existing.endCountFrom
                off = existing.off
                constraintsJson = existing.constraintsJson ?: ""
                tags = tagsOf(constraintsJson)
            }
            loaded = true
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (routineId == null) "New routine" else "Edit routine") },
                navigationIcon = {
                    IconButton(onClick = onSaved) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding ->
        if (!loaded) return@Scaffold
        // Built-in routines never end.
        val ends = routineId == null || RoutineLog.canDelete(routineId)
        val sinceLast = anchor == RoutineEntity.ANCHOR_SINCE_LAST
        val errors = routineFormErrors(
            title, routineId == null, sinceLast, timesPerWindow, perDays,
            if (ends) endsOn else "", if (ends) endAfter else "",
        )
        val shown = if (tried) errors else RoutineFormErrors()
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
        ) {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("Title") },
                singleLine = true,
                isError = shown.title != null,
                supportingText = shown.title?.let { { Text(it) } },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
            Sentence {
                if (sinceLast) {
                    Words("Again")
                    NumberField(perDays, { perDays = it }, "Days", shown.days != null)
                    Words("days after the last time")
                } else {
                    NumberField(timesPerWindow, { timesPerWindow = it }, "Times", shown.times != null)
                    Words("times every")
                    NumberField(perDays, { perDays = it }, "Days", shown.days != null)
                    Words("days")
                }
            }
            FieldError(shown.times)
            FieldError(shown.days)
            // An error must not hide in the folded part.
            val open = more || shown.endsOn != null || shown.endAfter != null
            TextButton(onClick = { more = !open }) { Text(if (open) "Less" else "More") }
            if (open) {
                Text("How to count", style = MaterialTheme.typography.labelLarge)
                CountChoice("A number of times in a period", !sinceLast) { anchor = RoutineEntity.ANCHOR_WINDOW }
                CountChoice("A while after I last did it", sinceLast) { anchor = RoutineEntity.ANCHOR_SINCE_LAST }
                Spacer(Modifier.height(12.dp))
                Text(text = "When it is due", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = onDue == RoutineEntity.ON_DUE_NOTIFY,
                        onClick = { onDue = RoutineEntity.ON_DUE_NOTIFY },
                        label = { Text("Notify me") },
                    )
                    FilterChip(
                        selected = onDue == RoutineEntity.ON_DUE_SCHEDULE_TASK,
                        onClick = { onDue = RoutineEntity.ON_DUE_SCHEDULE_TASK },
                        label = { Text("Schedule a task") },
                    )
                }
                Spacer(Modifier.height(12.dp))
                AvailabilityFields(constraintsJson, rememberPlanningHours().sets) { constraintsJson = it }
                if (ends) {
                    Spacer(Modifier.height(12.dp))
                    Text("Ends (optional)", style = MaterialTheme.typography.labelLarge)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val lastDay = runCatching { LocalDate.parse(endsOn) }.getOrNull()
                        Text("Last day")
                        DateButton(lastDay, "Never") { endsOn = it.toString() }
                        if (endsOn.isNotEmpty()) TextButton(onClick = { endsOn = "" }) { Text("Clear") }
                    }
                    FieldError(shown.endsOn)
                    Sentence {
                        Words("Stop after")
                        NumberField(endAfter, { endAfter = it }, "End after times", shown.endAfter != null)
                        Words("times done")
                    }
                    FieldError(shown.endAfter)
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text("Tags (optional)") },
                    supportingText = { Text("For rule scripts. Separate with commas.") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(20.dp))
            if (shown != RoutineFormErrors()) FieldError("Fix the marked fields to save.")
            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    tried = true
                    if (errors != RoutineFormErrors()) return@Button
                    val times = if (sinceLast) sinceLastTimes else timesPerWindow.trim().toInt()
                    val days = perDays.trim().toInt()
                    val lastDay = endsOn.trim().takeIf { ends && it.isNotEmpty() }
                    val count = endAfter.trim().takeIf { ends && it.isNotEmpty() }
                    // A second press must not add a second routine.
                    if (saving) return@Button
                    saving = true
                    scope.launch {
                        val db = LifeOpsDatabase.getInstance(context)
                        val id = routineId ?: newRoutineId(db, title)
                        // The new routine is not the removed one.
                        if (routineId == null) RoutineRemoval.forget(context, id)
                        db.routineDao().upsert(
                            RoutineEntity(
                                id = id,
                                title = title.trim().ifBlank { id },
                                timesPerWindow = times,
                                perDays = days,
                                anchor = anchor,
                                onDue = onDue,
                                constraintsJson = withTags(constraintsJson, tags).ifBlank { null },
                                endsOn = lastDay,
                                endAfter = count?.toInt(),
                                // An unchanged limit keeps counting from where it did.
                                endCountFrom = count?.toInt()?.let {
                                    countFrom.takeIf { _ -> it == savedEndAfter } ?: System.currentTimeMillis()
                                },
                                off = off,
                            ),
                        )
                        onSaved()
                    }
                },
            ) { Text("Save") }
            if (routineId != null) {
                TextButton(onClick = { confirmDelete = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
            if (confirmDelete && routineId != null) {
                DeleteRoutineDialog(title.ifBlank { routineId }, onDismiss = { confirmDelete = false }) {
                    confirmDelete = false
                    scope.launch {
                        removeRoutine(context, routineId)
                        onSaved()
                    }
                }
            }
        }
    }
}

/** What is wrong with each field of the routine form; all null when it can be saved. */
internal data class RoutineFormErrors(
    val title: String? = null,
    val times: String? = null,
    val days: String? = null,
    val endsOn: String? = null,
    val endAfter: String? = null,
)

internal fun routineFormErrors(
    title: String, isNew: Boolean, sinceLast: Boolean, times: String, days: String,
    endsOn: String, endAfter: String, today: LocalDate = LocalDate.now(),
): RoutineFormErrors {
    fun positive(text: String) = (text.trim().toIntOrNull() ?: 0) >= 1
    return RoutineFormErrors(
        title = "Give it a name".takeIf { isNew && title.isBlank() },
        times = "Times must be 1 or more".takeIf { !sinceLast && !positive(times) },
        days = "Days must be 1 or more".takeIf { !positive(days) },
        endsOn = "Pick today or later".takeIf { endsOn.isNotBlank() && !isDayFromToday(endsOn.trim(), today) },
        endAfter = "Use 1 or more, or leave it empty".takeIf { endAfter.isNotBlank() && !positive(endAfter) },
    )
}

@Composable
private fun CountChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Text(label, Modifier.padding(start = 12.dp))
    }
}

/** Words and number fields that read as one line, wrapping when they must. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Sentence(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowScope.Words(text: String) = Text(text, Modifier.align(Alignment.CenterVertically))

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, name: String, error: Boolean) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        isError = error,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true,
        modifier = Modifier.width(80.dp).semantics { contentDescription = name },
    )
}

@Composable
private fun FieldError(message: String?) {
    if (message != null) {
        Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun NoRoutines(offered: List<RoutineEntity>, onAdd: (String) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp)) {
        Text("No routines yet. Tap + to make your own.")
        if (offered.isEmpty()) return@Column
        Text("Or start with a built-in one", Modifier.padding(top = 20.dp, bottom = 4.dp),
            style = MaterialTheme.typography.titleSmall)
        offered.forEach { routine ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(routine.title, fontWeight = FontWeight.Bold)
                    Text(routine.cadenceLabel(), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(
                    onClick = { onAdd(routine.id) },
                    modifier = Modifier.semantics { contentDescription = "Add ${routine.title}" },
                ) { Text("Add") }
            }
        }
    }
}

@Composable
private fun DeleteRoutineDialog(title: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete $title?") },
        confirmButton = { TextButton(onClick = onDelete) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private suspend fun removeRoutine(context: Context, id: String) {
    // Leaving the screen must not stop it halfway.
    withContext(NonCancellable + Dispatchers.IO) {
        val db = LifeOpsDatabase.getInstance(context)
        if (RoutineLog.canDelete(id)) {
            RoutineRemoval.remove(context, db, id)
            // Redraws, and queues the tick that clears FlowSavvy.
            localTasksChanged(context)
        } else {
            RoutineSwitch.set(context, db, id, on = false)
        }
    }
}

/** A new routine's id, made from its title. One that a routine has, or had and left
 * history under, is passed over. Never holds "_", which marks a routine's skips. */
internal suspend fun newRoutineId(db: LifeOpsDatabase, title: String): String {
    val words = title.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    val base = words.joinToString("-").take(40).trimEnd('-').ifEmpty { "routine" }
    suspend fun used(id: String) = RoutineDefaults.isBuiltIn(id) || db.routineDao().getById(id) != null ||
        db.historyEventDao().getForDomain(id).isNotEmpty() || db.historyEventDao().getForDomain("${id}_skip").isNotEmpty()
    var id = base
    var next = 2
    while (used(id)) id = "$base-${next++}"
    return id
}

/** Whether [text] is a date that has not passed. */
internal fun isDayFromToday(text: String, today: LocalDate = LocalDate.now()): Boolean =
    runCatching { !LocalDate.parse(text).isBefore(today) }.getOrDefault(false)

/** A routine's tags, kept in its constraints for rule scripts. */
internal fun tagsOf(constraintsJson: String): String {
    val tags = runCatching { JSONObject(constraintsJson).optJSONArray("tags") }.getOrNull() ?: return ""
    return (0 until tags.length()).joinToString(", ") { tags.optString(it) }
}

/** [constraintsJson] with [tags] (comma or space separated); text that is not JSON is left as typed. */
internal fun withTags(constraintsJson: String, tags: String): String {
    val json = if (constraintsJson.isBlank()) {
        JSONObject()
    } else {
        runCatching { JSONObject(constraintsJson) }.getOrNull() ?: return constraintsJson
    }
    val words = tags.split(',', ' ').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }.distinct()
    if (words.joinToString(", ") == tagsOf(constraintsJson)) return constraintsJson
    if (words.isEmpty()) json.remove("tags") else json.put("tags", JSONArray(words))
    return if (json.length() == 0) "" else json.toString()
}
