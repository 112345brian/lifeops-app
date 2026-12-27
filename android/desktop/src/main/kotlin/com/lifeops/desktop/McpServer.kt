package com.lifeops.desktop

import com.lifeops.briefing.Typical
import com.lifeops.briefing.cleanKind
import com.lifeops.briefing.kindTypical
import com.lifeops.briefing.overallFactor
import com.lifeops.briefing.partTypicals
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.Due
import com.lifeops.briefing.scheduling.busySpans
import com.lifeops.briefing.scheduling.fits
import com.lifeops.briefing.scheduling.label
import com.lifeops.briefing.sync.SyncTask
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
    private val hoursPerDay: () -> Int,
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
                .sortedWith(TASK_ORDER)
            JSONObject().put("tasks", JSONArray(tasks.map(::json))).putOpt("sync_problem", problem).toString()
        }
        "add_task" -> saved(
            store.add(
                title = args.text("title") ?: throw IllegalArgumentException("A title is needed"),
                minutes = args.whole("minutes"),
                due = args.text("due"),
                priority = args.whole("priority")?.toInt() ?: 0,
                kind = args.text("kind"),
            ),
        )
        "start_task" -> {
            val id = args.id()
            store.startTimer(id)
            JSONObject().put("id", id).put("started", dueText(store.timers().getValue(id), zone)).toString()
        }
        "stop_task" -> stopTask(args)
        "task_stats" -> stats(args.text("kind"))
        "complete_task" -> saved(store.setCompleted(args.id(), args.flag("done") ?: true))
        "edit_task" -> saved(
            store.edit(
                id = args.id(),
                title = args.text("title"),
                minutes = args.whole("minutes"),
                due = args.text("due"),
                priority = args.whole("priority")?.toInt(),
                kind = args.text("kind"),
            ),
        )
        "list_events" -> listEvents(args.whole("days")?.toInt() ?: 7)
        else -> deadlineFit(args.whole("hours_per_day")?.toInt() ?: hoursPerDay())
    }

    private fun saved(task: SyncTask): String {
        // A change that has not reached the phone's side must not read as synced.
        val problem = sync()
        return json(task).putOpt("sync_problem", problem).toString()
    }

    private fun stopTask(args: JSONObject): String {
        val running = store.timers().keys
        val id = args.text("id") ?: running.singleOrNull()
            ?: throw IllegalArgumentException(if (running.isEmpty()) "Nothing is being timed" else "A task id is needed")
        require(id in running) { "That task is not being timed" }
        // Naming a part is enough to mark it done.
        val part = args.text("part") ?: "".takeIf { args.flag("part_done") == true }
        store.stopTimer(id, part, args.whole("minutes"))
        if (args.flag("task_done") == true) store.setCompleted(id, true)
        return saved(requireNotNull(store.list().tasks.find { it.id == id }) { "No such task" })
    }

    private fun stats(kind: String?): String {
        val problem = sync()
        val list = store.list()
        val past = list.tasks.map { it.toPast() }
        fun typical(t: Typical) = JSONObject().put("median_minutes", t.median / 60_000)
            .put("low_minutes", t.low / 60_000).put("high_minutes", t.high / 60_000).put("times", t.count)
        val kinds = (kind?.let(::listOf) ?: past.mapNotNull { cleanKind(it.kind) }).distinctBy { it.lowercase() }
        return JSONObject()
            .put("kinds", JSONArray(kinds.map { name ->
                JSONObject().put("kind", name).putOpt("whole_task", kindTypical(name, past)?.let(::typical))
                    .put("parts", JSONObject().also { json ->
                        partTypicals(name, past).forEach { (part, t) -> json.put(part, typical(t)) }
                    })
            }))
            .putOpt("actual_over_estimate", overallFactor(past))
            .put("running", JSONArray(list.timers.map { (id, at) -> JSONObject().put("id", id).put("since", dueText(at, zone)) }))
            .putOpt("sync_problem", problem)
            .toString()
    }

    private fun deadlineFit(hours: Int): String {
        require(hours in 1..24) { "Hours a day must be between 1 and 24" }
        val problem = sync()
        val list = store.list()
        val calendar = phone()?.calendar.orEmpty()
        val open = list.tasks.filter { it.remainingDurationMillis > 0 }
        val dues = open.mapNotNull { task ->
            task.deadlineEpochMillis?.let {
                Due(task.id, Duration.ofMillis(task.remainingDurationMillis), Instant.ofEpochMilli(it))
            }
        }
        val verdicts = fits(dues, now(), Duration.ofHours(hours.toLong()), zone, busySpans(calendar))
        val byId = open.associateBy { it.id }
        val rows = verdicts.map { (id, fit) -> json(byId.getValue(id)).put("verdict", fit.label()).put("short", fit.short) }
        return JSONObject()
            .put("hours_per_day", hours)
            .put("short_count", verdicts.values.count { it.short })
            .put("with_deadline", JSONArray(rows))
            .put("without_deadline", open.size - dues.size)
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
        .put("minutes_spent", task.spentDurationMillis / 60_000)
        .putOpt("due", task.deadlineEpochMillis?.let { dueText(it, zone) })
        .put("priority", task.priority)
        .put("done", task.completed)
        .putOpt("kind", task.kind)
        .put("minutes_guessed", task.estimateGuessed)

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
        val minutes = "minutes" to field("integer", "Total time needed, in minutes; leave out if the user gave none")
        val kind = "kind" to field("string", "What sort of task, such as essay; suggested from the title if left out")
        val due = "due" to field("string", "2027-01-04 (end of day) or 2027-01-04 17:00, local time")
        val priority = "priority" to field("integer", "0 normal, 1 high, 2 highest")
        return JSONArray(
            listOf(
                tool("list_tasks", "Tasks shared with the phone", emptyList(),
                    "include_done" to field("boolean", "Also list finished tasks")),
                tool("add_task", "Add a task", listOf("title"), title, minutes, due, priority, kind),
                tool("start_task", "Start timing a task, when the user says they are starting it", listOf("id"), id),
                tool("stop_task", "Stop timing and record the session", emptyList(),
                    "id" to field("string", "Task id; may be left out when one task is being timed"),
                    "part" to field("string", "Portion just finished, such as outline"),
                    "part_done" to field("boolean", "A portion was finished, without a name"),
                    "task_done" to field("boolean", "The whole task is finished"),
                    "minutes" to field("integer", "What the session really took, if the timer was left running")),
                tool("task_stats", "How long kinds of task and their parts usually take", emptyList(),
                    "kind" to field("string", "Only this kind")),
                tool("complete_task", "Mark a task done, or reopen it", listOf("id"), id,
                    "done" to field("boolean", "False reopens; default true")),
                tool("edit_task", "Change a task; only the fields given. An empty due removes the deadline", listOf("id"),
                    id, title, minutes, due, priority, kind),
                tool("deadline_fit", "Whether there is enough time before each deadline", emptyList(),
                    "hours_per_day" to field("integer", "Hours a day for these tasks; default is the desktop setting")),
                tool("list_events", "Events from the phone's calendar, read only", emptyList(),
                    "days" to field("integer", "From today, 1 to 14; default 7")),
            ),
        )
    }

    private companion object {
        val TOOL_NAMES = setOf("list_tasks", "add_task", "complete_task", "edit_task", "deadline_fit", "list_events",
            "start_task", "stop_task", "task_stats")
    }
}

/** Done last, then by priority; the deadline breaks ties. */
val TASK_ORDER: Comparator<SyncTask> = compareBy<SyncTask> { it.remainingDurationMillis == 0L }
    .thenByDescending { it.priority }
    .thenBy { it.deadlineEpochMillis ?: Long.MAX_VALUE }
    .thenBy { it.id }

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
        hoursPerDay = { settings.load().hoursPerDay },
        sync = { cloud.sync(store) },
        phone = cloud::snapshot,
    )
    System.`in`.bufferedReader(Charsets.UTF_8).forEachLine { line ->
        if (line.isNotBlank()) server.handle(line)?.let { out.print(it + "\n"); out.flush() }
    }
}
