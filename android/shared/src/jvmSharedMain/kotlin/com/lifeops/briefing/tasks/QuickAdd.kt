package com.lifeops.briefing.tasks

import com.lifeops.briefing.sync.SyncTask
import org.json.JSONObject
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** Every [every] days, weeks or months; [unit] is "day", "week" or "month". */
data class QuickRepeat(val every: Int, val unit: String, val afterDone: Boolean = false) {
    /** The form the recurrence column stores. A monthly series keeps the day of its first [deadline]. */
    fun toJson(deadline: LocalDateTime?): String = JSONObject().put("every", every).put("unit", unit)
        .apply {
            if (unit == "month" && deadline != null) put("day", deadline.dayOfMonth)
            if (afterDone) put("from", "done")
        }.toString()
}

/** A task that "+name" can add a new one to. */
data class QuickWhole(val id: String, val title: String)

/** The tasks of [tasks] that "+name" may name: the open ones that already have parts. */
fun wholesIn(tasks: List<SyncTask>): List<QuickWhole> =
    tasks.filter { !it.completed && taskTree(tasks).children(it.id).isNotEmpty() }.map { QuickWhole(it.id, it.title) }

/** What one typed line says. A null field was not in the line. [priority] is -1 to 2. */
data class QuickAdd(
    val title: String,
    val minutes: Long? = null,
    val deadline: LocalDateTime? = null,
    val priority: Int? = null,
    val repeat: QuickRepeat? = null,
    /** When it can be started, from "from friday"; midnight when no time was typed. */
    val startAt: LocalDateTime? = null,
    /** From "#school", in the order typed. */
    val tags: List<String> = emptyList(),
    /** The id of the task the new one is to be a part of, from "+name". Whoever saves the task
     * links the two. */
    val partOf: String? = null,
    /** The title of [partOf], to say where the new task goes. */
    val partOfTitle: String? = null,
) {
    val understoodSomething: Boolean
        get() = minutes != null || deadline != null || priority != null || repeat != null || startAt != null ||
            tags.isNotEmpty() || partOf != null

    /** "2 h · From Mon Dec 28 · Due Fri Jan 1, 11:59 PM · High · Every week"; empty when there is nothing to say. */
    fun summary(): String = listOfNotNull(
        minutes?.let(::durationLabel),
        startAt?.let { "From ${(if (it.toLocalTime() == LocalTime.MIDNIGHT) START else DUE).format(it)}" },
        deadline?.let { "Due ${DUE.format(it)}" },
        priority?.let { listOf("Low", "Normal", "High", "ASAP").getOrNull(it + 1) },
        repeat?.let {
            (if (it.every == 1) "Every ${it.unit}" else "Every ${it.every} ${it.unit}s") +
                (if (it.afterDone) " after done" else "")
        },
        tags.takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" },
        partOfTitle?.let { "Part of $it" },
    ).joinToString(" · ")
}

private val TAG = Regex("#\\p{L}[\\p{L}\\p{N}_-]{0,59}")
/** Starts with a letter, so "+1" is never a name. */
private val PART = Regex("\\+\\p{L}.*")
private val DUE = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US)
private val START = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
private val END_OF_DAY = LocalTime.of(23, 59)

/** Longer than any typed line; a pasted page is kept as text. */
private const val MAX_PARSED = 1_000
private const val MAX_MINUTES = 525_600L
private const val LONGEST_PHRASE = 5

private fun durationLabel(minutes: Long): String = when {
    minutes < 60 -> "$minutes min"
    minutes % 60 == 0L -> "${minutes / 60} h"
    else -> "${minutes / 60} h ${minutes % 60} min"
}

/**
 * Reads "essay 2h @friday !high every week from monday". Plain words count only at the end of
 * the line, so "Buy 2 tickets for Friday Night Lights" stays a title; "@...",
 * "!high", "#school" and "+name" count anywhere. Text in double quotes is never read, and whatever is
 * not understood stays in the title. A line that would leave no title is all title.
 * [wholes] are the tasks "+name" may name: by the whole title or an unambiguous start of it,
 * with spaces, "-" and "_" not counted.
 */
fun parseQuickAdd(line: String, now: LocalDateTime, wholes: List<QuickWhole> = emptyList()): QuickAdd {
    val text = line.replace("\u0000", "").trim()
    if (text.length > MAX_PARSED) return QuickAdd(text)
    val tokens = Regex("\\S+").findAll(text).toList()
    val quoted = Regex("\"[^\"]*\"").findAll(text).map { it.range }.toList()
    val words = tokens.map { token ->
        if (quoted.any { token.range.first <= it.last && token.range.last >= it.first }) "" else token.value.lowercase()
    }
    val found = Found(now)
    val used = BooleanArray(tokens.size)
    fun take(from: Int, to: Int): Boolean {
        val phrase = words.subList(from, to)
        if ((from until to).any { used[it] || words[it].isEmpty() } || !found.accept(phrase)) return false
        used.fill(true, from, to)
        return true
    }

    // A tag starts with a letter, so "problem set #3" stays as it is.
    val tags = mutableListOf<String>()
    words.forEachIndexed { i, word ->
        if (TAG.matches(word)) {
            tags += tokens[i].value.drop(1)
            used[i] = true
        }
    }

    var whole: QuickWhole? = null
    for (i in words.indices) {
        if (!PART.matches(words[i])) continue
        whole = wholeNamed(words[i].drop(1), wholes) ?: continue
        used[i] = true
        break
    }

    var end = tokens.size
    while (end > 0) {
        if (used[end - 1]) { end--; continue }
        val start = (maxOf(0, end - LONGEST_PHRASE) until end).firstOrNull { take(it, end) } ?: break
        end = start
    }
    words.forEachIndexed { i, word ->
        if (word.startsWith("@") || word.startsWith("!")) {
            (minOf(words.size, i + LONGEST_PHRASE) downTo i + 1).firstOrNull { take(i, it) }
        }
    }

    if (used.none { it } || used.all { it }) return QuickAdd(text)
    val title = StringBuilder()
    var previous = -1
    tokens.forEachIndexed { i, token ->
        if (used[i]) return@forEachIndexed
        if (title.isNotEmpty()) {
            // Spacing is kept as typed unless something was taken out between.
            title.append(if (previous == i - 1) text.substring(tokens[previous].range.last + 1, token.range.first) else " ")
        }
        title.append(token.value)
        previous = i
    }
    val deadline = found.deadline()
    return QuickAdd(title.toString(), found.minutes, deadline, found.priority, found.repeat, found.startAt,
        tags.distinctBy { it.lowercase() }, whole?.id, whole?.title)
}

/** The one task of [wholes] that [name] means, or null when none or several do. */
private fun wholeNamed(name: String, wholes: List<QuickWhole>): QuickWhole? {
    fun key(text: String) = text.lowercase().filterNot { it.isWhitespace() || it == '-' || it == '_' }
    val wanted = key(name)
    val found = wholes.filter { key(it.title) == wanted }.ifEmpty { wholes.filter { key(it.title).startsWith(wanted) } }
    return found.distinctBy { it.id }.singleOrNull()
}

/** [line] without its "#tags", and those tags; for a name that is read no further. */
fun takeTags(line: String): Pair<String, List<String>> {
    val words = line.trim().split(' ')
    val (tags, rest) = words.partition { TAG.matches(it) }
    val name = rest.filter { it.isNotEmpty() }.joinToString(" ")
    return if (tags.isEmpty() || name.isEmpty()) line.trim() to emptyList() else name to tags.map { it.drop(1) }
}

private class Day(val date: LocalDate, val weekday: Boolean = false)

/** Collects phrases. The first of each kind wins, and a second stays in the title. */
private class Found(private val now: LocalDateTime) {
    var minutes: Long? = null
    var priority: Int? = null
    var repeat: QuickRepeat? = null
    var startAt: LocalDateTime? = null
    private var day: Day? = null
    private var time: LocalTime? = null

    fun accept(words: List<String>): Boolean =
        priority(words) || duration(words) || repeat(words) || start(words) || moment(words)

    fun deadline(): LocalDateTime? {
        val today = now.toLocalDate()
        val at = time
        val on = day
        if (on == null) {
            if (at == null) return null
            val soonest = today.atTime(at)
            return if (soonest > now) soonest else soonest.plusDays(1)
        }
        // "friday 9am" typed on a Friday afternoon means the next one.
        var result = on.date.atTime(at ?: END_OF_DAY)
        if (on.weekday && result <= now) result = result.plusWeeks(1)
        // "from jan 10 due friday" means the Friday after it can be started.
        val from = startAt
        while (on.weekday && from != null && result <= from) result = result.plusWeeks(1)
        return result
    }

    /** from|start|starting|not before, [next] date, [at] time if any. A time alone is not a start. */
    private fun start(words: List<String>): Boolean {
        if (startAt != null) return false
        var rest = when {
            words.firstOrNull() in listOf("from", "start", "starting") -> words.drop(1)
            words.take(2) == listOf("not", "before") -> words.drop(2)
            else -> return false
        }
        val next = rest.firstOrNull() == "next"
        if (next) rest = rest.drop(1)
        for (length in minOf(2, rest.size) downTo 1) {
            val on = date(rest.take(length), marked = true, next = next) ?: continue
            if (next && !on.weekday) continue
            var tail = rest.drop(length)
            if (tail.firstOrNull() == "at") tail = tail.drop(1)
            val at = if (tail.size == 1) clock(tail[0], sure = true) else null
            if (tail.isNotEmpty() && at == null) continue
            val result = on.date.atTime(at ?: LocalTime.MIDNIGHT)
            // Without a time, today has already started.
            startAt = if (on.weekday && at != null && result <= now) result.plusWeeks(1) else result
            return true
        }
        return false
    }

    private fun priority(words: List<String>): Boolean {
        if (priority != null || words.size != 1) return false
        priority = when (words[0]) {
            "!low" -> -1
            "!normal" -> 0
            "!high" -> 1
            "!asap", "!highest", "!urgent" -> 2
            else -> return false
        }
        return true
    }

    private fun duration(words: List<String>): Boolean {
        if (minutes != null) return false
        val word = when {
            words.size == 1 -> words[0]
            words.size == 2 && words[0] == "for" -> words[1]
            else -> return false
        }
        val total = Regex("(\\d{1,4}(?:\\.\\d{1,2})?)(?:h|hr|hrs|hour|hours)").matchEntire(word)
            ?.let { Math.round(it.groupValues[1].toDouble() * 60) }
            ?: Regex("(\\d{1,6})(?:m|min|mins|minute|minutes)").matchEntire(word)?.let { it.groupValues[1].toLong() }
            ?: Regex("(\\d{1,4})h([0-5]?\\d)(?:m|min)?").matchEntire(word)
                ?.let { it.groupValues[1].toLong() * 60 + it.groupValues[2].toLong() }
            ?: return false
        if (total !in 1..MAX_MINUTES) return false
        minutes = total
        return true
    }

    private fun repeat(words: List<String>): Boolean {
        if (repeat != null) return false
        if (words.size == 1) {
            val unit = mapOf("daily" to "day", "weekly" to "week", "monthly" to "month")[words[0]] ?: return false
            repeat = QuickRepeat(1, unit)
            return true
        }
        // "every 2 days after done" counts from when it was finished.
        if (words.size in 4..5 && words.takeLast(2) == listOf("after", "done")) {
            if (!repeat(words.dropLast(2))) return false
            repeat = repeat?.copy(afterDone = true)
            return true
        }
        if (words[0] != "every" || words.size > 3) return false
        val every = if (words.size == 2) 1 else words[1].toIntOrNull()?.takeIf { it in 1..1000 } ?: return false
        val last = words.last()
        val unit = if (every == 1) last else last.removeSuffix("s")
        if (unit in listOf("day", "week", "month")) {
            repeat = QuickRepeat(every, unit)
            return true
        }
        // "every friday"
        val weekday = weekday(last, short = false) ?: return false
        if (words.size != 2 || day != null) return false
        repeat = QuickRepeat(1, "week")
        day = Day(now.toLocalDate().with(TemporalAdjusters.nextOrSame(weekday)), weekday = true)
        return true
    }

    /** [by|due|on|@] [next] date [at] time, or either half alone. */
    private fun moment(words: List<String>): Boolean {
        var rest = words
        var marked = false
        if (rest.firstOrNull() in listOf("by", "due", "on")) {
            marked = true
            rest = rest.drop(1)
        }
        if (rest.firstOrNull()?.startsWith("@") == true) {
            marked = true
            rest = listOf(rest[0].drop(1)) + rest.drop(1)
        }
        if (rest.isEmpty()) return false

        val next = rest[0] == "next"
        val body = if (next) rest.drop(1) else rest
        for (length in minOf(2, body.size) downTo 1) {
            val on = date(body.take(length), marked || next, next) ?: continue
            if (next && !on.weekday) continue
            var tail = body.drop(length)
            if (tail.firstOrNull() == "at") tail = tail.drop(1)
            val at = if (tail.size == 1) clock(tail[0], sure = true) else null
            if (tail.isNotEmpty() && at == null || length + (if (next) 1 else 0) < rest.size && at == null) continue
            if (day != null || at != null && time != null) return false
            day = on
            if (at != null) time = at
            return true
        }

        if (next || time != null) return false
        val afterAt = rest.size == 2 && rest[0] == "at"
        if (rest.size != 1 && !afterAt) return false
        time = clock(rest.last(), sure = marked || afterAt) ?: return false
        return true
    }

    private fun date(words: List<String>, marked: Boolean, next: Boolean): Day? {
        val today = now.toLocalDate()
        if (words.size == 2) {
            val (a, b) = words
            val month = month(a) ?: month(b) ?: return null
            val number = Regex("(\\d{1,2})(?:st|nd|rd|th)?,?").matchEntire(if (month(a) != null) b else a)
                ?.groupValues?.get(1)?.toInt() ?: return null
            return upcoming(month, number)
        }
        val word = words[0]
        if (word == "today") return Day(today)
        if (word == "tomorrow") return Day(today.plusDays(1))
        weekday(word, short = marked)?.let {
            val adjuster = if (next) TemporalAdjusters.next(it) else TemporalAdjusters.nextOrSame(it)
            return Day(today.with(adjuster), weekday = true)
        }
        Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").matchEntire(word)?.let {
            val (year, month, number) = it.destructured
            return dateOf(year.toInt(), month.toInt(), number.toInt())?.let(::Day)
        }
        if (!marked) return null
        val slashed = Regex("(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}))?").matchEntire(word) ?: return null
        val (month, number, year) = slashed.destructured
        if (year.isEmpty()) return upcoming(month.toInt(), number.toInt())
        return dateOf(year.toInt(), month.toInt(), number.toInt())?.let(::Day)
    }

    /** This year's, or next year's once it has passed. */
    private fun upcoming(month: Int, number: Int): Day? {
        val today = now.toLocalDate()
        val date = dateOf(today.year, month, number)?.takeIf { it >= today } ?: dateOf(today.year + 1, month, number)
        return date?.let(::Day)
    }

    private fun dateOf(year: Int, month: Int, number: Int): LocalDate? = try {
        LocalDate.of(year, month, number)
    } catch (e: DateTimeException) {
        null
    }

    /** "sat", "sun" and "wed" are words too, so short names need a marker. */
    private fun weekday(word: String, short: Boolean): DayOfWeek? = DayOfWeek.entries.firstOrNull {
        val name = it.name.lowercase()
        word == name || short && (word == name.take(3) || word == "tues" && it == DayOfWeek.TUESDAY ||
            word == "thurs" && it == DayOfWeek.THURSDAY)
    }

    private fun month(word: String): Int? {
        val index = java.time.Month.entries.indexOfFirst {
            val name = it.name.lowercase()
            word == name || word == name.take(3) || word == "sept" && it == java.time.Month.SEPTEMBER
        }
        return if (index < 0) null else index + 1
    }

    /** A bare "3:16" may be a chapter and verse, so without am or pm it needs [sure]. */
    private fun clock(word: String, sure: Boolean): LocalTime? {
        if (word == "noon") return if (sure) LocalTime.NOON else null
        val match = Regex("(\\d{1,2})(?::(\\d{2}))?(am|pm)?").matchEntire(word) ?: return null
        val (hourText, minuteText, half) = match.destructured
        var hour = hourText.toInt()
        val minute = minuteText.ifEmpty { "0" }.toInt()
        if (minute > 59) return null
        if (half.isEmpty()) {
            if (!sure || minuteText.isEmpty() || hour > 23) return null
        } else {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (half == "pm") 12 else 0
        }
        return LocalTime.of(hour, minute)
    }
}
