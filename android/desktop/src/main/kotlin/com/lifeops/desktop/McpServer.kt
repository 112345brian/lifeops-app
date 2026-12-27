package com.lifeops.desktop

import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.Fit
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.isLingering
import com.lifeops.briefing.scheduling.taskOrder
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.tasks.parseQuickAdd
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.PrintStream
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

private val PROTOCOLS = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05")

/**
 * A Model Context Protocol server over stdin and stdout (one JSON-RPC message a
 * line) for the tasks shared with the phone. It runs only while the client that
 * launched it does, and opens no port. [sync] shares tasks with the phone and
 * returns what went wrong, if anything; [phone] is the phone's last snapshot.
 */
class McpServer(
    private val store: TaskStore,
    private val hours: () -> WorkHours,
    private val now: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val sync: () -> String? = { null },
    private val phone: () -> PhoneSnapshot? = { null },
) {
    /** The reply to one line, or null when none is due. */
    fun handle(line: String): String? {
        val text = line.trim()
        if (!text.startsWith("{") && !text.startsWith("[")) return error(JSONObject.NULL, -32700, "Parse error")
        val message = try {
            JSONTokener(text).nextValue() as? JSONObject
        } catch (e: JSONException) {
            return error(JSONObject.NULL, -32700, "Parse error")
        } ?: return error(JSONObject.NULL, -32600, "Invalid request")
        val id = message.opt("id")
        val method = message.opt("method") as? String
        if (method == null) {
            // A reply to something we never asked is ignored.
            if (message.has("result") || message.has("error")) return null
            return error(id ?: JSONObject.NULL, -32600, "Invalid request")
        }
        if (id == null) return null
        val params = message.optJSONObject("params") ?: JSONObject()
        return when (method) {
            "initialize" -> result(id, initialize(params))
            "ping" -> result(id, JSONObject())
            "tools/list" -> result(id, JSONObject().put("tools", tools()))
            "tools/call" -> {
                val name = params.optString("name")
                if (name !in TOOL_NAMES) return error(id, -32602, "Unknown tool: $name")
                result(id, call(name, params.optJSONObject("arguments") ?: JSONObject()))
            }
            else -> error(id, -32601, "Method not found")
        }
    }

    private fun initialize(params: JSONObject): JSONObject {
        val asked = params.optString("protocolVersion")
        return JSONObject()
            .put("protocolVersion", if (asked in PROTOCOLS) asked else PROTOCOLS[1])
            .put("capabilities", JSONObject().put("tools", JSONObject()))
            .put("serverInfo", JSONObject().put("name", "lifeops").put("version", "1.0"))
    }

    private fun call(name: String, args: JSONObject): JSONObject {
        val (text, failed) = try {
            run(name, args) to false
        } catch (e: IllegalArgumentException) {
            (e.message ?: "Bad arguments") to true
        } catch (e: JSONException) {
            (e.message ?: "Bad arguments") to true
        } catch (e: Exception) {
            "Could not do that: ${e.message ?: e.javaClass.simpleName}" to true
        }
        return JSONObject()
            .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            .put("isError", failed)
    }

    private fun run(name: String, args: JSONObject): String = when (name) {
        "list_tasks" -> {
            val problem = sync()
            val list = store.list()
            val all = args.optBoolean("include_done", false)
            val tasks = list.tasks.filter { all || it.remainingDurationMillis > 0 }
                .sortedWith(syncTaskOrder(syncFits(list.tasks, hours(), now(), zone, busy())))
            JSONObject().put("tasks", JSONArray(tasks.map(::json))).putOpt("sync_problem", problem).toString()
        }
        "add_task" -> addTask(args)
        "complete_task" -> saved(store.setCompleted(args.id(), args.flag("done") ?: true))
        "edit_task" -> saved(
            store.edit(
                id = args.id(),
                title = args.text("title"),
                minutes = args.whole("minutes"),
                due = args.text("due"),
                priority = args.whole("priority")?.toInt(),
            ),
        )
        "list_events" -> listEvents(args.whole("days")?.toInt() ?: 7)
        else -> deadlineFit(args.whole("hours_per_day")?.toInt())
    }

    /** A "title" is taken as written; a "line" is read, and fields given win over it. */
    private fun addTask(args: JSONObject): String {
        val line = args.text("line")
        require(line == null || args.text("title") == null) { "Give a title or a line, not both" }
        val read = line?.let { parseQuickAdd(it, LocalDateTime.ofInstant(now(), zone)) }
        val title = (read?.title ?: args.text("title"))?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("A title is needed")
        val minutes = args.whole("minutes") ?: read?.let { it.minutes ?: 30 }
            ?: throw IllegalArgumentException("Minutes are needed")
        val due = args.text("due") ?: read?.deadline?.let(::dueInput)
        val priority = args.whole("priority")?.toInt() ?: read?.priority ?: 0
        if (args.flag("preview") == true) {
            return JSONObject().put("preview", true).put("title", title).put("minutes", minutes)
                .putOpt("due", due).put("priority", priority).putOpt("understood", read?.summary()).toString()
        }
        val task = store.add(title, minutes, due, priority, read?.repeat?.toJson(read.deadline))
        val problem = sync()
        return json(task).putOpt("understood", read?.summary()).putOpt("sync_problem", problem).toString()
    }

    private fun saved(task: SyncTask): String {
        // A change that has not reached the phone's side must not read as synced.
        val problem = sync()
        return json(task).putOpt("sync_problem", problem).toString()
    }

    private fun busy() = busySpans(phone()?.calendar.orEmpty())

    /** [every] is that many hours on every day that is not off, instead of the set hours. */
    private fun deadlineFit(every: Int?): String {
        require(every == null || every in 1..24) { "Hours a day must be between 1 and 24" }
        val set = hours()
        val used = every?.let { WorkHours(Duration.ofHours(it.toLong()), daysOff = set.daysOff) } ?: set
        val problem = sync()
        val list = store.list()
        val calendar = phone()?.calendar.orEmpty()
        val open = list.tasks.filter { it.remainingDurationMillis > 0 }
        val verdicts = syncFits(open, used, now(), zone, busySpans(calendar))
        val titles = open.associate { it.id to it.title }
        val rows = open.filter { it.id in verdicts }.sortedWith(syncTaskOrder(verdicts)).map { task ->
            val fit = verdicts.getValue(task.id)
            json(task).put("verdict", fit.label(task.id, titles::get)).put("short", fit.short)
                .putOpt("late_days", fit.lateDays).putOpt("move", fit.move)
        }
        return JSONObject()
            .put("hours_per_day", used.perDay.toHours())
            // Only when some days differ from hours_per_day.
            .putOpt("hours_by_weekday", used.weekly.takeIf { it.isNotEmpty() }?.let { days ->
                JSONObject().also { json -> days.forEach { (day, time) -> json.put(day.name.lowercase(), time.toMinutes() / 60.0) } }
            })
            .putOpt("days_off", used.daysOff.takeIf { it.isNotEmpty() }?.let { off -> JSONArray(off.sorted().map { it.toString() }) })
            .put("short_count", verdicts.values.count { it.short })
            .put("with_deadline", JSONArray(rows))
            .put("without_deadline", open.size - verdicts.size)
            .put(
                "note",
                if (calendar.isEmpty()) "Calendar events are not counted." else "Phone calendar counted for 14 days only.",
            )
            .putOpt("sync_problem", problem)
            .toString()
    }

    private fun listEvents(days: Int): String {
        require(days in 1..14) { "Days must be between 1 and 14" }
        val problem = sync()
        val snapshot = phone()
        val today = now().atZone(zone).toLocalDate()
        val until = today.plusDays(days.toLong()).atStartOfDay(zone).toInstant()
        val events = snapshot?.calendar.orEmpty()
            .filter { it.span.end > today.atStartOfDay(zone).toInstant() && it.span.start < until }
            .sortedBy { it.span.start }
        fun text(at: Instant, allDay: Boolean) =
            dueText(at.toEpochMilli(), zone).let { if (allDay) it.take(10) else it }
        return JSONObject()
            .put("events", JSONArray(events.map {
                JSONObject().put("title", it.title).put("start", text(it.span.start, it.allDay))
                    // An all-day event ends at the next midnight; name its last day.
                    .put("end", text(if (it.allDay) it.span.end.minusMillis(1) else it.span.end, it.allDay))
                    .put("all_day", it.allDay).put("busy", it.busy)
            }))
            .putOpt("phone_data_from", snapshot?.let { dueText(it.exportedAtEpochMillis, zone) })
            .putOpt("sync_problem", problem)
            .toString()
    }

    private fun json(task: SyncTask): JSONObject = JSONObject()
        .put("id", task.id)
        .put("title", task.title)
        .put("minutes", task.estimatedDurationMillis / 60_000)
        .put("minutes_left", task.remainingDurationMillis / 60_000)
        .putOpt("due", task.deadlineEpochMillis?.let { dueText(it, zone) })
        .put("priority", task.priority)
        .put("done", task.completed)
        .put("lingering", isLingering(task.deadlineEpochMillis, task.earliestStartEpochMillis,
            task.completed, now().toEpochMilli()))

    private fun JSONObject.id(): String = text("id") ?: throw IllegalArgumentException("A task id is needed")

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

    private fun result(id: Any, result: JSONObject) =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()

    private fun error(id: Any, code: Int, message: String) = JSONObject().put("jsonrpc", "2.0").put("id", id)
        .put("error", JSONObject().put("code", code).put("message", message)).toString()

    private fun tools(): JSONArray {
        fun field(type: String, description: String) = JSONObject().put("type", type).put("description", description)
        fun tool(name: String, description: String, required: List<String>, vararg fields: Pair<String, JSONObject>) =
            JSONObject().put("name", name).put("description", description).put(
                "inputSchema",
                JSONObject().put("type", "object")
                    .put("properties", JSONObject().also { json -> fields.forEach { json.put(it.first, it.second) } })
                    .put("required", JSONArray(required)),
            )
        val id = "id" to field("string", "Task id from list_tasks")
        val title = "title" to field("string", "What needs doing")
        val minutes = "minutes" to field("integer", "Total time needed, in minutes")
        val due = "due" to field("string", "2027-01-04 (end of day) or 2027-01-04 17:00, local time")
        val priority = "priority" to field("integer", "0 normal, 1 high, 2 highest")
        return JSONArray(
            listOf(
                tool("list_tasks", "Tasks shared with the phone", emptyList(),
                    "include_done" to field("boolean", "Also list finished tasks")),
                tool("add_task", "Add a task: a title with minutes, or one typed line", emptyList(),
                    "line" to field("string", "Instead of title, e.g. essay 2h @friday !high every week"),
                    title, minutes, due, priority,
                    "preview" to field("boolean", "Only show what would be saved")),
                tool("complete_task", "Mark a task done, or reopen it", listOf("id"), id,
                    "done" to field("boolean", "False reopens; default true")),
                tool("edit_task", "Change a task; only the fields given. An empty due removes the deadline", listOf("id"),
                    id, title, minutes, due, priority),
                tool("deadline_fit", "Whether there is enough time before each deadline", emptyList(),
                    "hours_per_day" to field("integer", "The same hours every working day; default is the desktop's hours by weekday")),
                tool("list_events", "Events from the phone's calendar, read only", emptyList(),
                    "days" to field("integer", "From today, 1 to 14; default 7")),
            ),
        )
    }

    private companion object {
        val TOOL_NAMES = setOf("list_tasks", "add_task", "complete_task", "edit_task", "deadline_fit", "list_events")
    }
}

/** Whether each open task with a deadline fits. */
fun syncFits(
    tasks: List<SyncTask>, hours: WorkHours, now: Instant, zone: ZoneId, busy: List<TimeSpan> = emptyList(),
): Map<String, Fit> = fits(
    tasks.filter { it.remainingDurationMillis > 0 }.mapNotNull { task ->
        task.deadlineEpochMillis?.let {
            Due(task.id, Duration.ofMillis(task.remainingDurationMillis), Instant.ofEpochMilli(it),
                Instant.ofEpochMilli(task.earliestStartEpochMillis), task.priority)
        }
    },
    now, hours, zone, busy,
)

fun syncTaskOrder(fits: Map<String, Fit>): Comparator<SyncTask> =
    taskOrder<SyncTask>(fits, { it.id }, { it.remainingDurationMillis == 0L }, { it.priority }, { it.deadlineEpochMillis }).thenBy { it.id }

/** `--state-dir` overrides the desktop app's own folder. */
fun main(args: Array<String>) {
    // Only protocol messages may reach stdout; anything a library prints goes to stderr.
    val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")
    System.setOut(System.err)
    val options = args.toList().chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }
    val settings = DesktopSettings()
    val stateDir = options["--state-dir"]?.let(::File) ?: TaskStore.defaultStateDir()
    val store = TaskStore(stateDir)
    store.importFolder(settings.oldSyncDir())
    val cloud = DesktopCloud(stateDir)
    val server = McpServer(
        store,
        hours = { settings.load().workHours },
        sync = { cloud.sync(store) },
        phone = cloud::snapshot,
    )
    System.`in`.bufferedReader(Charsets.UTF_8).forEachLine { line ->
        if (line.isNotBlank()) server.handle(line)?.let { out.print(it + "\n"); out.flush() }
    }
}
