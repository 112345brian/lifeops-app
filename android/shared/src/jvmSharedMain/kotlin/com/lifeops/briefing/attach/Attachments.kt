package com.lifeops.briefing.attach

import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.security.MessageDigest

/*
 * Files, links and notes attached to a task, for "Break down". They travel between
 * the phone and the computer as lines among the task changes; a file's bytes go
 * apart, in chunks, and are deleted from the cloud once the computer has them.
 * Everything here is stored unencrypted, and all of it is untrusted data.
 */

/** Firestore's free tier holds 1 GiB; a file waits there only until the computer takes it. */
const val MAX_ATTACHMENT_BYTES = 10L * 1024 * 1024
const val MAX_TASK_ATTACHMENT_BYTES = 30L * 1024 * 1024
const val MAX_ATTACHMENTS = 20
/** Under the 1 MiB a document may hold; firestore.rules allows 700 KiB. */
const val CHUNK_BYTES = 700_000
private const val MAX_TEXT = 2000
private const val MAX_NAME = 120

/** File types Claude can read. Word and OpenDocument files are turned into text first. */
private val PLAIN_TYPES = setOf("pdf", "png", "jpg", "jpeg", "gif", "webp", "txt", "md", "tex", "csv")
private val DOCUMENT_TYPES = setOf("docx", "odt")
private val ID = Regex("[A-Za-z0-9-]{8,40}")

/** The extension a file called [name] is kept under on the computer, or null if it cannot be attached. */
fun storedExtension(name: String): String? {
    val extension = name.substringAfterLast('.', "").lowercase()
    return when (extension) {
        in PLAIN_TYPES -> extension
        in DOCUMENT_TYPES -> "txt"
        else -> null
    }
}

/** For a name that came without an extension. */
fun extensionForMime(mime: String?): String? = when (mime?.lowercase()) {
    "application/pdf" -> "pdf"
    "image/png" -> "png"
    "image/jpeg" -> "jpg"
    "image/gif" -> "gif"
    "image/webp" -> "webp"
    "text/plain" -> "txt"
    "text/markdown" -> "md"
    "text/csv" -> "csv"
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
    "application/vnd.oasis.opendocument.text" -> "odt"
    else -> null
}

/** No control or formatting characters, one line, and not long. */
fun cleanLine(text: String, max: Int): String =
    text.map { c ->
        if (c.isISOControl() || c.category == CharCategory.FORMAT || c.category == CharCategory.LINE_SEPARATOR ||
            c.category == CharCategory.PARAGRAPH_SEPARATOR
        ) ' ' else c
    }.joinToString("").trim().take(max).trim()

/** A file name made [cleanLine], cut short without losing its extension. */
fun cleanName(name: String): String {
    val line = cleanLine(name, 1000)
    if (line.length <= MAX_NAME) return line
    val extension = line.substringAfterLast('.', "").take(10)
    return line.take(MAX_NAME - extension.length - 1) + "." + extension
}

/** Only web links; anything else is refused. Never opened by an unattended run. */
fun cleanLink(text: String): String? =
    text.trim().takeIf { it.length <= MAX_TEXT && it.matches(Regex("(?i)https?://[^\\s\\p{C}]+")) }

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

fun chunkCount(size: Long): Int = ((size + CHUNK_BYTES - 1) / CHUNK_BYTES).toInt()

enum class Kind {
    FILE,
    LINK,
    /** The user's own words, such as an answer to a question. */
    NOTE,
    /** [Attachment.ref] is the attachment to take away. */
    REMOVE,
    /** [Attachment.ref] is the proposal that was decided, [Attachment.text] how. */
    DECIDED,
}

data class Attachment(
    val id: String,
    val task: String,
    val at: Long,
    val kind: Kind,
    val name: String = "",
    val url: String = "",
    val text: String = "",
    val size: Long = 0,
    val chunks: Int = 0,
    val sha: String = "",
    val ref: String = "",
) {
    /** Something the task actually carries, not a note about one. */
    val isResource get() = kind == Kind.FILE || kind == Kind.LINK || kind == Kind.NOTE

    val label: String
        get() = when (kind) {
            Kind.LINK -> url
            Kind.NOTE -> text
            else -> name
        }

    fun toJson(): JSONObject = JSONObject().put("v", "att").put("id", id).put("task", task).put("t", at).put("k", kind.name)
        .also { o ->
            if (name.isNotEmpty()) o.put("name", name)
            if (url.isNotEmpty()) o.put("url", url)
            if (text.isNotEmpty()) o.put("text", text)
            if (size > 0) o.put("size", size)
            if (chunks > 0) o.put("chunks", chunks)
            if (sha.isNotEmpty()) o.put("sha", sha)
            if (ref.isNotEmpty()) o.put("ref", ref)
        }

    fun toLine(): String = toJson().toString()

    companion object {
        fun from(o: JSONObject): Attachment? {
            if (o.optString("v") != "att") return null
            val id = o.optString("id")
            val task = o.optString("task")
            val at = o.optLong("t")
            val kind = Kind.entries.find { it.name == o.optString("k") } ?: return null
            if (!ID.matches(id) || task.isBlank() || task.length > 200 || at <= 0) return null
            val entry = Attachment(
                id, task, at, kind, cleanName(o.optString("name")), o.optString("url"),
                o.optString("text").take(MAX_TEXT), o.optLong("size"), o.optInt("chunks"), o.optString("sha"),
                o.optString("ref").takeIf(ID::matches).orEmpty(),
            )
            val valid = when (kind) {
                // No chunks and no hash: a file added on the computer, never in the cloud.
                Kind.FILE -> entry.name.isNotEmpty() && storedExtension(entry.name) != null &&
                    entry.size in 1..MAX_ATTACHMENT_BYTES &&
                    ((entry.chunks == 0 && entry.sha.isEmpty()) ||
                        (entry.chunks == chunkCount(entry.size) && entry.sha.matches(Regex("[0-9a-f]{64}"))))
                Kind.LINK -> cleanLink(entry.url) != null
                Kind.NOTE -> entry.text.isNotBlank()
                Kind.REMOVE, Kind.DECIDED -> entry.ref.isNotEmpty()
            }
            return entry.takeIf { valid }
        }

        fun parse(line: String): Attachment? = try {
            (JSONTokener(line.trim()).nextValue() as? JSONObject)?.let(::from)
        } catch (e: JSONException) {
            null
        }
    }
}

/** Changes when anything is added or removed; a proposal made from another set is out of date. */
fun signature(attachments: List<Attachment>): String =
    attachments.filter { it.isResource }.map { it.id }.sorted().joinToString(",")

/** Why [name] of [size] bytes cannot join [already], or null when it can. */
fun attachProblem(name: String, size: Long, already: List<Attachment>): String? = when {
    storedExtension(name) == null -> "Type not supported"
    size <= 0 -> "Empty file"
    size > MAX_ATTACHMENT_BYTES -> "Over 10 MB"
    already.size >= MAX_ATTACHMENTS -> "Too many attachments"
    already.sumOf { it.size } + size > MAX_TASK_ATTACHMENT_BYTES -> "Over 30 MB on this task"
    else -> null
}

/** Where a file's chunks and the lines about attachments go. Every call throws IOException on failure. */
interface FileRemote {
    /** Uploading what is already there succeeds. */
    fun putFile(id: String, bytes: ByteArray)

    /** Null when a chunk is missing. */
    fun getFile(id: String, chunks: Int): ByteArray?

    fun deleteFile(id: String, chunks: Int)

    fun note(note: Attachment)
}
