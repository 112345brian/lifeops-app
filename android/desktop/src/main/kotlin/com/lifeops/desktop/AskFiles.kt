package com.lifeops.desktop

import com.lifeops.briefing.sync.Ask
import com.lifeops.briefing.sync.AskStatus
import com.lifeops.briefing.sync.askLine
import com.lifeops.briefing.sync.askStatuses
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException

/*
 * "Ask Claude" on this computer. Requests are appended to one file, by the window
 * or by whichever process synced the phone's; the watcher alone writes what
 * became of them.
 */

private const val ASKS_FILE = "asks.jsonl"
private const val STATUS_FILE = "ask-status.json"
internal const val PUSH_TOKEN_FILE = "phone-push-token"
private const val KEPT = 50
/** Sent to the phone. */
private const val SENT = 5

fun appendAsks(dir: File, asks: List<Ask>) {
    if (asks.isEmpty()) return
    dir.mkdirs()
    val there = readAsks(dir).mapTo(mutableSetOf()) { it.id }
    val fresh = asks.filter { there.add(it.id) }
    if (fresh.isNotEmpty()) File(dir, ASKS_FILE).appendText(fresh.joinToString("") { it.toLine() + "\n" })
}

fun readAsks(dir: File): List<Ask> = File(dir, ASKS_FILE).takeIf { it.isFile }?.readLines().orEmpty().mapNotNull(Ask::parse)

fun loadStatuses(dir: File): List<AskStatus> =
    runCatching { askStatuses(JSONArray(File(dir, STATUS_FILE).readText())) }.getOrDefault(emptyList())

fun saveStatus(dir: File, status: AskStatus) {
    val all = loadStatuses(dir).filter { it.id != status.id } + status
    writeAtomically(File(dir, STATUS_FILE), JSONArray(all.takeLast(KEPT).map { it.toJson() }).toString())
}

/** The computer's document for the phone: the latest suggestion and what became of its requests. */
fun outbox(dir: File): String? {
    val suggestion = Suggestion.load(dir)
    val statuses = loadStatuses(dir).takeLast(SENT)
    val attachments = AttachmentStore(dir)
    val files = attachments.outboxFiles()
    val proposals = attachments.outboxProposals()
    if (suggestion == null && statuses.isEmpty() && files.length() == 0 && proposals.length() == 0) return null
    val json = suggestion?.let { JSONObject(it.toJson()) } ?: JSONObject()
    return json.put("asks", JSONArray(statuses.map { it.toJson() }))
        .put("files", files).put("proposals", proposals).toString()
}

/**
 * The last request of the past day about each task (null: the whole plan), as a
 * line to show. With [breakdown], the requests for steps instead.
 */
fun askLines(dir: File, now: Long, breakdown: Boolean = false): Map<String?, String> {
    val statuses = loadStatuses(dir).associateBy { it.id }
    val running = watcherRunning(dir)
    return readAsks(dir).filter { it.breakdown == breakdown && now - it.at < 24 * 60 * 60_000L }.sortedBy { it.at }.associate { ask ->
        val status = statuses[ask.id]
        ask.task to if (status == null && !running) "Watcher not running on this computer." else askLine(ask, status, now)
    }
}

/** Whether a watcher holds its lock. */
fun watcherRunning(dir: File): Boolean = try {
    dir.mkdirs()
    RandomAccessFile(File(dir, "watcher.lock"), "rw").use { file ->
        val lock = file.channel.tryLock()
        lock?.release()
        lock == null
    }
} catch (e: OverlappingFileLockException) {
    true
} catch (e: IOException) {
    true
}
