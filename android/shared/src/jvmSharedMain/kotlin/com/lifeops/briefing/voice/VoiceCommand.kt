package com.lifeops.briefing.voice

import com.lifeops.briefing.tasks.QuickAdd
import com.lifeops.briefing.tasks.QuickWhole
import com.lifeops.briefing.tasks.parseQuickAdd
import java.time.LocalDateTime

/* What one spoken or typed sentence asks for. Anything unclear is Unknown, never a guess. */

sealed interface VoiceCommand {
    data class Add(val task: QuickAdd, val breakDown: Boolean = false) : VoiceCommand
    /** [name] null means the task just added. */
    data class BreakDown(val name: String?) : VoiceCommand
    /** An event, which a command cannot make; [name] may be empty. */
    data class AddEvent(val name: String) : VoiceCommand
    data object Now : VoiceCommand
    data class Done(val name: String) : VoiceCommand
    data class Skip(val name: String) : VoiceCommand
    data class Start(val name: String) : VoiceCommand
    /** [name] null means whatever is running. */
    data class Stop(val name: String?) : VoiceCommand
    data object Undo : VoiceCommand
    data class Unknown(val said: String) : VoiceCommand
}

private const val MAX_COMMAND = 1_000

private fun pattern(regex: String) = Regex(regex, RegexOption.IGNORE_CASE)

private val ADD = listOf(
    pattern("(?:add|create|make)(?: a| an)?(?: new)? task(?: called| named| to)?[: ]+(.+)"),
    // "to" may be left out, but "remind me what ..." asks something.
    pattern(
        "(?:new task|remind me(?!(?: to| about)?$)(?! (?:what|when|where|how|why|who|which|if|whether)\\b)" +
            "(?: to| about)?)[: ]+(.+)",
    ),
    pattern("add[: ]+(?!a task$|a new task$|task$)(.+)"),
)
private val EVENT = listOf(
    pattern("(?:add|create|make|schedule|new)(?: an?)?(?: new)?(?: calendar)? event(?:(?: called| named| for)?[: ]+(.+))?"),
    pattern("(?:add|put) (?!(?:a |an )?(?:new )?task\\b)(.+) (?:to|on|in) (?:my |the )?calendar"),
)
private val NOW = pattern("what(?: matters)?(?: right)? now|what(?:'s| is)? next|what matters|what should i do(?: now| next)?")
private val UNDO = pattern("undo(?: that| it| last)?")
private val STOP = pattern("stop(?:(?: the| my)? timer)?(?:(?: for| on)? (.+))?")
private val START = pattern("start(?:(?: the| a| my)? timer)?(?: for| on)? (.+)")
/** When it was, which is no part of the name. */
private const val TODAY = "(?: today| tonight| this (?:morning|afternoon|evening))?"
private const val I_JUST = "i(?:'ve| have)?(?: just)?"
private val SKIP = listOf(pattern("skip (.+)"), pattern("$I_JUST (?:skipped|missed) (.+?)$TODAY"))
private const val BREAK_IT = "break (?:it|that|this)(?: task)? down"
private val AND_BREAK = pattern("(?:,? (?:and(?: then)?|then)|,|\\.) $BREAK_IT$")
private val BREAK_LAST = pattern(BREAK_IT)
private val BREAK = listOf(pattern("break down (.+)"), pattern("break (.+) down"))
private val DONE = listOf(
    pattern("mark (.+?)(?: as)? (?:done|complete|completed|finished)"),
    pattern("(?:i(?:'ve| have)? )?(?:done with|finished|completed|did|done) (.+)"),
    pattern("(?:finish|complete|tick off|check off) (.+)"),
    pattern("(.+?) (?:is )?done"),
    pattern("$I_JUST (?:went|been|gone) to (.+?)$TODAY"),
)

fun parseVoice(said: String, now: LocalDateTime, wholes: List<QuickWhole> = emptyList()): VoiceCommand {
    val text = said.replace("\u0000", "").replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()
    if (text.length > MAX_COMMAND) return VoiceCommand.Unknown(text)
    val line = text.trimEnd('.', '?', '!', ' ').replace(pattern("^(?:please |hey |ok |okay )+|,? please$"), "")
    fun whole(regex: Regex) = regex.matchEntire(line)

    val asked = AND_BREAK.find(line)
    val adding = asked?.let { line.substring(0, it.range.first).trimEnd('.', ',', ' ') } ?: line
    EVENT.firstNotNullOfOrNull { whole(it) }?.let { return VoiceCommand.AddEvent(it.groupValues[1]) }
    ADD.firstNotNullOfOrNull { it.matchEntire(adding) }
        ?.let { return VoiceCommand.Add(spokenTask(it.groupValues[1], now, wholes), asked != null) }
    if (whole(BREAK_LAST) != null) return VoiceCommand.BreakDown(null)
    BREAK.firstNotNullOfOrNull { whole(it) }?.let { return VoiceCommand.BreakDown(it.groupValues[1]) }
    if (whole(UNDO) != null) return VoiceCommand.Undo
    if (whole(NOW) != null) return VoiceCommand.Now
    whole(STOP)?.let { return VoiceCommand.Stop(it.groupValues[1].ifBlank { null }) }
    whole(START)?.let { return VoiceCommand.Start(it.groupValues[1]) }
    SKIP.firstNotNullOfOrNull { whole(it) }?.let { return VoiceCommand.Skip(it.groupValues[1]) }
    DONE.firstNotNullOfOrNull { whole(it) }?.let { return VoiceCommand.Done(it.groupValues[1]) }
    return VoiceCommand.Unknown(text)
}

private val NUMBERS = listOf(
    "forty five" to 45, "forty-five" to 45, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
    "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10, "eleven" to 11, "twelve" to 12,
    "fifteen" to 15, "twenty" to 20, "thirty" to 30, "forty" to 40,
)
private val NUMBER = "(\\d{1,4}(?:\\.\\d{1,2})?|" + NUMBERS.joinToString("|") { it.first } + ")"
private const val HOURS = "(?:hours?|hrs?)"
private const val MINUTES = "(?:minutes?|mins?)"

private fun number(word: String): String =
    NUMBERS.firstOrNull { it.first.equals(word, ignoreCase = true) }?.second?.toString() ?: word

/** Phrases as a recognizer writes them, in the words [parseQuickAdd] reads. */
private val SPOKEN: List<Pair<Regex, (MatchResult) -> String>> = listOf(
    pattern("\\bhalf an hour\\b") to { _ -> "30min" },
    pattern("\\b(?:an|one|1) hour and a half\\b") to { _ -> "90min" },
    pattern("\\b$NUMBER and a half $HOURS\\b") to { m -> "${number(m.groupValues[1])}.5h" },
    pattern("\\b$NUMBER $HOURS(?: and)? $NUMBER $MINUTES\\b") to
        { m -> "${number(m.groupValues[1])}h${number(m.groupValues[2])}m" },
    pattern("\\ban hour\\b") to { _ -> "1h" },
    pattern("\\b$NUMBER $HOURS\\b") to { m -> "${number(m.groupValues[1])}h" },
    pattern("\\b$NUMBER $MINUTES\\b") to { m -> "${number(m.groupValues[1])}min" },
    pattern("\\b(\\d{1,2}(?::\\d{2})?) ?([ap])\\.? ?m\\b\\.?") to { m -> "${m.groupValues[1]}${m.groupValues[2].lowercase()}m" },
    pattern("\\b(?:with )?(?:a )?(?:deadline|due date)(?: of| is)?\\b") to { _ -> "due" },
    pattern("\\b(?:(high)(?:est)? priority|priority high)\\b") to { _ -> "!high" },
    pattern("\\b(?:(?:urgent|asap) priority|priority (?:urgent|asap))\\b") to { _ -> "!asap" },
)

/** A phrase that was not used goes back into the title as it was said. */
private fun spokenTask(said: String, now: LocalDateTime, wholes: List<QuickWhole>): QuickAdd {
    var line = said.replace(pattern(",(?= (?:for|due|by|deadline|high|\\d|$NUMBER\\b))"), "")
    val changed = mutableListOf<Pair<String, String>>()
    for ((regex, to) in SPOKEN) {
        line = regex.replace(line) { match -> to(match).also { changed += it to match.value } }
    }
    val read = parseQuickAdd(line, now, wholes)
    if (!read.understoodSomething) return QuickAdd(said.trim())
    var title = read.title
    for ((now_, before) in changed.asReversed()) {
        title = title.replaceFirst(Regex("(?<!\\S)${Regex.escape(now_)}(?!\\S)"), Regex.escapeReplacement(before))
    }
    return read.copy(title = title.trimEnd(',', ' '))
}

private fun words(text: String): List<String> =
    text.lowercase().replace(Regex("['\\u2019]"), "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

/**
 * The [items] that [said] may mean: those with exactly that title, else every one whose
 * title holds all its words. More than one is for the user to choose between.
 */
fun <T> matchTitle(said: String, items: List<T>, title: (T) -> String): List<T> {
    val raw = words(said)
    val trimmed = raw.dropWhile { it == "the" || it == "my" }
        .let { if (it.size > 1 && it.last() in listOf("task", "routine", "timer")) it.dropLast(1) else it }
    for (query in listOf(raw, trimmed).distinct()) {
        if (query.isEmpty()) continue
        val exact = items.filter { words(title(it)) == query }
        if (exact.isNotEmpty()) return exact
    }
    if (trimmed.sumOf { it.length } < 3) return emptyList()
    return items.filter { words(title(it)).containsAll(trimmed) }
}
