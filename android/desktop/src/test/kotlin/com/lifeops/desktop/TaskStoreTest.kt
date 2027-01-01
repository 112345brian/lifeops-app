package com.lifeops.desktop

import com.lifeops.briefing.scheduling.bufferChange
import com.lifeops.briefing.tasks.todayTasks
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.scheduling.weekChange
import com.lifeops.briefing.TaskDetails
import com.lifeops.briefing.sync.materialize
import com.lifeops.briefing.data.nextInstance
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.withItem
import com.lifeops.briefing.NewStep
import com.lifeops.briefing.asSteps
import com.lifeops.briefing.items
import com.lifeops.briefing.sync.changes
import com.lifeops.briefing.sync.TaskSyncState
import com.lifeops.briefing.data.BriefingState
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.scheduling.TimeSpan
import com.lifeops.briefing.sync.TaskOp
import com.lifeops.briefing.data.NextTasksState
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.defaultChange
import com.lifeops.briefing.scheduling.deleteChange
import com.lifeops.briefing.scheduling.nameChange
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

class TaskStoreTest {
    private val root = File.createTempFile("tasks", "").also { it.delete(); it.mkdirs() }
    private var clock = Instant.parse("2027-01-04T09:00:00Z").toEpochMilli()

    private fun store(name: String) = TaskStore(File(root, name), { clock++ }, ZoneId.of("UTC"))

    private val server = McpServer(
        store("mcp").also { it.changeHours(bufferChange(0), at = 1) }, { WorkHours(Duration.ofHours(2)) }, { Instant.parse("2027-01-04T09:00:00Z") }, ZoneId.of("UTC"),
        phone = { phone },
    )
    private var phone: PhoneSnapshot? = null

    @Test
    fun `the panel's menu and checkbox are carried out by an edit`() {
        val store = store("menu")
        val id = store.add("Read", 30).id
        store.edit(id, extras = TaskExtras(action = FormAction.DUPLICATE))
        assertEquals(2, store.list().tasks.size)
        assertTrue(store.edit(id, title = "Read more", extras = TaskExtras(action = FormAction.COMPLETE)).completed)
        assertEquals("Read more", store.list().tasks.first { it.id == id }.title)
        assertFalse(store.edit(id, extras = TaskExtras(action = FormAction.REOPEN)).completed)
        store.edit(id, extras = TaskExtras(action = FormAction.DELETE))
        assertEquals(1, store.list().tasks.size)
    }

    @Test
    fun `locked times are written and cleared, and left alone when not given`() {
        val store = store("pins")
        val locked = "[{\"start\":1000,\"end\":61000}]"
        val id = store.add("Read", 1, extras = TaskExtras(pins = locked)).id
        assertEquals(locked, store.edit(id, title = "Read more").pinnedBlocksJson)
        assertEquals("[]", store.edit(id, extras = TaskExtras(pins = "[]")).pinnedBlocksJson)
    }

    @Test
    fun `a habit waits for its day and can be set back to the next one`() {
        val store = store("habit")
        val daily = Recurrence(2, Recurrence.Unit.DAY, afterDone = true).toJson()
        val made = store.add("Water", 10, due = "2027-01-05 17:00", recurrenceJson = daily, availableFrom = "2027-01-05 00:00")
        assertEquals(17L * 60, Recurrence.parse(made.recurrenceJson)!!.leadMinutes)
        val back = store.edit(made.id, availableFrom = "", extras = TaskExtras(repeat = daily))
        assertNull(Recurrence.parse(back.recurrenceJson)!!.leadMinutes)
    }

    @Test
    fun `a new priority replaces where a task was dragged`() {
        val store = store("placed")
        val id = store.add("Read", 30).id
        store.update(id) { it.copy(placedAfter = "[]") }
        assertEquals("[]", store.edit(id, title = "Read more").placedAfter)
        assertNull(store.edit(id, priority = 1).placedAfter)
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun `a task takes several sets, and editing it otherwise keeps them`() {
        val desk = store("several")
        desk.changeHours(nameChange("w", "Work") + nameChange("s", "School"))
        val task = desk.add("Report", 30, hours = "Work, School")
        assertEquals("@w,@s", task.hoursSpec)
        assertEquals("@w,@s", desk.edit(task.id, title = "Essay").hoursSpec)
        desk.changeHours(deleteChange("w"))
        assertEquals("School", desk.hourSets().label(desk.list().tasks.single().hoursSpec))
    }

    @Test
    fun `a new task keeps five minutes free each side until set otherwise`() {
        val store = store("buffers")
        assertEquals(5 to 5, store.add("Read", 30).let { it.bufferBeforeMinutes to it.bufferAfterMinutes })
        store.changeHours(bufferChange(0))
        assertEquals(0 to 0, store.add("Write", 30).let { it.bufferBeforeMinutes to it.bufferAfterMinutes })
    }

    @Test
    fun `the watcher's plan stays in the set hours around an event`() {
        val zone = ZoneId.of("UTC")
        val now = Instant.parse("2027-01-04T05:00:00Z")
        clock = now.toEpochMilli()
        val desk = store("plan")
        desk.changeHours(nameChange("main", "Hours") + weekChange("main", "mon 06:00-08:00; mon 09:00-12:00") + defaultChange("main") + bufferChange(0))
        desk.add("Report", 180)
        val event = CalendarEvent("Class", TimeSpan(Instant.parse("2027-01-04T07:00:00Z"),
            Instant.parse("2027-01-04T10:00:00Z")), allDay = false, busy = true)
        val hours = WorkHours(Duration.ofHours(8)).including(desk.hourSets())
        val plan = evaluate(WatchState(), desk.list().tasks, listOf(event), Long.MAX_VALUE, hours, now, zone).plan
        assertEquals(listOf("06:00:00-07:00:00", "10:00:00-12:00:00"), plan.map { (_, span) ->
            "%tT-%tT".format(span.start.atZone(zone), span.end.atZone(zone))
        })
    }

    @Test
    fun `the old sync folder is taken in once, without losing anything`() {
        val folder = File(root, "old").apply { mkdirs() }
        val op = TaskOp("phone", 5, "local:x", mapOf("title" to "From the phone", "estimatedDurationMillis" to 60_000L,
            "earliestStartEpochMillis" to 0L))
        File(folder, "tasks-ops-phone.jsonl").writeText(op.toLine() + "\n")
        File(folder, "lifeops-snapshot.json").writeText("old snapshot")
        val desk = store("desk")
        desk.add("Mine", 30)
        desk.importFolder(folder)
        assertEquals(setOf("Mine", "From the phone"), desk.list().tasks.map { it.title }.toSet())
        assertEquals("old snapshot", File(root, "desk/lifeops-snapshot.json").readText())
        desk.delete("local:x")
        desk.importFolder(folder)
        assertEquals(listOf("Mine"), desk.list().tasks.map { it.title })
        assertEquals(2, folder.listFiles()!!.size)
        // A folder that is not there is tried again, not marked as done.
        val other = store("other")
        other.importFolder(File(root, "nowhere"))
        other.importFolder(folder)
        assertEquals("From the phone", other.list().tasks.single().title)
    }

    @Test
    fun `bad input is refused and nothing is written`() {
        val desk = store("desk")
        listOf<() -> Unit>(
            { desk.add("  ", 30) },
            { desk.add("x", 0) },
            { desk.add("x", 30, "tomorrow") },
            { desk.add("x", 30, priority = 9) },
            { desk.edit("nope", title = "x") },
        ).forEach { assertTrue(runCatching(it).exceptionOrNull() is IllegalArgumentException) }
        assertTrue(desk.list().tasks.isEmpty())
    }

    @Test
    fun `two stores on one state folder lose nothing`() {
        val threads = (1..4).map { n ->
            Thread { repeat(5) { TaskStore(File(root, "desk")).add("t$n-$it", 15) } }.apply { start() }
        }
        threads.forEach { it.join() }
        assertEquals(20, store("desk").list().tasks.size)
    }

    @Test
    fun `the phone's calendar is listed and counts against deadlines`() {
        fun at(text: String) = Instant.parse(text)
        val busy = CalendarEvent("Exam", TimeSpan(at("2027-01-04T09:00:00Z"), at("2027-01-04T16:00:00Z")), false, true)
        val day = CalendarEvent("Holiday", TimeSpan(at("2027-01-06T00:00:00Z"), at("2027-01-07T00:00:00Z")), true, false)
        tool("add_task", JSONObject("""{"title":"Essay","minutes":120,"due":"2027-01-04 17:00"}"""))
        assertEquals(0, tool("deadline_fit").first.getInt("short_count"))
        assertEquals(0, tool("list_events").first.getJSONArray("events").length())
        phone = PhoneSnapshot(
            at("2027-01-04T08:00:00Z").toEpochMilli(), BriefingState.empty(), NextTasksState(emptyList()),
            emptyList(), emptyList(), calendar = listOf(day, busy),
        )
        assertEquals(1, tool("deadline_fit").first.getInt("short_count"))
        val events = tool("list_events").first.getJSONArray("events")
        assertEquals("Exam", events.getJSONObject(0).getString("title"))
        assertEquals("2027-01-06", events.getJSONObject(1).getString("end"))
        assertEquals(1, tool("list_events", JSONObject("""{"days":1}""")).first.getJSONArray("events").length())
        assertTrue(tool("list_events", JSONObject("""{"days":30}""")).second)
    }

    private fun send(method: String, params: JSONObject? = null): JSONObject = JSONObject(
        server.handle(JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).putOpt("params", params).toString())!!,
    )

    private fun tool(name: String, arguments: JSONObject = JSONObject()): Pair<JSONObject, Boolean> {
        val result = send("tools/call", JSONObject().put("name", name).put("arguments", arguments)).getJSONObject("result")
        val text = result.getJSONArray("content").getJSONObject(0).getString("text")
        val failed = result.getBoolean("isError")
        return (if (failed) JSONObject().put("message", text) else JSONObject(text)) to failed
    }

    @Test
    fun `the assistant makes, renames and deletes tags`() {
        tool("set_tag", JSONObject("""{"name":"Home","colour":"#123456","priority":1,"minutes":25}"""))
        val added = tool("add_task", JSONObject("""{"title":"Sweep","list":"home"}""")).first
        assertEquals("Home", added.getJSONArray("tags").getString(0))
        assertEquals(1, added.getInt("priority"))
        assertEquals(25, added.getInt("minutes"))
        val renamed = tool("set_tag", JSONObject("""{"name":"home","rename":"House"}""")).first.getJSONArray("tags")
        assertEquals("House", renamed.getJSONObject(0).getString("name"))
        assertEquals("#123456", renamed.getJSONObject(0).getString("colour"))
        assertEquals(1, renamed.getJSONObject(0).getInt("open_tasks"))
        assertEquals(25, renamed.getJSONObject(0).getInt("minutes"))
        val left = tool("set_tag", JSONObject("""{"name":"House","delete":true}""")).first.getJSONArray("tags")
        assertEquals(0, left.length())
        assertEquals("Sweep", tool("list_tasks", JSONObject("""{"include_upcoming":true}""")).first.getJSONArray("tasks").getJSONObject(0).getString("title"))
        assertTrue(tool("set_tag", JSONObject("""{"name":"Nowhere","delete":true}""")).second)
        assertEquals(0, tool("list_tags").first.getJSONArray("tags").length())
    }

    @Test
    fun `a priority chosen here is not a tag's to give`() {
        tool("set_tag", JSONObject("""{"name":"Home","priority":2}"""))
        val normal = tool("add_task", JSONObject("""{"title":"Sweep","priority":0,"tags":["Home"]}""")).first
        assertEquals(0, normal.getInt("priority"))
        val filled = tool("add_task", JSONObject("""{"line":"Mop #home"}""")).first
        assertEquals(2, filled.getInt("priority"))
        val lowered = tool("edit_task", JSONObject("""{"id":"${filled.getString("id")}","priority":-1}""")).first
        assertEquals(-1, lowered.getInt("priority"))
    }

    @Test
    fun `the server speaks the protocol`() {
        val hello = send("initialize", JSONObject().put("protocolVersion", "2025-06-18")).getJSONObject("result")
        assertEquals("2025-06-18", hello.getString("protocolVersion"))
        assertTrue(hello.getJSONObject("capabilities").has("tools"))
        assertNull(server.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        assertEquals(21, send("tools/list").getJSONObject("result").getJSONArray("tools").length())
        assertEquals(-32601, send("resources/list").getJSONObject("error").getInt("code"))
        assertEquals(-32602, send("tools/call", JSONObject().put("name", "delete_task")).getJSONObject("error").getInt("code"))
        assertEquals(-32700, JSONObject(server.handle("{oops")!!).getJSONObject("error").getInt("code"))
        assertEquals(-32600, JSONObject(server.handle("[]")!!).getJSONObject("error").getInt("code"))
    }

    @Test
    fun `the tools add, edit, complete and judge deadlines`() {
        val added = tool("add_task", JSONObject("""{"title":"Essay","minutes":180,"due":"2027-01-04 17:00"}""")).first
        val id = added.getString("id")
        val fit = tool("deadline_fit").first
        assertEquals(1, fit.getInt("short_count"))
        val row = fit.getJSONArray("with_deadline").getJSONObject(0)
        assertEquals("Short 1 h", row.getString("verdict"))
        assertEquals(1, row.getInt("late_days"))
        assertEquals(0, tool("deadline_fit", JSONObject("""{"hours_per_day":8}""")).first.getInt("short_count"))
        assertEquals("Essay 2", tool("edit_task", JSONObject().put("id", id).put("title", "Essay 2")).first.getString("title"))
        assertTrue(tool("complete_task", JSONObject().put("id", id)).first.getBoolean("done"))
        assertEquals(0, tool("list_tasks").first.getJSONArray("tasks").length())
        assertEquals(1, tool("list_tasks", JSONObject("""{"include_done":true}""")).first.getJSONArray("tasks").length())
        assertTrue(tool("add_task", JSONObject("""{"title":"x","minutes":"ten"}""")).second)
        assertTrue(tool("complete_task", JSONObject("""{"id":"nope"}""")).second)
        assertFalse(store("mcp").list().tasks.isEmpty())
    }

    @Test
    fun `add_task reads a line, and a preview saves nothing`() {
        // Monday 2027-01-04, 09:00 UTC.
        val line = JSONObject().put("line", "essay 2h @friday !high every week")
        val preview = tool("add_task", JSONObject(line.toString()).put("preview", true)).first
        assertEquals("essay", preview.getString("title"))
        assertEquals("2 h · Due Fri Jan 8, 11:59 PM · High · Every week", preview.getString("understood"))
        assertTrue(store("mcp").list().tasks.isEmpty())

        val saved = tool("add_task", line).first
        assertEquals("essay", saved.getString("title"))
        assertEquals(120, saved.getInt("minutes"))
        assertEquals("2027-01-08 23:59", saved.getString("due"))
        assertEquals(1, saved.getInt("priority"))
        assertEquals("week", JSONObject(store("mcp").list().tasks.single().recurrenceJson!!).getString("unit"))

        // Fields given win; a line without a time is guessed from its words.
        val other = tool("add_task", JSONObject("""{"line":"call friday","due":"2027-01-05","priority":2}""")).first
        assertEquals(listOf("call", 15, "2027-01-05 23:59", 2),
            listOf(other.getString("title"), other.getInt("minutes"), other.getString("due"), other.getInt("priority")))
        // A title is taken as written.
        assertEquals("Read Friday", tool("add_task", JSONObject("""{"title":"Read Friday","minutes":5}""")).first.getString("title"))
        // Without minutes the estimate is filled in and marked as the app's.
        val guessed = tool("add_task", JSONObject("""{"title":"x"}""")).first
        assertTrue(guessed.getBoolean("minutes_guessed"))
        assertFalse(saved.getBoolean("minutes_guessed"))
        assertTrue(tool("add_task", JSONObject("""{"title":"x","line":"y","minutes":5}""")).second)
        assertTrue(tool("add_task", JSONObject("""{"line":"  "}""")).second)
    }

    @Test
    fun `steps become tasks the bigger one waits for, on both computers`() {
        val desk = store("desk")
        val task = desk.add("Essay", 180)
        desk.update(task.id) { asSteps(it, listOf(NewStep("Outline", 30)), byClaude = false) }
        val tasks = desk.list().tasks
        val child = tasks.single { it.id != task.id }
        val parent = tasks.single { it.id == task.id }
        assertEquals("Outline", child.title)
        assertNull(parent.shape)
        assertEquals("""["${child.id}"]""", parent.dependenciesJson)
    }

    @Test
    fun `a breakdown is undone on this computer and the next one`() {
        val desk = store("desk")
        val task = desk.add("Essay", 180)
        // A repeating task keeps its list.
        desk.update(task.id) { it.copy(recurrenceJson = Recurrence(1, Recurrence.Unit.WEEK).toJson()) }
        desk.update(task.id) { asSteps(it, listOf(NewStep("Outline", 30), NewStep("Draft", 90)), byClaude = true) }
        val outline = items(desk.list().tasks.single()).first().id
        desk.finishItem(task.id, outline, 25)
        val back = desk.unbreak(task.id)
        assertNull(back.shape)
        assertEquals("Essay", back.title)
        assertEquals(180 * 60_000L, back.estimatedDurationMillis)
        assertEquals(155 * 60_000L, back.remainingDurationMillis)
        assertEquals(back, desk.list().tasks.single())
    }

    @Test
    fun `an older breakdown finds its estimate in the log`() {
        val desk = store("desk")
        val task = desk.add("Essay", 180)
        // A repeating task keeps its list.
        desk.update(task.id) { it.copy(recurrenceJson = Recurrence(1, Recurrence.Unit.WEEK).toJson()) }
        desk.update(task.id) { asSteps(it, listOf(NewStep("Outline", 30)), byClaude = true) }
        // Made before the breakdown noted the estimate: the note is another number.
        desk.update(task.id) { it.withItem("_was", "user" to 0L) }
        assertEquals(180 * 60_000L, desk.unbreak(task.id).estimatedDurationMillis)
    }

    @Test
    fun `a tick goes to the right place`() {
        val desk = store("desk")
        val task = desk.add("Mine", 30)
        val ticked = mutableListOf<String>()
        val commands = object : TaskCommands {
            override fun add(title: String, minutes: Long?, due: String, priority: Int, kind: String, recurrenceJson: String?,
                availableFrom: String, tags: List<String>, extras: TaskExtras) = Unit
            override fun edit(id: String, title: String, minutes: Long?, due: String, priority: Int, kind: String,
                availableFrom: String?, tags: List<String>, extras: TaskExtras) = Unit
            override fun setCompleted(id: String, completed: Boolean) {
                ticked.add("shared:$id")
            }
            override fun delete(id: String) = Unit
            override fun logTime(id: String, minutes: Long) = Unit
            override fun startTimer(id: String) = Unit
            override fun stopTimer(id: String, part: String?, minutes: Long?) = Unit
            override fun fixLast(id: String, minutes: Long) = Unit
            override fun change(id: String, edit: (SyncTask) -> SyncTask) = Unit
            override fun finishItem(id: String, item: String) = Unit
            override fun remember(made: List<com.lifeops.briefing.taste.Choice>) = Unit
            override fun undoBreakdown(id: String) = Unit
        }
        val complete = completer(desk.list().tasks, commands) { ticked.add("remote:$it") }!!
        complete(task.id)
        complete("77")
        assertEquals(listOf("shared:${task.id}", "remote:77"), ticked)

        val board = todayTasks(NextTasksState(listOf(NextTask("77", "Theirs", null))), desk.list().tasks,
            WorkHours(Duration.ofHours(3)), Instant.parse("2027-01-04T09:00:00Z"))
        assertEquals(listOf("77", task.id), board.tasks.map { it.id })
    }

    @Test
    fun `timers and logs add up and survive reopening the app`() {
        val id = store("timer").add("Essay", 60).id
        store("timer").startTimer(id)
        clock += 90 * 60_000L
        val reopened = store("timer")
        assertEquals(setOf(id), reopened.list().timers.keys)
        reopened.logTime(id, 15)
        reopened.setCompleted(id, true)
        val task = reopened.list().tasks.single()
        assertEquals(105L, task.spentDurationMillis / 60_000)
        assertTrue(reopened.list().timers.isEmpty())
    }

    @Test
    fun `start, part done and stats through the assistant tools`() {
        val desk = store("tools")
        val server = McpServer(desk, { WorkHours(Duration.ofHours(3)) }, zone = ZoneId.of("UTC"))
        fun call(name: String, args: String): JSONObject {
            val line = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args))).toString()
            val result = JSONObject(server.handle(line)!!).getJSONObject("result")
            assertFalse(result.toString(), result.getBoolean("isError"))
            return JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
        }
        repeat(3) { n ->
            val id = call("add_task", """{"title":"Essay $n","kind":"essay"}""").getString("id")
            call("start_task", """{"id":"$id"}""")
            clock += 60 * 60_000L
            call("stop_task", """{"part":"draft","task_done":true}""")
        }
        val stats = call("task_stats", "{}").getJSONArray("kinds").getJSONObject(0)
        assertEquals(60, stats.getJSONObject("whole_task").getInt("median_minutes"))
        assertEquals(3, stats.getJSONObject("parts").getJSONObject("draft").getInt("times"))
        // No kind and no minutes: both come from the earlier essays.
        val next = call("add_task", """{"title":"Essay on rivers"}""")
        assertEquals("essay", next.getString("kind"))
        assertEquals(60, next.getInt("likely_minutes"))
        assertTrue(next.getInt("planning_minutes") > 60)
    }

    @Test
    fun `a task added without minutes is guessed from its title`() {
        val trash = store("guess").add("Take out the trash", null)
        assertEquals(5 * 60_000L, trash.estimatedDurationMillis)
        assertTrue(trash.estimateGuessed)
        assertEquals(20 * 60_000L, store("guess").add("Take out the trash", 20).estimatedDurationMillis)
    }

    @Test
    fun `a monthly repeat follows a due date moved to another day`() {
        val desk = store("month")
        val id = desk.add("Rent", 5, "2027-01-31 17:00", recurrenceJson = "{\"every\":1,\"unit\":\"month\",\"day\":31}").id
        desk.edit(id, due = "2027-02-28 17:00")
        desk.edit(id, title = "Rent due", due = "2027-02-28 18:00")
        desk.setCompleted(id, true)
        fun next(of: String) = dueText(desk.list().tasks.single { it.id == of }.deadlineEpochMillis!!, ZoneId.of("UTC"))
        assertEquals("2027-03-28 18:00", next("$id~1"))
        desk.edit("$id~1", due = "2027-03-15 17:00")
        // The next one opens later; make it available to finish it now.
        desk.edit("$id~1", availableFrom = "")
        desk.setCompleted("$id~1", true)
        assertEquals("2027-04-15 17:00", next("$id~2"))
    }

    @Test
    fun `reading does not rewrite the file, and a cut-off one is survived`() {
        val desk = store("cut")
        desk.add("A", 5)
        desk.add("B", 5)
        val state = File(root, "cut/tasks-state.jsonl")
        assertTrue(state.setLastModified(1_000_000))
        desk.list()
        desk.timers()
        assertEquals(1_000_000, state.lastModified())
        // Half a line at the end is dropped, not the rest.
        state.appendText("{\"v\":1,\"d\":\"x\",\"t\":9")
        assertEquals(2, desk.list().tasks.size)
        // Nothing left: set aside, never overwritten.
        state.writeText("")
        assertTrue(desk.list().tasks.isEmpty())
        assertEquals(1, File(root, "cut").listFiles()!!.count { ".corrupt-" in it.name })
        assertTrue(state.isFile)
    }

    @Test
    fun `finishing a repeating task here makes the next one once`() {
        val desk = store("repeat")
        val id = desk.add("Water", 5, "2027-01-04 17:00").id
        val state = File(File(root, "repeat"), "tasks-state.jsonl")
        val loaded = TaskSyncState.load(state)
        val rule = desk.list().tasks.single().copy(recurrenceJson = "{\"every\":1,\"unit\":\"day\"}")
        loaded.merge(changes(loaded.log, desk.list().tasks, listOf(rule), loaded.device, clock++)).save(state)
        desk.setCompleted(id, true)
        desk.setCompleted(id, true)
        assertEquals(listOf(id, "$id~1"), desk.list().tasks.map { it.id }.sorted())
        desk.setCompleted(id, false)
        assertEquals(listOf(id), desk.list().tasks.map { it.id })
        desk.setCompleted(id, true)
        assertEquals(listOf(id, "$id~1"), desk.list().tasks.map { it.id }.sorted())
    }

    @Test
    fun `the assistant makes named hours that limit what fits, and they sync`() {
        val desk = store("hours")
        val server = McpServer(desk, { WorkHours(Duration.ofHours(8)) },
            { Instant.parse("2027-01-04T09:30:00Z") }, ZoneId.of("UTC"))
        fun call(name: String, args: String): JSONObject {
            val line = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args))).toString()
            val result = JSONObject(server.handle(line)!!).getJSONObject("result")
            assertFalse(result.toString(), result.getBoolean("isError"))
            return JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
        }
        val made = call("set_hours", """{"name":"Work","weekly":"mon 09:00-10:00","default":true}""")
        assertEquals("Work", made.getString("default"))
        call("set_hours", """{"name":"work","date":"2027-01-11","date_hours":"off","for_list":"Job"}""")
        call("set_hours", """{"date":"2027-01-06","day_off":true}""")
        val id = call("add_task", """{"title":"Report","minutes":120,"due":"2027-01-04","hours":"Work"}""").getString("id")
        assertEquals("Work", call("list_tasks", "{}").getJSONArray("tasks").getJSONObject(0).getString("hours"))
        assertTrue(call("deadline_fit", """{"hours_per_day":8}""").getJSONArray("with_deadline")
            .getJSONObject(0).getBoolean("short"))
        val sets = desk.list().hourSets
        assertEquals("@${sets.named("Work")!!.id}", desk.list().tasks.single { it.id == id }.hoursSpec)
        assertEquals(sets.defaultId, sets.tags["Job"])
        assertEquals(1, sets.daysOff.size)
        // A script is stored and listed with the set; one that does not work is refused.
        val scripted = call("set_hours", """{"name":"Work","script":"function hours(day) { return day.normal; }"}""")
        assertEquals("function hours(day) { return day.normal; }",
            scripted.getJSONArray("sets").getJSONObject(0).getString("script"))
        val refused = JSONObject().put("jsonrpc", "2.0").put("id", 2).put("method", "tools/call")
            .put("params", JSONObject().put("name", "set_hours")
                .put("arguments", JSONObject().put("name", "Work").put("script", "function hours("))).toString()
        assertTrue(JSONObject(server.handle(refused)!!).getJSONObject("result").getBoolean("isError"))
        assertEquals("function hours(day) { return day.normal; }", desk.list().hourSets.named("Work")!!.script)
        // Only what differs is written again.
        val before = File(root, "hours/tasks-state.jsonl").readText()
        desk.changeHours(defaultChange(sets.defaultId))
        assertEquals(before, File(root, "hours/tasks-state.jsonl").readText())
    }

    @Test
    fun `days off kept on the computer move into the shared hours`() {
        val desk = store("off")
        val settings = DesktopSettings(File(root, "settings.properties"), object : SecretCipher {
            override fun encrypt(plain: String) = plain
            override fun decrypt(stored: String) = stored
        })
        settings.save(DesktopConfig(hoursByDay = ";2027-01-06"))
        moveLocalHours(settings, desk)
        assertEquals(";", settings.load().hoursByDay)
        assertEquals(listOf("2027-01-06"), desk.hourSets().daysOff.map { it.toString() })
    }

    @Test
    fun `Claude rates the items of a sheet without touching the user's numbers`() {
        val desk = store("sheet")
        val server = McpServer(desk, { WorkHours(Duration.ofHours(3)) }, zone = ZoneId.of("UTC"))
        fun call(name: String, args: String): JSONObject {
            val line = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args))).toString()
            val result = JSONObject(server.handle(line)!!).getJSONObject("result")
            assertFalse(result.toString(), result.getBoolean("isError"))
            return JSONObject(result.getJSONArray("content").getJSONObject(0).getString("text"))
        }
        val id = call("add_task", """{"title":"Problem set","sheet":"C:/sheet.pdf"}""").getString("id")
        assertTrue(call("set_items", """{"id":"$id","count":3}""").has("todo"))
        desk.update(id) { it.withItem("1", "user" to 300_000L) }
        val rated = call("rate_items", """{"id":"$id","items":[{"item":"1","effort":3},{"item":"2","effort":2,"why":"proof"},{"item":"3","minutes":12}]}""")
        assertFalse(rated.has("todo"))
        val items = rated.getJSONArray("items")
        assertEquals("yours", items.getJSONObject(0).getString("estimate_from"))
        assertEquals("Claude", items.getJSONObject(1).getString("estimate_from"))
        val after = call("finish_item", """{"id":"$id","item":"2","minutes":30}""")
        assertTrue(after.getJSONArray("items").getJSONObject(1).getBoolean("done"))
        assertEquals(30, after.getInt("minutes_spent"))
    }

    @Test
    fun `a task that is not available is hidden and cannot be finished, here or by the assistant`() {
        val desk = store("avail")
        val server = McpServer(desk, { WorkHours(Duration.ofHours(3)) },
            { Instant.parse("2027-01-04T09:00:00Z") }, ZoneId.of("UTC"))
        fun call(name: String, args: String): JSONObject {
            val line = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                .put("params", JSONObject().put("name", name).put("arguments", JSONObject(args))).toString()
            return JSONObject(server.handle(line)!!).getJSONObject("result")
        }
        val id = desk.add("Later", 30, availableFrom = "2027-02-01", tags = listOf("Home")).id
        assertTrue(runCatching { desk.setCompleted(id, true) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(call("complete_task", """{"id":"$id"}""").getBoolean("isError"))
        assertFalse(desk.list().tasks.single().completed)
        assertFalse("Later" in call("list_tasks", "{}").toString())
        assertTrue("Later" in call("list_tasks", """{"include_upcoming":true,"list":"home"}""").toString())
        assertFalse("Later" in call("list_tasks", """{"include_upcoming":true,"list":"Work"}""").toString())
        desk.edit(id, availableFrom = "")
        assertTrue(desk.setCompleted(id, true).completed)
    }

    @Test
    fun `the window can edit every field, and the assistant the details`() {
        val desk = store("fields")
        val id = desk.add("Visit", 30, "2027-01-31 17:00", extras = TaskExtras(
            hours = "mon-fri 09:00-17:00", repeat = """{"every":1,"unit":"month"}""",
            details = TaskDetails(location = "Town hall", bufferBeforeMinutes = 15),
        )).id
        val made = desk.list().tasks.single()
        assertEquals("mon,tue,wed,thu,fri 09:00-17:00", made.hoursSpec)
        assertTrue(JSONObject("""{"every":1,"unit":"month","day":31}""").similar(JSONObject(made.recurrenceJson!!)))
        assertEquals("Town hall", made.location)
        val edited = desk.edit(id, extras = TaskExtras(hours = "", wholeBlock = true, dropIfMissed = true, repeat = ""))
        assertEquals(null, edited.hoursSpec)
        assertEquals(null, edited.recurrenceJson)
        assertTrue(edited.wholeBlock)
        // Taking the repeat off ends auto-ignore.
        assertFalse(edited.dropIfMissed)
        assertEquals("Town hall", edited.location)

        val added = tool("add_task", JSONObject("""{"title":"x","notes":"n","colour":"blue","buffer_after_minutes":10}"""))
        assertEquals("#1976D2", added.first.getString("colour"))
        assertEquals(10, added.first.getInt("buffer_after_minutes"))
        val mcpId = added.first.getString("id")
        assertTrue(tool("edit_task", JSONObject("""{"id":"$mcpId","title":"y","colour":"puce"}""")).second)
        val cleared = tool("edit_task", JSONObject("""{"id":"$mcpId","notes":""}""")).first
        assertEquals("x", cleared.getString("title"))
        assertFalse(cleared.has("notes"))
    }

    @Test
    fun `ASAP is listed before work short of time`() {
        // Made before the server's fixed "now", so neither is still upcoming.
        clock -= 60_000
        val shared = store("mcp")
        shared.add("Short", 1200, "2027-01-04 10:00")
        shared.add("Now", 30, priority = 2)
        val line = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"list_tasks","arguments":{}}}"""
        val text = JSONObject(server.handle(line)!!).getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")
        val titles = JSONObject(text).getJSONArray("tasks")
        assertEquals(listOf("Now", "Short"), (0 until titles.length()).map { titles.getJSONObject(it).getString("title") })
    }

    @Test
    fun `a timer of zero minutes is thrown away`() {
        val desk = store("desk")
        val task = desk.add("Mine", 30)
        desk.startTimer(task.id)
        clock += 3 * 3_600_000
        desk.stopTimer(task.id, minutes = 0)
        assertEquals(0L, desk.list().tasks.single().spentDurationMillis)
        assertTrue(desk.timers().isEmpty())
    }

    @Test
    fun `taking a repeat off or counting it from done ends auto-ignore`() {
        val desk = store("desk")
        fun made() = desk.add("Stretch", 30, "2027-01-04 10:00",
            extras = TaskExtras(repeat = """{"every":1,"unit":"day"}""", dropIfMissed = true)).id
        assertFalse(desk.edit(made(), extras = TaskExtras(repeat = "")).dropIfMissed)
        val habit = Recurrence(1, Recurrence.Unit.DAY, afterDone = true).toJson()
        assertFalse(desk.edit(made(), extras = TaskExtras(repeat = habit)).dropIfMissed)
        // Said outright, it stays on.
        assertTrue(desk.edit(made(), extras = TaskExtras(repeat = habit, dropIfMissed = true)).dropIfMissed)
    }

    @Test
    fun `changing a repeat's interval in a short month keeps the 31st`() {
        val desk = store("desk")
        val id = desk.add("Rent", 30, "2027-02-28 17:00", extras = TaskExtras(repeat = """{"every":1,"unit":"month"}""")).id
        desk.edit(id, extras = TaskExtras(repeat = """{"every":1,"unit":"month","day":31}"""))
        desk.edit(id, extras = TaskExtras(repeat = """{"every":2,"unit":"month","day":31}"""))
        assertEquals(31, Recurrence.parse(desk.list().tasks.single().recurrenceJson)!!.dayOfMonth)
    }

    @Test
    fun `a timer running on a repeat the phone rolled past is not lost`() {
        val desk = store("desk")
        val task = desk.add("Stretch", 30, "2027-01-04 10:00",
            extras = TaskExtras(repeat = """{"every":1,"unit":"day"}""", dropIfMissed = true))
        desk.startTimer(task.id)
        // The phone, which saw none of this, moves on to the next one.
        val log = TaskSyncState.load(File(root, "desk/tasks-state.jsonl")).log
        val before = materialize(log)
        val later = task.deadlineEpochMillis!! + 1
        val roll = changes(log, before, listOf(nextInstance(before.single(), later, ZoneId.of("UTC"))!!), "phone", later)
        val cloud = TaskSyncState.load(File(root, "desk/tasks-state.jsonl")).merge(roll)
        cloud.save(File(root, "desk/tasks-state.jsonl"))
        clock += 3_600_000
        desk.stopTimer(task.id)

        val back = desk.list().tasks.single { it.id == task.id }
        assertTrue(back.spentDurationMillis >= 3_600_000)
    }
}
