package com.lifeops.briefing.board

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import org.json.JSONObject
import org.json.JSONTokener

/**
 * A [Board] written by hand: a line that is not indented says when, and the indented lines under
 * it say what to show. Whatever has no words here is written as the JSON [Board] stores, so a
 * board survives [format] then [parse] unchanged. The words are listed in docs/scheduled_widgets.md.
 */
object ScheduleText {
    private val weekdays = DayOfWeek.entries.filter { it < DayOfWeek.SATURDAY }.toSet()
    private val weekends = DayOfWeek.entries.toSet() - weekdays
    private val everyDay = DayOfWeek.entries.toSet()
    private val unconditional = setOf("always", "otherwise", "else")

    /** Throws [IllegalArgumentException] naming the line that cannot be read. */
    fun parse(text: String, id: String, name: String = "Widget"): Board {
        var boardName = name
        var stack = false
        val scenes = mutableListOf<Scene>()
        text.lineSequence().forEachIndexed { index, line ->
            val words = line.trim()
            if (words.isEmpty() || words.startsWith("#")) return@forEachIndexed
            try {
                when {
                    line.first().isWhitespace() -> {
                        val scene = requireNotNull(scenes.lastOrNull()) { "Say when before what to show" }
                        scenes[scenes.lastIndex] = scene.copy(blocks = scene.blocks + block(words))
                    }
                    words.startsWith("name:") -> boardName = unquoted(words.removePrefix("name:").trim())
                    words.startsWith("show:") -> stack = when (val how = words.removePrefix("show:").trim()) {
                        "every match" -> true
                        "first match" -> false
                        else -> throw IllegalArgumentException("Show \"first match\" or \"every match\", not \"$how\"")
                    }
                    else -> scenes += scene(words)
                }
            } catch (e: Exception) {
                // org.json and java.time throw their own types; one line number covers them all.
                throw IllegalArgumentException("Line ${index + 1}: ${e.message}", e)
            }
        }
        return Board(id, boardName, scenes, stack)
    }

    fun format(board: Board): String = buildString {
        val name = board.name
        val plain = name == name.trim() && !name.startsWith("\"") && '\n' !in name && '\r' !in name
        appendLine("name: ${if (plain) name else JSONObject.quote(name)}")
        if (board.stack) appendLine("show: every match")
        board.scenes.forEach { scene ->
            appendLine()
            appendLine(header(scene))
            scene.blocks.forEach { appendLine("  ${line(it)}") }
        }
    }

    // --- when ---

    private fun header(scene: Scene): String {
        val start = JSONObject.quote(scene.name) + if (scene.enabled) "" else " off"
        val condition = scene.condition ?: return "$start always"
        val parts = if (condition is Condition.All) condition.of else listOf(condition)
        val words = "$start ${parts.joinToString(" ") { words(it).orEmpty() }}"
        return words.takeIf { runCatching { scene(it).condition }.getOrNull() == condition }
            ?: "$start if ${condition.toJson()}"
    }

    private fun words(condition: Condition): String? = when (condition) {
        is Condition.Time -> "${condition.from}-${condition.to}"
        is Condition.Days -> when (condition.days) {
            weekdays -> "weekdays"
            weekends -> "weekends"
            everyDay -> "daily"
            else -> DayOfWeek.entries.filter { it in condition.days }.joinToString(",") { it.short() }
        }
        is Condition.Dates ->
            if (condition.from == condition.to) "${condition.from}" else "${condition.from}..${condition.to}"
        else -> null
    }

    private fun scene(header: String): Scene {
        var rest = header
        var name: String? = null
        if (rest.startsWith("\"")) {
            val reader = JSONTokener(rest.substring(1))
            name = reader.nextString('"')
            val tail = StringBuilder()
            while (reader.more()) tail.append(reader.next())
            rest = tail.toString().trim()
        }
        var json: Condition? = null
        val at = Regex("(^|\\s)if\\s*\\{").find(rest)
        if (at != null) {
            json = Condition.fromJson(JSONObject(rest.substring(rest.indexOf('{', at.range.first))))
            rest = rest.substring(0, at.range.first)
        }
        var words = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val enabled = words.firstOrNull() != "off"
        if (!enabled) words = words.drop(1)
        val parts = words.filter { it.lowercase() !in unconditional }.map(::condition)
        require(parts.count { it is Condition.Time } < 2) { "For two stretches of hours, write two scenes" }
        val all = parts + listOfNotNull(json)
        return Scene(
            name = name ?: header,
            condition = when {
                all.isEmpty() -> null
                all.size == 1 -> all[0]
                else -> Condition.All(all)
            },
            enabled = enabled,
        )
    }

    private val hours = Regex("(\\d{1,2})(?::(\\d\\d))?(am|pm)?-(\\d{1,2})(?::(\\d\\d))?(am|pm)?")
    private val dates = Regex("(\\d{4}-\\d\\d-\\d\\d)(?:\\.\\.(\\d{4}-\\d\\d-\\d\\d))?")

    private fun condition(word: String): Condition {
        val lower = word.lowercase()
        hours.matchEntire(lower)?.destructured?.let { (h1, m1, half1, h2, m2, half2) ->
            require(half1.isEmpty() == half2.isEmpty()) { "Put am or pm on both times in \"$word\", or neither" }
            return Condition.Time(time(h1, m1, half1), time(h2, m2, half2))
        }
        dates.matchEntire(lower)?.let { match ->
            val from = LocalDate.parse(match.groupValues[1])
            return Condition.Dates(from, match.groupValues[2].ifEmpty { null }?.let(LocalDate::parse) ?: from)
        }
        return when (lower) {
            "weekdays" -> Condition.Days(weekdays)
            "weekends" -> Condition.Days(weekends)
            "daily" -> Condition.Days(everyDay)
            else -> Condition.Days(lower.split(",").flatMap { days(it, word) }.toSet())
        }
    }

    private fun time(hour: String, minute: String, half: String): LocalTime {
        var h = hour.toInt()
        val m = minute.ifEmpty { "0" }.toInt()
        if (half.isNotEmpty()) {
            require(h in 1..12) { "$hour$half is not a time" }
            h = h % 12 + if (half == "pm") 12 else 0
        }
        // 24:00 is how the end of a day is often written.
        if (h == 24 && m == 0) h = 0
        require(h < 24 && m < 60) { "\"$hour:${minute.ifEmpty { "00" }}\" is not a time" }
        return LocalTime.of(h, m)
    }

    /** One day, or a run such as "fri-mon". */
    private fun days(text: String, word: String): List<DayOfWeek> {
        fun day(name: String) = requireNotNull(
            DayOfWeek.entries.find { name.length >= 3 && it.name.lowercase().startsWith(name) },
        ) { "\"$word\" is not a time, a day or a date" }
        val ends = text.split("-")
        require(ends.size <= 2) { "\"$word\" is not a run of days" }
        val first = day(ends[0])
        val length = (day(ends.last()).value - first.value + 7) % 7
        return (0..length).map { first.plus(it.toLong()) }
    }

    // --- what ---

    private val heading = Regex("(.*?)\\s+as\\s+(\"(?:[^\"\\\\]|\\\\.)*\")")

    private fun line(block: Block): String {
        val content = when (val c = block.content) {
            Block.Content.Weather -> "weather"
            is Block.Content.Commute -> buildString {
                append("commute ")
                if (c.from != HERE) append("${c.from} to ")
                append(c.to)
                if (c.mode != TravelMode.CAR) append(" by ${c.mode.name.lowercase()}")
                if (c.minutes > 0) append(" ${c.minutes}min")
            }
            is Block.Content.Calendar -> "calendar ${c.hours}h ${c.count}"
            is Block.Content.Tasks -> "tasks ${c.filter.name.lowercase()} ${c.count}" +
                if (c.contains.isEmpty()) "" else " matching ${c.contains}"
            is Block.Content.Habits -> "habits ${if (c.dueOnly) "due" else "all"} ${c.count}"
            is Block.Content.News -> "news ${c.count} ${c.feeds.joinToString(" ")}"
            is Block.Content.Text -> "text ${c.text}"
            is Block.Content.Pushed -> "server ${c.key}".trim()
            is Block.Content.Script -> null
        }
        val words = content?.let { if (block.title.isEmpty()) it else "$it as ${JSONObject.quote(block.title)}" }
        return words?.takeIf {
            '\n' !in it && '\r' !in it && runCatching { block(it) }.getOrNull() == block
        } ?: block.toJson().toString()
    }

    private fun block(line: String): Block {
        val text = line.trim()
        if (text.startsWith("{")) return Block.fromJson(JSONObject(text))
        val titled = heading.matchEntire(text)
        val body = titled?.groupValues?.get(1) ?: text
        val title = titled?.groupValues?.get(2)?.let(::unquoted).orEmpty()
        val kind = body.substringBefore(' ')
        val rest = body.substringAfter(' ', "").trim()
        val words = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
        fun unknown(word: String): Nothing = throw IllegalArgumentException("\"$word\" does not belong after $kind")
        fun count(word: String) = (word.toIntOrNull() ?: unknown(word)).coerceIn(1, 20)
        val content = when (kind) {
            "weather" -> Block.Content.Weather.also { if (rest.isNotEmpty()) unknown(rest) }
            "commute" -> commute(rest)
            "calendar" -> words.fold(Block.Content.Calendar()) { calendar, word ->
                val span = Regex("(\\d{1,4})h").matchEntire(word)
                if (span == null) calendar.copy(count = count(word))
                else calendar.copy(hours = span.groupValues[1].toInt().coerceIn(1, 24 * 14))
            }
            "tasks" -> {
                val matching = Regex("(^|\\s)matching\\s+").find(rest)
                val options = if (matching == null) rest else rest.substring(0, matching.range.first)
                val contains = if (matching == null) "" else rest.substring(matching.range.last + 1)
                options.split(Regex("\\s+")).filter { it.isNotEmpty() }
                    .fold(Block.Content.Tasks(contains = contains)) { tasks, word ->
                        val filter = TaskFilter.entries.find { it.name.equals(word, true) }
                        if (filter != null) tasks.copy(filter = filter) else tasks.copy(count = count(word))
                    }
            }
            "habits" -> words.fold(Block.Content.Habits()) { habits, word ->
                when (word) {
                    "due" -> habits.copy(dueOnly = true)
                    "all" -> habits.copy(dueOnly = false)
                    else -> habits.copy(count = count(word))
                }
            }
            "news" -> {
                val given = words.firstOrNull()?.toIntOrNull()
                val feeds = if (given == null) words else words.drop(1)
                require(feeds.isNotEmpty()) { "Say which feed: news https://…" }
                Block.Content.News(feeds, given?.coerceIn(1, 20) ?: 3)
            }
            "text" -> Block.Content.Text(rest)
            "server" -> Block.Content.Pushed(rest)
            else -> throw IllegalArgumentException("Nothing is called \"$kind\"")
        }
        return Block(content, title)
    }

    private fun commute(rest: String): Block.Content.Commute {
        var left = rest
        var minutes = 0
        var mode = TravelMode.CAR
        Regex("(.*?)\\s+(\\d{1,4})\\s*min").matchEntire(left)?.destructured?.let { (before, number) ->
            left = before
            minutes = number.toInt()
        }
        Regex("(.*?)\\s+by\\s+(car|transit|bike|walk)", RegexOption.IGNORE_CASE).matchEntire(left)
            ?.destructured?.let { (before, how) ->
                left = before
                mode = TravelMode.valueOf(how.uppercase())
            }
        left = left.removePrefix("to ").trim()
        val ends = left.split(" to ", limit = 2)
        require(ends.last().isNotBlank()) { "Say where to: commute Home" }
        return Block.Content.Commute(if (ends.size == 2) ends[0].trim() else HERE, ends.last().trim(), mode, minutes)
    }

    private fun unquoted(text: String): String =
        if (text.length > 1 && text.startsWith("\"")) JSONTokener(text.substring(1)).nextString('"') else text
}
