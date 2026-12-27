package com.lifeops.desktop

import com.lifeops.briefing.scheduling.Due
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
 * launched it does, and opens no port.
 */
class McpServer(
    private val store: TaskStore,
    private val hoursPerDay: () -> Int,
    private val now: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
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
            val list = store.list()
            val all = args.optBoolean("include_done", false)
            val tasks = list.tasks.filter { all || it.remainingDurationMillis > 0 }
                .sortedWith(TASK_ORDER)
            JSONObject().put("tasks", JSONArray(tasks.map(::json))).putOpt("sync_problem", list.problem).toString()
        }
        "add_task" -> saved(
            store.add(
                title = args.text("title") ?: throw IllegalArgumentException("A title is needed"),
                minutes = args.whole("minutes") ?: throw IllegalArgumentException("Minutes are needed"),
                due = args.text("due"),
                priority = args.whole("priority")?.toInt() ?: 0,
            ),
        )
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
        else -> deadlineFit(args.whole("hours_per_day")?.toInt() ?: hoursPerDay())
    }

    private fun saved(task: SyncTask): String {
        // A change that has not reached the sync folder must not read as synced.
        val problem = store.list().problem
        return json(task).putOpt("sync_problem", problem).toString()
    }

    private fun deadlineFit(hours: Int): String {
        require(hours in 1..24) { "Hours a day must be between 1 and 24" }
        val list = store.list()
        val open = list.tasks.filter { it.remainingDurationMillis > 0 }
        val dues = open.mapNotNull { task ->
            task.deadlineEpochMillis?.let {
                Due(task.id, Duration.ofMillis(task.remainingDurationMillis), Instant.ofEpochMilli(it))
            }
        }
        val verdicts = fits(dues, now(), Duration.ofHours(hours.toLong()), zone)
        val byId = open.associateBy { it.id }
        val rows = verdicts.map { (id, fit) -> json(byId.getValue(id)).put("verdict", fit.label()).put("short", fit.short) }
        return JSONObject()
            .put("hours_per_day", hours)
            .put("short_count", verdicts.values.count { it.short })
            .put("with_deadline", JSONArray(rows))
            .put("without_deadline", open.size - dues.size)
            .put("note", "Calendar events are not counted.")
            .putOpt("sync_problem", list.problem)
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
                tool("add_task", "Add a task", listOf("title", "minutes"), title, minutes, due, priority),
                tool("complete_task", "Mark a task done, or reopen it", listOf("id"), id,
                    "done" to field("boolean", "False reopens; default true")),
                tool("edit_task", "Change a task; only the fields given. An empty due removes the deadline", listOf("id"),
                    id, title, minutes, due, priority),
                tool("deadline_fit", "Whether there is enough time before each deadline", emptyList(),
                    "hours_per_day" to field("integer", "Hours a day for these tasks; default is the desktop setting")),
            ),
        )
    }

    private companion object {
        val TOOL_NAMES = setOf("list_tasks", "add_task", "complete_task", "edit_task", "deadline_fit")
    }
}

/** Done last, then by priority; the deadline breaks ties. */
val TASK_ORDER: Comparator<SyncTask> = compareBy<SyncTask> { it.remainingDurationMillis == 0L }
    .thenByDescending { it.priority }
    .thenBy { it.deadlineEpochMillis ?: Long.MAX_VALUE }
    .thenBy { it.id }

/** `--sync-dir` and `--state-dir` override the desktop app's own folders. */
fun main(args: Array<String>) {
    // Only protocol messages may reach stdout; anything a library prints goes to stderr.
    val out = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")
    System.setOut(System.err)
    val options = args.toList().chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }
    val settings = DesktopSettings()
    val store = TaskStore(
        syncDir = { options["--sync-dir"]?.let(::File) ?: settings.load().syncDir },
        stateDir = options["--state-dir"]?.let(::File) ?: TaskStore.defaultStateDir(),
    )
    val server = McpServer(store, hoursPerDay = { settings.load().hoursPerDay })
    System.`in`.bufferedReader(Charsets.UTF_8).forEachLine { line ->
        if (line.isNotBlank()) server.handle(line)?.let { out.print(it + "\n"); out.flush() }
    }
}
