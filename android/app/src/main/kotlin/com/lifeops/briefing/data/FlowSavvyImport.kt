package com.lifeops.briefing.data

import com.lifeops.briefing.availability.partLinks
import com.lifeops.briefing.toSync
import com.lifeops.briefing.tags.cleanTag
import com.lifeops.briefing.tasks.parseDueAt
import com.lifeops.briefing.tasks.flowSavvyOrigin
import androidx.room.withTransaction
import com.lifeops.briefing.FlowSavvyClient
import com.lifeops.briefing.flowSavvyPriority
import com.lifeops.briefing.cleanBuffer
import com.lifeops.briefing.cleanColour
import com.lifeops.briefing.cleanLocation
import com.lifeops.briefing.plainNotes
import com.lifeops.briefing.availability.WeeklyWindows
import com.lifeops.briefing.availability.checkedDependencies
import com.lifeops.briefing.availability.dependencyIds
import com.lifeops.briefing.calendar.encodePins
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.dateChange
import com.lifeops.briefing.scheduling.migratedSetId
import com.lifeops.briefing.scheduling.migratedSetName
import com.lifeops.briefing.scheduling.nameChange
import com.lifeops.briefing.scheduling.weekChange
import org.json.JSONArray
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.json.JSONObject

private const val DEFAULT_TASK_MINUTES = 30

data class FlowSavvyImportResult(
    val added: Int,
    val finished: Int,
    /** Copies already here that gained something they lacked. */
    val filled: Int = 0,
    /** New tasks whose repeat rule could not be read; they come over once. */
    val unreadRepeats: Int = 0,
)

/** Copies FlowSavvy tasks onto the phone. It only reads. Running it again adds nothing
 * that is already here and never changes local edits; a copy whose original was since
 * finished in FlowSavvy is marked done once. A copy lacking something FlowSavvy has
 * gets it once: "filled" in its source records what was already offered, so what is
 * cleared here afterwards stays cleared. A fixed-time task comes over pinned to its
 * time, and one imported earlier as movable is pinned if it was not changed since. */
suspend fun importFromFlowSavvy(
    db: LifeOpsDatabase,
    list: (completed: Boolean) -> JSONObject,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    /** FlowSavvy list ids to their names; a task in an unnamed list gets none. */
    listNames: Map<String, String> = emptyMap(),
    /** Scheduling hours by FlowSavvy id, and by list id for tasks that use their list's. */
    hoursById: Map<String, String> = emptyMap(),
    listHours: Map<String, String> = emptyMap(),
    /** What FlowSavvy calls its scheduling hours, by id. */
    hourNames: Map<String, String> = emptyMap(),
    /** Tasks deleted here: they stay deleted. */
    deleted: Set<String> = emptySet(),
): FlowSavvyImportResult {
    // Both reads finish before anything is written, so a failed one changes nothing.
    fun items(completed: Boolean): List<JSONObject> {
        val array = list(completed).getJSONArray("items")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }
    val open = items(false).distinctBy { it.text("id") }
    val closed = items(true)
    val done = closed.mapNotNull { it.text("id") }.toSet()
    // Occurrences changed on their own come as separate items; the series skips their dates.
    val moved = (open + closed).filter { it.text("parentItemId") != null }
        .groupBy({ it.text("parentItemId")!! }, { it.text("occurrenceDate") })
    val remote = open.mapNotNull { item ->
        val id = item.text("id") ?: return@mapNotNull null
        id to remoteTask(item, moved[id].orEmpty(), zone, listNames, hoursById, listHours)
    }.toMap()
    return db.withTransaction {
        val dao = db.ownedTaskDao()
        val repository = OwnedTaskRepository(db)
        var finished = 0
        var filled = 0
        val filledIds = mutableSetOf<String>()
        for (task in dao.getAll()) {
            if (task.sourceProvider != FLOWSAVVY_SOURCE || task.completed) continue
            val source = runCatching { JSONObject(task.sourceJson.orEmpty()) }.getOrDefault(JSONObject())
            if (task.sourceId in done) {
                if (source.optBoolean("remoteDone")) continue
                repository.save(task.copy(completed = true, sourceJson = source.put("remoteDone", true).toString()))
                finished++
                continue
            }
            val there = remote[task.sourceId] ?: continue
            val merged = task.filledFrom(there, source, now, zone)
            if (merged == task) continue
            repository.save(merged)
            if (merged.copy(sourceJson = task.sourceJson) != task) {
                filled++
                filledIds += task.id
            }
        }
        val here = dao.getAll()
        val known = supersededRemoteIds(here) + deleted.mapNotNull(::flowSavvyOrigin)
        // A series FlowSavvy gave a new id is still the one already here.
        val replaced = here.filter { !it.completed && flowSavvyOrigin(it.id).let { id -> id != null && id !in remote } }
            .mapNotNull { task -> Recurrence.parse(task.recurrenceJson)?.let { task.title to it.pattern() } }.toSet()
        var unread = 0
        val fresh = open.mapNotNull { item ->
            val id = item.text("id") ?: return@mapNotNull null
            val title = item.text("title") ?: return@mapNotNull null
            if (id in known || id in done || item.optBoolean("completed")) return@mapNotNull null
            val there = remote.getValue(id).pastSkipped(zone)
            val rule = there.rule(there.due, zone)
            if (rule != null && (title to rule.pattern()) in replaced) return@mapNotNull null
            if (rule == null && item.text("recurrenceRule") != null) unread++
            val minutes = there.minutes ?: DEFAULT_TASK_MINUTES
            // A rule that could not be read is offered again, for a version that can.
            val offered = there.offers().filter { it != "repeat" || rule != null }
            val source = JSONObject(item.toString()).put("filled", JSONArray(offered))
            OwnedTaskEntity(
                notes = there.notes,
                location = there.location,
                colour = there.colour,
                bufferBeforeMinutes = there.bufferBefore,
                bufferAfterMinutes = there.bufferAfter,
                priority = there.priority,
                minimumBlockMillis = when {
                    there.fixed != null -> minutes
                    there.block > 0 -> minOf(there.block, minutes)
                    else -> 15
                } * 60_000L,
                wholeBlock = there.fixed != null || there.block >= minutes,
                pinnedBlocksJson = there.fixed?.let { encodePins(listOf(it)) } ?: "[]",
                tags = listOfNotNull(there.listName),
                hoursSpec = there.hours,
                id = "$FLOWSAVVY_SOURCE:$id", title = title,
                estimatedDurationMillis = minutes * 60_000L,
                estimateGuessed = there.minutes == null,
                completedDurationMillis = item.optInt("progressMinutes", 0).coerceIn(0, minutes - 1) * 60_000L,
                earliestStartEpochMillis = there.from ?: now,
                deadlineEpochMillis = there.due,
                recurrenceJson = rule?.let { withLead(it.toJson(), there.from, there.due, zone) },
                dropIfMissed = rule != null && there.dropIfMissed,
                sourceProvider = FLOWSAVVY_SOURCE, sourceId = id, sourceJson = source.toString(),
            )
        }
        val added = repository.insertIfAbsent(fresh).count { it != -1L }
        // After the insert, so that a task can wait for one that just came over.
        val freshIds = fresh.mapTo(mutableSetOf()) { it.id }
        filled += (linkDependencies(dao, repository, open) - freshIds - filledIds).size
        createHourSets(db, hoursById, hourNames, listNames, listHours)
        FlowSavvyImportResult(added = added, finished = finished, filled = filled, unreadRepeats = unread)
    }
}

/** What one FlowSavvy task says, in this app's terms. Null or zero means it says nothing. */
private data class RemoteTask(
    val priority: Int,
    val minutes: Int?,
    val block: Int,
    val listName: String?,
    val hours: String?,
    val from: Long?,
    val due: Long?,
    val rrule: String?,
    /** Dates with no occurrence in the series: deleted, or changed on their own. */
    val skipped: Set<LocalDate>,
    val dropIfMissed: Boolean,
    val notes: String?,
    val location: String?,
    val colour: String?,
    val bufferBefore: Int,
    val bufferAfter: Int,
    /** The time a task that is not auto-scheduled is set to. */
    val fixed: TimeSpan?,
) {
    fun rule(anchor: Long?, zone: ZoneId): Recurrence? =
        recurrenceFromRrule(rrule, anchor?.let { day(it, zone) }, zone)?.let { rule ->
            rule.copy(except = skipped.filter { anchor == null || it > day(anchor, zone) }.toSet())
        }

    /** A series whose first date was skipped starts at its next one. */
    fun pastSkipped(zone: ZoneId): RemoteTask {
        val start = due ?: return this
        val rule = recurrenceFromRrule(rrule, day(start, zone), zone) ?: return this
        var date = day(start, zone)
        repeat(skipped.size) { if (date in skipped) date = rule.step(date) }
        val days = ChronoUnit.DAYS.between(day(start, zone), date)
        if (days == 0L) return this
        fun later(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).plusDays(days).toInstant().toEpochMilli()
        val pin = fixed?.let {
            TimeSpan(Instant.ofEpochMilli(later(it.start.toEpochMilli())), Instant.ofEpochMilli(later(it.end.toEpochMilli())))
        }
        return copy(due = later(start), from = from?.let(::later), fixed = pin)
    }

    /** The fields this task has a value for. */
    fun offers(): List<String> = listOfNotNull(
        "priority".takeIf { priority != 0 }, "block".takeIf { block > 0 }, "list".takeIf { listName != null },
        "hours".takeIf { hours != null }, "from".takeIf { from != null }, "due".takeIf { due != null },
        "repeat".takeIf { rrule != null }, "drop".takeIf { dropIfMissed },
        "notes".takeIf { notes != null }, "location".takeIf { location != null }, "colour".takeIf { colour != null },
        "buffers".takeIf { bufferBefore > 0 || bufferAfter > 0 },
        // Last, so that the dates it is compared by are filled first.
        "fixed".takeIf { fixed != null },
    )

    private fun day(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}

private fun remoteTask(
    item: JSONObject, moved: List<String?>, zone: ZoneId,
    listNames: Map<String, String>, hoursById: Map<String, String>, listHours: Map<String, String>,
): RemoteTask {
    fun millis(name: String): Long? = item.millis(name, zone)
    // A fixed-time task has a start and an end instead of a due date and a duration.
    val start = millis("startDateTime")
    val end = millis("endDateTime")
    val length = if (start != null && end != null && end > start) ((end - start) / 60_000).toInt() else null
    val fixed = if (item.has("isAutoScheduled") && !item.optBoolean("isAutoScheduled", true) && length != null && length > 0) {
        TimeSpan(Instant.ofEpochMilli(start!!), Instant.ofEpochMilli(end!!))
    } else null
    val cancelled = item.optJSONArray("cancelledOccurrenceDates") ?: JSONArray()
    val dates = moved + (0 until cancelled.length()).map { cancelled.optString(it) }
    val listId = item.text("listId")
    return RemoteTask(
        priority = flowSavvyPriority(item.text("priority")),
        minutes = fixed?.let { length } ?: item.optInt("durationMinutes", 0).takeIf { it > 0 } ?: length?.takeIf { it > 0 },
        block = item.optInt("minLengthMinutes", 0),
        listName = listId?.let(listNames::get),
        hours = (item.text("schedulingHoursId") ?: listId?.let(listHours::get))?.let(hoursById::get)
            ?.let(::weeklyText)?.let { "@" + migratedSetId(it) },
        from = millis("canBeStartedAt") ?: start,
        due = millis("dueDateTime") ?: end,
        rrule = item.text("recurrenceRule"),
        skipped = dates.mapNotNull { date -> date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } }.toSet(),
        dropIfMissed = item.optBoolean("isAutoIgnored"),
        notes = plainNotes(item.text("notes")),
        location = cleanLocation(item.text("location")),
        colour = cleanColour(item.text("customColor")),
        bufferBefore = cleanBuffer(item.optInt("bufferBeforeMinutes", 0)),
        bufferAfter = cleanBuffer(item.optInt("bufferAfterMinutes", 0)),
        fixed = fixed,
    )
}

private fun JSONObject.millis(name: String, zone: ZoneId): Long? = text(name)?.let { value ->
    runCatching { parseDueAt(value) }.getOrNull()?.atZone(zone)?.toInstant()?.toEpochMilli()
}

/** True while the times and length are still what [source], the item as imported, gave. */
private fun OwnedTaskEntity.timesAsImported(source: JSONObject, there: RemoteTask, zone: ZoneId): Boolean {
    val start = source.millis("startDateTime", zone)
    val end = source.millis("endDateTime", zone)
    val from = source.millis("canBeStartedAt", zone) ?: start
    val due = source.millis("dueDateTime", zone) ?: end
    val minutes = source.optInt("durationMinutes", 0).takeIf { it > 0 }
        ?: if (start != null && end != null && end > start) ((end - start) / 60_000).toInt() else null
    return (from == null || earliestStartEpochMillis == from) &&
        // One the import could not see then has just been filled from what is there now.
        (deadlineEpochMillis == due || (source.isNull("dueDateTime") && deadlineEpochMillis == there.due)) &&
        (estimateGuessed || minutes == null || estimatedDurationMillis == minutes * 60_000L)
}

/** This copy with what it lacks, offering each field of [there] at most once. */
private fun OwnedTaskEntity.filledFrom(there: RemoteTask, source: JSONObject, now: Long, zone: ZoneId): OwnedTaskEntity {
    val before = source.optJSONArray("filled")
    // Every import so far brought the dates, so ones it saw and are gone now were cleared here.
    val offered = if (before != null) {
        (0 until before.length()).map { before.getString(it) }.toMutableSet()
    } else {
        listOfNotNull(
            "from".takeIf { !source.isNull("canBeStartedAt") }, "due".takeIf { !source.isNull("dueDateTime") },
        ).toMutableSet()
    }
    var task = this
    for (field in there.offers()) {
        if (!offered.add(field)) continue
        task = when {
            field == "priority" && task.priority == 0 -> task.copy(priority = there.priority)
            field == "block" && !task.wholeBlock && task.minimumBlockMillis == 15 * 60_000L -> {
                val minutes = (task.estimatedDurationMillis / 60_000).toInt().coerceAtLeast(1)
                task.copy(minimumBlockMillis = minOf(there.block, minutes) * 60_000L, wholeBlock = there.block >= minutes)
            }
            field == "list" && task.tags.isEmpty() -> task.copy(tags = listOfNotNull(there.listName))
            field == "hours" && task.hoursSpec == null -> task.copy(hoursSpec = there.hours)
            field == "from" && task.earliestStartEpochMillis <= now -> task.copy(earliestStartEpochMillis = there.from!!)
            field == "due" && task.deadlineEpochMillis == null -> task.copy(deadlineEpochMillis = there.due)
            field == "repeat" && task.recurrenceJson == null -> task.copy(
                recurrenceJson = there.rule(task.deadlineEpochMillis ?: there.due, zone)
                    ?.let { withLead(it.toJson(), there.from, there.due, zone) },
            )
            // Dropping work already overdue would remove it without being asked.
            field == "drop" && task.recurrenceJson != null && (task.deadlineEpochMillis ?: now) >= now ->
                task.copy(dropIfMissed = true)
            field == "notes" && task.notes == null -> task.copy(notes = there.notes)
            field == "location" && task.location == null -> task.copy(location = there.location)
            field == "colour" && task.colour == null -> task.copy(colour = there.colour)
            field == "buffers" && task.bufferBeforeMinutes == 0 && task.bufferAfterMinutes == 0 ->
                task.copy(bufferBeforeMinutes = there.bufferBefore, bufferAfterMinutes = there.bufferAfter)
            field == "fixed" && task.pinnedBlocksJson == "[]" && task.timesAsImported(source, there, zone) -> {
                val pin = there.fixed!!
                val length = pin.duration.toMillis()
                val untouched = !task.wholeBlock && task.minimumBlockMillis == 15 * 60_000L
                task.copy(
                    pinnedBlocksJson = encodePins(listOf(pin)),
                    estimatedDurationMillis = length, estimateGuessed = false,
                    completedDurationMillis = task.completedDurationMillis.coerceAtMost(length - 60_000L).coerceAtLeast(0),
                    minimumBlockMillis = if (untouched) length else task.minimumBlockMillis,
                    wholeBlock = untouched || task.wholeBlock,
                )
            }
            else -> task
        }
    }
    // An unread rule is offered again, for a version that can read it.
    if (task.recurrenceJson == null && there.rrule != null && there.rule(there.due, zone) == null) offered.remove("repeat")
    if (offered.isEmpty()) return task
    if (before != null && before.length() == offered.size) return task
    return task.copy(sourceJson = source.put("filled", JSONArray(offered.sorted())).toString())
}

/** The weekly part of what [flowSavvyHours] gives. */
private fun weeklyText(spec: String): String? = WeeklyWindows.read(spec.substringBefore(OVERRIDE))?.text()

private const val OVERRIDE = '|'

/** Gives open copies what they wait for in FlowSavvy, once, like any other field.
 * Links already set here are left alone, and one that would make a loop is skipped.
 * Returns the ids that changed. */
private suspend fun linkDependencies(dao: OwnedTaskDao, repository: OwnedTaskRepository, open: List<JSONObject>): Set<String> {
    fun JSONObject.ids(name: String): List<String> = optJSONArray(name)
        ?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
    val before = mutableMapOf<String, MutableSet<String>>()
    for (item in open) {
        val id = item.text("id") ?: continue
        item.ids("blockedByIds").forEach { before.getOrPut(id) { mutableSetOf() } += it }
        item.ids("blocksIds").forEach { before.getOrPut(it) { mutableSetOf() } += id }
    }
    if (before.isEmpty()) return emptySet()
    val all = dao.getAll()
    val byRemote = all.filter { it.sourceProvider == FLOWSAVVY_SOURCE }.associateBy { it.sourceId }
    val links = all.associate { it.id to dependencyIds(it.dependenciesJson) }.toMutableMap()
    val parts = partLinks(all.map { it.toSync() })
    val changed = mutableSetOf<String>()
    for ((remoteId, waits) in before) {
        val task = byRemote[remoteId] ?: continue
        if (task.completed) continue
        val source = runCatching { JSONObject(task.sourceJson.orEmpty()) }.getOrDefault(JSONObject())
        val offered = source.optJSONArray("filled") ?: JSONArray()
        if ((0 until offered.length()).any { offered.optString(it) == "after" }) continue
        val wanted = waits.mapNotNull { byRemote[it]?.id }
        if (wanted.isEmpty()) continue
        var json = task.dependenciesJson
        if (links[task.id].isNullOrEmpty()) {
            val taken = mutableListOf<String>()
            for (id in wanted) {
                val next = runCatching { checkedDependencies(task.id, taken + id, links, parts) }.getOrNull() ?: continue
                taken += id
                json = next
            }
            links[task.id] = taken
        }
        repository.save(task.copy(dependenciesJson = json, sourceJson = source.put("filled", offered.put("after")).toString()))
        if (json != task.dependenciesJson) changed += task.id
    }
    return changed
}

/** Makes the named hours that copies and lists here now use, keyed as the upgrade to
 * named hours keys them, with their date overrides and list defaults. Whatever was
 * set, renamed or removed here is left as it is. */
private suspend fun createHourSets(
    db: LifeOpsDatabase, hoursById: Map<String, String>, names: Map<String, String>,
    listNames: Map<String, String>, listHours: Map<String, String>,
) {
    val used = db.ownedTaskDao().getAll().flatMapTo(mutableSetOf()) { it.hoursSpec?.split(",").orEmpty() }
    val rows = db.hourSettingDao().getAll().associate { it.key to it.value }
    val defaults = listHours.mapNotNull { (list, hours) -> (listNames[list] ?: return@mapNotNull null) to hours }
        .groupBy({ it.second }, { it.first })
    val changes = mutableMapOf<String, String>()
    for ((flowSavvyId, spec) in hoursById) {
        val weekly = weeklyText(spec) ?: continue
        val id = migratedSetId(weekly)
        val name = "set:$id:name"
        val lists = defaults[flowSavvyId].orEmpty()
        // A blank name is a set deleted here.
        if (rows[name]?.isEmpty() == true) continue
        if (name !in rows && name !in changes) {
            if ("@$id" !in used && lists.isEmpty()) continue
            changes.putAll(nameChange(id, names[flowSavvyId] ?: migratedSetName(weekly)))
            changes.putAll(weekChange(id, weekly))
        }
        for (override in spec.split(OVERRIDE).drop(1)) {
            val date = LocalDate.parse(override.substringBefore(' '))
            val change = dateChange(id, date, override.substringAfter(' '))
            if (change.keys.none { it in rows || it in changes }) changes.putAll(change)
        }
        for (list in lists) if ("list:$list" !in rows) changes.putIfAbsent("list:$list", id)
    }
    // Stamped like the upgrade, so a set renamed elsewhere keeps its name.
    db.setHourSettings(changes, now = 1)
}

private fun Recurrence.pattern() =
    copy(dayOfMonth = null, leadMinutes = null, count = null, until = null, except = emptySet(), doneOn = emptySet())

private const val PAGE_SIZE = 200
private const val MAX_PAGES = 500

/** Every page of a `GET /items` answer as one. */
fun allItems(page: (token: String?) -> JSONObject): JSONObject {
    val items = JSONArray()
    var token: String? = null
    repeat(MAX_PAGES) {
        val answer = page(token)
        val array = answer.getJSONArray("items")
        for (index in 0 until array.length()) items.put(array.get(index))
        token = answer.text("nextPageToken")
        if (token == null) return JSONObject().put("items", items)
    }
    error("FlowSavvy returned too many pages")
}

fun flowSavvyList(client: FlowSavvyClient): (Boolean) -> JSONObject = { completed ->
    allItems { token ->
        client.listItems(
            mapOf("itemType" to "task", "completed" to completed, "limit" to PAGE_SIZE, "pageToken" to token),
        )
    }
}

/** Names by id from `GET /lists`. An answer in an unexpected shape gives none. */
fun flowSavvyListNames(answer: JSONObject): Map<String, String> {
    val array = answer.optJSONArray("lists") ?: answer.optJSONArray("items") ?: return emptyMap()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull {
        val id = it.text("id") ?: return@mapNotNull null
        val name = it.text("title") ?: it.text("name") ?: return@mapNotNull null
        id to (cleanTag(name) ?: return@mapNotNull null)
    }.toMap()
}

/** Which scheduling hours each list uses by default, from `GET /lists`. */
fun flowSavvyListHours(answer: JSONObject): Map<String, String> {
    val array = answer.optJSONArray("lists") ?: return emptyMap()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull {
        val id = it.text("id") ?: return@mapNotNull null
        id to (it.text("schedulingHoursId") ?: return@mapNotNull null)
    }.toMap()
}

/** Names by id from `GET /scheduling-hours`. */
fun flowSavvyHourNames(answer: JSONObject): Map<String, String> {
    val array = answer.optJSONArray("schedulingHours") ?: return emptyMap()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull {
        val id = it.text("id") ?: return@mapNotNull null
        id to (it.text("title") ?: it.text("name") ?: return@mapNotNull null)
    }.toMap()
}

/** Weekly hours by id from `GET /scheduling-hours`, in this app's writing, each date
 * override following as "|2027-01-11 off" or "|2027-01-12 10:00-12:00". A set with no
 * weekly hours, or one unreadable, is left out, and so is an unreadable override. */
fun flowSavvyHours(answer: JSONObject): Map<String, String> {
    val array = answer.optJSONArray("schedulingHours") ?: return emptyMap()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull { set ->
        val id = set.text("id") ?: return@mapNotNull null
        val week = set.optJSONObject("recurringHours") ?: return@mapNotNull null
        val spec = week.keys().asSequence().flatMap { day -> week.ranges(day).map { "$day $it" } }.joinToString("; ")
        val windows = WeeklyWindows.read(spec) ?: return@mapNotNull null
        val dates = set.optJSONObject("dateOverrides") ?: JSONObject()
        val overrides = dates.keys().asSequence().sorted().mapNotNull { day ->
            val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return@mapNotNull null
            val array = dates.optJSONArray(day) ?: return@mapNotNull null
            val text = if (array.length() == 0) "off" else dates.ranges(day).joinToString(", ")
            // Ranges that cannot be read must not turn the day into one off.
            if (text.isEmpty() || runCatching { dateChange(id, date, text) }.isFailure) null else "$OVERRIDE$date $text"
        }.joinToString("")
        id to windows.text() + overrides
    }.toMap()
}

private fun JSONObject.ranges(name: String): List<String> {
    val ranges = optJSONArray(name) ?: return emptyList()
    return (0 until ranges.length()).mapNotNull { ranges.optJSONObject(it) }.mapNotNull { range ->
        val from = range.text("startTime") ?: return@mapNotNull null
        val to = range.text("endTime") ?: return@mapNotNull null
        "$from-$to"
    }
}

private fun JSONObject.text(name: String): String? =
    if (isNull(name)) null else optString(name).replace("\u0000", "").trim().takeIf { it.isNotEmpty() }
