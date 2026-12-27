package com.lifeops.desktop

import com.lifeops.briefing.attach.Attachment
import com.lifeops.briefing.attach.FileRemote
import com.lifeops.briefing.attach.Kind
import com.lifeops.briefing.attach.MAX_ATTACHMENTS
import com.lifeops.briefing.attach.MAX_ATTACHMENT_BYTES
import com.lifeops.briefing.attach.Proposal
import com.lifeops.briefing.attach.ProposalState
import com.lifeops.briefing.attach.attachProblem
import com.lifeops.briefing.attach.cleanLink
import com.lifeops.briefing.attach.cleanName
import com.lifeops.briefing.attach.sha256Hex
import com.lifeops.briefing.attach.signature
import com.lifeops.briefing.attach.storedExtension
import com.lifeops.briefing.sync.writeAtomically
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import java.util.zip.ZipInputStream

/** How long a file may stay missing from the cloud before it is given up on. */
private const val MISSING_MS = 24 * 60 * 60_000L
/** Attachments of a task that is gone are kept this long, in case it only has not arrived yet. */
private const val ORPHAN_MS = 7 * 24 * 60 * 60_000L
private const val MAX_REMEMBERED = 200
private const val MAX_DOCUMENT_TEXT = 2 * 1024 * 1024
private const val SENT_PROPOSALS = 30
private const val SENT_ATTACHMENTS = 200

/**
 * The computer's copy of what is attached to tasks, and the proposals made from
 * it. Kept unencrypted beside the tasks, shared by the window and the watcher.
 */
class AttachmentStore(private val dir: File = TaskStore.defaultStateDir(), private val now: () -> Long = System::currentTimeMillis) {
    /** [ready]: the bytes are here. [cloud]: chunks still to delete. [removed]: gone, apart from those. */
    private data class Entry(val att: Attachment, val ready: Boolean = true, val cloud: Boolean = false, val removed: Boolean = false)

    private class State(
        val entries: MutableList<Entry> = mutableListOf(),
        val gone: MutableList<String> = mutableListOf(),
        val proposals: MutableList<Proposal> = mutableListOf(),
        /** Task to when its attachments last changed. */
        val changed: MutableMap<String, Long> = mutableMapOf(),
    )

    private val index get() = File(dir, "attachments.json")

    /** Where the files of [task] are. The name is derived, so a synced task id is never a path. */
    fun folder(task: String): File = File(File(dir, "attachments"), sha256Hex(task.toByteArray()).take(16))

    private fun file(att: Attachment): File = File(folder(att.task), "${att.id}.${storedExtension(att.name) ?: "txt"}")

    fun list(task: String): List<Attachment> = read { s -> s.entries.filter { !it.removed && it.att.task == task }.map { it.att } }

    fun all(): List<Attachment> = read { s -> s.entries.filter { !it.removed }.map { it.att } }

    /** Whether a file of [task] is on its way but not here yet. */
    fun pending(task: String): Boolean = read { s -> s.entries.any { !it.removed && !it.ready && it.att.task == task } }

    /** The files a run may read for [task], in the order they were added. */
    fun localFiles(task: String): List<Pair<Attachment, File>> = read { s ->
        s.entries.filter { !it.removed && it.ready && it.att.task == task && it.att.kind == Kind.FILE }
            .map { it.att to file(it.att) }.filter { it.second.isFile }
    }

    fun changedAt(task: String): Long = read { it.changed[task] ?: 0 }

    fun proposals(): List<Proposal> = read { it.proposals.toList() }

    fun proposal(task: String): Proposal? = proposals().find { it.task == task }

    /** One proposal a task: the newest replaces the last. */
    fun save(proposal: Proposal): Unit = change { s ->
        s.proposals.removeAll { it.task == proposal.task }
        s.proposals.add(proposal)
        Unit
    }

    /** Marks the proposal [id] with [state]; false when it is not there. */
    fun decide(id: String, state: ProposalState): Boolean = change { s -> decide(s, id, state) }

    private fun decide(s: State, id: String, state: ProposalState): Boolean {
        val i = s.proposals.indexOfFirst { it.id == id && it.state != state }
        if (i >= 0) s.proposals[i] = s.proposals[i].copy(state = state)
        return i >= 0
    }

    /** Takes a file of this computer. Throws IllegalArgumentException with a few words to show. */
    fun addFile(task: String, source: File): Attachment {
        require(source.isFile) { "Not a file" }
        require(source.length() <= MAX_ATTACHMENT_BYTES) { "Over 10 MB" }
        val bytes = source.readBytes()
        val name = cleanName(source.name)
        attachProblem(name, bytes.size.toLong(), list(task))?.let { throw IllegalArgumentException(it) }
        val att = Attachment(UUID.randomUUID().toString(), task, now(), Kind.FILE, name, size = bytes.size.toLong())
        store(att, bytes)
        change { s -> s.entries.add(Entry(att)); s.changed[task] = now() }
        return att
    }

    fun addLink(task: String, url: String): Attachment =
        added(Attachment(UUID.randomUUID().toString(), task, now(), Kind.LINK, url = requireNotNull(cleanLink(url)) { "Not a web link" }))

    fun addNote(task: String, text: String): Attachment {
        require(text.isNotBlank()) { "Nothing to add" }
        return added(Attachment(UUID.randomUUID().toString(), task, now(), Kind.NOTE, text = text.trim().take(2000)))
    }

    private fun added(att: Attachment): Attachment {
        require(list(att.task).size < MAX_ATTACHMENTS) { "Too many attachments" }
        change { s -> s.entries.add(Entry(att)); s.changed[att.task] = now() }
        return att
    }

    fun remove(id: String): Unit = change { s -> remove(s, id) }

    private fun remove(s: State, id: String) {
        if (id !in s.gone) s.gone.add(id)
        val i = s.entries.indexOfFirst { it.att.id == id && !it.removed }
        if (i < 0) return
        val entry = s.entries[i]
        if (entry.att.kind == Kind.FILE) file(entry.att).delete()
        s.changed[entry.att.task] = now()
        if (entry.cloud) s.entries[i] = entry.copy(removed = true) else s.entries.removeAt(i)
    }

    /** What the phone sent, in order. Saying the same thing twice changes nothing. True when something changed. */
    fun receive(notes: List<Attachment>): Boolean {
        if (notes.isEmpty()) return false
        return change { s ->
            var changed = false
            for (note in notes) {
                when (note.kind) {
                    Kind.REMOVE -> if (note.ref !in s.gone) {
                        remove(s, note.ref)
                        changed = true
                    }
                    Kind.DECIDED -> ProposalState.entries.find { it.name == note.text }
                        ?.let { if (decide(s, note.ref, it)) changed = true }
                    Kind.FILE, Kind.LINK, Kind.NOTE -> {
                        if (note.id in s.gone || s.entries.any { it.att.id == note.id }) {
                            // A removed file may still have chunks to delete.
                            if (note.kind == Kind.FILE && note.id in s.gone && s.entries.none { it.att.id == note.id }) {
                                s.entries.add(Entry(note, ready = false, cloud = true, removed = true))
                            }
                        } else {
                            val isFile = note.kind == Kind.FILE
                            s.entries.add(Entry(note, ready = !isFile, cloud = isFile))
                            s.changed[note.task] = now()
                            changed = true
                        }
                    }
                }
            }
            changed
        }
    }

    /**
     * Downloads the files still in the cloud, then deletes their chunks there. True
     * when something changed. A network failure throws and is tried again later.
     */
    fun pull(remote: FileRemote): Boolean {
        var changed = false
        for (entry in read { s -> s.entries.filter { it.cloud } }) {
            val att = entry.att
            if (!entry.ready && !entry.removed) {
                val bytes = remote.getFile(att.id, att.chunks)
                if (bytes == null) {
                    if (now() - att.at > MISSING_MS) {
                        change { s -> remove(s, att.id) }
                        changed = true
                    }
                    continue
                }
                // Checked against what the phone said it sent; anything else is dropped.
                val ok = bytes.size.toLong() == att.size && sha256Hex(bytes) == att.sha && runCatching { store(att, bytes) }.isSuccess
                change { s ->
                    if (ok) update(s, att.id) { it.copy(ready = true) } else remove(s, att.id)
                    s.changed[att.task] = now()
                }
                changed = true
            }
            // Only now that it is here.
            remote.deleteFile(att.id, att.chunks)
            change { s ->
                val i = s.entries.indexOfFirst { it.att.id == att.id }
                if (i >= 0) {
                    if (s.entries[i].removed) s.entries.removeAt(i) else s.entries[i] = s.entries[i].copy(cloud = false)
                }
            }
        }
        return changed
    }

    private fun update(s: State, id: String, edit: (Entry) -> Entry) {
        val i = s.entries.indexOfFirst { it.att.id == id }
        if (i >= 0) s.entries[i] = edit(s.entries[i])
    }

    /** Word and OpenDocument files are kept as the text in them. */
    private fun store(att: Attachment, bytes: ByteArray) {
        val content = when (att.name.substringAfterLast('.').lowercase()) {
            "docx" -> documentText(bytes, "word/document.xml")
            "odt" -> documentText(bytes, "content.xml")
            else -> bytes
        }
        folder(att.task).mkdirs()
        file(att).writeBytes(content)
    }

    /** Deletes what belonged to tasks that are no longer there. */
    fun prune(tasks: Set<String>) {
        val old = read { s -> s.entries.filter { it.att.task !in tasks && now() - it.att.at > ORPHAN_MS && !it.cloud } }
        val stale = read { s -> s.proposals.filter { it.task !in tasks && now() - it.at > ORPHAN_MS } }
        if (old.isEmpty() && stale.isEmpty()) return
        change { s ->
            old.forEach { remove(s, it.att.id) }
            s.proposals.removeAll(stale.toSet())
        }
    }

    /** What the phone is told: every attachment (no file contents) and the proposals waiting for review. */
    fun outboxFiles(): JSONArray = JSONArray(
        read { s -> s.entries.filter { !it.removed && it.ready }.map { it.att.toJson() } }.takeLast(SENT_ATTACHMENTS),
    )

    fun outboxProposals(): JSONArray = JSONArray(
        proposals().filter { it.state == ProposalState.PENDING }.takeLast(SENT_PROPOSALS).map { it.toJson() },
    )

    fun signatureOf(task: String): String = signature(list(task))

    private fun <T> read(block: (State) -> T): T = locked { block(load()) }

    private fun <T> change(block: (State) -> T): T = locked {
        val state = load()
        val result = block(state)
        save(state)
        result
    }

    private fun load(): State {
        if (!index.isFile) return State()
        return runCatching {
            val o = JSONObject(index.readText())
            val entries = o.getJSONArray("entries")
            val gone = o.getJSONArray("gone")
            val proposals = o.getJSONArray("proposals")
            val changed = o.getJSONObject("changed")
            State(
                (0 until entries.length()).mapNotNull { i ->
                    val e = entries.getJSONObject(i)
                    Attachment.from(e.getJSONObject("att"))
                        ?.let { Entry(it, e.getBoolean("ready"), e.getBoolean("cloud"), e.getBoolean("removed")) }
                }.toMutableList(),
                (0 until gone.length()).map(gone::getString).toMutableList(),
                (0 until proposals.length()).mapNotNull { Proposal.from(proposals.getJSONObject(it)) }.toMutableList(),
                changed.keys().asSequence().associateWith(changed::getLong).toMutableMap(),
            )
        }.getOrElse {
            // Set aside, never written over.
            index.renameTo(File(dir, "attachments.json.corrupt-${now()}"))
            State()
        }
    }

    private fun save(s: State) = writeAtomically(
        index,
        JSONObject()
            .put("entries", JSONArray(s.entries.map {
                JSONObject().put("att", it.att.toJson()).put("ready", it.ready).put("cloud", it.cloud).put("removed", it.removed)
            }))
            .put("gone", JSONArray(s.gone.takeLast(MAX_REMEMBERED)))
            .put("proposals", JSONArray(s.proposals.takeLast(MAX_REMEMBERED).map { it.toJson() }))
            .put("changed", JSONObject().also { o -> s.changed.forEach { (k, v) -> o.put(k, v) } })
            .toString(),
    )

    private fun <T> locked(block: () -> T): T = synchronized(LOCK) {
        dir.mkdirs()
        RandomAccessFile(File(dir, "attachments.lock"), "rw").use { file -> file.channel.lock().use { block() } }
    }

    private companion object {
        val LOCK = Any()
    }
}

/** The words of a .docx or .odt file, one paragraph a line. */
internal fun documentText(bytes: ByteArray, entry: String): ByteArray {
    ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) {
            val next = zip.nextEntry ?: break
            if (next.name != entry) continue
            // Bounded, so a file that unpacks to gigabytes cannot fill memory.
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() < MAX_DOCUMENT_TEXT * 4) {
                val n = zip.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
            }
            val text = out.toByteArray().decodeToString()
                .replace(Regex("</(w:p|text:p|text:h)>"), "\n")
                .replace(Regex("<(w:tab|text:tab)/>"), "\t")
                .replace(Regex("<[^>]*>"), "")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
                .take(MAX_DOCUMENT_TEXT)
            require(text.isNotBlank()) { "No text in the document" }
            return text.toByteArray()
        }
    }
    throw IllegalArgumentException("Not a document")
}
