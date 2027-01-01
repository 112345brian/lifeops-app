package com.lifeops.briefing.lists

import com.lifeops.briefing.colourArgb
import com.lifeops.briefing.scheduling.isInbox
import com.lifeops.briefing.scheduling.listChange
import com.lifeops.briefing.sync.SyncTask

/*
 * Lists. A task is filed in one by name ([SyncTask.listName]). The list itself is
 * the synced setting "listcolour:<name>", so it syncs as the scheduling hours do
 * and can stand empty; a blank value says it was deleted. Its default hours are
 * the setting "list:<name>" that [com.lifeops.briefing.scheduling.HourSets] reads.
 * A name that tasks carry is always a list, recorded or not.
 */

private const val COLOUR = "listcolour:"
private const val HOURS = "list:"
const val MAX_LIST_NAME = 60

val LIST_PALETTE: List<String> = listOf(
    "#1976D2", "#D32F2F", "#388E3C", "#F57C00", "#7B1FA2", "#00897B",
    "#C2185B", "#795548", "#AFB42B", "#3949AB", "#0097A7", "#FBC02D",
)

data class ListInfo(val name: String, val colour: String) {
    val argb: Long get() = colourArgb(colour) ?: colourArgb(LIST_PALETTE[0])!!
}

/** A list name as stored, or null when nothing is left of it. */
fun cleanListName(text: String?): String? =
    text?.replace("\u0000", "")?.trim()?.take(MAX_LIST_NAME)?.trim()?.takeIf { it.isNotEmpty() }

/** Every list, by name: those recorded and those only tasks name. Two never share
 * a colour unless the user chose so or there are more lists than colours. */
fun taskLists(stored: Map<String, String>, taskNames: Collection<String?>): List<ListInfo> {
    val recorded = stored.filter { (key, value) -> key.startsWith(COLOUR) && colourArgb(value) != null }
        .mapKeys { it.key.removePrefix(COLOUR) }.filterKeys { it.isNotBlank() }
    val used = recorded.values.mapTo(mutableListOf()) { it.uppercase() }
    val others = taskNames.filterNotNull().filter { it.isNotBlank() && it !in recorded }.distinct().sorted()
    val given = others.associateWith { nextColour(used).also(used::add) }
    return (recorded + given).map { ListInfo(it.key, it.value) }
        .sortedWith(compareBy<ListInfo> { it.name.lowercase() }.thenBy { it.name })
}

/** The palette colour used least, the first of those. */
fun nextColour(used: Collection<String>): String =
    LIST_PALETTE.minBy { colour -> used.count { it.equals(colour, ignoreCase = true) } }

/** Why [name] cannot be given to a list, or null. [renaming] is its name now. */
fun listNameProblem(name: String, lists: List<ListInfo>, renaming: String? = null): String? {
    val clean = cleanListName(name) ?: return "Give the list a name"
    return when {
        isInbox(clean) -> "Inbox is taken"
        lists.any { it.name != renaming && it.name.equals(clean, ignoreCase = true) } -> "There is already a list called $clean"
        else -> null
    }
}

/** What becomes of a deleted list's tasks. */
sealed interface ListFate {
    /** All of them move to [list], or to none. */
    data class Move(val list: String? = null) : ListFate
    /** The open ones are deleted; finished ones are kept, in no list. */
    data object DeleteOpen : ListFate
}

sealed interface ListAction {
    data class Create(val name: String, val colour: String? = null, val hours: String = "") : ListAction
    /** Anything left null stays. [hours] is a set id or ids, [com.lifeops.briefing.scheduling.ANY_TIME], or blank for the default. */
    data class Change(val name: String, val newName: String? = null, val colour: String? = null, val hours: String? = null) : ListAction
    data class Delete(val name: String, val fate: ListFate) : ListAction
    /** Gives the lists only tasks name a colour that then stays. */
    data object Record : ListAction
}

/** What an action changes. Apply the task changes before [settings], so that an
 * old name is never left on a task after its list is gone. */
data class ListEdit(
    val tasks: Map<String, (SyncTask) -> SyncTask> = emptyMap(),
    val delete: List<String> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
    /** Stamps [settings] as this old, so that a choice made anywhere wins; null is now. */
    val stamp: Long? = null,
)

/** Throws [IllegalArgumentException] with words for the user when [action] cannot be done. */
fun listEdit(action: ListAction, stored: Map<String, String>, tasks: List<SyncTask>): ListEdit {
    val lists = taskLists(stored, tasks.map { it.listName })
    fun existing(name: String) = requireNotNull(lists.firstOrNull { it.name == name }) { "No list called $name" }
    fun changeable(name: String) = existing(name).also { require(!isInbox(it.name)) { "Inbox cannot be changed" } }
    fun checked(colour: String) = colour.uppercase().also { require(colourArgb(it) != null) { "Give the colour as #RRGGBB" } }
    fun hours(name: String, value: String) = listChange(name, value)
    fun inList(name: String) = tasks.filter { it.listName == name }
    fun moved(which: List<SyncTask>, to: String?): Map<String, (SyncTask) -> SyncTask> =
        which.associate { task -> task.id to { it: SyncTask -> it.copy(listName = to) } }
    return when (action) {
        is ListAction.Create -> {
            listNameProblem(action.name, lists)?.let { throw IllegalArgumentException(it) }
            val name = cleanListName(action.name)!!
            val colour = action.colour?.let(::checked) ?: nextColour(lists.map { it.colour })
            ListEdit(settings = mapOf(COLOUR + name to colour) + hours(name, action.hours))
        }
        is ListAction.Change -> {
            val was = existing(action.name)
            val name = action.newName?.let { cleanListName(it) ?: "" } ?: was.name
            val colour = action.colour?.let(::checked) ?: was.colour
            if (name == was.name) {
                ListEdit(settings = mapOf(COLOUR + name to colour) + action.hours?.let { hours(name, it) }.orEmpty())
            } else {
                changeable(was.name)
                listNameProblem(name, lists, renaming = was.name)?.let { throw IllegalArgumentException(it) }
                val newHours = action.hours?.let { hours(name, it) }
                    ?: mapOf(HOURS + name to stored[HOURS + was.name].orEmpty())
                ListEdit(
                    tasks = moved(inList(was.name), name),
                    settings = mapOf(COLOUR + name to colour, COLOUR + was.name to "", HOURS + was.name to "") + newHours,
                )
            }
        }
        is ListAction.Delete -> {
            val was = changeable(action.name)
            val gone = mapOf(COLOUR + was.name to "", HOURS + was.name to "")
            when (val fate = action.fate) {
                is ListFate.Move -> {
                    fate.list?.let { require(it != was.name) { "Pick another list" }; existing(it) }
                    ListEdit(tasks = moved(inList(was.name), fate.list), settings = gone)
                }
                ListFate.DeleteOpen -> {
                    val (done, open) = inList(was.name).partition { it.completed }
                    ListEdit(tasks = moved(done, null), delete = open.map { it.id }, settings = gone)
                }
            }
        }
        ListAction.Record -> ListEdit(
            settings = lists.filter { COLOUR + it.name !in stored }.associate { COLOUR + it.name to it.colour },
            stamp = 1,
        )
    }
}

/** The rows that make lists of the names tasks and default hours already use. */
fun listsFromNames(stored: Map<String, String>, taskNames: Collection<String?>): Map<String, String> {
    val withHours = stored.filter { (key, value) -> key.startsWith(HOURS) && value.isNotBlank() }
        .keys.map { it.removePrefix(HOURS) }
    return taskLists(stored, taskNames + withHours).filter { COLOUR + it.name !in stored }
        .associate { COLOUR + it.name to it.colour }
}
