package com.lifeops.briefing.ui

import com.lifeops.briefing.ui.PartsAsk
import com.lifeops.briefing.ui.PartsAskDialog
import com.lifeops.briefing.tags.matchTags
import com.lifeops.briefing.tags.cleanTag
import com.lifeops.briefing.eventCostItem
import com.lifeops.briefing.costChange
import com.lifeops.briefing.PlannedCost
import com.lifeops.briefing.tags.decodeTags
import com.lifeops.briefing.tags.encodeTags
import com.lifeops.briefing.tags.tagMinutes
import com.lifeops.briefing.tags.tagPriority
import com.lifeops.briefing.ui.LocalTags
import com.lifeops.briefing.ui.TagChips
import com.lifeops.briefing.ui.TagPick
import android.content.Context
import androidx.compose.foundation.horizontalScroll
import com.lifeops.briefing.availability.dependencyIds
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import com.lifeops.briefing.durationWords
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.lifeops.briefing.rememberPlanningHours
import com.lifeops.briefing.data.OpenedForm
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.time.format.DateTimeFormatter
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.learnedEstimate
import com.lifeops.briefing.suggestDuration
import com.lifeops.briefing.Field
import com.lifeops.briefing.Filled
import com.lifeops.briefing.suggestDetails
import com.lifeops.briefing.ui.SuggestionChips
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.TaskOptions
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.TaskCompletion
import com.lifeops.briefing.TaskDeletion
import com.lifeops.briefing.data.PhoneCalendar
import com.lifeops.briefing.localTasksChanged
import com.lifeops.briefing.toSync
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pins
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.Repeat
import com.lifeops.briefing.scheduling.TimeSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month
import kotlin.math.abs
import java.time.format.TextStyle
import java.util.Locale
import com.lifeops.briefing.tasks.parseQuickAdd
import com.lifeops.briefing.tasks.wholesIn
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** What the add and edit forms save. */
data class TaskDraft(
    val title: String,
    val minutes: Long,
    val deadlineEpochMillis: Long?,
    val priority: Int,
    val recurrence: Recurrence?,
    /** Blank for none. */
    val kind: String,
    /** The user did not give [minutes]. */
    val estimateGuessed: Boolean,
    val options: TaskOptions = TaskOptions(),
    /** The user tapped "Break down": ask for steps once the task exists. */
    val breakDown: Boolean = false,
    /** What the task waits for; null leaves it as stored. */
    val waitsFor: List<String>? = null,
    /** For a new task: the one it is to be a part of, as typed with "+name". */
    val partOf: String? = null,
)

/** Add a task, or change [task]. Only the title is needed; the rest is learned or defaulted.
 * A new task's line is read ("essay 2h friday"); what is picked below wins over it.
 * [initialText] came from another app, so it is read only once edited. */
@Composable
fun TaskEditor(
    task: OwnedTaskEntity?,
    busy: Boolean,
    initialText: String? = null,
    /** Earlier tasks, to suggest a kind and fill in an estimate the user has not typed. */
    past: List<PastTask> = emptyList(),
    onBadInput: (String) -> Unit,
    /** Tags already in use, to pick from. */
    tagNames: List<String> = emptyList(),
    /** Set when the form is a screen of its own: it gets a close button, and its
     * fields scroll between that and the button that saves. */
    onClose: (() -> Unit)? = null,
    /** An existing task's state and actions, above its fields. */
    panel: (@Composable () -> Unit)? = null,
    /** Asks Claude for the total; null where nothing can. */
    spark: (() -> Unit)? = null,
    /** Whether a new task can be sent to be broken down. */
    canBreakDown: Boolean = false,
    /** For a new task: the one it waits for. It starts with the same tags and hours. */
    /** The tag of the page a new task is added from. */
    inTag: String? = null,
    follows: OwnedTaskEntity? = null,
    /** Every task, to choose what this one waits for. */
    tasks: List<OwnedTaskEntity> = emptyList(),
    /** Where an event can be put; without a writable calendar there is no Event/Task switch. */
    events: EventSink? = phoneEvents(),
    /** For a new item: the time picked on the calendar. A task is fixed there unless auto-scheduled. */
    at: TimeSpan? = null,
    /** A new event went into the calendar. */
    onEventAdded: () -> Unit = { onClose?.invoke() },
    /** Takes over deleting, after the form has closed; null deletes at once. */
    deleteLater: (() -> Unit)? = null,
    /** Told before each save whether another task is wanted after it; adds the round button. */
    another: ((Boolean) -> Unit)? = null,
    /** More entries for the ⋮ menu of a saved task: timing it. */
    menu: List<Pair<String, () -> Unit>> = emptyList(),
    onSave: (TaskDraft) -> Unit,
) {
    // Read once: every safe call on [task] makes the compiler's flow analysis of this function far slower.
    val taskId = task?.id
    val storedJson = task?.recurrenceJson
    val zone = ZoneId.systemDefault()
    // Everything typed or picked is saveable, so rotating the phone keeps it.
    var problem by rememberSaveable { mutableStateOf<String?>(null) }
    val held = remember(taskId, task?.dependenciesJson) {
        task?.let { dependencyIds(it.dependenciesJson) } ?: listOfNotNull(follows?.id)
    }
    var waitsPicked by rememberSaveable(taskId) { mutableStateOf<String?>(null) }
    val waits = waitsPicked?.split("\n")?.filter { it.isNotEmpty() } ?: held
    val synced = remember(tasks, follows) { (tasks + listOfNotNull(follows)).distinctBy { it.id }.map { it.toSync() } }
    var asEvent by rememberSaveable(taskId) { mutableStateOf(false) }
    var budget by rememberSaveable(taskId) { mutableStateOf("") }
    val costs = LocalCosts.current
    var event by rememberSaveable(taskId, stateSaver = EventSaver) {
        mutableStateOf(at?.let { EventDraft.over(it, zone) } ?: EventDraft.at(LocalDateTime.now()))
    }
    val writable = events?.calendars?.filter { it.writable }.orEmpty()
    var autoPicked by rememberSaveable(taskId) { mutableStateOf(at?.let { false }) }
    // Null leaves the task's locked times.
    var fixedPins by rememberSaveable(taskId) { mutableStateOf(at?.let { encodePins(listOf(it)) }) }
    var ignorePicked by rememberSaveable(taskId) { mutableStateOf<Boolean?>(null) }
    var startPicked by rememberSaveable(taskId) { mutableStateOf<NextStart?>(null) }
    var dueCleared by rememberSaveable(taskId) { mutableStateOf(false) }
    var pickingDuration by rememberSaveable { mutableStateOf(false) }
    var title by rememberSaveable(taskId) { mutableStateOf(task?.title ?: initialText.orEmpty()) }
    var asTyped by rememberSaveable(taskId) { mutableStateOf(false) }
    // Null until the user gives one; what is shown meanwhile is learned.
    var pickedMinutes by rememberSaveable(taskId, task?.takeIf { !it.estimateGuessed }?.estimatedDurationMillis) {
        mutableStateOf(task?.takeIf { !it.estimateGuessed }?.let { "${startingMinutes(it, it.kind.orEmpty(), 0)}" })
    }
    var typedKind by rememberSaveable(taskId) { mutableStateOf(task?.let { it.kind.orEmpty() }) }
    var pickedDeadline by rememberSaveable(taskId) {
        mutableStateOf(task?.deadlineEpochMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) })
    }
    var pickedPriority by rememberSaveable(taskId) { mutableStateOf(task?.priority) }
    var pickedRepeat by rememberSaveable(taskId, stateSaver = RepeatSaver) {
        mutableStateOf(Recurrence.parse(storedJson))
    }
    var repeatPicked by rememberSaveable(taskId) { mutableStateOf(task != null) }
    // Shown only while it means something: still ahead, or carried on to repeats.
    var from by rememberSaveable(taskId) {
        mutableStateOf(task?.takeIf {
            it.earliestStartEpochMillis > System.currentTimeMillis() || Recurrence.parse(it.recurrenceJson)?.leadMinutes != null
        }?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it.earliestStartEpochMillis), zone) })
    }
    var fromCleared by rememberSaveable(taskId) { mutableStateOf(false) }
    var tagPick by rememberSaveable(taskId, stateSaver = TagPickSaver) { mutableStateOf(TagPick()) }
    val heldTags = remember(taskId) { startingTags(task, follows).ifEmpty { if (task == null) listOfNotNull(inTag) else emptyList() } }
    val knownTags = LocalTags.current
    val planning = rememberPlanningHours()
    val sets = planning.sets
    // Null until picked: the named hours may arrive after the form does.
    var pickedHours by rememberSaveable(taskId) { mutableStateOf(if (task == null) follows?.hoursSpec else null) }
    // The stored form, so that several sets keep apart.
    val hours = pickedHours ?: task?.hoursSpec.orEmpty()
    var block by rememberSaveable(taskId) { mutableStateOf(if (task?.wholeBlock == true) 0L else blockMinutes(task)) }
    var details by rememberSaveable(taskId, stateSaver = DetailsSaver) {
        mutableStateOf(task?.let {
            TaskDetails(it.notes, it.location, it.colour, it.bufferBeforeMinutes, it.bufferAfterMinutes)
        } ?: TaskDetails())
    }
    // A new task shows the default buffer until one is picked.
    var pickedBefore by rememberSaveable(taskId) { mutableStateOf<Int?>(null) }
    var pickedAfter by rememberSaveable(taskId) { mutableStateOf<Int?>(null) }
    val buffered = if (task != null) details else details.copy(
        bufferBeforeMinutes = pickedBefore ?: sets.bufferMinutes, bufferAfterMinutes = pickedAfter ?: sets.bufferMinutes,
    )

    val found = if (task == null && title != initialText) {
        parseQuickAdd(title, LocalDateTime.now(), wholesIn(tasks.map { it.toSync() })).takeIf { it.understoodSomething }
    } else {
        null
    }
    val read = found.takeUnless { asTyped }
    val tags = tagPick.applied(heldTags, read?.tags.orEmpty(), tagNames)
    var typedTag by rememberSaveable(taskId) { mutableStateOf("") }
    val savedTags = cleanTag(typedTag)?.let { matchTags(tags + it, tagNames) } ?: tags
    // What the tags would give a new task, shown until something is picked.
    val tagLength = if (task == null) tagMinutes(tags, knownTags) else null
    val guess = if (typedKind == null) suggestKind(read?.title ?: title, past) else null
    val kind = typedKind ?: guess?.kind.orEmpty()
    val wanted = read?.title ?: title
    val learned = remember(wanted, kind, past) {
        if (task == null) suggestDuration(wanted, kind, past) else learnedEstimate(kind, past)
    }
    val minutes = pickedMinutes ?: read?.minutes?.toString()
        ?: "${tagLength ?: startingMinutes(task, kind, learned.millis)}"
    val opens = from ?: read?.startAt?.takeUnless { fromCleared }
    val priority = pickedPriority ?: read?.priority ?: 0
    val shownPriority = pickedPriority ?: read?.priority
        ?: (if (task == null) tagPriority(tags, knownTags) else null) ?: 0
    val repeat = if (repeatPicked) pickedRepeat else {
        read?.repeat?.let { Recurrence.parse(it.toJson(read.deadline)) }
    }
    val wasAuto = remember(taskId, task?.pinnedBlocksJson) { task?.let { isAutoScheduled(it.toSync()) } ?: true }
    val auto = autoPicked ?: wasAuto
    val needsDue = needsDue(auto, repeat, storedJson,
        task?.deadlineEpochMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) })
    val deadline = pickedDeadline ?: read?.deadline
        ?: if (needsDue && !dueCleared) defaultRepeatDue(LocalDate.now()) else null
    val storedRule = Recurrence.parse(storedJson)
    val storedDue = task?.deadlineEpochMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) }
    val storedStart = nextStart(storedRule, storedDue)
    val habitStart = repeat?.afterDone == true && (startPicked ?: storedStart) == NextStart.NOT_BEFORE && deadline != null
    val ignored = autoIgnore(ignorePicked, repeat, storedRule, task?.dropIfMissed ?: false)
    val spans = pins(fixedPins ?: task?.pinnedBlocksJson ?: "[]", task?.completed == true)

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Where the calendar has the task now, for turning auto-schedule off.
    val planned by produceState<List<TimeSpan>>(emptyList(), taskId, planning) {
        if (task != null) value = withContext(Dispatchers.IO) {
            runCatching {
                val now = Instant.now()
                val events = if (PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)) {
                    PhoneCalendar.occurrences(context, now.minusSeconds(86_400), now.plusSeconds(120 * 86_400L), zone)
                } else {
                    emptyList()
                }
                val all = LifeOpsDatabase.getInstance(context).ownedTaskDao().getAll().map { it.toSync() }
                scheduledSpans(task.id, all, events, planning, now, zone)
            }.getOrDefault(emptyList())
        }
    }

    var breakDown by rememberSaveable(taskId) { mutableStateOf(false) }
    // Everything that can be typed or picked, as text, to tell whether closing would lose anything.
    val entered = listOf(
        title, pickedMinutes, typedKind, pickedDeadline, dueCleared, pickedPriority, pickedRepeat?.toJson(), from,
        fromCleared, tagPick, pickedHours, block, details, pickedBefore, pickedAfter, waitsPicked, autoPicked,
        fixedPins, ignorePicked, startPicked, asEvent, event,
    ).joinToString("\u0001")
    val untouched = rememberSaveable(taskId) { entered }
    val guard = LocalCloseGuard.current
    SideEffect { guard?.dirty = entered != untouched }
    val offers = if (task != null) emptyList() else {
        val filled = Filled(tags, details.location.orEmpty(), hours, deadline != null)
        val length = minutes.toLongOrNull() ?: 0
        remember(wanted, past, length, filled, sets) {
            suggestDetails(wanted, past, length, filled, sets, LocalDateTime.now(), zone)
        }.filter { canBreakDown || it.field != Field.BREAKDOWN }
    }

    fun bad(text: String) {
        problem = text
        onBadInput(text)
    }

    /** What the form would save, or null with [problem] saying why not. */
    fun built(): TaskDraft? {
        val draft = formDraft(
            FormFields(
                read?.title ?: title, auto, wasAuto, fixedPins, spans, task?.spentDurationMillis ?: 0,
                // Something is always shown here, so what does not read is wrong.
                minutes.toLongOrNull() ?: 0, deadline, hours, repeat, storedJson, storedDue,
                task?.dropIfMissed ?: false, ignorePicked, startPicked,
            ),
            sets,
        )
        draft.problem?.let { bad(it); return null }
        problem = null
        val estimate = draft.minutes!!
        val lockTo = draft.lockTo
        val due = deadline?.atZone(zone)?.toInstant()?.toEpochMilli()
        val rule = savedRule(repeat, deadline, task, zone)
        val guessed = pickedMinutes == null && read?.minutes == null && (auto || lockTo == null)
        val starts = when (val choice = draft.opens) {
            Opens.Keep -> opens
            Opens.Now -> null
            is Opens.At -> choice.time
        }
        val options = TaskOptions(
            availableFrom = starts?.atZone(zone)?.toInstant()?.toEpochMilli(), tags = savedTags, hours = hours,
            wholeBlock = block == 0L, dropIfMissed = draft.dropIfMissed, pins = lockTo,
            minimumBlockMillis = minimumBlockMillis(block, task),
            details = buffered,
            priorityPicked = task == null && (pickedPriority ?: read?.priority) == 0,
        )
        // Nothing is cleared here: the caller closes the form once the save has worked.
        return TaskDraft(read?.title ?: title, estimate, due, priority, rule, kind, guessed, options,
            breakDown && offers.any { it.field == Field.BREAKDOWN },
            if (task == null) waits else waits.takeIf { it != held }, partOf = read?.partOf)
    }

    // The menu and the checkbox act at once; the screen behind follows the database.
    fun act(block: suspend (LifeOpsDatabase, OwnedTaskRepository) -> Unit) {
        scope.launch {
            try {
                withContext(NonCancellable) {
                    val db = LifeOpsDatabase.getInstance(context)
                    block(db, OwnedTaskRepository(db))
                    localTasksChanged(context)
                }
                onClose?.invoke()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                bad(e.message ?: "Couldn't save the task.")
            }
        }
    }

    val partsAsk = remember { PartsAsk() }
    PartsAskDialog(partsAsk)
    // Before this task is finished or deleted from here.
    fun askingParts(verb: String, go: () -> Unit) {
        val id = task?.id ?: return go()
        partsAsk.before(listOf(id), tasks.map { it.toSync() }, verb, go)
    }

    fun saveEvent() {
        val refused = putEvent(events, event, title, details.location.orEmpty(), zone)
        if (refused != null) {
            bad(refused)
            return
        }
        problem = null
        if (budget.isNotEmpty()) costs?.change?.invoke(mapOf(costChange(PlannedCost(eventCostItem(event.start.toLocalDate(), title.trim()), title.trim(),
            budget.toInt(), "", event.start.toLocalDate(),
            if (event.allDay) null else event.start.hour * 60 + event.start.minute))))
        // A converted task is the event now.
        if (task == null) onEventAdded() else act { db, _ -> TaskDeletion.delete(context, db, task.id) }
    }

    fun save(again: Boolean = false) {
        if (busy) return
        another?.invoke(again)
        if (!asEvent) {
            built()?.let(onSave)
            return
        }
        if (title.isBlank()) return
        // The task goes once it is an event, so that is asked about before anything is made.
        askingParts("Delete") { saveEvent() }
    }

    fun toggleAuto(on: Boolean) {
        autoPicked = on
        if (!on && wasAuto && fixedPins == null) {
            fixedPins = pinsWhenFixed(planned, minutes.toLongOrNull(), learned.millis, LocalDateTime.now(), zone)
        }
    }

    // A new task is typed straight away; what another app shared is read first.
    val titleFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val window = LocalWindowInfo.current
    if (task == null && initialText == null) LaunchedEffect(Unit) {
        titleFocus.requestFocus()
        // A window just opened takes no keyboard until it has focus.
        snapshotFlow { window.isWindowFocused }.first { it }
        keyboard?.show()
    }

    Column(if (onClose == null) Modifier else Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // An existing task's state; a new one keeps its close button beside the name.
        if (task != null) Row(Modifier.fillMaxWidth().padding(top = if (onClose == null) 0.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (onClose != null) CloseButton { guard?.request() ?: onClose() }
            Box(Modifier.weight(1f)) {
                StatusPill(when {
                    task.completed -> "Completed"
                    !auto -> "Fixed time"
                    else -> planned.firstOrNull()?.let {
                        "Scheduled " + DateTimeFormatter.ofPattern("EEE h:mm a").format(it.start.atZone(zone))
                    } ?: "Not scheduled"
                })
            }
            PanelMenu(
                onConvert = {
                    planned.firstOrNull()?.let {
                        val start = LocalDateTime.ofInstant(it.start, zone)
                        event = EventDraft(start, start.plusMinutes(minutes.toLongOrNull()?.coerceAtLeast(1) ?: 60))
                    }
                    event = event.copy(tags = tags)
                    asEvent = true
                }.takeIf { writable.isNotEmpty() },
                autoIgnore = ignored.takeIf { repeat != null || task.dropIfMissed },
                onAutoIgnore = { ignorePicked = it },
                onDuplicate = { act { _, repository -> repository.duplicate(task.id) } },
                extra = menu,
                onDelete = {
                    // A screen that offers Undo asks about open parts itself.
                    if (deleteLater == null) {
                        askingParts("Delete") { act { db, _ -> TaskDeletion.delete(context, db, task.id) } }
                    } else {
                        onClose?.invoke()
                        deleteLater()
                    }
                },
            )
        }
        Row(Modifier.padding(top = if (task == null && onClose != null) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically) {
        if (task == null && onClose != null) CloseButton { guard?.request() ?: onClose() }
        if (task != null) RoundCheck(task.completed, MaterialTheme.colorScheme.onSurface, "Done", enabled = !busy) {
            // What was typed is saved first; if it cannot be, nothing happens and the form stays.
            val draft = built()
            if (draft != null) {
                val mark = { act { db, _ -> saveAndMark(context, db, task, draft, zone) } }
                if (task.completed) mark() else askingParts("Finish", mark)
            }
        }
        TextField(title, { title = it }, label = { Text(if (asEvent) "Event name" else "Task name") },
            placeholder = { Text("e.g. essay 2h friday") },
            textStyle = MaterialTheme.typography.headlineSmall, singleLine = true,
            trailingIcon = asTypedToggle(found != null && !asEvent, asTyped) { asTyped = !asTyped },
            colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.weight(1f).focusRequester(titleFocus))
        }
        Column(if (onClose == null) Modifier else Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!asEvent) read?.partOfTitle?.let { Text("Part of $it", style = MaterialTheme.typography.bodySmall) }
        if (writable.isNotEmpty() && (task == null || asEvent)) KindSwitch(asEvent) {
            asEvent = it
            if (it) event = event.tagged(tags, knownTags)
        }
        if (asEvent) {
            FormCard {
                EventFields(event, writable,
                    date = { value, pick -> DateButton(value, "Date", plain = true) { pick(it) } },
                    time = { value, pick -> TimeButton(value, plain = true) { pick(it) } }) { event = it }
            }
            EventExtras(taskId, event, { event = it }, details.location.orEmpty(), { details = details.copy(location = it) },
                budget, { budget = it })
        } else {
        FormCard {
            SwitchRow("Auto-schedule", auto, ::toggleAuto)
            if (!auto && spans.isNotEmpty()) {
                val start = LocalDateTime.ofInstant(spans.first().start, zone)
                val end = LocalDateTime.ofInstant(spans.last().end, zone)
                fun fix(from: LocalDateTime, to: LocalDateTime) {
                    if (to <= from) return bad("The end must be after the start.")
                    problem = null
                    fixedPins = encodePins(listOf(TimeSpan(from.atZone(zone).toInstant(), to.atZone(zone).toInstant())))
                }
                // A new start keeps the length.
                fun move(to: LocalDateTime) = fix(to, to.plus(java.time.Duration.between(start, end)))
                FieldRow("Starts") {
                    DateButton(start.toLocalDate(), "Date", plain = true) { move(it.atTime(start.toLocalTime())) }
                    TimeButton(start.toLocalTime(), plain = true) { move(start.toLocalDate().atTime(it)) }
                }
                FieldRow("Ends") {
                    DateButton(end.toLocalDate(), "Date", plain = true) { fix(start, it.atTime(end.toLocalTime())) }
                    TimeButton(end.toLocalTime(), plain = true) { fix(start, end.toLocalDate().atTime(it)) }
                }
            }
        }

        FormCard {
            if (auto) {
            FieldRow("I need") {
                ReadTint(pickedMinutes == null && read?.minutes != null) {
                    TextButton(onClick = { pickingDuration = true }) {
                        Text(if (task?.noOwnWork == true && pickedMinutes == null) "None"
                            else minutes.toLongOrNull()?.takeIf { it > 0 }?.let { durationWords(it * 60_000) } ?: "Set")
                    }
                }
                spark?.let { AskTotal(it) }
            }
            learned.why?.takeIf { pickedMinutes == null && read?.minutes == null && tagLength == null && (task == null || kind != task.kind.orEmpty()) }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            FieldRow("during") { HourWheel(sets, hours, { pickedHours = it }) }
            }
            FieldRow("Priority") {
                ReadTint(pickedPriority == null && read?.priority != null) {
                    Pick(PRIORITIES.firstOrNull { it.first == shownPriority }?.second ?: "Normal", PRIORITIES) { pickedPriority = it }
                }
            }
            FieldRow("Due by") {
                val due = deadline
                ReadTint(pickedDeadline == null && read?.deadline != null) {
                    DateButton(due?.toLocalDate(), "No deadline", plain = true) {
                        pickedDeadline = it.atTime(due?.toLocalTime() ?: LocalTime.of(17, 0))
                        dueCleared = false
                    }
                    TimeButton(due?.toLocalTime(), plain = true) {
                        pickedDeadline = (due?.toLocalDate() ?: LocalDate.now()).atTime(it)
                        dueCleared = false
                    }
                }
                if (due != null) IconButton(onClick = { pickedDeadline = null; dueCleared = true }) {
                    Icon(Icons.Default.Close, contentDescription = "Clear deadline")
                }
            }
        }
        SuggestionChips(offers, breakDown, { breakDown = it }) { offer ->
            when (offer.field) {
                Field.TAG -> tagPick = tagPick.toggled(offer.value, true)
                Field.PLACE -> details = details.copy(location = offer.value)
                Field.HOURS -> pickedHours = offer.value
                Field.DUE -> pickedDeadline = LocalDateTime.parse(offer.value)
                Field.BREAKDOWN -> Unit
            }
        }

        val readStart = from == null && !fromCleared && read?.startAt != null
        val readRepeat = !repeatPicked && read?.repeat != null
        val sections = listOfNotNull(
            FormSection("tags", "Tags", FormIcons.Tag, savedTags.isNotEmpty()),
            FormSection("notes", "Notes", FormIcons.Notes, !details.notes.isNullOrEmpty()),
            FormSection("repeat", "Repeat", FormIcons.Repeat, repeat != null),
            // A saved task lists what it waits for in its panel.
            FormSection("waits", "Waits for", FormIcons.Waits, waits.isNotEmpty()).takeIf { panel == null },
            FormSection("place", "Location", FormIcons.Place, !details.location.isNullOrEmpty()),
            FormSection("more", "More options", FormIcons.More, opens != null && from != null || readStart ||
                listOf(buffered.bufferBeforeMinutes, buffered.bufferAfterMinutes).any { it != 0 && it != sets.bufferMinutes }),
        )
        val open = rememberOpenSections(taskId, sections)
        SectionBar(sections, open)
        val shown = sections.filter(open::shows).map { it.key }
        if ("tags" in shown) FormCard { TagChips(tags, tagNames, onTyping = { typedTag = it }) { tag, on -> tagPick = tagPick.toggled(tag, on) } }
        if ("notes" in shown) FormCard {
            OutlinedTextField(details.notes.orEmpty(), { details = details.copy(notes = it) },
                label = { Text("Notes") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
        }
        if ("waits" in shown) FormCard { DependencyField(taskId, synced, waits) { waitsPicked = it.joinToString("\n") } }
        if ("place" in shown) FormCard {
            OutlinedTextField(details.location.orEmpty(), { details = details.copy(location = it) },
                label = { Text("Location") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        if ("repeat" in shown) RepeatSection(repeat, readRepeat, deadline, startPicked ?: storedStart, ignored,
            onPick = { repeatPicked = true; pickedRepeat = it },
            onStart = {
                // Said on the rule too, so that the repeat is the one being saved.
                repeatPicked = true
                pickedRepeat = repeat?.copy(leadMinutes = null)
                startPicked = it
                if (it == NextStart.NEXT_DAY) from = null
            },
            onIgnore = { ignorePicked = it })

        if ("more" in shown) {
        FormCard {
            FieldRow("Can be started") {
                val shown = if (habitStart) deadline?.toLocalDate()?.atStartOfDay() else opens
                ReadTint(readStart && !habitStart) {
                    DateButton(shown?.toLocalDate(), "Now", plain = true) {
                        from = it.atTime(shown?.toLocalTime() ?: LocalTime.MIDNIGHT)
                        startPicked = NextStart.OTHER
                        fromCleared = false
                    }
                    if (shown != null) TimeButton(shown.toLocalTime(), plain = true) {
                        from = shown.toLocalDate().atTime(it)
                        startPicked = NextStart.OTHER
                    }
                }
                if (shown != null) {
                    IconButton(onClick = { from = null; fromCleared = true; startPicked = NextStart.OTHER }) {
                        Icon(Icons.Default.Close, contentDescription = "Start now")
                    }
                }
            }
        }

        FormCard {
            Row(Modifier.fillMaxWidth().toggleable(value = block != 0L, role = Role.Switch) { block = if (it) blockMinutes(task) else 0L },
                verticalAlignment = Alignment.CenterVertically) {
                Text("Splittable", Modifier.weight(1f))
                Switch(checked = block != 0L, onCheckedChange = null)
            }
            if (block != 0L) FieldRow("Min duration") {
                Pick(durationWords(block * 60_000), BLOCK_PRESETS.map { it to durationWords(it * 60_000) }) { block = it }
            }
        }

        FormCard {
            listOf("Buffer before" to true, "Buffer after" to false).forEach { (label, before) ->
                val value = if (before) buffered.bufferBeforeMinutes else buffered.bufferAfterMinutes
                fun words(m: Int) = if (m == 0) "None" else durationWords(m * 60_000L)
                FieldRow(label) {
                    // An imported length outside the usual ones can be picked again.
                    val own = if (before) task?.bufferBeforeMinutes else task?.bufferAfterMinutes
                    val choices = (listOf(0, 5, 15, 30, 60) + listOfNotNull(own, value)).distinct().sorted()
                    Pick(words(value), choices.map { it to words(it) }) {
                        if (before) pickedBefore = it else pickedAfter = it
                        details = if (before) details.copy(bufferBeforeMinutes = it) else details.copy(bufferAfterMinutes = it)
                    }
                }
            }
        }

        }
        }
        panel?.invoke()
        }
        problem?.takeIf { onClose != null }?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        SaveBar(if (task == null) "Add" else "Save", !busy && title.isNotBlank(),
            Modifier.padding(bottom = if (onClose == null) 0.dp else 8.dp), another?.takeIf { !asEvent || task == null }?.let { { save(again = true) } }) { save() }
    }
    if (pickingDuration) DurationDialog(minutes.toLongOrNull() ?: 30, { pickingDuration = false }) {
        pickedMinutes = "$it"
        pickingDuration = false
    }
}

@Composable
private fun RepeatSection(
    repeat: Recurrence?, read: Boolean, deadline: LocalDateTime?, start: NextStart, ignored: Boolean,
    onPick: (Recurrence?) -> Unit, onStart: (NextStart) -> Unit, onIgnore: (Boolean) -> Unit,
) {
        FormCard {
            FieldRow("Repeat") {
                ReadTint(read) {
                    Pick(REPEAT_PRESETS.firstOrNull { it.first == repeat?.let { r -> r.unit to r.weekdays } }?.second ?: "Custom", REPEAT_PRESETS) { picked ->
                        val after = repeat?.afterDone == true
                        onPick(picked?.let { (unit, weekdays) ->
                            // Picking what it already is keeps its days, end and count.
                            repeat?.takeIf { it.unit == unit && it.weekdays == weekdays }
                                ?: Recurrence(1, unit, afterDone = after, weekdays = weekdays)
                        })
                    }
                }
            }
        repeat?.let { rule ->
            HabitChoices(rule, start, deadline != null,
                offerNotBefore = deadline?.let(::canWaitForTheDay) == true,
                onAfterDone = { onPick(rule.copy(afterDone = it)) }, onStart = onStart)
            SwitchRow("Auto-ignore", ignored, onIgnore)
        }
        repeat?.takeIf { !it.weekdays }?.let { rule ->
            EveryStepper(rule.every, rule.unit.name.lowercase()) { onPick(rule.copy(every = it)) }
            if (rule.unit == Recurrence.Unit.DAY) TimesStepper(rule.times) { onPick(rule.timesPer(it)) }
        }
        repeat?.takeIf { it.unit == Recurrence.Unit.MONTH }?.let { rule -> deadline?.toLocalDate()?.let { date ->
            Choices(monthPatterns(date), Triple(rule.days, rule.positions, rule.monthDays)) { (days, positions, monthDays) ->
                onPick(rule.copy(days = days, positions = positions, monthDays = monthDays))
            }
        } }
        repeat?.takeIf { it.unit == Recurrence.Unit.WEEK }?.let { rule ->
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DayOfWeek.values().forEach { day ->
                    FilterChip(selected = day in rule.days, label = { Text(shortDay(day)) }, onClick = {
                        onPick(rule.copy(days = if (day in rule.days) rule.days - day else rule.days + day))
                    })
                }
            }
        }
        repeat?.let { rule ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DateButton(rule.until, "Ends") {
                    onPick(rule.copy(until = it))
                }
                if (rule.until != null) {
                    TextButton(onClick = {
                        onPick(rule.copy(until = null))
                    }) { Text("Clear") }
                }
            }
            OutlinedTextField(rule.count?.toString().orEmpty(), { text ->
                onPick(rule.copy(count = text.toIntOrNull()?.takeIf { it in 1..100_000 }))
            }, label = { Text("Times left") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
        }
        }
}

/** Puts the form's event in the chosen calendar; says why when it cannot. */
private fun putEvent(events: EventSink?, draft: EventDraft, title: String, location: String, zone: ZoneId): String? {
    val writable = events?.calendars?.filter { it.writable }.orEmpty()
    val calendar = writable.find { it.id == draft.calendarId } ?: writable.firstOrNull()
    val made = draft.toEvent(title, location, zone)
    return when {
        events == null || calendar == null -> "No calendar can take an event."
        made == null -> "The end must be after the start."
        !events.add(calendar.id, made) -> "Couldn't add the event."
        else -> null
    }
}

/** The editor's circle: what was typed is saved, then the task is finished or reopened. */
private suspend fun saveAndMark(
    context: Context, db: LifeOpsDatabase, task: OwnedTaskEntity, draft: TaskDraft, zone: ZoneId,
) {
    saveEdit(db, OwnedTaskRepository(db), task, draft, zone)
    TaskCompletion.set(context, db, task.id, !task.completed)
}

/** The tags a form opens with: the task's, or those of the one a new task follows. */
private fun startingTags(task: OwnedTaskEntity?, follows: OwnedTaskEntity?): List<String> = (task ?: follows)?.tags.orEmpty()

private val TagPickSaver = listSaver<TagPick, String>(
    save = { listOf(it.added, it.removed) },
    restore = { TagPick(it[0], it[1]) },
)

/** The phone's own calendars, once the Calendar tab may use them. */
@Composable
private fun phoneEvents(): EventSink? {
    val context = LocalContext.current
    val calendars by produceState(emptyList<CalCalendar>(), context) {
        if (PhoneCalendar.isOn(context) && PhoneCalendar.hasPermission(context)) {
            value = withContext(Dispatchers.IO) { PhoneCalendar.counted(context) }
        }
    }
    return EventSink(calendars) { id, event -> PhoneCalendar.add(context, id, event) }.takeIf { calendars.isNotEmpty() }
}

private val EventSaver = listSaver<EventDraft, Any>(
    save = {
        listOf(it.start.toString(), it.end.toString(), it.allDay, it.repeat.name, it.calendarId ?: -1L,
            it.busy?.toString().orEmpty(), it.travelBefore, it.travelAfter, encodeTags(it.tags).orEmpty())
    },
    restore = {
        EventDraft(LocalDateTime.parse(it[0] as String), LocalDateTime.parse(it[1] as String), it[2] as Boolean,
            Repeat.valueOf(it[3] as String), (it[4] as Long).takeIf { id -> id >= 0 },
            (it[5] as String).toBooleanStrictOrNull(), it[6] as Int, it[7] as Int, decodeTags(it[8] as String))
    },
)

/** Editing shows the task's own estimate until its kind changes; a new task shows what was learned. */
internal fun startingMinutes(task: OwnedTaskEntity?, kind: String, learnedMillis: Long): Long =
    if (task != null && kind == task.kind.orEmpty()) (task.estimatedDurationMillis / 60_000).coerceAtLeast(1)
    else learnedMillis / 60_000

internal fun blockMinutes(task: OwnedTaskEntity?): Long =
    ((task?.minimumBlockMillis ?: (15 * 60_000L)) / 60_000).coerceAtLeast(1)

/** [block] is 0 for work that cannot be split. A length the form did not change is kept to the millisecond. */
internal fun minimumBlockMillis(block: Long, task: OwnedTaskEntity?): Long = when {
    task != null && (block == 0L || block == blockMinutes(task)) -> task.minimumBlockMillis
    block == 0L -> 15 * 60_000L
    else -> block * 60_000
}

private val RepeatSaver = Saver<Recurrence?, String>(save = { it?.toJson().orEmpty() }, restore = { Recurrence.parse(it) })

private val DetailsSaver = listSaver<TaskDetails, Any>(
    save = { listOf(it.notes.orEmpty(), it.location.orEmpty(), it.colour.orEmpty(), it.bufferBeforeMinutes, it.bufferAfterMinutes) },
    restore = {
        fun text(at: Int) = (it[at] as String).takeIf { value -> value.isNotEmpty() }
        TaskDetails(text(0), text(1), text(2), it[3] as Int, it[4] as Int)
    },
)

/** What the edit form would save for [task] with nothing touched. */
internal fun openedForm(task: OwnedTaskEntity, zone: ZoneId): OpenedForm {
    val deadline = task.deadlineEpochMillis?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) }
    val rule = savedRule(Recurrence.parse(task.recurrenceJson), deadline, task, zone)
    val from = task.earliestStartEpochMillis.takeIf {
        it > System.currentTimeMillis() || Recurrence.parse(task.recurrenceJson)?.leadMinutes != null
    }
    val kind = task.kind.orEmpty()
    return OpenedForm(
        task, task.title, startingMinutes(task, kind, 0) * 60_000,
        deadline?.atZone(zone)?.toInstant()?.toEpochMilli(), task.priority, rule, kind, task.estimateGuessed,
        TaskOptions(
            availableFrom = from, tags = task.tags, hours = task.hoursSpec.orEmpty(),
            wholeBlock = task.wholeBlock, dropIfMissed = savedIgnore(null, rule, task.recurrenceJson, task.dropIfMissed),
            minimumBlockMillis = minimumBlockMillis(if (task.wholeBlock) 0 else blockMinutes(task), task),
            details = TaskDetails(task.notes, task.location, task.colour, task.bufferBeforeMinutes, task.bufferAfterMinutes),
        ),
    )
}

/** A monthly rule follows its due date to another day, and otherwise keeps its day:
 * the 31st stays the 31st when edited in a short month. */
internal fun savedRule(rule: Recurrence?, deadline: LocalDateTime?, task: OwnedTaskEntity?, zone: ZoneId): Recurrence? {
    if (rule == null || rule.unit != Recurrence.Unit.MONTH) return rule
    val before = task?.deadlineEpochMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    val kept = Recurrence.parse(task?.recurrenceJson)
        ?.takeIf { it.unit == Recurrence.Unit.MONTH && before == deadline?.toLocalDate() }?.dayOfMonth
    return rule.copy(dayOfMonth = kept ?: deadline?.dayOfMonth ?: rule.dayOfMonth)
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FieldRow(label: String, value: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        // The label is measured first, so wide values wrap beside it instead of squeezing it.
        Text(label, Modifier.padding(end = 12.dp))
        // A value too wide for one line, with a large font, goes on to the next.
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.End) { value() }
    }
}

/** A value that opens its choices. */
@Composable
private fun <T> Pick(shown: String, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text(shown) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (value, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { open = false; onPick(value) })
            }
        }
    }
}

@Composable
private fun <T> Choices(options: List<Pair<T, String>>, selected: T, onPick: (T) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(selected = selected == value, onClick = { onPick(value) }, label = { Text(label) })
        }
    }
}

private fun shortDay(day: DayOfWeek) = day.getDisplayName(TextStyle.SHORT, Locale.US)

fun repeatLabel(recurrenceJson: String?): String? = Recurrence.parse(recurrenceJson)?.let {
    val unit = if (it.weekdays) "weekday" else it.unit.name.lowercase()
    val days = it.days.sorted().joinToString(", ", transform = ::shortDay)
    val which = it.positions.sorted().joinToString(", ", transform = ::ordinal)
    val dates = it.monthDays.sorted().joinToString(", ") { day -> if (day < 0) "${ordinal(day)} day" else "$day" }
    val months = it.months.sorted().joinToString(", ") { month -> Month.of(month).getDisplayName(TextStyle.SHORT, Locale.US) }
    val on = listOf(which, days, dates).filter(String::isNotEmpty).joinToString(" ")
    (if (it.times > 1) timesSentence(it) else
        (if (it.every == 1) "Every $unit" else "Every ${it.every} ${unit}s") +
            (if (on.isEmpty()) "" else " on $on") + (if (months.isEmpty()) "" else " in $months") +
            (if (it.afterDone) " after done" else "")) + (it.until?.let { date -> " until $date" } ?: "") +
        (it.count?.let { left -> ", $left left" } ?: "")
}

/** "2nd"; negative numbers count from the end, so -1 is "last". */
private fun ordinal(n: Int): String {
    if (n == -1) return "last"
    val size = abs(n)
    val suffix = if (size % 100 in 11..13) "th" else when (size % 10) { 1 -> "st"; 2 -> "nd"; 3 -> "rd"; else -> "th" }
    return "$size$suffix" + if (n < 0) " last" else ""
}

/** The ways a monthly repeat can follow [date]: its number, its weekday, or the month's end. */
private fun monthPatterns(date: LocalDate): List<Pair<Triple<Set<DayOfWeek>, Set<Int>, Set<Int>>, String>> {
    val day = setOf(date.dayOfWeek)
    val nth = (date.dayOfMonth - 1) / 7 + 1
    val none = emptySet<Int>()
    return listOfNotNull(
        Triple(emptySet<DayOfWeek>(), none, none) to "Day ${date.dayOfMonth}",
        Triple(day, setOf(nth), none) to "${ordinal(nth)} ${shortDay(date.dayOfWeek)}",
        (Triple(day, setOf(-1), none) to "Last ${shortDay(date.dayOfWeek)}")
            .takeIf { date.dayOfMonth + 7 > date.lengthOfMonth() },
        (Triple(emptySet<DayOfWeek>(), none, setOf(-1)) to "Last day")
            .takeIf { date.dayOfMonth == date.lengthOfMonth() },
    )
}
