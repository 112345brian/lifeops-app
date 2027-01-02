package com.lifeops.briefing.ui

import androidx.compose.ui.graphics.vector.ImageVector

/** A mark the notes' buttons can put in, as Markdown. Markdown has no underline, so none is offered. */
enum class NoteFormat(val label: String, val mark: String) {
    BOLD("Bold", "B"), ITALIC("Italic", "I"), STRIKE("Strikethrough", "S"),
    NUMBERED("Numbered list", "1."), BULLET("Bulleted list", "-"), CHECKLIST("Checklist", "- [ ]"), LINK("Link", "[]");

    /** Null where the button is its letter. */
    val icon: ImageVector?
        get() = when (this) {
            NUMBERED -> FormIcons.Numbered
            BULLET -> FormIcons.Bulleted
            CHECKLIST -> FormIcons.Subtasks
            LINK -> FormIcons.Link
            else -> null
        }
}

/** Notes after a mark, and what is then selected. */
data class NoteEdit(val text: String, val start: Int, val end: Int)

private val LIST_MARK = Regex("^(\\s*)(- \\[[ xX]] |[-*] |\\d+\\. )")

/** Puts [format] round the selection, or before each of its lines; a mark already there is taken off. */
fun formatNotes(text: String, start: Int, end: Int, format: NoteFormat): NoteEdit {
    val from = minOf(start, end).coerceIn(0, text.length)
    val to = maxOf(start, end).coerceIn(0, text.length)
    return when (format) {
        NoteFormat.BOLD -> wrap(text, from, to, "**")
        NoteFormat.ITALIC -> wrap(text, from, to, "*")
        NoteFormat.STRIKE -> wrap(text, from, to, "~~")
        NoteFormat.LINK -> link(text, from, to)
        else -> list(text, from, to, format)
    }
}

private fun wrap(text: String, from: Int, to: Int, mark: String): NoteEdit {
    var before = 0
    while (from - before > 0 && text[from - before - 1] == mark[0]) before++
    var after = 0
    while (to + after < text.length && text[to + after] == mark[0]) after++
    val around = minOf(before, after)
    // One star is italic and two are bold, so three are both.
    val on = if (mark == "*") around % 2 == 1 else around >= mark.length
    val size = mark.length
    return if (on) {
        NoteEdit(text.removeRange(to, to + size).removeRange(from - size, from), from - size, to - size)
    } else {
        NoteEdit(text.substring(0, from) + mark + text.substring(from, to) + mark + text.substring(to), from + size, to + size)
    }
}

private fun link(text: String, from: Int, to: Int): NoteEdit {
    val words = text.substring(from, to).ifEmpty { "text" }
    val made = "[$words](url)"
    val out = text.substring(0, from) + made + text.substring(to)
    // What is still to be typed is left selected: the words, else the address.
    val at = if (from == to) from + 1 else from + words.length + 3
    return NoteEdit(out, at, at + if (from == to) words.length else 3)
}

private fun list(text: String, from: Int, to: Int, format: NoteFormat): NoteEdit {
    val first = if (from == 0) 0 else text.lastIndexOf('\n', from - 1) + 1
    // A selection ending just after a line break does not take the next line with it.
    val reach = if (to > from && text[to - 1] == '\n') to - 1 else to
    val last = text.indexOf('\n', reach).let { if (it < 0) text.length else it }
    val lines = text.substring(first, last).split('\n')
    fun kind(line: String): NoteFormat? = LIST_MARK.find(line)?.groupValues?.get(2)?.let {
        when {
            it.startsWith("- [") -> NoteFormat.CHECKLIST
            it[0].isDigit() -> NoteFormat.NUMBERED
            else -> NoteFormat.BULLET
        }
    }
    val off = lines.all { kind(it) == format }
    val changed = lines.mapIndexed { index, line ->
        val bare = LIST_MARK.replace(line, "$1")
        if (off) return@mapIndexed bare
        val mark = if (format == NoteFormat.NUMBERED) "${index + 1}. " else "${format.mark} "
        mark + bare
    }.joinToString("\n")
    val out = text.substring(0, first) + changed + text.substring(last)
    if (from != to) return NoteEdit(out, first, first + changed.length)
    val at = (from + changed.length - (last - first)).coerceIn(first, first + changed.length)
    return NoteEdit(out, at, at)
}
