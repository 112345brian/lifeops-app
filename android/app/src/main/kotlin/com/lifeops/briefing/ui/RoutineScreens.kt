package com.lifeops.briefing.ui

import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.RoutineSwitch
import kotlinx.coroutines.withContext
import android.content.Context
import kotlinx.coroutines.Dispatchers
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarDuration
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
import androidx.compose.material3.Switch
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
import com.lifeops.briefing.data.toRoutine
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.status
import com.lifeops.briefing.pastDayName
import java.time.LocalDate
import java.time.LocalDateTime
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
    suspend fun reload() {
        withContext(Dispatchers.IO) {
            // The queued tick clears FlowSavvy.
            if (RoutineRemoval.removeEnded(context, LifeOpsDatabase.getInstance(context))) localTasksChanged(context)
        }
        routines = keepOrder(routines, withContext(Dispatchers.IO) { RoutineRules.load(context).first })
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
            if (routines.isEmpty()) {
                item { Text("No routines yet. Tap + to create one.", Modifier.padding(16.dp)) }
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
                    skippedOn = view.skippedOn,
                    label = view.label,
                    next = view.next,
                    onMove = { from, to -> move(routine, from, to) },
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutineEditScreen(routineId: String?, onSaved: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var id by remember { mutableStateOf(routineId ?: "") }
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
    var advanced by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(routineId == null) }
    var confirmDelete by remember { mutableStateOf(false) }

    LaunchedEffect(routineId) {
        if (routineId != null) {
            val existing = LifeOpsDatabase.getInstance(context).routineDao().getById(routineId)
            if (existing != null) {
                id = existing.id
                title = existing.title
                timesPerWindow = existing.timesPerWindow.toString()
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
        topBar = { TopAppBar(title = { Text(if (routineId == null) "New routine" else "Edit routine") }) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        if (!loaded) return@Scaffold
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "Advanced view", style = MaterialTheme.typography.labelLarge)
                Switch(
                    checked = advanced,
                    onCheckedChange = {
                        // Both views show the tags.
                        if (it) constraintsJson = withTags(constraintsJson, tags) else tags = tagsOf(constraintsJson)
                        advanced = it
                    },
                )
            }
            Spacer(Modifier.height(12.dp))

            if (!advanced) {
                OutlinedTextField(
                    value = id,
                    onValueChange = { id = it },
                    label = { Text("Id") },
                    enabled = routineId == null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = tags,
                    onValueChange = { tags = it },
                    label = { Text("Tags") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = timesPerWindow,
                        onValueChange = { timesPerWindow = it },
                        label = { Text("Times") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = perDays,
                        onValueChange = { perDays = it },
                        label = { Text("Per days") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(text = "Count", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = anchor == RoutineEntity.ANCHOR_WINDOW,
                        onClick = { anchor = RoutineEntity.ANCHOR_WINDOW },
                        label = { Text("In any period") },
                    )
                    FilterChip(
                        selected = anchor == RoutineEntity.ANCHOR_SINCE_LAST,
                        onClick = { anchor = RoutineEntity.ANCHOR_SINCE_LAST },
                        label = { Text("Since last time") },
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(text = "When due", style = MaterialTheme.typography.labelLarge)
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
                // Built-in routines never end.
                if (RoutineLog.canDelete(id.trim())) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = endsOn,
                            onValueChange = { endsOn = it },
                            label = { Text("End date") },
                            placeholder = { Text("YYYY-MM-DD") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = endAfter,
                            onValueChange = { endAfter = it },
                            label = { Text("End after") },
                            placeholder = { Text("Times") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                AvailabilityFields(constraintsJson, rememberPlanningHours().sets) { constraintsJson = it }
            } else {
                OutlinedTextField(
                    value = constraintsJson,
                    onValueChange = { constraintsJson = it },
                    label = { Text("constraintsJson") },
                    modifier = Modifier.fillMaxWidth().height(240.dp),
                )
            }

            Spacer(Modifier.height(20.dp))
            Button(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    val times = timesPerWindow.toIntOrNull()
                    val days = perDays.toIntOrNull()
                    if (id.isBlank() || times == null || times < 1 || days == null || days < 1) {
                        scope.launch { snackbarHostState.showSnackbar("Id, times, and per-days must be valid") }
                        return@Button
                    }
                    val ends = RoutineLog.canDelete(id.trim())
                    val lastDay = endsOn.trim().takeIf { ends && it.isNotEmpty() }
                    val count = endAfter.trim().takeIf { ends && it.isNotEmpty() }
                    if (lastDay != null && !isDayFromToday(lastDay)) {
                        scope.launch { snackbarHostState.showSnackbar("End date must be YYYY-MM-DD, today or later") }
                        return@Button
                    }
                    if (count != null && (count.toIntOrNull() ?: 0) < 1) {
                        scope.launch { snackbarHostState.showSnackbar("End after must be 1 or more") }
                        return@Button
                    }
                    scope.launch {
                        val dao = LifeOpsDatabase.getInstance(context).routineDao()
                        if (routineId == null && dao.getById(id.trim()) != null) {
                            snackbarHostState.showSnackbar("That id is already used")
                            return@launch
                        }
                        // The new routine is not the removed one.
                        if (routineId == null) RoutineRemoval.forget(context, id.trim())
                        dao.upsert(
                            RoutineEntity(
                                id = id.trim(),
                                title = title.ifBlank { id.trim() },
                                timesPerWindow = times,
                                perDays = days,
                                anchor = anchor,
                                onDue = onDue,
                                constraintsJson = (if (advanced) constraintsJson else withTags(constraintsJson, tags))
                                    .ifBlank { null },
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
