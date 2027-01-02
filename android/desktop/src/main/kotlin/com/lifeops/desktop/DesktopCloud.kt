package com.lifeops.desktop

import com.lifeops.briefing.data.PhoneSnapshot
import com.lifeops.briefing.sync.CompletionMove
import com.lifeops.briefing.sync.EventRequest
import com.lifeops.briefing.data.SNAPSHOT_FILE_NAME
import com.lifeops.briefing.sync.FirebaseProject
import com.lifeops.briefing.sync.Firestore
import com.lifeops.briefing.sync.RoutineDef
import com.lifeops.briefing.sync.RoutineEdit
import com.lifeops.briefing.sync.SyncException
import com.lifeops.briefing.sync.isEncryptedSyncKey
import com.lifeops.briefing.sync.isSyncKey
import com.lifeops.briefing.sync.newPairingCode
import com.lifeops.briefing.sync.writeAtomically
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.Properties

/** Written into the build from android/app/google-services.json; null without it. */
fun bundledFirebaseProject(): FirebaseProject? {
    val p = Properties()
    DesktopCloud::class.java.getResourceAsStream("/firebase.properties")?.use(p::load) ?: return null
    val id = p.getProperty("projectId")
    val key = p.getProperty("apiKey")
    return if (id.isNullOrBlank() || key.isNullOrBlank()) null else FirebaseProject(id, key)
}

/**
 * The computer's side of syncing with the phone through Firestore: it makes the
 * sync key, shares the tasks and keeps a copy of the phone's snapshot.
 */
class DesktopCloud(
    private val dir: File = TaskStore.defaultStateDir(),
    private val cipher: SecretCipher = systemCipher,
    private val project: FirebaseProject? = bundledFirebaseProject(),
    private val endpoint: String = "https://firestore.googleapis.com",
    private val push: Pusher = Push(),
    private val now: () -> Long = System::currentTimeMillis,
) {
    val snapshotFile = File(dir, SNAPSHOT_FILE_NAME)
    private var announced = false
    private var toldPhone: String? = null
    private var snapshotAt: Long? = null

    /** When the last sync that worked finished, in this run. */
    var lastSynced: Long? = null
        private set

    /**
     * The key to paste into the phone, made on first use and kept encrypted. One
     * that is there but cannot be read is never replaced: that would leave the
     * phone syncing with the old one, and neither would say so.
     */
    fun key(): String {
        val file = File(dir, "sync-key")
        fun read() = runCatching { cipher.decrypt(file.readText().trim()) }.getOrNull()?.takeIf(::isSyncKey)
            ?: throw SyncException("Cannot read the sync key. To make another, delete $file")
        if (file.exists()) return read()
        dir.mkdirs()
        val fresh = newPairingCode()
        // Written in full before it takes the name, and only if nothing has it yet.
        val temp = File.createTempFile("sync-key.", ".tmp", dir)
        try {
            temp.writeText(cipher.encrypt(fresh))
            Files.move(temp.toPath(), file.toPath())
        } catch (e: FileAlreadyExistsException) {
            // The window and the MCP server started together; take the other's key.
            return read()
        } finally {
            temp.delete()
        }
        return fresh
    }

    /** Why money figures are left out of what is sent to the phone; null when they are sent. */
    fun moneyHeld(): String? = if (runCatching { isEncryptedSyncKey(key()) }.getOrDefault(true)) {
        null
    } else {
        "not sent to the phone, as the sync key is not encrypted. Press New key and paste it into the phone."
    }

    private val editsFile = File(dir, "routine-edits.jsonl")
    private val editsSentFile = File(dir, "routine-edits-sent")

    /** The newest change made here to each routine's window. */
    fun routineEdits(): Map<String, RoutineEdit> = if (!editsFile.isFile) emptyMap() else
        editsFile.readLines().mapNotNull(RoutineEdit::parse).associateBy { it.routine }

    /** Kept on disk, so it still reaches the phone after being offline. */
    @Synchronized
    fun editRoutine(edit: RoutineEdit) {
        val all = routineEdits() + (edit.routine to edit)
        writeAtomically(editsFile, all.values.joinToString("") { it.toLine() + "\n" })
    }

    private val movesFile = File(dir, "completion-moves.jsonl")
    private val movesSentFile = File(dir, "completion-moves-sent")

    /** Completions moved here, oldest first. */
    fun completionMoves(): List<CompletionMove> = if (!movesFile.isFile) emptyList() else
        movesFile.readLines().mapNotNull(CompletionMove::parse)

    @Synchronized
    fun moveCompletion(move: CompletionMove) {
        writeAtomically(movesFile, (completionMoves() + move).joinToString("") { it.toLine() + "\n" })
    }

    private fun sendMoves(remote: Firestore): Int {
        val sent = if (movesSentFile.isFile) movesSentFile.readLines().toSet() else emptySet()
        val waiting = completionMoves().filter { "${remote.id} ${it.id}" !in sent }
        var done = sent
        waiting.forEach {
            remote.completionMove(it)
            done = done + "${remote.id} ${it.id}"
            writeAtomically(movesSentFile, done.joinToString("\n"))
        }
        return waiting.size
    }

    private val eventsFile = File(dir, "event-requests.jsonl")
    private val eventsSentFile = File(dir, "event-requests-sent")

    /** Calendar changes asked for here, oldest first. */
    fun eventRequests(): List<EventRequest> = if (!eventsFile.isFile) emptyList() else
        eventsFile.readLines().mapNotNull(EventRequest::parse)

    /** Those older than a month have long reached the phone, or never will, and are dropped. */
    @Synchronized
    fun requestEvent(request: EventRequest) {
        dir.mkdirs()
        // The window and the MCP server both add to this file.
        RandomAccessFile(File(dir, "events.lock"), "rw").use { file ->
            file.channel.lock().use {
                val kept = eventRequests().filter { request.at - it.at < 31 * 86_400_000L }
                writeAtomically(eventsFile, (kept + request).joinToString("") { it.toLine() + "\n" })
            }
        }
    }

    private fun sendEventRequests(remote: Firestore): Int {
        val sent = if (eventsSentFile.isFile) eventsSentFile.readLines().toSet() else emptySet()
        val waiting = eventRequests().filter { "${remote.id} ${it.id}" !in sent }
        var done = sent
        waiting.forEach {
            remote.eventRequest(it)
            done = done + "${remote.id} ${it.id}"
            writeAtomically(eventsSentFile, done.joinToString("\n"))
        }
        return waiting.size
    }

    private val defsFile = File(dir, "routine-defs.jsonl")
    private val defsSentFile = File(dir, "routine-defs-sent")

    /** Routines added or changed here, oldest first. */
    fun routineDefs(): List<RoutineDef> = if (!defsFile.isFile) emptyList() else
        defsFile.readLines().mapNotNull(RoutineDef::parse)

    /** All are kept, not only the newest: a change builds on the one before it. */
    @Synchronized
    fun defineRoutine(def: RoutineDef) {
        writeAtomically(defsFile, (routineDefs() + def).joinToString("") { it.toLine() + "\n" })
    }

    private fun sendRoutineDefs(remote: Firestore): Int {
        val sent = if (defsSentFile.isFile) defsSentFile.readLines().toSet() else emptySet()
        val waiting = routineDefs().filter { "${remote.id} ${it.id}" !in sent }
        var done = sent
        waiting.forEach {
            remote.routineDef(it)
            done = done + "${remote.id} ${it.id}"
            writeAtomically(defsSentFile, done.joinToString("\n"))
        }
        return waiting.size
    }

    private fun sendRoutineEdits(remote: Firestore): Int {
        val sent = if (editsSentFile.isFile) editsSentFile.readLines().toSet() else emptySet()
        val waiting = routineEdits().values.filter { "${remote.id} ${it.id}" !in sent }
        var done = sent
        waiting.forEach {
            remote.routineEdit(it)
            done = done + "${remote.id} ${it.id}"
            writeAtomically(editsSentFile, done.joinToString("\n"))
        }
        return waiting.size
    }

    /**
     * Revokes the current key, deleting what is stored under it, and makes another
     * for the phone. The old one stays unless that worked, so it can be tried
     * again. Null when it worked.
     */
    @Synchronized
    fun newKey(store: TaskStore): String? {
        val project = project ?: return "Sync is off: no google-services.json in this build"
        try {
            val old = Firestore(project, key(), endpoint)
            // What the phone sent and was not read yet. It fails if already revoked.
            runCatching {
                store.sync(old)
                AttachmentStore(dir).pull(old)
            }
            old.revoke()
            writeAtomically(File(dir, "sync-key"), cipher.encrypt(newPairingCode()))
        } catch (e: Exception) {
            return e.message ?: "Sync failed"
        }
        announced = false
        toldPhone = null
        snapshotAt = null
        return sync(store)
    }

    /** This build cannot sync at all. */
    val off: Boolean get() = project == null

    /** Null when it worked, otherwise what to show. The phone's snapshot is read at most every five minutes. */
    @Synchronized
    fun sync(store: TaskStore, freshSnapshot: Boolean = false): String? {
        val project = project ?: return "Sync is off: no google-services.json in this build"
        return try {
            // A snapshot an earlier version left readable.
            sealFile(snapshotFile, cipher)
            val remote = Firestore(project, key(), endpoint)
            if (!announced) {
                toldPhone = told()
                remote.announce(outbox(dir, cipher))
                announced = true
            }
            // Changes made here reach a closed app; quietly, as they need no answer.
            if (store.sync(remote) + sendRoutineDefs(remote) + sendRoutineEdits(remote) + sendMoves(remote) + sendEventRequests(remote) > 0) push(urgent = false)
            // Files from the phone; then tell it what is here now.
            AttachmentStore(dir).pull(remote)
            val current = told()
            if (current != toldPhone) {
                remote.announce(outbox(dir, cipher))
                toldPhone = current
                push(urgent = false)
            }
            val at = snapshotAt
            if (freshSnapshot || at == null || now() - at >= SNAPSHOT_EVERY_MS) {
                remote.getSnapshot()?.let {
                    // Checked first, so a bad one never replaces a good one.
                    PhoneSnapshot.fromJson(it)
                    writeSealed(snapshotFile, it, cipher)
                }
                snapshotAt = now()
            }
            lastSynced = now()
            null
        } catch (e: SyncException) {
            e.message
        } catch (e: Exception) {
            "Sync failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** What the phone is shown about attachments and proposals. */
    private fun told(): String = AttachmentStore(dir).let { it.outboxFiles().toString() + it.outboxProposals() }

    /** Sends a new suggestion, and what became of requests, to where the phone reads it. Null when it worked. */
    @Synchronized
    fun publishSuggestion(): String? {
        val project = project ?: return "Sync is off: no google-services.json in this build"
        return try {
            Firestore(project, key(), endpoint).announce(outbox(dir, cipher))
            pushNews()
            null
        } catch (e: Exception) {
            e.message ?: "Sync failed"
        }
    }

    /**
     * A new answer is pushed urgently, as the phone notifies it; a request that
     * ended without one quietly; one still under way not at all.
     */
    private fun pushNews() {
        val suggestion = Suggestion.load(dir)?.id.orEmpty()
        val finished = loadStatuses(dir).lastOrNull { it.finished }?.id.orEmpty()
        val file = File(dir, "pushed")
        val before = if (file.isFile) file.readText().split("\n") else listOf("", "")
        val answered = suggestion != before.getOrElse(0) { "" }
        if (!answered && finished == before.getOrElse(1) { "" }) return
        // A push that failed is not repeated: the phone's own tick still gets there.
        push(urgent = answered)
        writeAtomically(file, "$suggestion\n$finished")
    }

    private fun push(urgent: Boolean) {
        val file = File(dir, PUSH_TOKEN_FILE)
        val token = file.takeIf { it.isFile }?.readText()?.trim().orEmpty()
        if (token.isEmpty()) return
        if (push.send(token, urgent) == Push.Outcome.GONE) file.delete()
    }

    /** The phone's last snapshot, if one has arrived. */
    fun snapshot(): PhoneSnapshot? =
        runCatching { PhoneSnapshot.fromJson(readSealed(snapshotFile, cipher)) }.getOrNull()

    private companion object {
        const val SNAPSHOT_EVERY_MS = 5 * 60 * 1000L
    }
}
