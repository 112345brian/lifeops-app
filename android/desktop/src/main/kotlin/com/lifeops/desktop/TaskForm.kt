package com.lifeops.desktop

import com.lifeops.briefing.ui.BufferCard
import com.lifeops.briefing.ui.ColourCard
import com.lifeops.briefing.ui.DateValue
import com.lifeops.briefing.ui.EditorHeader
import com.lifeops.briefing.ui.EditorTheme
import com.lifeops.briefing.ui.EditorTitle
import com.lifeops.briefing.ui.LocalSecondColumn
import com.lifeops.briefing.ui.LocationCard
import com.lifeops.briefing.ui.NotesCard
import com.lifeops.briefing.ui.SentenceCard
import com.lifeops.briefing.ui.SentenceRow
import com.lifeops.briefing.ui.SettingCard
import com.lifeops.briefing.ui.SplitCard
import com.lifeops.briefing.ui.StartRow
import com.lifeops.briefing.ui.TagsCard
import com.lifeops.briefing.ui.TimeValue
import com.lifeops.briefing.tags.matchTags
import com.lifeops.briefing.tags.cleanTag
import com.lifeops.briefing.eventCostItem
import com.lifeops.briefing.costChange
import com.lifeops.briefing.PlannedCost
import com.lifeops.briefing.ui.LocalCosts
import com.lifeops.briefing.ui.rememberOpenSections
import com.lifeops.briefing.ui.FormIcons
import com.lifeops.briefing.ui.FormSection
import com.lifeops.briefing.ui.EventExtras
import com.lifeops.briefing.tags.tagMinutes
import com.lifeops.briefing.tags.tagPriority
import com.lifeops.briefing.ui.LocalTags
import com.lifeops.briefing.ui.tagged
import com.lifeops.briefing.ui.TagChips
import com.lifeops.briefing.ui.TagPick
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.ui.asTypedToggle
import com.lifeops.briefing.ui.DependencyField
import com.lifeops.briefing.ui.EventDraft
import com.lifeops.briefing.ui.EventFields
import com.lifeops.briefing.ui.EventSink
import com.lifeops.briefing.ui.KindSwitch
import com.lifeops.briefing.ui.RoundCheck
import com.lifeops.briefing.ui.DurationDialog
import com.lifeops.briefing.ui.NextStart
import com.lifeops.briefing.ui.Opens
import com.lifeops.briefing.ui.PanelMenu
import com.lifeops.briefing.ui.SwitchRow
import com.lifeops.briefing.ui.autoIgnore
import com.lifeops.briefing.ui.canWaitForTheDay
import com.lifeops.briefing.ui.defaultRepeatDue
import com.lifeops.briefing.ui.FormDraft
import com.lifeops.briefing.ui.FormFields
import com.lifeops.briefing.ui.formDraft
import com.lifeops.briefing.ui.needsDue
import com.lifeops.briefing.ui.pinsWhenFixed
import com.lifeops.briefing.ui.isAutoScheduled
import com.lifeops.briefing.ui.nextStart
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pins
import com.lifeops.briefing.scheduling.TimeSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.produceState
import java.time.Duration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import com.lifeops.briefing.ui.LocalCloseGuard
import com.lifeops.briefing.ui.LocalPanelWide
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import com.lifeops.briefing.PastTask
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.details
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.learnedEstimate
import com.lifeops.briefing.suggestDuration
import com.lifeops.briefing.Field
import com.lifeops.briefing.Filled
import com.lifeops.briefing.suggestDetails
import com.lifeops.briefing.ui.SuggestionChips
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.parseQuickAdd
import com.lifeops.briefing.tasks.wholesIn
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What the form saves, in the words [TaskStore] reads. */
data class TaskFormResult(
    val title: String,
    /** Null: not given, so learned. */
    val minutes: Long?,
    /** "2027-01-04 17:00", blank for none. */
    val due: String,
    val priority: Int,
    /** Blank for none. */
    val kind: String,
    /** The repeat read from a new task's line. */
    val recurrenceJson: String?,
    /** Null: left alone. */
    val availableFrom: String?,
    val tags: List<String>,
    val extras: TaskExtras,
)

/** Add a task, or change [task]: the phone's form. Only the title is needed. A new
 * task's line is read ("essay 2h friday"); what is picked below wins over it. */
@Composable
internal fun TaskForm(
    task: SyncTask?,
    past: List<PastTask>,
    sets: HourSets,
    /** Tags already in use, to pick from. */
    tagNames: List<String>,
    onClose: () -> Unit,
    /** An existing task's state and actions, under its fields. */
    panel: (@Composable () -> Unit)? = null,
    /** An existing task's "I've completed" card. */
    progress: (@Composable () -> Unit)? = null,
    /** An existing task's buttons that stay under its name, outside what scrolls. */
    pinned: (@Composable () -> Unit)? = null,
    /** An existing task's "Waits for" list, which saves at once; null leaves the form's own field. */
    waitsList: (@Composable () -> Unit)? = null,
    /** A saved task's subtask card. */
    subtasks: (@Composable () -> Unit)? = null,
    /** Asks Claude for the total; null where nothing can. */
    spark: (() -> Unit)? = null,
    /** Where the calendar has a task now, for turning auto-schedule off. */
    scheduled: (String) -> List<TimeSpan> = { emptyList() },
    /** Whether a new task can be sent to be broken down. */
    canBreakDown: Boolean = false,
    /** For a new task: the one it waits for. It starts with the same tags and hours. */
    /** The tag of the page a new task is added from. */
    inTag: String? = null,
    follows: SyncTask? = null,
    /** Every task, to choose what this one waits for. */
    tasks: List<SyncTask> = emptyList(),
    /** Where an event can be put; without a writable calendar there is no Event/Task switch. */
    events: EventSink? = null,
    /** For a new item: the time picked on the calendar. A task is fixed there unless auto-scheduled. */
    at: TimeSpan? = null,
    /** Takes over the menu's Delete; null saves it as the form's own action. */
    deleteLater: (() -> Unit)? = null,
    /** Told before each save whether another task is wanted after it; adds the round button. */
    another: ((Boolean) -> Unit)? = null,
    /** More entries for the menu of a saved task: timing it. */
    menu: List<Pair<String, () -> Unit>> = emptyList(),
    /** A new item that went to the calendar. */
    onEventAdded: () -> Unit = onClose,
    onSave: (TaskFormResult) -> Unit,
) {
    val zone = ZoneId.systemDefault()
    fun local(at: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(at), zone)
    var problem by remember { mutableStateOf<String?>(null) }
    val held = remember { task?.let { dependencyIds(it.dependenciesJson) } ?: listOfNotNull(follows?.id) }
    var waits by remember { mutableStateOf(held) }
    var asEvent by remember { mutableStateOf(false) }
    var budget by remember { mutableStateOf("") }
    val costs = LocalCosts.current
    var event by remember {
        mutableStateOf(at?.let { EventDraft.over(it, zone) } ?: EventDraft.at(LocalDateTime.now()))
    }
    val writable = events?.calendars?.filter { it.writable }.orEmpty()
    var autoPicked by remember { mutableStateOf(at?.let { false }) }
    // Null leaves the task's locked times.
    var fixedPins by remember { mutableStateOf(at?.let { encodePins(listOf(it)) }) }
    var ignorePicked by remember { mutableStateOf<Boolean?>(null) }
    var startPicked by remember { mutableStateOf<NextStart?>(null) }
    var pickingDuration by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf(task?.title.orEmpty()) }
    var asTyped by remember { mutableStateOf(false) }
    // Null until the user gives one; what is shown meanwhile is learned.
    // A total taken or rescaled meanwhile replaces what the form held.
    var pickedMinutes by remember(task?.takeIf { !it.estimateGuessed }?.estimatedDurationMillis) {
        mutableStateOf(task?.takeIf { !it.estimateGuessed }?.let { it.estimatedDurationMillis / 60_000 })
    }
    var typedKind by remember { mutableStateOf(task?.let { it.kind.orEmpty() }) }
    var pickedDeadline by remember { mutableStateOf(task?.deadlineEpochMillis?.let(::local)) }
    var deadlineCleared by remember { mutableStateOf(false) }
    var pickedPriority by remember { mutableStateOf(task?.priority?.coerceIn(-1, 2)) }
    var pickedRepeat by remember { mutableStateOf(Recurrence.parse(task?.recurrenceJson)) }
    var repeatPicked by remember { mutableStateOf(false) }
    // Shown only while it is still ahead.
    val shownFrom = remember {
        task?.earliestStartEpochMillis?.takeIf { it > System.currentTimeMillis() }?.let { dueText(it) }.orEmpty()
    }
    var from by remember { mutableStateOf(task?.earliestStartEpochMillis?.takeIf { shownFrom.isNotEmpty() }?.let(::local)) }
    var fromCleared by remember { mutableStateOf(false) }
    var tagPick by remember { mutableStateOf(TagPick()) }
    val heldTags = remember { (task ?: follows)?.tags.orEmpty().ifEmpty { if (task == null) listOfNotNull(inTag) else emptyList() } }
    val knownTags = LocalTags.current
    // The stored form, so that several sets keep apart.
    var hours by remember { mutableStateOf((task ?: follows)?.hoursSpec.orEmpty()) }
    var block by remember {
        mutableStateOf(if (task?.wholeBlock == true) 0L else (task?.minimumBlockMillis ?: (15 * 60_000L)) / 60_000)
    }
    var blockPicked by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(task?.details ?: TaskDetails()) }
    // A new task shows the default buffer until one is picked.
    var pickedBefore by remember { mutableStateOf<Int?>(null) }
    var pickedAfter by remember { mutableStateOf<Int?>(null) }
    val buffered = if (task != null) details else details.copy(
        bufferBeforeMinutes = pickedBefore ?: sets.bufferMinutes, bufferAfterMinutes = pickedAfter ?: sets.bufferMinutes,
    )

    // A new task's line is read; a picked field wins over it.
    val found = if (task == null) parseQuickAdd(title, LocalDateTime.now(), wholesIn(tasks)).takeIf { it.understoodSomething } else null
    val read = found.takeUnless { asTyped }
    val tags = tagPick.applied(heldTags, read?.tags.orEmpty(), tagNames)
    var typedTag by remember { mutableStateOf("") }
    val savedTags = cleanTag(typedTag)?.let { matchTags(tags + it, tagNames) } ?: tags
    // What the tags would give a new task, shown until something is picked.
    val tagLength = if (task == null) tagMinutes(tags, knownTags) else null
    val guess = if (typedKind == null) suggestKind(read?.title ?: title, past) else null
    val kind = typedKind ?: guess?.kind.orEmpty()
    val wanted = read?.title ?: title
    val learned = remember(wanted, kind, past) {
        if (task == null) suggestDuration(wanted, kind, past) else learnedEstimate(kind, past)
    }
    val minutes = pickedMinutes ?: read?.minutes
    val priority = pickedPriority ?: read?.priority ?: 0
    val shownPriority = pickedPriority ?: read?.priority
        ?: (if (task == null) tagPriority(tags, knownTags) else null) ?: 0
    val opens = from ?: read?.startAt?.takeUnless { fromCleared }
    val readRepeat = read?.repeat?.toJson(read.deadline)
    val repeat = if (repeatPicked) pickedRepeat else pickedRepeat ?: Recurrence.parse(readRepeat)
    val wasAuto = remember(task?.pinnedBlocksJson) { task?.let(::isAutoScheduled) ?: true }
    val auto = autoPicked ?: wasAuto
    val needsDue = needsDue(auto, repeat, task?.recurrenceJson, task?.deadlineEpochMillis?.let(::local))
    val deadline = pickedDeadline ?: read?.deadline.takeUnless { deadlineCleared }
        ?: if (needsDue && !deadlineCleared) defaultRepeatDue(LocalDate.now()) else null
    val storedRule = Recurrence.parse(task?.recurrenceJson)
    val storedDue = task?.deadlineEpochMillis?.let(::local)
    val storedStart = nextStart(storedRule, storedDue)
    val habitStart = repeat?.afterDone == true && (startPicked ?: storedStart) == NextStart.NOT_BEFORE && deadline != null
    val ignored = autoIgnore(ignorePicked, repeat, storedRule, task?.dropIfMissed ?: false)
    val spans = pins(fixedPins ?: task?.pinnedBlocksJson ?: "[]", task?.completed == true)
    // The planner runs off the UI thread.
    val planned by produceState(emptyList<TimeSpan>(), task?.id) {
        value = withContext(Dispatchers.IO) { runCatching { task?.let { scheduled(it.id) } }.getOrNull().orEmpty() }
    }

    fun draft() = formDraft(
        FormFields(
            read?.title ?: title, auto, wasAuto, fixedPins, spans, task?.spentDurationMillis ?: 0, minutes, deadline,
            hours, repeat, task?.recurrenceJson, storedDue, task?.dropIfMissed ?: false, ignorePicked, startPicked,
        ),
        sets,
    )

    var breakDown by remember { mutableStateOf(false) }
    // Everything that can be typed or picked, to tell whether closing would lose anything.
    val entered = listOf(
        title, pickedMinutes, typedKind, pickedDeadline, deadlineCleared, pickedPriority, pickedRepeat, from, fromCleared,
        tagPick, hours, block, details, pickedBefore, pickedAfter, waits, autoPicked, fixedPins, ignorePicked,
        startPicked, asEvent, event,
    )
    val untouched = remember { entered }
    val guard = LocalCloseGuard.current
    SideEffect { guard?.dirty = entered != untouched }
    val offers = if (task != null) emptyList() else {
        val filled = Filled(tags, details.location.orEmpty(), hours, deadline != null || deadlineCleared)
        val length = minutes ?: tagLength ?: (learned.millis / 60_000)
        remember(wanted, past, length, filled, sets) {
            suggestDetails(wanted, past, length, filled, sets, LocalDateTime.now(), zone)
        }.filter { canBreakDown || it.field != Field.BREAKDOWN }
    }

    fun result(draft: FormDraft = draft()): TaskFormResult {
        // Blank is "now", which drops how early the repeat opens.
        val fromText = when (val choice = draft.opens) {
            Opens.Keep -> opens?.let(::dueInput).orEmpty()
            Opens.Now -> ""
            is Opens.At -> dueInput(choice.time)
        }
        val unchanged = draft.opens == Opens.Keep && task != null && fromText == shownFrom
        val extras = TaskExtras(
            hours = hours,
            // An unusual length from elsewhere is left unless one is picked.
            wholeBlock = (block == 0L).takeIf { blockPicked },
            minimumBlockMillis = ((if (block == 0L) 15 else block) * 60_000).takeIf { blockPicked },
            dropIfMissed = draft.dropIfMissed,
            pins = draft.lockTo,
            repeat = if (repeatPicked) pickedRepeat?.toJson().orEmpty() else null,
            details = buffered,
            // With the list on screen, links are saved there and the form leaves them alone.
            waitsFor = waits.filter { id -> tasks.any { it.id == id } || id == follows?.id }.takeIf { waitsList == null },
            breakDown = breakDown && offers.any { it.field == Field.BREAKDOWN },
            priorityPicked = task == null && (pickedPriority ?: read?.priority) == 0,
            partOf = read?.partOf,
        )
        return TaskFormResult(
            read?.title ?: title, draft.minutes, deadline?.let(::dueInput).orEmpty(), priority, kind, readRepeat,
            fromText.takeIf { !unchanged && !(task == null && it.isEmpty()) }, savedTags, extras,
        )
    }

    // The fields as the form opened, before anything was touched.
    val opened = remember { task?.let { result() } }

    fun save(action: FormAction? = null, again: Boolean = false) {
        another?.invoke(again)
        if (asEvent && action == null) {
            if (title.isBlank()) return
            val calendar = writable.find { it.id == event.calendarId } ?: writable.firstOrNull()
            val made = event.toEvent(title, details.location.orEmpty(), zone)
            problem = when {
                calendar == null -> "No calendar can take an event."
                made == null -> "The end must be after the start."
                events?.add?.invoke(calendar.id, made) != true -> "Couldn't add the event."
                else -> null
            }
            if (problem != null) return
            if (budget.isNotEmpty()) costs?.change?.invoke(mapOf(costChange(PlannedCost(eventCostItem(event.start.toLocalDate(), title.trim()), title.trim(),
                budget.toInt(), "", event.start.toLocalDate(),
                if (event.allDay) null else event.start.hour * 60 + event.start.minute))))
            // A converted task is the event now.
            val stored = opened
            if (stored == null) onEventAdded() else onSave(stored.copy(extras = stored.extras.copy(opened = stored, action = FormAction.DELETE)))
            return
        }
        val draft = draft()
        problem = draft.problem
        if (problem != null) return
        val saved = result(draft)
        onSave(saved.copy(extras = saved.extras.copy(opened = opened, action = action)))
    }

    /** The menu acts on the task as it is stored, not on what is half typed. */
    fun menu(action: FormAction) {
        opened?.let { onSave(it.copy(extras = it.extras.copy(opened = it, action = action))) }
    }

    fun toggleAuto(on: Boolean) {
        autoPicked = on
        if (!on && wasAuto && fixedPins == null) {
            fixedPins = pinsWhenFixed(planned, minutes, learned.millis, LocalDateTime.now(), zone)
        }
    }


    val titleFocus = remember { FocusRequester() }
    if (task == null) LaunchedEffect(Unit) { titleFocus.requestFocus() }

    val readStart = from == null && !fromCleared && read?.startAt != null
    val fromLine = !repeatPicked && read?.repeat != null
    // A saved task shows everything. For a new one the rest waits behind "More options", but what
    // already says something shows without it.
    val moreSection = FormSection("more", "More options", FormIcons.More, task != null)
    val startSection = FormSection("start", "Can be started", FormIcons.Clock, opens != null && from != null || readStart)
    val repeatSection = FormSection("repeat", "Repeat", FormIcons.Repeat, repeat != null)
    val bufferSection = FormSection("buffers", "Buffers", FormIcons.Ruler,
        listOf(buffered.bufferBeforeMinutes, buffered.bufferAfterMinutes).any { it != 0 && it != sets.bufferMinutes })
    val waitsSection = FormSection("waits", "Waits for", FormIcons.Waits, waits.isNotEmpty()).takeIf { waitsList == null }
    val placeSection = FormSection("place", "Location", FormIcons.Place, !details.location.isNullOrEmpty())
    val open = rememberOpenSections(task?.id,
        listOfNotNull(startSection, repeatSection, bufferSection, waitsSection, placeSection))
    val more = open.shows(moreSection)
    fun shows(section: FormSection?) = section != null && (more || open.shows(section))
    // A saved task's panel and the further options go beside the rest in a wide window.
    val beside = !asEvent && (more || panel != null)
    val wide = LocalPanelWide.current && beside
    val second = LocalSecondColumn.current
    SideEffect { second?.value = beside }

    EditorTheme {
    Column(Modifier.padding(horizontal = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        EditorHeader({ guard?.request() ?: onClose() }, if (task == null) "Add" else "Save", title.isNotBlank(),
            another?.takeIf { !asEvent || task == null }?.let { { save(again = true) } }, { save() },
            state = task?.let {
                when {
                    it.completed -> "Completed"
                    !auto -> "Fixed time"
                    else -> planned.firstOrNull()?.let { span ->
                        "Scheduled " + DateTimeFormatter.ofPattern("EEE h:mm a").format(span.start.atZone(zone))
                    } ?: "Not scheduled"
                }
            },
            menu = task?.let { held -> {
                PanelMenu(
                    extra = menu,
                    onConvert = {
                        planned.firstOrNull()?.let {
                            val start = LocalDateTime.ofInstant(it.start, zone)
                            event = EventDraft(start, start.plusMinutes(minutes?.coerceAtLeast(1) ?: 60))
                        }
                        event = event.copy(tags = tags)
                        asEvent = true
                    }.takeIf { writable.isNotEmpty() },
                    autoIgnore = ignored.takeIf { repeat != null || held.dropIfMissed },
                    onAutoIgnore = { ignorePicked = it },
                    onDuplicate = { menu(FormAction.DUPLICATE) },
                    onDelete = { if (deleteLater == null) menu(FormAction.DELETE) else deleteLater() },
                )
            } })
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorTitle(title, { title = it }, if (asEvent) "Event name" else "Task name", titleFocus, { save() },
                asTypedToggle(found != null && !asEvent, asTyped) { asTyped = !asTyped },
                struck = task?.completed == true,
                leading = task?.let { held ->
                    {
                        RoundCheck(held.completed, MaterialTheme.colorScheme.primary, "Done") {
                            save(if (held.completed) FormAction.REOPEN else FormAction.COMPLETE)
                        }
                    }
                })
            if (!asEvent) pinned?.invoke()
            if (!asEvent) read?.partOfTitle?.let { Text("$it waits for this", style = MaterialTheme.typography.bodySmall) }
            if (writable.isNotEmpty() && (task == null || asEvent)) KindSwitch(asEvent) {
                asEvent = it
                if (it) event = event.tagged(tags, knownTags)
            }
            if (asEvent) {
                EventFields(event, writable, dial = false) { event = it }
                EventExtras(event, { event = it }, details.location.orEmpty(), { details = details.copy(location = it) },
                    budget, { budget = it })
            } else {
            val basics: @Composable () -> Unit = {
            TagsCard(savedTags) { TagChips(tags, tagNames, onTyping = { typedTag = it }) { tag, on -> tagPick = tagPick.toggled(tag, on) } }
            SettingCard(FormIcons.Sparkle) {
                SwitchRow("Auto-schedule", auto, ::toggleAuto)
                if (!auto && spans.isNotEmpty()) {
                    val start = LocalDateTime.ofInstant(spans.first().start, zone)
                    val end = LocalDateTime.ofInstant(spans.last().end, zone)
                    fun fix(from: LocalDateTime, to: LocalDateTime) {
                        if (to <= from) {
                            problem = "The end must be after the start."
                            return
                        }
                        problem = null
                        fixedPins = encodePins(listOf(TimeSpan(from.atZone(zone).toInstant(), to.atZone(zone).toInstant())))
                    }
                    // A new start keeps the length.
                    fun move(to: LocalDateTime) = fix(to, to.plus(Duration.between(start, end)))
                    SentenceRow("Starts") {
                        DateValue(start.toLocalDate(), "Date") { move(it.atTime(start.toLocalTime())) }
                        TimeValue(start.toLocalTime(), dial = false) { move(start.toLocalDate().atTime(it)) }
                    }
                    SentenceRow("Ends") {
                        DateValue(end.toLocalDate(), "Date") { fix(start, it.atTime(end.toLocalTime())) }
                        TimeValue(end.toLocalTime(), dial = false) { fix(start, end.toLocalDate().atTime(it)) }
                    }
                }
            }

            SentenceCard(
                auto = auto,
                duration = if (task?.noOwnWork == true && pickedMinutes == null) "None"
                    else durationWords((minutes?.takeIf { it > 0 } ?: tagLength ?: (learned.millis / 60_000)) * 60_000),
                durationRead = pickedMinutes == null && read?.minutes != null,
                onDuration = { pickingDuration = true }, spark = spark,
                why = learned.why?.takeIf { pickedMinutes == null && read?.minutes == null && tagLength == null },
                sets = sets, hours = hours, onHours = { hours = it },
                priority = shownPriority.coerceIn(-1, 2), priorityRead = pickedPriority == null && read?.priority != null,
                onPriority = { pickedPriority = it },
                due = deadline, dueRead = pickedDeadline == null && read?.deadline != null,
                onDue = { pickedDeadline = it; deadlineCleared = it == null }, dial = false,
                started = if (!shows(startSection)) null else ({
                    val shown = if (habitStart) deadline?.toLocalDate()?.atStartOfDay() else opens
                    StartRow(shown, readStart && !habitStart, dial = false,
                        onDate = {
                            from = it.atTime(shown?.toLocalTime() ?: LocalTime.MIDNIGHT)
                            startPicked = NextStart.OTHER
                            fromCleared = false
                        },
                        onTime = {
                            from = (shown?.toLocalDate() ?: LocalDate.now()).atTime(it)
                            startPicked = NextStart.OTHER
                        },
                        onClear = { from = null; fromCleared = true; startPicked = NextStart.OTHER })
                }),
                more = more, onMore = if (task != null) null else ({ open.toggle("more") }),
            )
            SuggestionChips(offers, breakDown, { breakDown = it }) { offer ->
                when (offer.field) {
                    Field.TAG -> tagPick = tagPick.toggled(offer.value, true)
                    Field.PLACE -> details = details.copy(location = offer.value)
                    Field.HOURS -> hours = offer.value
                    Field.DUE -> pickedDeadline = LocalDateTime.parse(offer.value)
                    Field.BREAKDOWN -> Unit
                }
            }
            if (shows(repeatSection)) SettingCard(FormIcons.Repeat) {
                RepeatFields(repeat, deadline != null, startPicked ?: storedStart, read = fromLine,
                    offerNotBefore = deadline?.let(::canWaitForTheDay) == true,
                    onStart = {
                        pickedRepeat = repeat?.copy(leadMinutes = null)
                        repeatPicked = true
                        startPicked = it
                        if (it == NextStart.NEXT_DAY) from = null
                    }) { pickedRepeat = it; repeatPicked = true }
                if (repeat != null) SwitchRow("Auto-ignore", ignored) { ignorePicked = it }
            }
            if (more) SplitCard(block, { block = if (it) 15L else 0L; blockPicked = true }) { block = it; blockPicked = true }
            if (shows(bufferSection)) BufferCard(buffered.bufferBeforeMinutes, buffered.bufferAfterMinutes,
                task?.bufferBeforeMinutes to task?.bufferAfterMinutes,
                onBefore = { pickedBefore = it; details = details.copy(bufferBeforeMinutes = it) },
                onAfter = { pickedAfter = it; details = details.copy(bufferAfterMinutes = it) })
            progress?.invoke()
            subtasks?.invoke()
            waitsList?.let { list -> SettingCard(FormIcons.Waits) { list() } }
            if (shows(waitsSection)) SettingCard(FormIcons.Waits) { DependencyField(task?.id, tasks, waits) { waits = it } }
            }
            val rest: @Composable () -> Unit = {
                if (shows(placeSection)) LocationCard(details.location.orEmpty()) { details = details.copy(location = it) }
                ColourCard(details.colour) { details = details.copy(colour = it) }
                NotesCard(details.notes.orEmpty()) { details = details.copy(notes = it) }
                panel?.invoke()
            }
            if (wide) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { basics() }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { rest() }
            } else {
                basics()
                rest()
            }
            }
        }
    }
    }
    if (pickingDuration) {
        DurationDialog(minutes ?: (learned.millis / 60_000), { pickingDuration = false }) {
            pickedMinutes = it
            pickingDuration = false
        }
    }
}
