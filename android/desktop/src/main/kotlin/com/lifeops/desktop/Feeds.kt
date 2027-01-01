package com.lifeops.desktop

import com.lifeops.briefing.tags.cleanTags
import com.lifeops.briefing.tags.decodeTags
import com.lifeops.briefing.tags.encodeTags
import com.lifeops.briefing.calendar.CalCalendar
import com.lifeops.briefing.calendar.MAX_TRAVEL
import com.lifeops.briefing.calendar.NewEvent
import com.lifeops.briefing.calendar.Repeat
import com.lifeops.briefing.calendar.allDaySpan
import com.lifeops.briefing.cleanNotes
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.withChanges
import com.lifeops.briefing.sync.writeAtomically
import com.lifeops.briefing.tasks.cleanTitle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.UUID

/*
 * The one door for outside programs: each fetches what it likes, in any
 * language, and hands LifeOps tasks and events under its own name and ids.
 * See docs/intake.md. Another kind of thing is another branch of [Feeds.upsert].
 */

private val SOURCE = Regex("[a-z0-9][a-z0-9_-]{0,39}")
private val WITH_OFFSET = Regex(""".*(Z|[+-]\d{2}:?\d{2})$""")

/** One field a source may set on a task. A value is a String, a Long or null. */
private class TaskField(
    val name: String,
    val get: (SyncTask) -> Any?,
    /** The user has not filled it in, so a source giving it for the first time may. */
    val unset: (SyncTask, Long) -> Boolean,
    val set: (SyncTask, Any?) -> SyncTask,
)

private val TASK_FIELDS = listOf(
    TaskField("title", { it.title }, { _, _ -> false }, { t, v -> t.copy(title = v as String) }),
    TaskField("due", { it.deadlineEpochMillis }, { t, _ -> t.deadlineEpochMillis == null },
        { t, v -> t.copy(deadlineEpochMillis = v as Long?) }),
    TaskField("available_from", { it.earliestStartEpochMillis }, { t, now -> t.earliestStartEpochMillis <= now },
        { t, v -> t.copy(earliestStartEpochMillis = v as Long? ?: t.earliestStartEpochMillis) }),
    TaskField("minutes", { it.estimatedDurationMillis / 60_000 }, { t, _ -> t.estimateGuessed },
        { t, v -> t.copy(estimatedDurationMillis = (v as Long) * 60_000, estimateGuessed = false) }),
    TaskField("priority", { it.priority.toLong() }, { t, _ -> t.priority == 0 },
        { t, v -> t.copy(priority = (v as Long).toInt()) }),
    // Named as when a task had one list: what sources wrote before still compares.
    TaskField("list", { encodeTags(it.tags) }, { t, _ -> t.tags.isEmpty() },
        { t, v -> t.copy(tags = decodeTags(v as String?)) }),
    TaskField("notes", { it.notes }, { t, _ -> t.notes == null }, { t, v -> t.copy(notes = v as String?) }),
)

class Feeds(
    private val store: TaskStore,
    private val dir: File,
    /** Queues a change to the phone's calendar, which only the phone can write. */
    private val send: (EventRequest) -> Unit,
    private val calendars: () -> List<CalCalendar>,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private class Item(val kind: String, val id: String, val json: JSONObject)

    /** Every item is checked before anything is written. */
    fun upsert(source: String, items: List<JSONObject>): JSONObject = locked(source) { state ->
        val read = items.map { json ->
            val kind = json.text("kind") ?: "task"
            require(kind == "task" || kind == "event") { "Kind is task or event" }
            val id = requireNotNull(json.text("id")?.takeIf { it.isNotBlank() && it.length <= 200 }) {
                "Every item needs an id of up to 200 characters"
            }
            Item(kind, id, json)
        }
        require(read.distinctBy { it.kind to it.id }.size == read.size) { "The same id is given twice" }
        // Built first, so a bad one stops the lot.
        val tasks = read.filter { it.kind == "task" }.map { it to taskValues(it.json) }
        val events = read.filter { it.kind == "event" }.map { it to event(source, it) }
        tasks.forEach { (item, values) ->
            val entry = state.task(item.id)
            val isNew = entry == null || !entry.has("task") && !entry.optBoolean("closed")
            require(!isNew || values["title"] != null) { "A new task needs a title: ${item.id}" }
            require("title" !in values || values["title"] != null) { "A title cannot be removed" }
        }
        val results = JSONArray()
        tasks.forEach { (item, values) -> results.put(result(item, upsertTask(source, state, item.id, values))) }
        events.forEach { (item, request) -> results.put(result(item, upsertEvent(state, item.id, request))) }
        JSONObject().put("results", results)
    }

    private fun result(item: Item, outcome: String) =
        JSONObject().put("kind", item.kind).put("id", item.id).put("result", outcome)

    /** Removes everything from [source], or only the [ids] of the [kind] given. */
    fun remove(source: String, kind: String?, ids: List<String>?): JSONObject = locked(source) { state ->
        require(kind == null || kind == "task" || kind == "event") { "Kind is task or event" }
        var tasks = 0
        var events = 0
        if (kind != "event") {
            val entries = state.tasks
            (ids ?: entries.keys().asSequence().toList()).forEach { id ->
                val entry = entries.optJSONObject(id) ?: return@forEach
                val task = entry.text("task") ?: return@forEach
                val here = store.list().tasks.find { it.id == task }
                if (here != null) {
                    store.delete(task)
                    tasks++
                }
                // What the user finished or deleted stays that way, even if offered again.
                if (here == null || here.completed) entry.put("closed", true)
                else entry.put("gen", entry.optInt("gen") + 1)
                entry.remove("task")
                entry.remove("written")
                state.save()
            }
        }
        if (kind != "task") {
            val entries = state.events
            (ids ?: entries.keys().asSequence().toList()).forEach { id ->
                val entry = entries.optJSONObject(id) ?: return@forEach
                if (entry.optBoolean("removed")) return@forEach
                val sent = EventRequest.parse(entry.getString("sent")) ?: return@forEach
                send(sent.copy(id = UUID.randomUUID().toString(), at = now(), remove = true))
                entry.put("removed", true)
                events++
                state.save()
            }
        }
        JSONObject().put("tasks_removed", tasks).put("events_removed", events)
    }

    /** What [source] has here; with no source, the names of those that have anything. */
    fun list(source: String?): JSONObject {
        if (source == null) {
            val names = dir.listFiles().orEmpty().mapNotNull {
                Regex("""feed-(.+)\.json""").matchEntire(it.name)?.groupValues?.get(1)
            }
            return JSONObject().put("sources", JSONArray(names.sorted()))
        }
        return locked(source) { state ->
            val here = store.list().tasks.associateBy { it.id }
            val tasks = JSONArray()
            state.tasks.keys().asSequence().sorted().forEach { id ->
                val entry = state.tasks.getJSONObject(id)
                val task = entry.text("task")?.let(here::get)
                if (task == null && !entry.has("task") && !entry.optBoolean("closed")) return@forEach
                val row = JSONObject().put("id", id)
                    .put("state", if (task == null) "closed" else if (task.completed) "done" else "open")
                if (task != null) {
                    row.put("task_id", task.id).put("title", task.title)
                        .putOpt("due", task.deadlineEpochMillis?.let { dueText(it, zone) })
                }
                tasks.put(row)
            }
            val events = JSONArray()
            state.events.keys().asSequence().sorted().forEach { id ->
                val entry = state.events.getJSONObject(id)
                if (entry.optBoolean("removed")) return@forEach
                val sent = EventRequest.parse(entry.getString("sent")) ?: return@forEach
                events.put(JSONObject().put("id", id).put("title", sent.title)
                    .put("start", sent.day ?: dueText(sent.start, zone)))
            }
            JSONObject().put("tasks", tasks).put("events", events)
        }
    }

    /** The fields given, cleaned; an empty text removes a value and is null here. */
    private fun taskValues(json: JSONObject): Map<String, Any?> = buildMap {
        json.text("title")?.let { put("title", if (it.isBlank()) null else cleanTitle(it)) }
        json.text("due")?.let { put("due", if (it.isBlank()) null else time(it)) }
        json.text("available_from")?.let {
            put("available_from", if (it.isBlank()) null else time(it, startOfDay = true))
        }
        json.whole("minutes")?.let {
            require(it in 1..525_600) { "Minutes must be between 1 and 525600" }
            put("minutes", it)
        }
        json.whole("priority")?.let {
            require(it in 0..2) { "Priority is 0 (normal), 1 (high) or 2 (ASAP)" }
            put("priority", it)
        }
        if (json.has("list") || json.has("tags")) encodeTags(tagsIn(json))?.let { put("list", it) }
        json.text("notes")?.let { put("notes", cleanNotes(it)) }
    }

    /** Local time as elsewhere in LifeOps, or one that names its offset. */
    private fun time(text: String, startOfDay: Boolean = false): Long {
        val value = text.trim()
        if (value.length > 10 && WITH_OFFSET.matches(value)) {
            val at = try {
                OffsetDateTime.parse(value.replace(' ', 'T'))
            } catch (e: DateTimeParseException) {
                throw IllegalArgumentException("Cannot read the time $value")
            }
            return at.toInstant().truncatedTo(ChronoUnit.MINUTES).toEpochMilli()
        }
        return requireNotNull(if (startOfDay) parseAvailable(value, zone) else parseDue(value, zone))
    }

    private fun upsertTask(source: String, state: State, external: String, values: Map<String, Any?>): String {
        var entry = state.task(external)
        if (entry?.optBoolean("closed") == true) return "left"
        val tasks = store.list().tasks
        var id = entry?.text("task")
        if (id == null) {
            val gen = entry?.optInt("gen") ?: 0
            id = "local:feed-${hash("$source\n$external")}" + if (gen > 0) "~$gen" else ""
            entry = JSONObject().put("gen", gen).put("task", id)
            state.tasks.put(external, entry)
            val here = tasks.find { it.id == id }
            if (here == null && !store.wasDeleted(id)) {
                add(id, values)
                entry.put("written", written(JSONObject(), values))
                state.save()
                return "added"
            }
            // Known here but not to the record, which was lost: taken as it stands.
            entry.put("written", written(JSONObject(), values))
            state.save()
            return "left"
        }
        val task = tasks.find { it.id == id }
        // Finished or deleted by the user: neither brought back nor changed.
        if (task == null || task.completed) return "left"
        val before = entry!!.optJSONObject("written") ?: JSONObject()
        var changed: SyncTask = task
        TASK_FIELDS.forEach { field ->
            if (!values.containsKey(field.name)) return@forEach
            val next = values[field.name]
            // Still as this source left it, so not the user's own.
            val follows = if (before.has(field.name)) same(field.get(task), before.get(field.name))
            else field.unset(task, now())
            if (follows) changed = field.set(changed, next)
        }
        val moved = changed != task
        if (moved) store.update(id) { current -> if (current.completed) current else current.withChanges(task, changed) }
        entry.put("written", written(before, values))
        state.save()
        return if (moved) "updated" else "unchanged"
    }

    /** "tags", a list of names, and "list", one name, which some sources still send. */
    private fun tagsIn(json: JSONObject): List<String> {
        val many = json.optJSONArray("tags")
        return cleanTags((0 until (many?.length() ?: 0)).map { many!!.optString(it) } + json.text("list"))
    }

    private fun add(id: String, values: Map<String, Any?>) {
        fun text(at: Any?) = (at as Long?)?.let { dueText(it, zone) }
        store.add(
            values.getValue("title") as String, values["minutes"] as Long?, text(values["due"]),
            (values["priority"] as Long?)?.toInt() ?: 0,
            availableFrom = text(values["available_from"]), tags = decodeTags(values["list"] as String?),
            id = id, notes = values["notes"] as String?,
        )
    }

    private fun written(before: JSONObject, values: Map<String, Any?>) = JSONObject(before.toString()).also { json ->
        values.forEach { (name, value) -> json.put(name, value ?: JSONObject.NULL) }
    }

    private fun same(current: Any?, stored: Any): Boolean = when {
        stored == JSONObject.NULL -> current == null
        stored is Number -> (current as? Long) == stored.toLong()
        else -> current == stored
    }

    /** The request that adds or updates the event, checked. */
    private fun event(source: String, item: Item): EventRequest {
        val json = item.json
        val title = cleanTitle(requireNotNull(json.text("title")) { "An event needs a title: ${item.id}" })
        val start = requireNotNull(json.text("start")?.trim()) { "An event needs a start: ${item.id}" }
        val allDay = json.flag("all_day") ?: false
        val span = if (allDay) {
            val date = requireNotNull(runCatching { LocalDate.parse(start) }.getOrNull()) {
                "An all-day event starts on a date such as 2027-01-04"
            }
            val days = json.whole("days") ?: 1
            require(days in 1..366) { "Days must be 1 to 366" }
            allDaySpan(date, days.toInt(), zone)
        } else {
            require(start.length > 10) { "An event needs a time of day, or all_day: ${item.id}" }
            val from = time(start)
            val to = json.text("end")?.let(::time) ?: (from + (json.whole("minutes") ?: 60) * 60_000)
            require(to > from && to - from <= 366 * 86_400_000L) { "An event must end after it starts: ${item.id}" }
            TimeSpan(Instant.ofEpochMilli(from), Instant.ofEpochMilli(to))
        }
        val repeat = json.text("repeat")?.let { name ->
            requireNotNull(Repeat.entries.find { it.name.equals(name, ignoreCase = true) }) {
                "Repeat is one of ${Repeat.entries.joinToString { it.name.lowercase() }}"
            }
        } ?: Repeat.NEVER
        fun travel(name: String): Int {
            val minutes = json.whole(name) ?: 0
            require(minutes in 0..MAX_TRAVEL) { "Travel is 0 to $MAX_TRAVEL minutes" }
            return minutes.toInt()
        }
        val event = NewEvent(
            title, span, allDay, json.text("location")?.trim().orEmpty(), repeat,
            travel("travel_before_minutes"), travel("travel_after_minutes"), json.flag("busy") ?: true, tagsIn(json),
        )
        val named = json.text("calendar")
        val writable = calendars()
        val calendar = requireNotNull(
            if (named == null) writable.firstOrNull() else writable.find { it.name.equals(named, ignoreCase = true) },
        ) {
            if (writable.isEmpty()) "The phone has shared no calendar yet" else
                "No such calendar; there are ${writable.joinToString { it.name }}"
        }
        return EventRequest.add(calendar.id, event, now(), zone).copy(key = "$source/${hash(item.id)}")
    }

    private fun upsertEvent(state: State, external: String, request: EventRequest): String {
        val entry = state.events.optJSONObject(external)
        val old = entry?.takeIf { !it.optBoolean("removed") }?.let { EventRequest.parse(it.getString("sent")) }
        fun EventRequest.content() = copy(id = "", at = 0, calendar = 0)
        if (old?.content() == request.content()) return "unchanged"
        // The phone adds or updates by the key, and keeps the user's own changes.
        send(request)
        state.events.put(external, JSONObject().put("sent", request.toLine()))
        state.save()
        return if (old == null) "added" else "updated"
    }

    private class State(private val file: File) {
        private val json = JSONObject(if (file.isFile) file.readText() else "{}")
        val tasks: JSONObject = json.optJSONObject("tasks") ?: JSONObject().also { json.put("tasks", it) }
        val events: JSONObject = json.optJSONObject("events") ?: JSONObject().also { json.put("events", it) }
        fun task(id: String): JSONObject? = tasks.optJSONObject(id)
        fun save() = writeAtomically(file, json.toString())
    }

    /** One program at a time, across processes. */
    private fun <T> locked(source: String, block: (State) -> T): T {
        require(SOURCE.matches(source)) { "A source is lower case letters, digits, - or _, up to 40" }
        return synchronized(LOCK) {
            dir.mkdirs()
            RandomAccessFile(File(dir, "feeds.lock"), "rw").use { file ->
                file.channel.lock().use { block(State(File(dir, "feed-$source.json"))) }
            }
        }
    }

    private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        .take(12).joinToString("") { "%02x".format(it) }

    private fun JSONObject.text(name: String): String? {
        if (!has(name) || isNull(name)) return null
        return requireNotNull(opt(name) as? String) { "$name must be text" }
    }

    private fun JSONObject.whole(name: String): Long? {
        if (!has(name) || isNull(name)) return null
        val value = opt(name)
        require(value is Int || value is Long) { "$name must be a whole number" }
        return (value as Number).toLong()
    }

    private fun JSONObject.flag(name: String): Boolean? {
        if (!has(name) || isNull(name)) return null
        return requireNotNull(opt(name) as? Boolean) { "$name must be true or false" }
    }

    private companion object {
        val LOCK = Any()
    }
}
