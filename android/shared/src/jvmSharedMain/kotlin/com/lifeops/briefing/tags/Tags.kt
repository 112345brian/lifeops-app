package com.lifeops.briefing.tags

import com.lifeops.briefing.pins.HIDDEN_TAG
import com.lifeops.briefing.calendar.TAG_CALENDAR_KEY
import com.lifeops.briefing.colourArgb
import com.lifeops.briefing.scheduling.isInbox
import com.lifeops.briefing.scheduling.tagHoursChange
import com.lifeops.briefing.sync.SyncTask

/*
 * Tags. A task carries any number of them by name ([SyncTask.tags]), in the
 * order they were added; where two disagree, the earlier one wins. A tag's
 * settings are synced settings:
 *
 *   listcolour:<name>   its colour; this row is the tag, so it can stand unused,
 *                       and a blank value says it was deleted
 *   list:<name>         its scheduling hours, read by HourSets
 *   tagpriority:<name>  -1 to 2
 *   taglength:<name>    the usual length in minutes
 *   tagcalendar:<name>  where its tasks are copied, see chosenCalendar
 *
 * The first two keys are those lists used, so each old list is a tag with its
 * colour and hours, and a device that still has lists reads them.
 * A name that tasks carry is always a tag, recorded or not.
 */

private const val COLOUR = "listcolour:"
private const val HOURS = "list:"
private const val PRIORITY = "tagpriority:"
private const val LENGTH = "taglength:"
const val MAX_TAG_NAME = 60
const val MAX_TAG_MINUTES = 1440L

/** [SyncTask.prioritySource]: the task's own unless it is 0, so tags may fill it. */
const val PRIORITY_AUTO = 0
/** The priority is a tag's, and follows the tag. */
const val PRIORITY_FROM_TAG = 1
/** The user chose it, Normal included. */
const val PRIORITY_PICKED = 2

/** [TagAction.Change] value that takes a tag's priority away. */
const val NO_PRIORITY = Int.MIN_VALUE

val TAG_PALETTE: List<String> = listOf(
    "#1976D2", "#D32F2F", "#388E3C", "#F57C00", "#7B1FA2", "#00897B",
    "#C2185B", "#795548", "#AFB42B", "#3949AB", "#0097A7", "#FBC02D",
)

data class TagInfo(val name: String, val colour: String, val priority: Int? = null, val minutes: Long? = null) {
    val argb: Long get() = colourArgb(colour) ?: colourArgb(TAG_PALETTE[0])!!
}

/** A tag name as stored, or null when nothing is left of it. */
fun cleanTag(text: String?): String? = text?.replace("\u0000", "")?.replace('\n', ' ')?.replace('\r', ' ')
    ?.trim()?.trimStart('#')?.trim()?.take(MAX_TAG_NAME)?.trim()?.takeIf { it.isNotEmpty() }

/** Cleaned names, in order, each once whatever its case. */
fun cleanTags(names: Collection<String?>): List<String> =
    names.mapNotNull(::cleanTag).distinctBy { it.lowercase() }

/** [names] cleaned, each spelled as the tag in [known] it names. */
fun matchTags(names: Collection<String?>, known: Collection<String>): List<String> =
    cleanTags(names).map { name -> known.firstOrNull { it.equals(name, ignoreCase = true) } ?: name }

/** Tags as one line of text each; null for none. */
fun encodeTags(tags: List<String>): String? = tags.joinToString("\n").takeIf { it.isNotEmpty() }

fun decodeTags(text: String?): List<String> = text?.split('\n')?.filter { it.isNotBlank() }.orEmpty().distinct()

private fun priorityOf(stored: Map<String, String>, name: String): Int? =
    stored[PRIORITY + name]?.toIntOrNull()?.takeIf { it in -1..2 }

private fun minutesOf(stored: Map<String, String>, name: String): Long? =
    stored[LENGTH + name]?.toLongOrNull()?.takeIf { it in 1..MAX_TAG_MINUTES }

/** The first of [tags] with a usual length wins. */
fun tagMinutes(tags: List<String>, known: List<TagInfo>): Long? =
    tags.firstNotNullOfOrNull { name -> known.firstOrNull { it.name == name }?.minutes }

fun tagPriority(tags: List<String>, known: List<TagInfo>): Int? =
    tags.firstNotNullOfOrNull { name -> known.firstOrNull { it.name == name }?.priority }

/** Every tag, by name: those recorded and those only tasks carry. Two never share
 * a colour unless the user chose so or there are more tags than colours. */
fun allTags(stored: Map<String, String>, taskNames: Collection<String>): List<TagInfo> {
    val recorded = stored.filter { (key, value) -> key.startsWith(COLOUR) && colourArgb(value) != null }
        .mapKeys { it.key.removePrefix(COLOUR) }.filterKeys { it.isNotBlank() }
    val used = recorded.values.mapTo(mutableListOf()) { it.uppercase() }
    val others = taskNames.filter { it.isNotBlank() && it !in recorded }.distinct().sorted()
    val given = others.associateWith { nextColour(used).also(used::add) }
    return (recorded + given).map { TagInfo(it.key, it.value, priorityOf(stored, it.key), minutesOf(stored, it.key)) }
        .sortedWith(compareBy<TagInfo> { it.name.lowercase() }.thenBy { it.name })
}

/** The palette colour used least, the first of those. */
fun nextColour(used: Collection<String>): String =
    TAG_PALETTE.minBy { colour -> used.count { it.equals(colour, ignoreCase = true) } }

/** Why [name] cannot be given to a tag, or null. [renaming] is its name now. */
fun tagNameProblem(name: String, tags: List<TagInfo>, renaming: String? = null): String? {
    val clean = cleanTag(name) ?: return "Name it"
    return when {
        isInbox(clean) -> "Inbox is taken"
        tags.any { it.name != renaming && it.name.equals(clean, ignoreCase = true) } -> "Name is taken"
        else -> null
    }
}

/*
 * What tags give a task is written into it, so that everything that sorts, plans
 * and shows reads it with no more work; [SyncTask.prioritySource] and
 * [SyncTask.estimateGuessed] say what may be written over. Hours and colour are
 * looked up as they are used and never written.
 */
fun SyncTask.withTagDefaults(stored: Map<String, String>): SyncTask {
    if (completed) return this
    var task = this
    if (prioritySource != PRIORITY_PICKED && (prioritySource == PRIORITY_FROM_TAG || priority == 0)) {
        val given = tags.firstNotNullOfOrNull { priorityOf(stored, it) }
        if (given != null) {
            task = task.copy(priority = given, prioritySource = PRIORITY_FROM_TAG)
        } else if (prioritySource == PRIORITY_FROM_TAG) {
            task = task.copy(priority = 0, prioritySource = PRIORITY_AUTO)
        }
    }
    // A total the app worked out; one broken into steps is the total of them.
    if (estimateGuessed && shape == null) {
        tags.firstNotNullOfOrNull { minutesOf(stored, it) }?.let {
            task = task.copy(estimatedDurationMillis = it * 60_000)
        }
    }
    return task
}

fun applyTagDefaults(tasks: List<SyncTask>, stored: Map<String, String>): List<SyncTask> =
    tasks.map { it.withTagDefaults(stored) }

/** [after] with a priority that was changed marked as the user's. */
fun ownPriority(before: SyncTask, after: SyncTask): SyncTask =
    if (after.priority != before.priority && after.prioritySource == before.prioritySource) {
        after.copy(prioritySource = PRIORITY_PICKED)
    } else {
        after
    }

sealed interface TagAction {
    data class Create(
        val name: String, val colour: String? = null, val hours: String = "",
        val priority: Int? = null, val minutes: Long? = null,
    ) : TagAction

    /** Anything left null stays. [hours] is a set id or ids, [com.lifeops.briefing.scheduling.ANY_TIME],
     * or blank for the default. [NO_PRIORITY] and 0 [minutes] take the setting away. */
    data class Change(
        val name: String, val newName: String? = null, val colour: String? = null, val hours: String? = null,
        val priority: Int? = null, val minutes: Long? = null,
    ) : TagAction

    /** Takes the tag off everything; nothing is deleted. */
    data class Delete(val name: String) : TagAction

    /** Gives the tags only tasks carry a colour that then stays. */
    data object Record : TagAction
}

/** What an action changes. Apply the task changes before [settings], so that an
 * old name is never left on a task after its tag is gone. */
data class TagEdit(
    val tasks: Map<String, (SyncTask) -> SyncTask> = emptyMap(),
    val settings: Map<String, String> = emptyMap(),
    /** Stamps [settings] as this old, so that a choice made anywhere wins; null is now. */
    val stamp: Long? = null,
)

/** Throws [IllegalArgumentException] with words for the user when [action] cannot be done. */
fun tagEdit(action: TagAction, stored: Map<String, String>, tasks: List<SyncTask>): TagEdit {
    val tags = allTags(stored, tasks.flatMap { it.tags })
    fun existing(name: String) = requireNotNull(tags.firstOrNull { it.name == name }) { "No tag called $name" }
    fun changeable(name: String) = existing(name).also { require(!isInbox(it.name)) { "Inbox cannot be changed" } }
    fun checked(colour: String) = colour.uppercase().also { require(colourArgb(it) != null) { "Give the colour as #RRGGBB" } }
    fun priority(name: String, value: Int): Map<String, String> {
        if (value == NO_PRIORITY) return mapOf(PRIORITY + name to "")
        require(value in -1..2) { "Priority is -1 to 2" }
        return mapOf(PRIORITY + name to "$value")
    }
    fun length(name: String, value: Long): Map<String, String> {
        require(value in 0..MAX_TAG_MINUTES) { "Minutes are 0 to $MAX_TAG_MINUTES" }
        return mapOf(LENGTH + name to if (value == 0L) "" else "$value")
    }
    fun retagged(name: String, to: String?): Map<String, (SyncTask) -> SyncTask> =
        tasks.filter { name in it.tags }.associate { task ->
            task.id to { it: SyncTask -> it.copy(tags = it.tags.mapNotNull { tag -> if (tag == name) to else tag }.distinct()) }
        }
    return when (action) {
        is TagAction.Create -> {
            tagNameProblem(action.name, tags)?.let { throw IllegalArgumentException(it) }
            val name = cleanTag(action.name)!!
            val colour = action.colour?.let(::checked) ?: nextColour(tags.map { it.colour })
            TagEdit(settings = mapOf(COLOUR + name to colour) + tagHoursChange(name, action.hours) +
                action.priority?.let { priority(name, it) }.orEmpty() + action.minutes?.let { length(name, it) }.orEmpty())
        }
        is TagAction.Change -> {
            val was = existing(action.name)
            val name = action.newName?.let { cleanTag(it) ?: "" } ?: was.name
            val colour = action.colour?.let(::checked) ?: was.colour
            val changed = action.priority?.let { priority(name, it) }.orEmpty() +
                action.minutes?.let { length(name, it) }.orEmpty() +
                action.hours?.let { tagHoursChange(name, it) }.orEmpty()
            if (name == was.name) {
                TagEdit(settings = mapOf(COLOUR + name to colour) + changed)
            } else {
                changeable(was.name)
                tagNameProblem(name, tags, renaming = was.name)?.let { throw IllegalArgumentException(it) }
                val carried = listOf(HOURS, PRIORITY, LENGTH, HIDDEN_TAG).associate { it + name to stored[it + was.name].orEmpty() }
                val gone = listOf(COLOUR, HOURS, PRIORITY, LENGTH, HIDDEN_TAG).associate { it + was.name to "" }
                val calendar = stored[TAG_CALENDAR_KEY + was.name]?.let {
                    mapOf(TAG_CALENDAR_KEY + was.name to "", TAG_CALENDAR_KEY + name to it)
                }.orEmpty()
                TagEdit(retagged(was.name, name), gone + carried + changed + calendar + (COLOUR + name to colour))
            }
        }
        is TagAction.Delete -> {
            val was = changeable(action.name)
            val calendar = (TAG_CALENDAR_KEY + was.name).takeIf { it in stored }?.let { mapOf(it to "") }.orEmpty()
            TagEdit(retagged(was.name, null), listOf(COLOUR, HOURS, PRIORITY, LENGTH, HIDDEN_TAG).associate { it + was.name to "" } + calendar)
        }
        TagAction.Record -> TagEdit(
            settings = tags.filter { COLOUR + it.name !in stored }.associate { COLOUR + it.name to it.colour },
            stamp = 1,
        )
    }
}

/** The rows that make tags of the names tasks and default hours already use. */
fun tagsFromNames(stored: Map<String, String>, taskNames: Collection<String?>): Map<String, String> {
    val withHours = stored.filter { (key, value) -> key.startsWith(HOURS) && value.isNotBlank() }
        .keys.map { it.removePrefix(HOURS) }
    return allTags(stored, taskNames.filterNotNull() + withHours).filter { COLOUR + it.name !in stored }
        .associate { COLOUR + it.name to it.colour }
}
