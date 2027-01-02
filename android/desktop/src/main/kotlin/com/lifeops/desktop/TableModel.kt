package com.lifeops.desktop

import com.lifeops.briefing.tasks.TaskTree
import com.lifeops.briefing.tasks.taskTree
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.calendar.pinned
import com.lifeops.briefing.cleanLocation
import com.lifeops.briefing.cleanNotes
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.ui.timesSentence
import com.lifeops.briefing.data.dueAt
import com.lifeops.briefing.data.withLead
import com.lifeops.briefing.durationWords
import com.lifeops.briefing.scheduling.HourSets
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.listGroup
import com.lifeops.briefing.suggestKind
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tags.PRIORITY_PICKED
import com.lifeops.briefing.tags.cleanTags
import com.lifeops.briefing.tags.matchTags
import com.lifeops.briefing.tasks.DefaultPartRules
import com.lifeops.briefing.tasks.LinkResult
import com.lifeops.briefing.tasks.PartRules
import com.lifeops.briefing.tasks.REMOVED_PART
import com.lifeops.briefing.tasks.cleanTitle
import com.lifeops.briefing.tasks.parseDueAt
import com.lifeops.briefing.tasks.parseQuickAdd
import com.lifeops.briefing.tasks.partOrder
import com.lifeops.briefing.tasks.wholesIn
import com.lifeops.briefing.tasks.withPart
import com.lifeops.briefing.tasks.withoutPart
import com.lifeops.briefing.toPastTask
import com.lifeops.briefing.ui.PRIORITIES
import com.lifeops.briefing.ui.savedIgnore
import com.lifeops.briefing.views.BuiltInViews
import com.lifeops.briefing.views.PartTaskViews
import com.lifeops.briefing.views.SavedView
import com.lifeops.briefing.views.SortBy
import com.lifeops.briefing.views.TaskFilter
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.roundToInt

/* What the Table page shows and changes (issue #28), with no Compose in it. */

/** The columns, left to right. A [bulk] one can be set on every selected row at once. */
internal enum class TableColumn(val label: String, val width: Int, val bulk: Boolean = true) {
    DONE("Done", 56),
    TITLE("Title", 280, bulk = false),
    WORK("Work", 72),
    START("Start", 132),
    DUE("Due", 132),
    AT("At", 176),
    REPEAT("Repeat", 140),
    PRIORITY("Priority", 80),
    TAGS("Tags", 160),
    HOURS("Hours", 140),
    PLACE("Place", 130),
    DETAIL("Detail", 220),
    PART_OF("Needed by", 180),
    PARTS("Waits for", 220, bulk = false),
    IN_ORDER("In order", 76),
    WAITING_ON("Waiting on", 160),
    CHECK_AGAIN("Check again", 140),
    /** Where the task came from: shown only. */
    SOURCE("Source", 110, bulk = false),
}

/** The title column is no narrower than this, in dp, however little room there is. */
private const val TITLE_LEAST = 160

/** The columns after the title that a window of 1024 shows whole. */
private val FIRST_SHOWN = listOf(TableColumn.DONE, TableColumn.WORK, TableColumn.START, TableColumn.DUE, TableColumn.AT)

/** How wide [column] is drawn, in dp: wider with larger text, but the title, which stays on
 * screen while the others scroll, takes under half of the [room] dp the table has, and gives way
 * so that the columns up to At are whole. */
internal fun columnWidth(column: TableColumn, fontScale: Float, room: Float): Int {
    fun wide(of: TableColumn) = (of.width * maxOf(1f, fontScale)).roundToInt()
    if (column != TableColumn.TITLE) return wide(column)
    val most = minOf(wide(column), maxOf(TITLE_LEAST, (room * 0.45f).roundToInt()))
    val spare = room.toInt() - FIRST_SHOWN.sumOf(::wide)
    return if (spare < TITLE_LEAST) most else minOf(most, spare)
}

/** What reading and editing a cell needs besides the task. */
internal class TableContext(
    val tasks: List<SyncTask>,
    val sets: HourSets,
    val now: Instant,
    val zone: ZoneId,
    val knownTags: List<String> = emptyList(),
    val rules: PartRules = DefaultPartRules,
) {
    val byId: Map<String, SyncTask> = tasks.associateBy { it.id }
    val wholesOf: Map<String, List<String>> = buildMap<String, MutableList<String>> {
        val tree = TaskTree(tasks)
        tasks.forEach { whole -> tree.children(whole.id).forEach { getOrPut(it) { mutableListOf() }.add(whole.id) } }
    }

    fun with(changed: List<SyncTask>) = TableContext(changed, sets, now, zone, knownTags, rules)

    fun titles(ids: List<String>): String = ids.mapNotNull { byId[it]?.title }.joinToString("; ")
}

private fun TableContext.today() = now.atZone(zone).toLocalDate()

private fun stamp(millis: Long, ctx: TableContext) =
    stampLabel(Instant.ofEpochMilli(millis).atZone(ctx.zone).toLocalDateTime(), ctx.today())

internal fun cellText(task: SyncTask, column: TableColumn, ctx: TableContext): String = when (column) {
    TableColumn.DONE -> if (task.completed) "Done" else ""
    TableColumn.TITLE -> task.title
    TableColumn.WORK -> if (task.noOwnWork) "none" else durationWords(task.estimatedDurationMillis)
    // Zero is "available now", as a blank cell is.
    TableColumn.START -> task.earliestStartEpochMillis.takeIf { it > 0 }?.let { stamp(it, ctx) }.orEmpty()
    TableColumn.DUE -> task.deadlineEpochMillis?.let { stamp(it, ctx) }.orEmpty()
    TableColumn.AT -> task.pinned.joinToString("; ") { spanText(it, ctx) }
    TableColumn.REPEAT -> repeatText(Recurrence.parse(task.recurrenceJson))
    TableColumn.PRIORITY -> PRIORITIES.first { it.first == listGroup(task.priority) }.second
    TableColumn.TAGS -> task.tags.joinToString(", ")
    TableColumn.HOURS -> ctx.sets.label(task.hoursSpec)
    TableColumn.PLACE -> task.location.orEmpty()
    TableColumn.DETAIL -> task.notes.orEmpty()
    TableColumn.PART_OF -> ctx.titles(ctx.wholesOf[task.id].orEmpty())
    TableColumn.PARTS -> ctx.titles(taskTree(ctx.tasks).children(task.id))
    TableColumn.IN_ORDER -> if (task.partsInOrder) "yes" else ""
    TableColumn.WAITING_ON -> task.waitingOn.orEmpty()
    TableColumn.CHECK_AGAIN -> task.checkAgainEpochMillis?.let { stamp(it, ctx) }.orEmpty()
    TableColumn.SOURCE -> task.sourceProvider.orEmpty()
}

/* Typed values. */

private fun spanText(span: TimeSpan, ctx: TableContext): String {
    val from = span.start.atZone(ctx.zone).toLocalDateTime()
    val to = span.end.atZone(ctx.zone).toLocalDateTime()
    return "${stampLabel(from, ctx.today())}-${to.format(CLOCK_TIME)}"
}

private val SPAN = Regex("""(\d{4}-\d{2}-\d{2}) +(\d{1,2}):(\d{2}) *- *(\d{1,2}):(\d{2})""")

/** The day, start and end of "2027-01-04 09:00-10:30" or "Jan 4, 9:00 AM-10:30 AM". */
private fun spanParts(part: String, today: LocalDate): Triple<LocalDate, LocalTime, LocalTime> {
    val why = "A time looks like Jan 4, 9:00 AM-10:30 AM"
    SPAN.matchEntire(part)?.let { found ->
        val (date, h1, m1, h2, m2) = found.destructured
        require(h1.toInt() < 24 && h2.toInt() < 24 && m1.toInt() < 60 && m2.toInt() < 60) { "No such time: $part" }
        return Triple(parseDueAt(date).toLocalDate(), LocalTime.of(h1.toInt(), m1.toInt()), LocalTime.of(h2.toInt(), m2.toInt()))
    }
    val from = requireNotNull(readShown(part.substringBeforeLast('-'), today)) { why }
    // The end is a time alone: read on the start's day.
    val to = requireNotNull(readShown("${dayLabel(from.first, today)}, ${part.substringAfterLast('-').trim()}", today)) { why }
    return Triple(from.first, requireNotNull(from.second) { why }, requireNotNull(to.second) { why })
}

private fun typedSpans(text: String, zone: ZoneId, today: LocalDate): List<TimeSpan> =
    text.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
        val (day, start, end) = spanParts(part, today)
        val from = day.atTime(start)
        var to = day.atTime(end)
        if (to == from) throw IllegalArgumentException("A time needs a length: $part")
        if (to < from) to = to.plusDays(1)
        TimeSpan(from.atZone(zone).toInstant(), to.atZone(zone).toInstant())
    }

private val SHIFT = Regex("""([+-])(\d{1,4})""")

/** A date as typed: the stored forms, "today", "tomorrow", "+3", or words such as "friday 5pm".
 * [from] says it opens a task rather than being its due time. Null for a blank one. */
internal fun typedDate(text: String, ctx: TableContext, from: Boolean): Long? {
    val typed = text.replace("\u0000", "").trim()
    if (typed.isEmpty()) return null
    val today = ctx.now.atZone(ctx.zone).toLocalDate()
    fun millis(at: LocalDateTime) = at.atZone(ctx.zone).toInstant().toEpochMilli()
    val unsaid = if (from) LocalTime.MIDNIGHT else LocalTime.of(23, 59)
    fun day(days: Long) = millis(today.plusDays(days).atTime(unsaid))
    if (typed.equals("today", ignoreCase = true)) return day(0)
    if (typed.equals("tomorrow", ignoreCase = true)) return day(1)
    SHIFT.matchEntire(typed)?.let { return day((it.groupValues[1] + it.groupValues[2]).toLong()) }
    // What the cell shows.
    readShown(typed, today)?.let { (date, time) -> return millis(date.atTime(time ?: unsaid)) }
    if (typed.first().isDigit() && '-' in typed) {
        return if (from) parseAvailable(typed, ctx.zone) else parseDue(typed, ctx.zone)
    }
    val read = parseQuickAdd("x ${if (from) "from" else "due"} $typed", LocalDateTime.ofInstant(ctx.now, ctx.zone))
    val at = if (from) read.startAt else read.deadline
    require(read.title == "x" && at != null) { "Not a date: $typed" }
    return millis(at)
}

private val HOURS_MINUTES = Regex("""(?:(\d+(?:\.\d+)?) *(?:h|hours?))? *(?:(\d+) *(?:m|min|mins|minutes?)?)?""")

/** "90", "90 min", "2h", "1.5 h" or "1 h 30 min", as minutes. */
internal fun typedLength(text: String): Long {
    val found = HOURS_MINUTES.matchEntire(text.trim().lowercase())
    val hours = found?.groupValues?.get(1).orEmpty()
    val minutes = found?.groupValues?.get(2).orEmpty()
    require(hours.isNotEmpty() || minutes.isNotEmpty()) { "A length looks like 45, 2h or 1h 30m; \"none\" for no own work" }
    val total = (hours.toDoubleOrNull() ?: 0.0) * 60 + (minutes.toDoubleOrNull() ?: 0.0)
    require(total >= 1 && total <= 525_600) { "Minutes must be between 1 and 525600" }
    return Math.round(total)
}

internal fun repeatText(rule: Recurrence?): String {
    if (rule == null) return ""
    val unit = rule.unit.name.lowercase()
    val base = when {
        rule.times > 1 -> timesSentence(rule)
        rule.weekdays -> "weekdays"
        rule.every == 1 -> if (rule.unit == Recurrence.Unit.DAY) "daily" else "${unit}ly"
        else -> "every ${rule.every} ${unit}s"
    }
    // What a cell cannot say is marked, and stays unless the cell is typed over.
    val custom = rule.days.isNotEmpty() || rule.monthDays.isNotEmpty() || rule.positions.isNotEmpty() ||
        rule.months.isNotEmpty() || rule.until != null || rule.count != null
    return base + (if (rule.afterDone && rule.times == 1) " after done" else "") + (if (custom) " (custom)" else "")
}

private val TIMES = Regex("""(\d{1,3}) +times in +(\d{1,3}) +days?""")
private val EVERY = Regex("""every(?: +(\d{1,3}))? +(day|week|month|year)s?""")

/** The rule [text] names; null for none. */
internal fun typedRepeat(text: String): Recurrence? {
    var typed = text.trim().lowercase()
    if (typed.isEmpty() || typed == "none") return null
    TIMES.matchEntire(typed.removeSuffix(" (custom)"))?.destructured?.let { (times, days) ->
        require(times.toInt() >= 1 && days.toInt() >= 1) { "A repeat is every 1 or more" }
        return Recurrence(days.toInt(), Recurrence.Unit.DAY, afterDone = true).timesPer(times.toInt())
    }
    val afterDone = typed.endsWith(" after done")
    typed = typed.removeSuffix(" after done").trim()
    if (typed == "weekdays") return Recurrence(1, Recurrence.Unit.DAY, afterDone = afterDone, weekdays = true)
    val named = mapOf("daily" to Recurrence.Unit.DAY, "weekly" to Recurrence.Unit.WEEK,
        "monthly" to Recurrence.Unit.MONTH, "yearly" to Recurrence.Unit.YEAR)[typed]
    if (named != null) return Recurrence(1, named, afterDone = afterDone)
    val found = requireNotNull(EVERY.matchEntire(typed)) { "A repeat looks like daily, weekdays or every 2 weeks" }
    val every = found.groupValues[1].ifEmpty { "1" }.toInt()
    require(every >= 1) { "A repeat is every 1 or more" }
    return Recurrence(every, Recurrence.Unit.valueOf(found.groupValues[2].uppercase()), afterDone = afterDone)
}

private fun typedPriority(text: String): Int {
    val typed = text.trim()
    PRIORITIES.firstOrNull { it.second.equals(typed, ignoreCase = true) }?.let { return it.first }
    val number = typed.toIntOrNull()
    require(number != null && number in -1..2) { "Priority is low, normal, high or ASAP" }
    return number
}

private fun typedFlag(text: String): Boolean = when (text.trim().lowercase()) {
    "yes", "y", "true" -> true
    "", "no", "n", "false" -> false
    else -> throw IllegalArgumentException("Type yes or no")
}

/** The tasks named in [text], titles or ids separated by ";". [linked] wins among equal titles. */
private fun named(text: String, linked: Collection<String>, ctx: TableContext): List<String> =
    text.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { name ->
        if (name in ctx.byId) return@map name
        val found = ctx.tasks.filter { it.title.equals(name, ignoreCase = true) }
        val narrowed = found.filter { it.id in linked }.ifEmpty { found.filterNot { it.completed } }.ifEmpty { found }
        require(narrowed.isNotEmpty()) { "No task named $name" }
        require(narrowed.size == 1) { "More than one task is named $name" }
        narrowed.single().id
    }.distinct()

/* Editing. */

internal sealed interface TableEdit {
    /** What each changed task was and is to be; empty when nothing differs. */
    data class Change(val changes: List<Pair<SyncTask, SyncTask>>) : TableEdit
    /** [why] is to be shown; nothing is changed. */
    data class Refused(val why: String) : TableEdit
}

/**
 * [text] typed into [column] for the tasks [ids]. All of them take it or none does. With one
 * task, text equal to what the cell shows changes nothing. With several, "needed by" adds to what
 * needs each; with "+" in front, tags and waits-for add too. [TableColumn.DONE] is not
 * edited here: finishing goes through the task commands.
 */
internal fun tableEdit(ids: List<String>, column: TableColumn, text: String, ctx: TableContext): TableEdit {
    return try {
        require(column != TableColumn.DONE && column != TableColumn.SOURCE) { "${column.label} cannot be typed" }
        val bulk = ids.size > 1
        require(!bulk || column.bulk) { "${column.label} is set one task at a time" }
        val only = ids.singleOrNull()?.let(ctx.byId::get)
        if (only != null && text == cellText(only, column, ctx)) return TableEdit.Change(emptyList())
        var now = ctx
        for (id in ids) {
            val task = now.byId[id] ?: continue
            val changed = edited(task, column, text, now, bulk)
            if (changed.isNotEmpty()) {
                val by = changed.associateBy { it.id }
                now = now.with(now.tasks.map { by[it.id] ?: it })
            }
        }
        TableEdit.Change(ctx.tasks.mapNotNull { was -> now.byId.getValue(was.id).takeIf { it != was }?.let { was to it } })
    } catch (e: IllegalArgumentException) {
        TableEdit.Refused(e.message ?: "Could not change that")
    }
}

private fun LinkResult.changed(): List<SyncTask> = when (this) {
    is LinkResult.Done -> changed
    is LinkResult.Refused -> throw IllegalArgumentException(why)
}

/** The tasks that differ after [text] is typed for [task]. */
private fun edited(task: SyncTask, column: TableColumn, text: String, ctx: TableContext, bulk: Boolean): List<SyncTask> {
    fun only(changed: SyncTask) = listOf(changed).filter { it != task }
    val adding = text.trimStart().startsWith("+")
    val added = text.trimStart().removePrefix("+")
    return when (column) {
        TableColumn.DONE, TableColumn.SOURCE -> emptyList()
        TableColumn.TITLE -> only(task.copy(title = cleanTitle(text)))
        TableColumn.WORK ->
            if (text.trim().lowercase() in listOf("none", "0")) only(task.copy(noOwnWork = true))
            else only(task.copy(estimatedDurationMillis = typedLength(text) * 60_000, estimateGuessed = false, noOwnWork = false))
        TableColumn.START -> {
            val from = typedDate(text, ctx, from = true)
            only(task.copy(
                // Blank makes it available now.
                earliestStartEpochMillis = from ?: minOf(ctx.now.toEpochMilli(), task.earliestStartEpochMillis),
                recurrenceJson = withLead(task.recurrenceJson, from, task.deadlineEpochMillis, ctx.zone),
            ))
        }
        TableColumn.DUE -> only(task.dueAt(typedDate(text, ctx, from = false), ctx.zone))
        TableColumn.AT -> {
            require(!task.completed) { "A finished task keeps its times" }
            val spans = typedSpans(text, ctx.zone, ctx.today())
            only(task.copy(pinnedBlocksJson = if (spans.isEmpty()) "[]" else encodePins(spans)))
        }
        TableColumn.REPEAT -> {
            val rule = typedRepeat(text)
            val json = rule?.let {
                repeatFor(it.toJson(), task.recurrenceJson, task.deadlineEpochMillis, task.deadlineEpochMillis, ctx.zone)
            }
            only(task.copy(
                recurrenceJson = json,
                dropIfMissed = savedIgnore(null, Recurrence.parse(json), task.recurrenceJson, task.dropIfMissed),
            ))
        }
        TableColumn.PRIORITY -> {
            val priority = typedPriority(text)
            only(task.copy(
                priority = priority, prioritySource = PRIORITY_PICKED,
                // A newer choice of priority replaces where it was dragged.
                placedAfter = task.placedAfter.takeIf { priority == task.priority },
            ))
        }
        TableColumn.TAGS -> {
            val typed = matchTags(added.split(','), ctx.knownTags)
            only(task.copy(tags = if (adding) cleanTags(task.tags + typed) else typed))
        }
        TableColumn.HOURS -> {
            val spec = ctx.sets.spec(text)
            require(spec != null || text.isBlank()) { "No such hours: $text" }
            only(task.copy(hoursSpec = spec))
        }
        TableColumn.PLACE -> only(task.copy(location = cleanLocation(text)))
        TableColumn.DETAIL -> only(task.copy(notes = cleanNotes(text)))
        TableColumn.PART_OF -> partOfEdit(task, added, ctx, keep = bulk || adding)
        TableColumn.PARTS -> partsEdit(task, text, ctx)
        TableColumn.IN_ORDER -> only(task.copy(partsInOrder = typedFlag(text)))
        TableColumn.WAITING_ON -> {
            val on = text.replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
            only(task.copy(waitingOn = on, checkAgainEpochMillis = task.checkAgainEpochMillis.takeIf { on != null }))
        }
        TableColumn.CHECK_AGAIN -> {
            val at = typedDate(text, ctx, from = true)
            require(at == null || !task.waitingOn.isNullOrBlank()) { "Say what ${task.title} is waiting on first" }
            only(task.copy(checkAgainEpochMillis = at))
        }
    }
}

private fun partOfEdit(task: SyncTask, text: String, ctx: TableContext, keep: Boolean): List<SyncTask> {
    val had = ctx.wholesOf[task.id].orEmpty()
    val wanted = named(text, had, ctx)
    var now = ctx
    val changed = linkedMapOf<String, SyncTask>()
    fun apply(result: LinkResult) {
        val made = result.changed()
        made.forEach { changed[it.id] = it }
        if (made.isNotEmpty()) now = now.with(now.tasks.map { changed[it.id] ?: it })
    }
    if (!keep) (had - wanted.toSet()).forEach { apply(now.rules.removePart(it, task.id, now.tasks)) }
    (wanted - had.toSet()).forEach { apply(now.rules.addPart(it, task.id, now.tasks)) }
    return changed.values.toList()
}

/** The parts of [whole] become those named, in the order named. */
private fun partsEdit(whole: SyncTask, text: String, ctx: TableContext): List<SyncTask> {
    val had = taskTree(ctx.tasks).children(whole.id)
    val wanted = named(text, had, ctx)
    var now = ctx
    fun apply(result: LinkResult) {
        val made = result.changed().associateBy { it.id }
        if (made.isNotEmpty()) now = now.with(now.tasks.map { made[it.id] ?: it })
    }
    (had - wanted.toSet()).forEach { apply(now.rules.removePart(whole.id, it, now.tasks)) }
    (wanted - had.toSet()).forEach { apply(now.rules.addPart(whole.id, it, now.tasks)) }
    fun order() = taskTree(now.tasks).children(whole.id)
    if (order() != wanted) {
        for (i in wanted.indices.reversed()) {
            apply(now.rules.addPart(whole.id, wanted[i], now.tasks, before = wanted.getOrNull(i + 1)))
        }
    }
    return now.tasks.filter { it != ctx.byId[it.id] }
}

/** The due time of each of [ids] moved by [days]; one with none counts from today. */
internal fun shiftDue(ids: List<String>, days: Long, ctx: TableContext): TableEdit.Change {
    val today = ctx.now.atZone(ctx.zone).toLocalDate().atTime(23, 59)
    return TableEdit.Change(ids.mapNotNull(ctx.byId::get).map { task ->
        val due = task.deadlineEpochMillis?.let { Instant.ofEpochMilli(it).atZone(ctx.zone).toLocalDateTime() } ?: today
        task to task.dueAt(due.plusDays(days).atZone(ctx.zone).toInstant().toEpochMilli(), ctx.zone)
    })
}

/* One Undo. */

/**
 * This task with what differs between [from] and [to] taken over. With [guarded], only where it
 * still holds the value of [from], so that a change made since is kept.
 */
internal fun SyncTask.patched(from: SyncTask, to: SyncTask, guarded: Boolean): SyncTask {
    fun <T> pick(get: (SyncTask) -> T): T {
        val old = get(from)
        val new = get(to)
        val here = get(this)
        return if (old == new || (guarded && here != old)) here else new
    }
    var result = copy(
        title = pick { it.title },
        estimatedDurationMillis = pick { it.estimatedDurationMillis },
        estimateGuessed = pick { it.estimateGuessed },
        noOwnWork = pick { it.noOwnWork },
        earliestStartEpochMillis = pick { it.earliestStartEpochMillis },
        deadlineEpochMillis = pick { it.deadlineEpochMillis },
        pinnedBlocksJson = pick { it.pinnedBlocksJson },
        recurrenceJson = pick { it.recurrenceJson },
        dropIfMissed = pick { it.dropIfMissed },
        priority = pick { it.priority },
        prioritySource = pick { it.prioritySource },
        placedAfter = pick { it.placedAfter },
        tags = pick { it.tags },
        hoursSpec = pick { it.hoursSpec },
        location = pick { it.location },
        notes = pick { it.notes },
        partsInOrder = pick { it.partsInOrder },
        waitingOn = pick { it.waitingOn },
        checkAgainEpochMillis = pick { it.checkAgainEpochMillis },
        parentId = pick { it.parentId },
    )
    // Part links one by one: each is merged on its own.
    val old = partOrder(from.partOrderJson)
    val new = partOrder(to.partOrderJson)
    val here = partOrder(partOrderJson)
    for (part in old.keys + new.keys) {
        val was = old[part] ?: REMOVED_PART
        val next = new[part] ?: REMOVED_PART
        if (was == next || (guarded && (here[part] ?: REMOVED_PART) != was)) continue
        result = if (next < 0) result.withoutPart(part) else result.withPart(part, next)
    }
    // Last: taking a part out above also takes it out of here.
    return result.copy(dependenciesJson = pick { it.dependenciesJson })
}

/** One thing done in the table, as it can be taken back. */
internal data class TableStep(
    val label: String,
    val changes: List<Pair<SyncTask, SyncTask>> = emptyList(),
    /** In the order finished. */
    val finished: List<String> = emptyList(),
    val reopened: List<String> = emptyList(),
) {
    val edits: Map<String, (SyncTask) -> SyncTask>
        get() = changes.associate { (was, new) -> was.id to { task: SyncTask -> task.patched(was, new, guarded = false) } }

    /** Whether [tasks] show any of this still in place. False while it is being saved, after a
     * save that failed and after a question answered with Cancel. */
    fun happened(tasks: List<SyncTask>): Boolean {
        val by = tasks.associateBy { it.id }
        return changes.any { (was, new) -> by[was.id]?.let { it.patched(new, was, guarded = true) != it } == true } ||
            finished.any { by[it]?.completed == true } || reopened.any { by[it]?.completed == false }
    }

    fun undo(tasks: List<SyncTask>, commands: TaskCommands) {
        val by = tasks.associateBy { it.id }
        val back = changes.filter { it.first.id in by }.associate { (was, new) ->
            was.id to { task: SyncTask -> task.patched(new, was, guarded = true) }
        }
        if (back.isNotEmpty()) commands.changeAll(back)
        finished.asReversed().filter { by[it]?.completed == true }.forEach { commands.setCompleted(it, false) }
        val again = reopened.filter { by[it]?.completed == false }
        if (again.isNotEmpty()) commands.completeAll(again)
    }
}

/** [ids] with each one's parts and what it waits for ahead of it, as they must be finished. */
internal fun finishOrder(ids: List<String>, tasks: List<SyncTask>): List<String> {
    val by = tasks.associateBy { it.id }
    val wanted = ids.toSet()
    val tree = taskTree(tasks)
    val seen = mutableSetOf<String>()
    val order = mutableListOf<String>()
    fun visit(id: String) {
        val task = by[id] ?: return
        if (!seen.add(id)) return
        tree.links(id).forEach(::visit)
        if (id in wanted) order += id
    }
    ids.forEach(::visit)
    return order
}

/** Reopens [ids] when all are finished, else finishes the open ones. Null when there is nothing. */
internal fun toggleDone(ids: List<String>, tasks: List<SyncTask>): TableStep? {
    val by = tasks.associateBy { it.id }
    val here = ids.mapNotNull(by::get)
    if (here.isEmpty()) return null
    if (here.all { it.completed }) return TableStep("Reopened ${counted(here.size)}", reopened = here.map { it.id })
    val open = finishOrder(here.filterNot { it.completed }.map { it.id }, tasks)
    return TableStep("Finished ${counted(open.size)}", finished = open)
}

internal fun counted(n: Int) = if (n == 1) "1 task" else "$n tasks"

/* Rows. */

internal enum class TableShow(val label: String, val view: SavedView) {
    ALL("All", SavedView("table", "All")),
    PROJECTS(BuiltInViews.PROJECTS.name, BuiltInViews.PROJECTS),
    MILESTONES("Milestones", BuiltInViews.MILESTONES),
}

/** The tasks the table lists, through the shared filter and sort. Projects come with their parts. */
internal fun tableShown(
    show: SavedView, text: String, sort: SortBy, showDone: Boolean, tasks: List<SyncTask>, ctx: TableContext,
): List<SyncTask> {
    val views = PartTaskViews(ctx.rules, ctx.sets.prefer)
    fun matching(filter: TaskFilter) =
        views.apply(SavedView("table", "", filter, sort = sort), tasks, ctx.now, ctx.zone).flatMap { it.tasks }
    // A saved view may ask for text of its own, which what is typed narrows rather than replaces.
    val own = show.filter.text
    val typed = if (own.isEmpty() || text.isEmpty()) null else matching(TaskFilter(text = text)).mapTo(HashSet()) { it.id }
    val matched = matching(if (own.isEmpty()) show.filter.copy(text = text) else show.filter)
        .filter { (typed == null || it.id in typed) && (showDone || !it.completed) }
    if (show.id != TableShow.PROJECTS.view.id) return matched
    val under = matched.flatMap { ctx.rules.allParts(it.id, tasks) }.mapTo(HashSet()) { it.id }
    val all = matching(TaskFilter())
    val ids = matched.mapTo(HashSet()) { it.id }
    return all.filter { it.id in ids || (it.id in under && (showDone || !it.completed)) }
}

/** [key] tells apart the places of a task that is a part of several. */
internal data class TableRow(
    val key: String, val task: SyncTask, val depth: Int, val hasParts: Boolean, val expanded: Boolean,
)

/**
 * [shown] with parts nested under their wholes, in the whole's own order when [partOrder] and in
 * that of [shown] otherwise. A task's parts are listed at its first place only; a loop of parts
 * is cut. [collapsed] holds the keys of rows whose parts are put away.
 */
internal fun tableRows(shown: List<SyncTask>, collapsed: Set<String>, partOrder: Boolean = true): List<TableRow> {
    val by = shown.associateBy { it.id }
    val place = shown.withIndex().associate { it.value.id to it.index }
    val tree = taskTree(shown)
    val children = shown.associate { task ->
        val parts = tree.children(task.id)
        task.id to if (partOrder) parts else parts.sortedBy { place.getValue(it) }
    }
    val under = children.values.flatten().toSet()
    val rows = mutableListOf<TableRow>()
    val opened = mutableSetOf<String>()
    val listed = mutableSetOf<String>()
    fun below(id: String) {
        if (listed.add(id)) children.getValue(id).forEach(::below)
    }
    fun add(id: String, parent: String, depth: Int, above: Set<String>) {
        val key = "$parent/$id"
        val parts = children.getValue(id).filter { it !in above && it != id }
        val first = opened.add(id)
        val expanded = first && parts.isNotEmpty() && key !in collapsed
        listed += id
        rows += TableRow(key, by.getValue(id), depth, first && parts.isNotEmpty(), expanded)
        if (expanded) parts.forEach { add(it, key, depth + 1, above + id) }
        // Put away, not lost: they are not listed again as tasks of their own.
        else if (first) parts.forEach(::below)
    }
    shown.filter { it.id !in under }.forEach { add(it.id, "", 0, emptySet()) }
    // Only tasks in a loop with no way in are left.
    shown.forEach { if (it.id !in listed) add(it.id, "", 0, emptySet()) }
    return rows
}

/* Creating. */

internal data class NewTask(
    val title: String, val minutes: Long?, val due: String, val priority: Int, val kind: String,
    val recurrenceJson: String?, val availableFrom: String, val tags: List<String>, val extras: TaskExtras,
) {
    fun addTo(commands: TaskCommands) =
        commands.add(title, minutes, due, priority, kind, recurrenceJson, availableFrom, tags, extras)
}

/** What a typed line makes, as the add form reads it; [partOf] wins over a "+name" in it.
 * Null when there is no title. */
internal fun newTask(line: String, partOf: String?, ctx: TableContext): NewTask? {
    val read = parseQuickAdd(line, LocalDateTime.ofInstant(ctx.now, ctx.zone), wholesIn(ctx.tasks))
    if (read.title.isBlank()) return null
    return NewTask(
        title = read.title,
        minutes = read.minutes,
        due = read.deadline?.let(::dueInput).orEmpty(),
        priority = read.priority ?: 0,
        kind = suggestKind(read.title, ctx.tasks.map { it.toPastTask() })?.kind.orEmpty(),
        recurrenceJson = read.repeat?.toJson(read.deadline),
        availableFrom = read.startAt?.let(::dueInput).orEmpty(),
        tags = matchTags(read.tags, ctx.knownTags),
        extras = TaskExtras(priorityPicked = read.priority == 0, partOf = partOf ?: read.partOf),
    )
}
