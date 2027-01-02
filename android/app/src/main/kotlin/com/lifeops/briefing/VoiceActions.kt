package com.lifeops.briefing

import com.lifeops.briefing.tasks.openPartsQuestion
import com.lifeops.briefing.tags.allTags
import com.lifeops.briefing.tags.matchTags
import com.lifeops.briefing.data.tasteSettings
import com.lifeops.briefing.ai.pressedTasks
import com.lifeops.briefing.data.ownedFits
import android.content.Context
import com.lifeops.briefing.sync.AskState
import com.lifeops.briefing.availability.NotAvailableException
import com.lifeops.briefing.data.LifeOpsDatabase
import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.data.OwnedTaskRepository
import com.lifeops.briefing.data.Recurrence
import com.lifeops.briefing.data.toPast
import com.lifeops.briefing.scheduling.howShort
import com.lifeops.briefing.routines.RoutineLog
import com.lifeops.briefing.routines.RoutineView
import com.lifeops.briefing.rules.RoutineRules
import com.lifeops.briefing.data.TaskOptions
import com.lifeops.briefing.tasks.QuickAdd
import com.lifeops.briefing.tasks.RoutineSettings
import com.lifeops.briefing.tasks.wholesIn
import com.lifeops.briefing.tasks.supersededRemoteIds
import com.lifeops.briefing.ui.savedRule
import com.lifeops.briefing.voice.VoiceCommand
import com.lifeops.briefing.voice.matchTitle
import com.lifeops.briefing.voice.parseVoice
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** What to show for one command. A choice is carried out only when it is tapped. */
internal data class VoiceReply(
    val text: String,
    val canUndo: Boolean = false,
    val choices: List<VoiceChoice> = emptyList(),
    /** Offer the add form. */
    val addForm: Boolean = false,
    /** The task just added. */
    val taskId: String? = null,
)

internal class VoiceChoice(val label: String, val run: suspend () -> VoiceReply)

/** How long a spoken change can still be taken back by saying so. */
private const val UNDO_MILLIS = 10 * 60_000L
private val DEADLINE = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)

/**
 * Carries out spoken and typed commands on what this phone keeps, through the same
 * rules as the screens. FlowSavvy and YNAB are never written here.
 */
internal class VoiceActions(
    private val context: Context,
    private val db: LifeOpsDatabase = LifeOpsDatabase.getInstance(context),
    /** Widgets, reminders and the next tick. */
    private val changed: suspend () -> Unit = { localTasksChanged(context) },
    private val clock: () -> Long = System::currentTimeMillis,
    /** Asks the computer for steps; returns why not, or null once asked. */
    private val askSteps: suspend (String) -> String? = { task -> askComputer(context, task) },
) {
    private val repository = OwnedTaskRepository(db)
    private fun prefs() = context.getSharedPreferences("voice", Context.MODE_PRIVATE)

    private fun now(): LocalDateTime =
        LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(clock()), ZoneId.systemDefault())

    suspend fun handle(said: String): VoiceReply = try {
        val wholes = wholesIn(db.ownedTaskDao().getAll().map { it.toSync() })
        when (val command = parseVoice(said, now(), wholes)) {
            is VoiceCommand.Add -> add(command.task).let { added ->
                if (!command.breakDown) added
                else added.copy(text = added.text + "\n" + requested(added.taskId!!))
            }
            is VoiceCommand.AddEvent -> noEvent(command.name)
            is VoiceCommand.BreakDown -> breakDown(command.name)
            is VoiceCommand.Done -> done(command.name)
            is VoiceCommand.Skip -> skip(command.name)
            is VoiceCommand.Start -> start(command.name)
            is VoiceCommand.Stop -> stop(command.name)
            VoiceCommand.Undo -> undo()
            VoiceCommand.Now -> matters()
            is VoiceCommand.Unknown -> unknown(command.said)
        }
    } catch (e: NotAvailableException) {
        VoiceReply(e.message.orEmpty())
    }

    private fun unknown(said: String): VoiceReply = when {
        said.isEmpty() -> VoiceReply("Didn't catch that")
        said.lowercase().removeSuffix(".") in listOf("add", "add task", "add a task", "new task") ->
            VoiceReply("Add what?", addForm = true)
        // Anything else is most likely a task, so the button to add it is the whole reply.
        else -> said.removeSuffix(".").let { name ->
            VoiceReply("", choices = listOf(VoiceChoice("Add $name") { handle("add task $name") }))
        }
    }

    /** Says so rather than saving an event as a task; the add form can make one. */
    private fun noEvent(name: String) = VoiceReply(
        "Can't add events here. Use the add form and switch to Event.",
        choices = if (name.isEmpty()) emptyList()
        else listOf(VoiceChoice("Add $name as a task") { handle("add task $name") }),
        addForm = true,
    )

    private suspend fun add(task: QuickAdd): VoiceReply {
        val past = db.ownedTaskDao().getAll().map { it.toPast() }
        // The same choices the add form makes for what was left out.
        val kind = suggestKind(task.title, past)?.kind.orEmpty()
        val minutes = task.minutes ?: (suggestDuration(task.title, kind, past).millis / 60_000)
        val zone = ZoneId.systemDefault()
        val rule = task.repeat?.let { Recurrence.parse(it.toJson(task.deadline)) }
        val created = repository.create(
            task.title, minutes * 60_000, clock(), task.deadline?.atZone(zone)?.toInstant()?.toEpochMilli(),
            task.priority ?: 0, savedRule(rule, task.deadline, null, zone), kind, task.minutes == null,
            if (task.startAt == null && task.tags.isEmpty()) null else TaskOptions(
                availableFrom = task.startAt?.atZone(zone)?.toInstant()?.toEpochMilli(),
                tags = matchTags(task.tags, allTags(db.tasteSettings(), db.ownedTaskDao().getAll().flatMap { it.toSync().tags })
                    .map { it.name }),
            ),
        )
        task.partOf?.let { repository.addPart(it, created.id) }
        journal(JSONObject().put("type", "add").put("id", created.id).put("label", created.title))
        prefs().edit().putString("added", created.id).putLong("addedAt", clock()).commit()
        changed()
        val read = task.copy(minutes = minutes).summary()
        return VoiceReply("Added: ${created.title} · $read", canUndo = true, taskId = created.id)
    }

    private suspend fun requested(task: String): String = askSteps(task) ?: "Asked the computer for steps"

    private suspend fun breakDown(name: String?): VoiceReply {
        if (name == null) {
            val last = prefs().getString("added", null)
                ?.takeIf { clock() - prefs().getLong("addedAt", 0) <= UNDO_MILLIS && repository.exists(it) }
                ?: return VoiceReply("Break down what?")
            return VoiceReply(requested(last))
        }
        return pick(name, openTasks().map { Target.Task(it) }) { target ->
            val task = (target as Target.Task).task
            VoiceReply("${task.title}: ${requested(task.id)}")
        }
    }

    /** Open tasks to name; a switched-off routine's is not one. */
    private suspend fun openTasks(): List<OwnedTaskEntity> = db.ownedTaskDao().getAll()
        .filter { !it.completed && RoutineSettings.parse(it.routineJson)?.off != true }

    private suspend fun routines(): List<RoutineView> = RoutineRules.loadRuled(context, db, now()).first

    private sealed interface Target {
        val title: String
        val detail: String

        class Task(val task: OwnedTaskEntity) : Target {
            override val title get() = task.title
            override val detail
                get() = task.deadlineEpochMillis?.let {
                    "Due " + DEADLINE.format(java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
                } ?: "Task"
        }

        class Routine(val view: RoutineView) : Target {
            override val title get() = view.routine.title
            override val detail get() = "Routine"
        }

        /** FlowSavvy's own, which only a tap in the app may finish. */
        class Remote(override val title: String) : Target {
            override val detail get() = "FlowSavvy"
        }
    }

    /** One match is carried out, several are asked about, none does nothing. */
    private suspend fun pick(name: String, targets: List<Target>, act: suspend (Target) -> VoiceReply): VoiceReply {
        val found = matchTitle(name, targets) { it.title }
        return when (found.size) {
            0 -> VoiceReply("No match: $name")
            1 -> act(found[0])
            else -> VoiceReply(
                "Which one?",
                choices = found.take(6).map { target -> VoiceChoice("${target.title} · ${target.detail}") { act(target) } },
            )
        }
    }

    private suspend fun remoteTasks(owned: List<OwnedTaskEntity>): List<Target> {
        // A task copied from FlowSavvy is the copy, open or done.
        val here = owned.map { it.id }.toSet() + supersededRemoteIds(owned.map { it.toSync() })
        return TodayRepository.load(context).nextTasks.tasks
            .filter { it.id !in here }.map { Target.Remote(it.title) }
    }

    private suspend fun done(name: String): VoiceReply {
        val all = db.ownedTaskDao().getAll()
        // A routine's task is answered as the routine, which keeps to its window.
        val targets = all.filter { !it.completed && it.routineJson == null }.map { Target.Task(it) } +
            routines().map { Target.Routine(it) } + remoteTasks(all)
        return pick(name, targets) { target ->
            when (target) {
                is Target.Task -> finish(target.task)
                is Target.Routine -> answer(target.view, skipped = false)
                is Target.Remote -> VoiceReply("FlowSavvy task. Tick it in LifeOps.")
            }
        }
    }

    private suspend fun finish(task: OwnedTaskEntity): VoiceReply {
        if (db.ownedTaskDao().getById(task.id)?.completed != false) return VoiceReply("${task.title} is already done")
        openPartsQuestion(listOf(task.id), db.ownedTaskDao().getAll().map { it.toSync() })?.let {
            return VoiceReply("${task.title} has open parts. Finish it in LifeOps.")
        }
        val at = clock()
        val timing = TaskTimers.all(context).containsKey(task.id)
        TaskCompletion.set(context, db, task.id, true)
        journal(
            JSONObject().put("type", "done").put("id", task.id).put("label", task.title)
                .put("stopped", JSONArray(if (timing) listOf(task.id) else emptyList<String>())).put("stoppedAt", at),
        )
        changed()
        return VoiceReply("Done: ${task.title}", canUndo = true)
    }

    private suspend fun skip(name: String): VoiceReply {
        val targets = routines().map { Target.Routine(it) } +
            openTasks().filter { it.routineJson == null }.map { Target.Task(it) }
        return pick(name, targets) { target ->
            if (target is Target.Routine) answer(target.view, skipped = true)
            else VoiceReply("Only routines can be skipped")
        }
    }

    /** A routine done or skipped, as a swipe on Today does it. */
    private suspend fun answer(view: RoutineView, skipped: Boolean): VoiceReply {
        val id = view.routine.id
        val title = view.routine.title
        if (!skipped && view.alreadyDone()) return VoiceReply("$title is already done")
        val event = RoutineLog.record(db, id, skipped, clock(), view.gate)
        // Done already beats a skip, so there is nothing to record.
        if (skipped && routines().none { it.routine.id == id && it.loggedSkip }) {
            RoutineLog.undo(db, id, event)
            return VoiceReply("$title is already done")
        }
        journal(JSONObject().put("type", "routine").put("id", id).put("event", event).put("label", title))
        changed()
        return VoiceReply(if (skipped) "Skipped: $title" else "Done: $title", canUndo = true)
    }

    private suspend fun start(name: String): VoiceReply =
        pick(name, openTasks().map { Target.Task(it) }) { target ->
            val task = (target as Target.Task).task
            val before = TaskTimers.all(context)
            if (task.id in before) return@pick VoiceReply("Already timing ${task.title}")
            val at = clock()
            TaskTimers.start(context, task.id, at)
            // A Pomodoro block ends any other, which stops that timer.
            Pomodoro.started(context, repository, task.id, at)
            val stopped = before.keys - TaskTimers.all(context).keys
            journal(
                JSONObject().put("type", "start").put("id", task.id).put("label", task.title)
                    .put("stopped", JSONArray(stopped.toList())).put("stoppedAt", at),
            )
            TimerNotice.sync(context, db.ownedTaskDao())
            changed()
            VoiceReply("Timing: ${task.title}", canUndo = true)
        }

    private suspend fun stop(name: String?): VoiceReply {
        val running = TaskTimers.all(context).keys.mapNotNull { db.ownedTaskDao().getById(it) }.map { Target.Task(it) }
        if (running.isEmpty()) return VoiceReply("No timer running")
        val act: suspend (Target) -> VoiceReply = { target ->
            val task = (target as Target.Task).task
            val at = clock()
            TaskTimers.stop(context, repository, task.id, at)
            Pomodoro.stopped(context, task.id)
            journal(
                JSONObject().put("type", "stop").put("id", task.id).put("label", task.title)
                    .put("stopped", JSONArray(listOf(task.id))).put("stoppedAt", at),
            )
            TimerNotice.sync(context, db.ownedTaskDao())
            changed()
            VoiceReply("Stopped: ${task.title}", canUndo = true)
        }
        if (name != null) return pick(name, running, act)
        return if (running.size == 1) act(running[0]) else VoiceReply(
            "Which one?", choices = running.map { target -> VoiceChoice(target.title) { act(target) } },
        )
    }

    private fun journal(entry: JSONObject) {
        prefs().edit().putString("last", entry.put("at", clock()).toString()).commit()
    }

    /**
     * Takes back the last change made here, once. A stopped session stays logged, and
     * its timer starts again from where it stopped, so no time is lost or counted twice.
     */
    suspend fun undo(): VoiceReply {
        val entry = try {
            prefs().getString("last", null)?.let(::JSONObject)
        } catch (e: JSONException) {
            null
        }
        if (entry == null || clock() - entry.optLong("at") > UNDO_MILLIS) return VoiceReply("Nothing to undo")
        prefs().edit().remove("last").commit()
        val id = entry.getString("id")
        when (entry.getString("type")) {
            "add" -> {
                TaskTimers.discard(context, id)
                Pomodoro.stopped(context, id)
                repository.delete(id)
            }
            "done" -> if (repository.exists(id)) TaskCompletion.set(context, db, id, false)
            "routine" -> RoutineLog.undo(db, id, entry.getLong("event"))
            "start" -> {
                TaskTimers.discard(context, id)
                Pomodoro.stopped(context, id)
            }
        }
        val stopped = entry.optJSONArray("stopped")
        for (i in 0 until (stopped?.length() ?: 0)) {
            val task = stopped!!.getString(i)
            if (repository.exists(task)) TaskTimers.start(context, task, entry.getLong("stoppedAt"))
        }
        TimerNotice.sync(context, db.ownedTaskDao())
        changed()
        return VoiceReply("Undone: ${entry.getString("label")}")
    }

    /** What Today puts first: the current call, the running timer, the next tasks and due routines. */
    suspend fun matters(): VoiceReply {
        val owned = db.ownedTaskDao().getAll()
        val board = TodayRepository.load(context).nextTasks
        val tasks = withLocalTasks(board, owned, planningHours(context), clock(), busy = upcomingBusy(context)).tasks
        val fits = ownedFits(owned, planningHours(context), java.time.Instant.ofEpochMilli(clock()),
            ZoneId.systemDefault(), busy = upcomingBusy(context))
        val call = PhoneAsks.update(context).value
            ?.takeIf { it.current(pressedTasks(owned.map { task -> task.toSync() }, fits), clock()) }?.text
        val byId = owned.associateBy { it.id }
        /* Its title, then when it is due and by how much it does not fit. */
        fun line(id: String, title: String) = listOfNotNull(
            title,
            byId[id]?.deadlineEpochMillis?.let {
                "Due " + DEADLINE.format(java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))
            },
            fits[id]?.takeIf { it.short && !it.ignored }?.let { if (it.overdue) "Overdue" else it.howShort() },
        ).joinToString(" · ")
        val timing = TaskTimers.all(context).keys.mapNotNull { id -> owned.firstOrNull { it.id == id }?.title }
        val due = routines().filter {
            it.isOpen(now()) && !it.skipped && it.status.due && now().toLocalDate() !in it.doneDays
        }
        // A due routine is listed as due, not as a task too.
        val dueIds = due.map { it.routine.id }.toSet()
        val lines = listOfNotNull(call) + timing.map { "Timing: $it" } +
            tasks.filterNot { RoutineSettings.parse(byId[it.id]?.routineJson)?.id in dueIds }.take(3)
                .mapIndexed { i, task -> "${i + 1}. ${line(task.id, task.title)}" } +
            due.take(3).map { "Due: ${it.routine.title}" }
        return VoiceReply(lines.joinToString("\n").ifEmpty { "Nothing waiting" })
    }
}

private suspend fun askComputer(context: Context, task: String): String? {
    if (!PhoneCloud.isOn(context)) return "Turn on sync to break down"
    PhoneAsks.send(context, task, breakdown = true)
    val status = PhoneAsks.all(context).value?.lastOrNull { it.ask.task == task }?.status
    return status?.takeIf { it.state == AskState.FAILED }?.text
}
