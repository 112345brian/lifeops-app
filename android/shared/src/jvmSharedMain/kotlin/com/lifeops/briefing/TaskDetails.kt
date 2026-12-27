package com.lifeops.briefing

import com.lifeops.briefing.sync.SyncTask

const val MAX_NOTES = 8192
const val MAX_LOCATION = 200
const val MAX_BUFFER_MINUTES = 1440

/** The colours offered for a task; any other "#RRGGBB" (an imported one) is kept. */
val TASK_COLOURS: List<Pair<String, String>> = listOf(
    "Red" to "#D32F2F", "Orange" to "#F57C00", "Yellow" to "#FBC02D", "Green" to "#388E3C",
    "Blue" to "#1976D2", "Purple" to "#7B1FA2", "Grey" to "#757575",
)

private val HEX = Regex("#[0-9A-Fa-f]{6}")

fun cleanNotes(text: String?): String? =
    text?.replace("\u0000", "")?.replace("\r\n", "\n")?.trim()?.take(MAX_NOTES)?.takeIf { it.isNotEmpty() }

fun cleanLocation(text: String?): String? =
    text?.replace("\u0000", "")?.trim()?.take(MAX_LOCATION)?.takeIf { it.isNotEmpty() }

/** A palette name or "#RRGGBB" as "#RRGGBB"; null when blank or unreadable. */
fun cleanColour(text: String?): String? {
    val value = text?.trim().orEmpty()
    TASK_COLOURS.firstOrNull { it.first.equals(value, ignoreCase = true) }?.let { return it.second }
    return value.takeIf { HEX.matches(it) }?.uppercase()
}

fun cleanBuffer(minutes: Int): Int = minutes.coerceIn(0, MAX_BUFFER_MINUTES)

/** The "#RRGGBB" [colour] as opaque ARGB, or null. */
fun colourArgb(colour: String?): Long? = colour?.takeIf { HEX.matches(it) }?.let { 0xFF000000L or it.drop(1).toLong(16) }

/** What a task carries besides its scheduling. */
data class TaskDetails(
    val notes: String? = null,
    val location: String? = null,
    val colour: String? = null,
    val bufferBeforeMinutes: Int = 0,
    val bufferAfterMinutes: Int = 0,
) {
    fun cleaned() = TaskDetails(
        cleanNotes(notes), cleanLocation(location), cleanColour(colour),
        cleanBuffer(bufferBeforeMinutes), cleanBuffer(bufferAfterMinutes),
    )
}

val SyncTask.details: TaskDetails
    get() = TaskDetails(notes, location, colour, bufferBeforeMinutes, bufferAfterMinutes)

fun SyncTask.withDetails(details: TaskDetails): SyncTask = details.cleaned().let {
    copy(
        notes = it.notes, location = it.location, colour = it.colour,
        bufferBeforeMinutes = it.bufferBeforeMinutes, bufferAfterMinutes = it.bufferAfterMinutes,
    )
}

private val BREAKS = Regex("(?i)<br\\s*/?>|</(p|li|div|h[1-6]|ul|ol)>")
private val ITEMS = Regex("(?i)<li[^>]*>")
private val LINKS = Regex("""(?is)<a\s[^>]*href\s*=\s*["']([^"']*)["'][^>]*>(.*?)</a>""")
private val TAGS = Regex("</?[A-Za-z][^>]*>")

/** FlowSavvy notes are HTML; keeps the text, the list items and where links went. */
fun plainNotes(html: String?): String? {
    if (html == null) return null
    val linked = LINKS.replace(html) {
        val (url, text) = it.destructured
        if (url == text || url.isBlank()) text else "$text ($url)"
    }
    val text = TAGS.replace(BREAKS.replace(ITEMS.replace(linked, "- "), "\n"), "")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
    return cleanNotes(text.replace(Regex("\n{3,}"), "\n\n"))
}
