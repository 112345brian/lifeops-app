package com.lifeops.desktop

import com.lifeops.briefing.ai.assessmentOf
import com.lifeops.briefing.ai.wholeOf
import com.lifeops.briefing.ai.withAssessment
import com.lifeops.briefing.ai.splitAssessments
import com.lifeops.briefing.ai.breakdownAssessment
import com.lifeops.briefing.attach.sha256Hex
import com.lifeops.briefing.ai.Person
import com.lifeops.briefing.scheduling.inTaskOrder
import com.lifeops.briefing.ai.competingTasks
import com.lifeops.briefing.ai.summaryLine
import com.lifeops.briefing.attach.parseEstimate
import com.lifeops.briefing.attach.TOTAL
import com.lifeops.briefing.ai.SUGGESTION_FILE_NAME
import com.lifeops.briefing.data.NextTask
import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.attach.parseProposal
import com.lifeops.briefing.attach.signature
import com.lifeops.briefing.isDone
import com.lifeops.briefing.items
import com.lifeops.briefing.scheduling.CalendarEvent
import com.lifeops.briefing.sync.Ask
import com.lifeops.briefing.sync.AskState
import com.lifeops.briefing.sync.AskStatus
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.scheduling.including
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/** watcher.json in the assistant's folder. Both switches are off unless the file says otherwise. */
data class WatcherConfig(
    val enabled: Boolean = false,
    /** Whether Claude may be asked; without it only the arithmetic runs. */
    val judge: Boolean = false,
    /** How often tasks, the calendar and requests are looked at. Each look is two reads. */
    val pollSeconds: Int = 30,
    /** A question waits this long, so that changes arriving together make one call. */
    val batchMinutes: Int = 10,
    val maxCallsPerDay: Int = 4,
    val model: String = "",
    /** Calls a day for the user's own requests, apart from [maxCallsPerDay]. */
    val maxManualPerDay: Int = 10,
    /** The only folders an unattended run may take a worksheet from; none unless listed. */
    val worksheetFolders: List<String> = emptyList(),
    /** How often the money figures are read through Claude, when [judge] is on; 0 never. */
    val moneyHours: Int = 4,
) {
    companion object {
        /** Anything unreadable is off. */
        fun load(file: File): WatcherConfig {
            if (!file.isFile) return WatcherConfig()
            return try {
                val o = JSONObject(file.readText().removePrefix("\uFEFF"))
                val d = WatcherConfig()
                WatcherConfig(
                    enabled = o.optBoolean("enabled", false),
                    judge = o.optBoolean("judge", false),
                    pollSeconds = o.optInt("pollSeconds", d.pollSeconds).coerceIn(15, 24 * 3600),
                    batchMinutes = o.optInt("batchMinutes", d.batchMinutes).coerceIn(0, 24 * 60),
                    maxCallsPerDay = o.optInt("maxCallsPerDay", d.maxCallsPerDay).coerceIn(0, 48),
                    model = o.optString("model"),
                    maxManualPerDay = o.optInt("maxManualPerDay", d.maxManualPerDay).coerceIn(0, 48),
                    worksheetFolders = o.optJSONArray("worksheetFolders")?.let { a -> (0 until a.length()).map(a::optString) }
                        .orEmpty(),
                    moneyHours = o.optInt("moneyHours", d.moneyHours).coerceIn(0, 7 * 24),
                )
            } catch (e: JSONException) {
                WatcherConfig()
            }
        }

        fun defaultFile(): File {
            val dir = System.getenv("LIFEOPS_ASSISTANT_DIR")?.let(::File)
                ?: File(System.getenv("LOCALAPPDATA") ?: System.getProperty("user.home"), "LifeOps/assistant")
            return File(dir, "watcher.json")
        }
    }
}

sealed interface Reply {
    data class Answered(val text: String) : Reply
    /** A call was made and gave nothing usable. It counts, and is not repeated. */
    data class Failed(val reason: String) : Reply
    /** No call was made; the questions wait. */
    data class NotStarted(val reason: String) : Reply
}

fun interface Judge {
    fun ask(message: String, grant: Grant): Reply
}

/** Runs assistant/Invoke-Judgment.ps1, which puts the message into today's session. */
class ScriptJudge(
    private val script: File,
    private val workDir: File,
    private val model: String = "",
    private val shell: String = "pwsh",
    private val timeoutSeconds: Long = 420,
    /** Reading several files takes longer. */
    private val breakdownTimeoutSeconds: Long = 720,
) : Judge {
    override fun ask(message: String, grant: Grant): Reply {
        if (!script.isFile) return Reply.NotStarted("Restart the watcher from your LifeOps folder.")
        workDir.mkdirs()
        val input = File(workDir, "judgment-message.txt")
        val output = File(workDir, "judgment-reply.txt")
        input.writeText(message)
        output.delete()
        val command = mutableListOf(
            shell, "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-File", script.absolutePath,
            "-MessageFile", input.absolutePath,
        )
        if (model.isNotBlank()) command += listOf("-Model", model)
        if (!grant.none) {
            val file = File(workDir, "judgment-grant.json").apply { writeText(grant.toJson()) }
            command += listOf("-GrantFile", file.absolutePath)
        }
        val process = try {
            ProcessBuilder(command).redirectOutput(output)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start()
        } catch (e: IOException) {
            return Reply.NotStarted("Install PowerShell 7 on the computer.")
        }
        if (!process.waitFor(if (grant.breakdown == null) timeoutSeconds else breakdownTimeoutSeconds, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            return Reply.Failed("Took too long. Ask again.")
        }
        return parseReply(if (output.isFile) output.readText() else "")
    }
}

/** The script's last line is {"status": "answered" | "failed" | "notstarted", ...}. */
fun parseReply(output: String): Reply {
    val line = output.lineSequence().map { it.trim() }.lastOrNull { it.startsWith("{") }
    val json = try {
        line?.let { JSONTokener(it).nextValue() as? JSONObject }
    } catch (e: JSONException) {
        null
    } ?: return Reply.Failed(NO_ANSWER)
    val text = json.optString("text").trim()
    return when (json.optString("status")) {
        "answered" -> if (text.isEmpty()) Reply.Failed(NO_ANSWER) else Reply.Answered(text)
        "notstarted" -> Reply.NotStarted(json.optString("reason"))
        else -> Reply.Failed(json.optString("reason"))
    }
}

/** A request the computer sees later than this is refused rather than answered out of date. */
private const val ASK_EXPIRES_MS = 60 * 60_000L
/** Older ones are history, not even worth refusing. */
internal const val ASK_KEPT_MS = 24 * 60 * 60_000L
/** How far ahead of this computer's clock the phone's may be. */
private const val ASK_AHEAD_MS = 10 * 60_000L
private const val MAX_ASKED_TASKS = 30
/** Attachments must have stayed as they are this long before a proposal is redone. */
private const val RERUN_SETTLE_MS = 2 * 60_000L

private const val NO_ANSWER = "No answer. Ask again."

private const val MAX_SUGGESTION = 1500
private const val NOTHING_COMPETES = "Nothing competes"

/** Shared with the phone and with Refresh. */
typealias Suggestion = com.lifeops.briefing.ai.Suggestion

/** What one poll did, for the log and for tests. */
data class Poll(val evaluation: Evaluation?, val asked: Reply? = null, val problem: String? = null)

class Watcher(
    private val stateDir: File,
    private val store: TaskStore,
    private val sync: () -> String?,
    private val snapshot: () -> PhoneSnapshot?,
    private val hours: () -> WorkHours,
    private val config: () -> WatcherConfig,
    private val judge: Judge,
    /** Sends a new suggestion towards the phone. */
    private val publish: () -> String? = { null },
    private val hooks: (List<SyncTask>) -> JudgmentHooks = { TaskHooks(it, config().worksheetFolders) },
    private val now: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val stateFile = File(stateDir, "watch-state.json")
    private val attachments = AttachmentStore(stateDir) { now().toEpochMilli() }

    fun poll(): Poll {
        val config = config()
        val problem = sync()
        var previous = WatchState.load(stateFile)
        // A first look taken while offline would later read everything as new.
        if (!previous.initialized && problem != null) return Poll(null, problem = problem)
        val list = store.list()
        list.problem?.let { return Poll(null, problem = it) }
        val phone = snapshot()
        val at = now()
        val until = (phone?.let { Instant.ofEpochMilli(it.exportedAtEpochMillis) } ?: at)
            .atZone(zone).toLocalDate().plusDays(14).atStartOfDay(zone).toInstant().toEpochMilli()
        val calendar = phone?.calendar.orEmpty()
        val hours = hours().including(list.hourSets)
        val hooks = hooks(list.tasks)
        val evaluation = evaluate(previous, list.tasks, calendar, until, hours, at, zone, hooks,
            later = phone?.later.orEmpty())
        var state = evaluation.state
        state.save(stateFile)
        writeAtomically(File(stateDir, "plan.json"), planJson(evaluation, at, zone))

        attachments.prune(list.tasks.mapTo(mutableSetOf()) { it.id })
        if (config.judge && state.manualCalls < config.maxManualPerDay) redoChanged(list.tasks, at)

        // The user's own request comes first, without waiting for a batch.
        handleAsk(config, evaluation, list.tasks, calendar, hours, hooks, at, phone?.nextTasks?.tasks.orEmpty(),
            desktopPerson(list.stored, phone))?.let {
            return Poll(evaluation, it.first, it.second ?: problem)
        }

        val due = state.pending.any { at.toEpochMilli() - it.since >= config.batchMinutes * 60_000L }
        if (!config.judge || !due || state.calls >= config.maxCallsPerDay) return Poll(evaluation, problem = problem)
        val sent = nextBatch(state.pending)
        val grant = grantFor(sent, list.tasks, hooks)
        val message = judgmentMessage(sent, list.tasks, calendar, evaluation.fits, hours, at, zone, hooks, grant = grant,
            scheduled = phone?.nextTasks?.tasks.orEmpty(), person = desktopPerson(list.stored, phone))
        val waiting = state
        // Recorded before the call, so a crash in the middle cannot ask twice.
        state = state.copy(
            pending = state.pending - sent.toSet(),
            fired = state.fired + sent.map { it.key },
            calls = state.calls + 1,
        )
        state.save(stateFile)
        val rated = ratedSheets(grant, list.tasks)
        val reply = judge.ask(message, grant)
        when (reply) {
            is Reply.NotStarted -> waiting.save(stateFile)
            is Reply.Failed -> record(at, sent, "failed", reply.reason)
            is Reply.Answered -> {
                val text = keepAssessments(reply.text, sent, list.tasks, rated).take(MAX_SUGGESTION)
                record(at, sent, "answered", text)
                suggest(at, text, sent, list.tasks, calendar, evaluation)
                return Poll(evaluation, reply, publish() ?: problem)
            }
        }
        return Poll(evaluation, reply, problem)
    }

    /** The worksheet a run is given, as it was before: task to its file's hash and items. */
    private fun ratedSheets(grant: Grant, tasks: List<SyncTask>): Map<String, Pair<String, String>> {
        val id = grant.rate.singleOrNull() ?: return emptyMap()
        val task = tasks.find { it.id == id } ?: return emptyMap()
        val file = grant.sheet ?: return emptyMap()
        return mapOf(id to (sha(file) to task.itemsJson))
    }

    /**
     * Keeps each "ASSESSMENT" section of [reply] on its task's whole and returns the
     * rest. A worksheet counts as covered only where the run also rated its items.
     */
    private fun keepAssessments(
        reply: String, about: List<Trigger>, tasks: List<SyncTask>, sheets: Map<String, Pair<String, String>>,
    ): String {
        val (rest, found) = splitAssessments(reply)
        if (found.isEmpty()) return rest
        val handle = handles(about, tasks)
        val now = store.list().tasks
        assessed(about).forEach { id ->
            val said = found[handle[id]] ?: return@forEach
            val task = now.find { it.id == id } ?: return@forEach
            val read = sheets[id]?.takeIf { it.second != task.itemsJson }?.let { SHEET to it.first }
            // A worksheet sent but not rated is no longer covered, whatever was held for it.
            keep(task, now, said) { held -> if (id !in sheets) held else if (read == null) held - SHEET else held + read }
        }
        return rest
    }

    /** Stores [text] on the whole [task] belongs to, adding to what the one in use covers. */
    private fun keep(
        task: SyncTask, tasks: List<SyncTask>, text: String, seen: (Map<String, String>) -> Map<String, String>,
    ) {
        val covered = seen(assessmentOf(task, tasks)?.seen.orEmpty())
        // The task may have gone while Claude was busy.
        runCatching { store.update(wholeOf(task, tasks).id) { it.withAssessment(text, covered) } }
            .onFailure { log(stateDir, "Assessment not kept: ${it.message}") }
    }

    /** Keeps the line in [reply], or a blank one that shows nothing; returns the line. */
    private fun suggest(
        at: Instant, reply: String, about: List<Trigger>, all: List<SyncTask>, calendar: List<CalendarEvent>,
        evaluation: Evaluation,
    ): String? {
        val pressed = competingTasks(all, calendar, evaluation.fits, at, zone)
        val line = summaryLine(reply).takeIf { pressed.isNotEmpty() }
        // It goes when a task it is about stops being pressed, so only pressed ones are named.
        val named = about.map { it.taskId }.distinct()
        val tasks = if (about.any { it.taskId.isBlank() }) pressed
        else named.filter { it in pressed }.ifEmpty { pressed.ifEmpty { named } }
        writeAtomically(
            File(stateDir, SUGGESTION_FILE_NAME),
            Suggestion(UUID.randomUUID().toString(), at.toEpochMilli(), line.orEmpty(), tasks).toJson(),
        )
        return line
    }

    /**
     * The oldest request nothing has come of yet. Asking again is the point, so
     * nothing is deduplicated but the request itself. Null when there is none;
     * otherwise what was asked of Claude, if anything, and any problem sending.
     */
    private fun handleAsk(
        config: WatcherConfig, evaluation: Evaluation, tasks: List<SyncTask>, calendar: List<CalendarEvent>,
        hours: WorkHours, hooks: JudgmentHooks, at: Instant, scheduled: List<NextTask>, person: Person,
    ): Pair<Reply?, String?>? {
        val now = at.toEpochMilli()
        var statuses = loadStatuses(stateDir)
        // A call cut off by a crash or shutdown is not repeated.
        statuses.filter { it.state == AskState.WORKING }.forEach {
            saveStatus(stateDir, it.copy(state = AskState.FAILED, text = "Interrupted. Ask again."))
        }
        statuses = loadStatuses(stateDir).associateBy { it.id }.values.toList()
        val done = statuses.filter { it.state != AskState.WAITING }.mapTo(mutableSetOf()) { it.id }
        val asked = readAsks(stateDir).filter { it.id !in done && now - it.at < ASK_KEPT_MS }.sortedBy { it.at }
        // A breakdown waits for its files without holding up other requests.
        val (early, ready) = asked.partition { it.breakdown && it.task != null && attachments.pending(it.task!!) }
        var told: String? = null
        early.filter { waiting -> statuses.none { it.id == waiting.id } }.forEach {
            saveStatus(stateDir, AskStatus(it.id, AskState.WAITING, now, "for the files", it.task))
            told = publish()
        }
        val ask = ready.firstOrNull() ?: return told?.let { null to it }
        val before = statuses.find { it.id == ask.id }

        fun set(state: AskState, text: String): String? {
            saveStatus(stateDir, AskStatus(ask.id, state, now, text, ask.task))
            return publish()
        }
        fun refuse(why: String) = null to set(AskState.FAILED, why)

        // One dated ahead would never expire.
        if (ask.at - now > ASK_AHEAD_MS) return refuse("Check the date on your phone, then ask again.")
        // Steps are not out of date after an hour the way an answer about the day is.
        if (now - ask.at > if (ask.breakdown) ASK_KEPT_MS else ASK_EXPIRES_MS) return refuse("Too old by the time the computer saw it. Ask again.")
        if (!config.judge) return refuse("Claude is turned off: set \"judge\": true in watcher.json.")
        val state = WatchState.load(stateFile)
        if (state.manualCalls >= config.maxManualPerDay) return refuse("Daily limit of ${config.maxManualPerDay} reached. Try tomorrow.")
        val open = tasks.filter { it.remainingDurationMillis > 0 }
        val task = ask.task?.let { id -> open.find { it.id == id } ?: return refuse("That task is done or gone.") }
        if (ask.breakdown) {
            if (task == null) return refuse("No task named. Ask from a task.")
            return breakDown(ask, task, tasks, state, before, at, person, hours)
        }

        if (task == null && competingTasks(tasks, calendar, evaluation.fits, at, zone).isEmpty()) {
            suggest(at, "", listOf(Trigger(TriggerKind.ASKED, "ask:${ask.id}", "", ask.at)), tasks, calendar, evaluation)
            return null to set(AskState.ANSWERED, NOTHING_COMPETES)
        }

        val others = if (task != null) emptyList()
        else inTaskOrder(open, hours.sets.prefer).take(MAX_ASKED_TASKS).map { it.id }
        val worksheet = task?.takeIf { t -> t.shape != null && items(t).any { !isDone(it, t) } }?.let(hooks::worksheet)
        // Read again only when it changed, or has items nothing has judged yet.
        val covered = worksheet != null && hooks.unratedItems(task) == 0 &&
            assessmentOf(task, tasks)?.covers(SHEET, sha(worksheet)) == true
        val sheet = worksheet?.takeUnless { covered }
        val grant = when {
            sheet != null -> Grant(rate = listOf(task.id), sheet = sheet)
            else -> Grant(estimate = (task?.let(::listOf) ?: open.filter { it.id in others })
                .filter { it.shape == null && it.estimateGuessed }.map { it.id }.filter(::safeId))
        }
        val trigger = Trigger(TriggerKind.ASKED, "ask:${ask.id}", task?.id.orEmpty(), ask.at, others)
        val message = judgmentMessage(listOf(trigger), tasks, calendar, evaluation.fits, hours, at, zone, hooks, grant = grant,
            scheduled = scheduled, person = person, coveredSheets = if (covered) setOf(task!!.id) else emptySet())

        state.copy(manualCalls = state.manualCalls + 1).save(stateFile)
        set(AskState.WORKING, "")
        val rated = ratedSheets(grant, tasks)
        val reply = judge.ask(message, grant)
        return reply to when (reply) {
            is Reply.NotStarted -> {
                state.save(stateFile)
                saveStatus(stateDir, AskStatus(ask.id, AskState.WAITING, now, reply.reason, ask.task))
                // The same reason again every poll is not news.
                if (before?.text == reply.reason) null else publish()
            }
            is Reply.Failed -> {
                record(at, listOf(trigger), "failed", reply.reason)
                set(AskState.FAILED, reply.reason.ifBlank { NO_ANSWER })
            }
            is Reply.Answered -> {
                val text = keepAssessments(reply.text, listOf(trigger), tasks, rated).take(MAX_SUGGESTION)
                record(at, listOf(trigger), "answered", text)
                val line = suggest(at, text, listOf(trigger), tasks, calendar, evaluation)
                set(AskState.ANSWERED, line ?: NOTHING_COMPETES)
            }
        }
    }

    /** A proposal made from other attachments than there are now is asked for again. */
    private fun redoChanged(tasks: List<SyncTask>, at: Instant) {
        val millis = at.toEpochMilli()
        val statuses = loadStatuses(stateDir).associateBy { it.id }
        val open = tasks.filter { it.remainingDurationMillis > 0 }.mapTo(mutableSetOf()) { it.id }
        val queued = readAsks(stateDir)
            .filter { it.breakdown && millis - it.at < ASK_KEPT_MS && statuses[it.id]?.finished != true }
            .mapTo(mutableSetOf()) { it.task }
        for (proposal in attachments.proposals()) {
            val task = proposal.task
            val current = attachments.signatureOf(task)
            if (task !in open || task in queued || current == proposal.signature || attachments.pending(task) ||
                millis - attachments.changedAt(task) < RERUN_SETTLE_MS
            ) continue
            appendAsks(stateDir, listOf(Ask.new(task, millis, breakdown = true, estimate = proposal.shape == TOTAL)))
            // Asked once for this set, whatever comes of it.
            attachments.save(proposal.copy(signature = current))
        }
    }

    /**
     * One run for one task: it sees copies of that task's files and no tools, and
     * its reply can only become a proposal for that task.
     */
    private fun breakDown(
        ask: Ask, task: SyncTask, tasks: List<SyncTask>, state: WatchState, before: AskStatus?, at: Instant,
        person: Person, hours: WorkHours,
    ): Pair<Reply?, String?> {
        val now = at.toEpochMilli()
        fun set(status: AskState, text: String): String? {
            saveStatus(stateDir, AskStatus(ask.id, status, now, text, ask.task))
            return publish()
        }
        val attached = attachments.list(task.id)
        val files = attachments.localFiles(task.id)
        // A file is sent unless the assessment covers these very bytes.
        val earlier = assessmentOf(task, tasks)
        val hashes = files.associate { (file, path) -> file.id to sha(path) }
        val (covered, sent) = files.partition { (file, _) -> earlier?.covers(file.id, hashes.getValue(file.id)) == true }
        val message = breakdownMessage(task, attached, sent.map { it.first }, tasks, at, zone, total = ask.estimate,
            person = person, hours = hours, covered = covered.map { it.first })
        val grant = Grant(breakdown = task.id, files = sent.map { it.second })
        val trigger = Trigger(TriggerKind.ASKED, "breakdown:${ask.id}", task.id, ask.at)

        state.copy(manualCalls = state.manualCalls + 1).save(stateFile)
        set(AskState.WORKING, "")
        val reply = judge.ask(message, grant)
        return reply to when (reply) {
            is Reply.NotStarted -> {
                state.save(stateFile)
                saveStatus(stateDir, AskStatus(ask.id, AskState.WAITING, now, reply.reason, ask.task))
                if (before?.text == reply.reason) null else publish()
            }
            is Reply.Failed -> {
                record(at, listOf(trigger), "failed", reply.reason)
                set(AskState.FAILED, reply.reason.ifBlank { NO_ANSWER })
            }
            is Reply.Answered -> {
                val parse = if (ask.estimate) ::parseEstimate else ::parseProposal
                val proposal = parse(reply.text, task.id, now, signature(attached), UUID.randomUUID().toString())
                if (proposal == null) {
                    record(at, listOf(trigger), "failed", "No usable proposal")
                    set(AskState.FAILED, if (ask.estimate) "No usable total. Ask again." else "No usable steps. Ask again.")
                } else {
                    attachments.save(proposal)
                    val (said, read) = breakdownAssessment(reply.text)
                    if (said.isNotEmpty()) {
                        val now = store.list().tasks
                        keep(now.find { it.id == task.id } ?: task, now, said) { held ->
                            // One sent but not read is no longer covered, whatever was held for it.
                            held - sent.map { it.first.id }.toSet() + sent.filterIndexed { i, _ -> i + 1 in read }
                                .associate { it.first.id to hashes.getValue(it.first.id) }
                        }
                    }
                    val text = when {
                        proposal.shape == TOTAL -> "Total proposed"
                        proposal.steps.isEmpty() -> "Claude has questions"
                        else -> "${proposal.steps.size} steps proposed"
                    }
                    record(at, listOf(trigger), "answered", text)
                    set(AskState.ANSWERED, text)
                }
            }
        }
    }

    private fun record(at: Instant, triggers: List<Trigger>, status: String, text: String) {
        val line = JSONObject().put("at", dueText(at.toEpochMilli(), zone)).put("status", status)
            .put("triggers", JSONArray(triggers.map { it.key })).put("text", text)
        File(stateDir, "suggestions.jsonl").appendText("$line\n")
    }
}

/** The worksheet among the sources an assessment covers; attachments go by their ids. */
private const val SHEET = "sheet"

private fun sha(file: File): String = sha256Hex(file.readBytes())

private fun log(dir: File, text: String) {
    val file = File(dir, "watcher.log")
    if (file.length() > 500_000) file.delete()
    file.appendText("${Instant.now()} $text\n")
}

/** Shows what one poll would do with the data already on disk. No network, no call, nothing kept. */
fun dryRun(stateDir: File, hours: WorkHours, snapshot: PhoneSnapshot?, store: TaskStore, now: Instant, zone: ZoneId,
    worksheetFolders: List<String> = emptyList(),
): String {
    val list = store.list()
    val tasks = list.tasks
    val calendar = snapshot?.calendar.orEmpty()
    // As if the last look had seen nothing, so that everything waiting is listed.
    val hooks = TaskHooks(tasks, worksheetFolders)
    val evaluation = evaluate(WatchState(initialized = true), tasks, calendar, Long.MAX_VALUE, hours.including(list.hourSets), now, zone, hooks,
        later = snapshot?.later.orEmpty())
    val message = nextBatch(evaluation.state.pending).takeIf { it.isNotEmpty() }
        ?.let { judgmentMessage(it, tasks, calendar, evaluation.fits, hours.including(list.hourSets), now, zone, hooks,
            scheduled = snapshot?.nextTasks?.tasks.orEmpty(), person = desktopPerson(list.stored, snapshot)) }
    return "Plan: ${planJson(evaluation, now, zone)}\n" +
        (message?.let { "Would send:\n$it" } ?: "Nothing needs judgment.")
}

/**
 * The headless watcher. Options: --script <Invoke-Judgment.ps1>, --config <watcher.json>,
 * --state-dir <folder>, --once, --dry-run.
 */
fun main(args: Array<String>) {
    fun option(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val stateDir = option("--state-dir")?.let(::File) ?: TaskStore.defaultStateDir()
    val configFile = option("--config")?.let(::File) ?: WatcherConfig.defaultFile()
    val settings = DesktopSettings()
    val store = TaskStore(stateDir)
    val cloud = DesktopCloud(stateDir)
    if ("--dry-run" in args) {
        val folders = WatcherConfig.load(configFile).worksheetFolders
        println(dryRun(stateDir, settings.load().workHours, cloud.snapshot(), store, Instant.now(), ZoneId.systemDefault(), folders))
        return
    }
    if (!WatcherConfig.load(configFile).enabled) {
        println("The watcher is off. Set \"enabled\": true in $configFile")
        return
    }
    stateDir.mkdirs()
    if (acquireWatcherLock(stateDir) == null) {
        println("The watcher is already running.")
        exitProcess(0)
    }
    // Before the first run of Claude, whose working folder the key must not be in.
    Push.moveOldKey()
    val script = judgmentScript(option("--script"))
    log(stateDir, "Script: $script")
    val watcher = Watcher(
        stateDir, store,
        sync = { cloud.sync(store, freshSnapshot = true) },
        snapshot = cloud::snapshot,
        hours = { settings.load().workHours },
        config = { WatcherConfig.load(configFile) },
        judge = { message, grant -> ScriptJudge(script, stateDir, WatcherConfig.load(configFile).model).ask(message, grant) },
        publish = cloud::publishSuggestion,
    )
    val money = MoneyWatch(
        stateDir,
        read = { readMoneyByScript(script.resolveSibling("Read-Money.ps1"), stateDir) },
        publish = cloud::publishSuggestion,
        held = cloud::moneyHeld,
    )
    var lastProblem: String? = null
    while (true) {
        val config = WatcherConfig.load(configFile)
        if (!config.enabled) {
            log(stateDir, "Turned off")
            return
        }
        try {
            val poll = watcher.poll()
            poll.evaluation?.changes?.takeUnless { it.none }?.let { log(stateDir, "Changed: $it") }
            poll.asked?.let {
                val why = when (it) {
                    is Reply.Failed -> ": ${it.reason}"
                    is Reply.NotStarted -> ": ${it.reason}"
                    is Reply.Answered -> ""
                }
                log(stateDir, "Asked Claude: ${it.javaClass.simpleName}$why")
            }
            if (poll.problem != lastProblem) poll.problem?.let { log(stateDir, it) }
            lastProblem = poll.problem
            money.tick(config)?.let { log(stateDir, it) }
        } catch (e: Exception) {
            log(stateDir, "Poll failed: ${e.message ?: e.javaClass.simpleName}")
        }
        if ("--once" in args) return
        Thread.sleep(config.pollSeconds * 1_000L)
    }
}
