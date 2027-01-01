package com.lifeops.briefing.ui

import com.lifeops.briefing.data.OwnedTaskEntity
import com.lifeops.briefing.TaskDetails

/** What another app shared, as a task: a short name, and the link and the rest as notes. */
internal data class SharedTask(val name: String, val notes: String)

private const val NAME_MAX = 100
private const val NOTES_MAX = 10_000
private val LINK = Regex("https?://\\S+")

/** [subject] is a shared page's title, which makes the name; without one the first line does. */
internal fun sharedTask(text: CharSequence?, subject: CharSequence?): SharedTask {
    fun clean(value: CharSequence?) = value?.toString().orEmpty().replace("\u0000", "").replace("\r", "").trim()
    fun line(value: String) = value.replace(Regex("\\s+"), " ").trim()
    val body = clean(text).take(NOTES_MAX)
    val heading = line(clean(subject).take(NOTES_MAX))
    val name = heading.ifEmpty {
        body.lineSequence().map { line(LINK.replace(it, "")) }.firstOrNull { it.isNotEmpty() }
            ?: LINK.find(body)?.value?.substringAfter("://")?.substringBefore('/')?.removePrefix("www.").orEmpty()
    }
    // A first line that is the name is not said twice.
    var notes = if (line(body.substringBefore('\n')) == name) body.substringAfter('\n', "").trim() else body
    if (name.length <= NAME_MAX) return SharedTask(name, notes)
    // Too long for a name: all of it stays in the notes.
    notes = if (heading.isEmpty()) body else listOf(heading, notes).filter { it.isNotEmpty() }.joinToString("\n")
    val cut = name.take(NAME_MAX)
    return SharedTask(cut.substringBeforeLast(' ', cut).trim(), notes.take(NOTES_MAX))
}

/** The form has no field for [notes] from outside, so they follow whatever was typed there. */
internal fun TaskDraft.withNotes(notes: String): TaskDraft {
    if (notes.isBlank()) return this
    val details = options.details ?: TaskDetails()
    val all = listOfNotNull(details.notes?.takeIf { it.isNotBlank() }, notes).joinToString("\n\n")
    return copy(options = options.copy(details = details.copy(notes = all)))
}

/** The open tasks a shared file or link can go on, narrowed by [query]. */
internal fun attachable(tasks: List<OwnedTaskEntity>, query: String): List<OwnedTaskEntity> =
    tasks.filter { !it.completed && it.title.contains(query.trim(), ignoreCase = true) }
