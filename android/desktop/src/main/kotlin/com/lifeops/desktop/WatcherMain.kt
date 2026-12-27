package com.lifeops.desktop

import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.scheduling.WorkHours
import com.lifeops.briefing.sync.SyncTask
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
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
    val pollMinutes: Int = 5,
    /** A question waits this long, so that changes arriving together make one call. */
    val batchMinutes: Int = 10,
    val maxCallsPerDay: Int = 4,
    val model: String = "",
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
                    pollMinutes = o.optInt("pollMinutes", d.pollMinutes).coerceIn(1, 24 * 60),
                    batchMinutes = o.optInt("batchMinutes", d.batchMinutes).coerceIn(0, 24 * 60),
                    maxCallsPerDay = o.optInt("maxCallsPerDay", d.maxCallsPerDay).coerceIn(0, 48),
                    model = o.optString("model"),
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
) : Judge {
    override fun ask(message: String, grant: Grant): Reply {
        if (!script.isFile) return Reply.NotStarted("No script at $script")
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
            return Reply.NotStarted("Could not start $shell: ${e.message}")
        }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroyForcibly() }
            process.destroyForcibly()
            return Reply.Failed("Timed out")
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
    } ?: return Reply.Failed("No answer")
    val text = json.optString("text").trim()
    return when (json.optString("status")) {
        "answered" -> if (text.isEmpty()) Reply.Failed("Empty answer") else Reply.Answered(text)
        "notstarted" -> Reply.NotStarted(json.optString("reason"))
        else -> Reply.Failed(json.optString("reason"))
    }
}

const val SUGGESTION_FILE_NAME = "suggestion.json"
private const val MAX_SUGGESTION = 1500

data class Suggestion(val id: String, val at: Long, val text: String) {
    fun toJson(): String = JSONObject().put("id", id).put("at", at).put("text", text).toString()

    companion object {
        fun load(dir: File): Suggestion? = runCatching {
            val o = JSONObject(File(dir, SUGGESTION_FILE_NAME).readText())
            Suggestion(o.getString("id"), o.getLong("at"), o.getString("text"))
        }.getOrNull()
    }
}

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
    private val hooks: (List<SyncTask>) -> JudgmentHooks = ::TaskHooks,
    private val now: () -> Instant = Instant::now,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    private val stateFile = File(stateDir, "watch-state.json")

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
        val hours = hours()
        val hooks = hooks(list.tasks)
        val evaluation = evaluate(previous, list.tasks, calendar, until, hours, at, zone, hooks)
        var state = evaluation.state
        state.save(stateFile)
        writeAtomically(File(stateDir, "plan.json"), planJson(evaluation, at, zone))

        val due = state.pending.any { at.toEpochMilli() - it.since >= config.batchMinutes * 60_000L }
        if (!config.judge || !due || state.calls >= config.maxCallsPerDay) return Poll(evaluation, problem = problem)
        val sent = nextBatch(state.pending)
        val grant = grantFor(sent, list.tasks, hooks)
        val message = judgmentMessage(sent, list.tasks, calendar, evaluation.fits, hours, at, zone, hooks, grant = grant)
        val waiting = state
        // Recorded before the call, so a crash in the middle cannot ask twice.
        state = state.copy(
            pending = state.pending - sent.toSet(),
            fired = state.fired + sent.map { it.key },
            calls = state.calls + 1,
        )
        state.save(stateFile)
        val reply = judge.ask(message, grant)
        when (reply) {
            is Reply.NotStarted -> waiting.save(stateFile)
            is Reply.Failed -> record(at, sent, "failed", reply.reason)
            is Reply.Answered -> {
                val text = reply.text.take(MAX_SUGGESTION)
                record(at, sent, "answered", text)
                writeAtomically(
                    File(stateDir, SUGGESTION_FILE_NAME),
                    Suggestion(UUID.randomUUID().toString(), at.toEpochMilli(), text).toJson(),
                )
                return Poll(evaluation, reply, publish() ?: problem)
            }
        }
        return Poll(evaluation, reply, problem)
    }

    private fun record(at: Instant, triggers: List<Trigger>, status: String, text: String) {
        val line = JSONObject().put("at", dueText(at.toEpochMilli(), zone)).put("status", status)
            .put("triggers", JSONArray(triggers.map { it.key })).put("text", text)
        File(stateDir, "suggestions.jsonl").appendText("$line\n")
    }
}

private fun log(dir: File, text: String) {
    val file = File(dir, "watcher.log")
    if (file.length() > 500_000) file.delete()
    file.appendText("${Instant.now()} $text\n")
}

/** Shows what one poll would do with the data already on disk. No network, no call, nothing kept. */
fun dryRun(stateDir: File, hours: WorkHours, snapshot: PhoneSnapshot?, store: TaskStore, now: Instant, zone: ZoneId): String {
    val tasks = store.list().tasks
    val calendar = snapshot?.calendar.orEmpty()
    // As if the last look had seen nothing, so that everything waiting is listed.
    val hooks = TaskHooks(tasks)
    val evaluation = evaluate(WatchState(initialized = true), tasks, calendar, Long.MAX_VALUE, hours, now, zone, hooks)
    val message = nextBatch(evaluation.state.pending).takeIf { it.isNotEmpty() }
        ?.let { judgmentMessage(it, tasks, calendar, evaluation.fits, hours, now, zone, hooks) }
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
        println(dryRun(stateDir, settings.load().workHours, cloud.snapshot(), store, Instant.now(), ZoneId.systemDefault()))
        return
    }
    if (!WatcherConfig.load(configFile).enabled) {
        println("The watcher is off. Set \"enabled\": true in $configFile")
        return
    }
    stateDir.mkdirs()
    val lock = RandomAccessFile(File(stateDir, "watcher.lock"), "rw").channel.tryLock()
    if (lock == null) {
        println("The watcher is already running.")
        exitProcess(0)
    }
    val script = File(option("--script") ?: "assistant/Invoke-Judgment.ps1").absoluteFile
    val watcher = Watcher(
        stateDir, store,
        sync = { cloud.sync(store, freshSnapshot = true) },
        snapshot = cloud::snapshot,
        hours = { settings.load().workHours },
        config = { WatcherConfig.load(configFile) },
        judge = { message, grant -> ScriptJudge(script, stateDir, WatcherConfig.load(configFile).model).ask(message, grant) },
        publish = cloud::publishSuggestion,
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
            poll.asked?.let { log(stateDir, "Asked Claude: ${it.javaClass.simpleName}") }
            if (poll.problem != lastProblem) poll.problem?.let { log(stateDir, it) }
            lastProblem = poll.problem
        } catch (e: Exception) {
            log(stateDir, "Poll failed: ${e.message ?: e.javaClass.simpleName}")
        }
        if ("--once" in args) return
        Thread.sleep(config.pollMinutes * 60_000L)
    }
}
