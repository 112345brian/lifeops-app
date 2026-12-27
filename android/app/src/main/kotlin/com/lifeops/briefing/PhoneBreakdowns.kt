package com.lifeops.briefing

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.FileRemote
import com.lifeops.briefing.attach.Kind
import com.lifeops.briefing.attach.MAX_ATTACHMENT_BYTES
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposalState
import com.lifeops.briefing.attach.attachProblem
import com.lifeops.briefing.attach.chunkCount
import com.lifeops.briefing.attach.cleanLink
import com.lifeops.briefing.attach.cleanName
import com.lifeops.briefing.attach.extensionForMime
import com.lifeops.briefing.attach.sha256Hex
import com.lifeops.briefing.attach.storedExtension
import com.lifeops.briefing.ui.AttachmentRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

private const val MAX_REMEMBERED = 200

/** A line this phone made; [sent] once it, and its bytes, are in the cloud. */
data class Mine(val note: Attachment, val sent: Boolean = false)

/** What this phone knows about attachments and proposals. */
data class Resources(
    val mine: List<Mine> = emptyList(),
    /** What the computer says it has. */
    val theirs: List<Attachment> = emptyList(),
    val proposals: List<Proposal> = emptyList(),
    /** Attachments removed and proposals decided here, not to be shown again. */
    val removed: Set<String> = emptySet(),
) {
    fun rows(task: String): List<AttachmentRow> {
        val there = theirs.filter { it.task == task }
        val here = there.mapTo(mutableSetOf()) { it.id }
        val waiting = mine.filter { it.note.isResource && it.note.task == task && it.note.id !in here }
        return (there.map { AttachmentRow(it) } +
            waiting.map { AttachmentRow(it.note, if (it.sent) "Waiting for the computer" else "Uploading") })
            .filter { it.attachment.id !in removed }
    }

    fun proposal(task: String): Proposal? = proposals.find { it.task == task && it.id !in removed }

    /** After the computer's document arrives: what it has is no longer this phone's to remember. */
    fun received(files: List<Attachment>, proposals: List<Proposal>): Resources {
        val listed = files.mapTo(mutableSetOf()) { it.id }
        return copy(
            mine = mine.filterNot { it.sent && it.note.isResource && it.note.id in listed },
            theirs = files,
            proposals = proposals,
        )
    }

    fun with(note: Attachment): Resources = copy(
        mine = (if (note.kind == Kind.REMOVE) mine.filterNot { it.note.id == note.ref && !it.sent } else mine) + Mine(note),
        removed = if (note.ref.isEmpty()) removed else (removed + note.ref).toList().takeLast(MAX_REMEMBERED).toSet(),
    )

    fun sent(id: String): Resources = copy(
        mine = mine.map { if (it.note.id == id) it.copy(sent = true) else it }
            // A removal or a decision has nothing left to show once it is on its way.
            .filterNot { it.sent && !it.note.isResource }.takeLast(MAX_REMEMBERED),
    )

    fun toJson(): String = JSONObject()
        .put("mine", JSONArray(mine.map { JSONObject().put("note", it.note.toJson()).put("sent", it.sent) }))
        .put("theirs", JSONArray(theirs.map { it.toJson() }))
        .put("proposals", JSONArray(proposals.map { it.toJson() }))
        .put("removed", JSONArray(removed.toList()))
        .toString()

    companion object {
        private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }

        fun attachments(a: JSONArray?) = objects(a).mapNotNull(Attachment::from)

        fun proposals(a: JSONArray?) = objects(a).mapNotNull(Proposal::from)

        fun fromJson(text: String?): Resources = runCatching {
            val o = JSONObject(text!!)
            val removed = o.getJSONArray("removed")
            Resources(
                objects(o.getJSONArray("mine")).mapNotNull { m ->
                    Attachment.from(m.getJSONObject("note"))?.let { Mine(it, m.getBoolean("sent")) }
                },
                attachments(o.getJSONArray("theirs")),
                proposals(o.getJSONArray("proposals")),
                (0 until removed.length()).map(removed::getString).toSet(),
            )
        }.getOrDefault(Resources())
    }
}

/**
 * The phone's side of attaching: a shared or picked file is copied at once, sent
 * to the computer in chunks and then deleted here. Nothing is stored encrypted.
 */
object PhoneBreakdowns {
    private val state = MutableStateFlow<Resources?>(null)
    private val sending = Mutex()

    private fun prefs(context: Context) = context.getSharedPreferences("breakdowns", Context.MODE_PRIVATE)

    /** Not backed up. */
    private fun outboxFile(context: Context, id: String) = File(File(context.noBackupFilesDir, "attach-outbox"), id)

    fun all(context: Context): StateFlow<Resources?> {
        if (state.value == null) state.value = load(context)
        return state
    }

    private fun load(context: Context) = Resources.fromJson(prefs(context).getString("resources", null))

    @Synchronized
    private fun change(context: Context, edit: (Resources) -> Resources) {
        val next = edit(load(context))
        prefs(context).edit().putString("resources", next.toJson()).apply()
        state.value = next
    }

    /** Takes in the computer's document. */
    fun received(context: Context, outbox: JSONObject) {
        val files = outbox.optJSONArray("files") ?: return
        change(context) { it.received(Resources.attachments(files), Resources.proposals(outbox.optJSONArray("proposals"))) }
        val now = load(context)
        now.proposals.filter { it.id !in now.removed && it.state == ProposalState.PENDING }.forEach {
            Reminders.postOnce(context, "steps:${it.task}", it.id, "Steps ready", "Review them on the Tasks screen.")
        }
    }

    /** Null when all were taken, otherwise a few words about those that were not. */
    suspend fun addFiles(context: Context, task: String, uris: List<Uri>): String? = withContext(Dispatchers.IO) {
        val problems = uris.mapNotNull { uri ->
            runCatching { addFile(context, task, uri) }.exceptionOrNull()?.let { it.message ?: "Could not read" }
        }
        enqueue(context)
        problems.distinct().joinToString(", ").ifEmpty { null }
    }

    private fun addFile(context: Context, task: String, uri: Uri) {
        // Only what another app hands over; never a path into this app's own files.
        require(uri.scheme == "content" && uri.authority?.contains(context.packageName) != true) { "Not supported" }
        val resolver = context.contentResolver
        var name = cleanName(
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: "file",
        )
        if (storedExtension(name) == null) extensionForMime(resolver.getType(uri))?.let { name = "$name.$it" }
        val bytes = requireNotNull(resolver.openInputStream(uri)) { "Could not read" }.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (out.size() <= MAX_ATTACHMENT_BYTES) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            out.toByteArray()
        }
        val already = load(context).rows(task).map { it.attachment }
        attachProblem(name, bytes.size.toLong(), already)?.let { throw IllegalArgumentException(it) }
        val note = Attachment(
            UUID.randomUUID().toString(), task, System.currentTimeMillis(), Kind.FILE, name,
            size = bytes.size.toLong(), chunks = chunkCount(bytes.size.toLong()), sha = sha256Hex(bytes),
        )
        val file = outboxFile(context, note.id)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        change(context) { it.with(note) }
    }

    private fun add(context: Context, note: Attachment) {
        change(context) { it.with(note) }
        enqueue(context)
    }

    private fun note(task: String, kind: Kind, url: String = "", text: String = "", ref: String = "") =
        Attachment(UUID.randomUUID().toString(), task, System.currentTimeMillis(), kind, url = url, text = text, ref = ref)

    fun addLink(context: Context, task: String, url: String) {
        cleanLink(url)?.let { add(context, note(task, Kind.LINK, url = it)) }
    }

    fun addNote(context: Context, task: String, text: String) {
        if (text.isNotBlank()) add(context, note(task, Kind.NOTE, text = text.trim().take(2000)))
    }

    fun remove(context: Context, task: String, id: String) {
        outboxFile(context, id).delete()
        add(context, note(task, Kind.REMOVE, ref = id))
    }

    fun decide(context: Context, proposal: Proposal, state: ProposalState) =
        add(context, note(proposal.task, Kind.DECIDED, text = state.name, ref = proposal.id))

    /** Sends what is waiting, in order. Throws IOException when the cloud cannot be reached. */
    suspend fun flush(context: Context, remote: FileRemote? = PhoneCloud.remote(context)) = withContext(Dispatchers.IO) {
        if (remote == null) return@withContext
        sending.withLock {
            for (entry in load(context).mine.filter { !it.sent }) {
                val note = entry.note
                val file = outboxFile(context, note.id)
                if (note.kind == Kind.FILE) {
                    // Removed or lost before it was sent.
                    if (!file.isFile) {
                        change(context) { r -> r.copy(mine = r.mine.filterNot { it.note.id == note.id }) }
                        continue
                    }
                    remote.putFile(note.id, file.readBytes())
                }
                remote.note(note)
                change(context) { it.sent(note.id) }
                file.delete()
            }
        }
    }

    private fun enqueue(context: Context) {
        val request = OneTimeWorkRequestBuilder<AttachmentUploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("lifeops_attachments", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

class AttachmentUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        // The tasks first, so the computer knows the one a file belongs to.
        TaskSync.syncIfConfigured(applicationContext)
        PhoneBreakdowns.flush(applicationContext)
        Result.success()
    } catch (e: IOException) {
        Result.retry()
    }
}
