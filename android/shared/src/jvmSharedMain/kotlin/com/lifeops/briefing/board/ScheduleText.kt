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
        // The line of the first "otherwise", which means nothing once every match shows.
        var otherwise = 0
        val scenes = mutableListOf<Scene>()
        text.removePrefix("\uFEFF").lineSequence().forEachIndexed { index, line ->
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
                    else -> {
                        scenes += scene(words)
                        val said = words.substringAfterLast('"').lowercase().split(spaces)
                        if (otherwise == 0 && ("otherwise" in said || "else" in said)) otherwise = index + 1
                    }
                }
            } catch (e: Exception) {
                // org.json and java.time throw their own types; one line number covers them all.
                throw IllegalArgumentException("Line ${index + 1}: ${e.message}", e)
            }
        }
        require(!stack || otherwise == 0) {
            "Line $otherwise: with \"show: every match\", \"otherwise\" would always show. Write \"always\""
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
        // Several stretches of hours: any of them.
        is Condition.Any ->
            if (condition.of.size > 1 && condition.of.all { it is Condition.Time }) {
                condition.of.joinToString(" ") { words(it).orEmpty() }
            } else null
        is Condition.Not -> condition.of.let { inner ->
            if (inner is Condition.Days || inner is Condition.Dates) words(inner)?.let { "except $it" } else null
        }
        else -> null
    }

    private val spaces = Regex("\\s+")
    // The lookbehind keeps a long run of spaces from being tried from each of its places.
    private val dash = Regex("(?<!\\s)\\s*[-\u2013\u2014]\\s*")
    private val comma = Regex("(?<!\\s)\\s*,\\s*")
    private val conditionStart = Regex("(^|\\s)if\\s*\\{")

    private fun scene(header: String): Scene {
        var rest = header
        var name: String? = null
        if (rest.startsWith("\"")) {
            val reader = JSONTokener(rest.substring(1))
            name = reader.nextString('"')
            rest = remaining(reader).trim()
        } else if (rest.startsWith("\u201c")) {
            val end = rest.indexOf('\u201d')
            require(end > 0) { "Close the quote around the name" }
            name = rest.substring(1, end)
            rest = rest.substring(end + 1).trim()
        }
        var json: Condition? = null
        val at = conditionStart.find(rest)
        if (at != null) {
            val (read, after) = jsonThen(rest.substring(rest.indexOf('{', at.range.first)))
            require(after.isEmpty()) { "Nothing may follow the condition in braces: \"$after\"" }
            json = Condition.fromJson(read)
            rest = rest.substring(0, at.range.first)
        }
        var words = rest.replace(dash, "-").replace(comma, ",").split(spaces).filter { it.isNotEmpty() }
        val enabled = words.firstOrNull()?.lowercase() != "off"
        if (!enabled) words = words.drop(1)
        val times = mutableListOf<Condition>()
        val days = mutableSetOf<DayOfWeek>()
        var daysSaid = false
        val dateRanges = mutableListOf<Condition>()
        val exceptions = mutableListOf<Condition>()
        // Where each kind was first said, so a board reads back with its parts in the same order.
        val order = mutableListOf<String>()
        fun said(kind: String) { if (kind !in order) order += kind }
        var index = 0
        while (index < words.size) {
            val word = words[index++]
            if (word.lowercase() in unconditional) continue
            if (word.lowercase() == "except") {
                val next = requireNotNull(words.getOrNull(index++)) { "Say what to leave out: except fri" }
                val left = condition(next)
                require(left is Condition.Days || left is Condition.Dates) { "Only days and dates can be left out" }
                exceptions += Condition.Not(left)
                said("except${exceptions.size - 1}")
                continue
            }
            when (val part = condition(word)) {
                is Condition.Days -> { days += part.days; daysSaid = true; said("days") }
                is Condition.Dates -> { dateRanges += part; said("dates") }
                else -> { times += part; said("time") }
            }
        }
        require(dateRanges.size < 2) { "For dates apart from each other, write one scene for each" }
        val parts = order.map { kind ->
            when (kind) {
                "time" -> times.singleOrNull() ?: Condition.Any(times.toList())
                "days" -> Condition.Days(days.toSet())
                "dates" -> dateRanges.single()
                else -> exceptions[kind.removePrefix("except").toInt()]
            }
        }.filter { it !is Condition.Days || daysSaid }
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
            val to = match.groupValues[2].ifEmpty { null }?.let(LocalDate::parse) ?: from
            require(from <= to) { "\"$word\" ends before it starts" }
            return Condition.Dates(from, to)
        }
        return when (lower) {
            "weekdays" -> Condition.Days(weekdays)
            "weekends" -> Condition.Days(weekends)
            "daily" -> Condition.Days(everyDay)
            else -> Condition.Days(lower.split(",").filter { it.isNotEmpty() }.flatMap { days(it, word) }.toSet())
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
        ) { "\"$word\" is not a time, a day or a date (indent what to show)" }
        val ends = text.split("-")
        require(ends.size <= 2) { "\"$word\" is not a run of days" }
        val first = day(ends[0])
        val length = (day(ends.last()).value - first.value + 7) % 7
        return (0..length).map { first.plus(it.toLong()) }
    }

    // --- what ---

    private val straightHeading = Regex("\\sas\\s+\"")
    private val curlyHeading = Regex("\\sas\\s+\u201c")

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
            is Block.Content.Habits -> "habits ${if (c.dueOnly) "due" else "all"} ${c.count}" +
                if (c.contains.isEmpty()) "" else " matching ${c.contains}"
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

    /** Splits a trailing `as "Heading"` off [text]; the heading is blank when there is none. */
    private fun headed(text: String): Pair<String, String> {
        if (text.endsWith("\"")) {
            for (match in straightHeading.findAll(text)) {
                val reader = JSONTokener(text.substring(match.range.last + 1))
                val title = runCatching { reader.nextString('"') }.getOrNull() ?: continue
                if (!reader.more()) return text.substring(0, match.range.first).trim() to title
            }
        } else if (text.endsWith("\u201d")) {
            val match = curlyHeading.findAll(text).lastOrNull()
            if (match != null) {
                return text.substring(0, match.range.first).trim() to
                    text.substring(match.range.last + 1, text.length - 1)
            }
        }
        return text to ""
    }

    private fun block(line: String): Block {
        val text = line.trim()
        if (text.startsWith("{")) {
            val (json, after) = jsonThen(text)
            val block = Block.fromJson(json)
            if (after.isEmpty()) return block
            val (before, title) = headed(" $after")
            require(before.isEmpty() && title.isNotEmpty()) { "Only as \"Heading\" may follow a block in braces" }
            return block.copy(title = title)
        }
        val (body, title) = headed(text)
        val word = body.takeWhile { !it.isWhitespace() }
        val kind = word.lowercase()
        val rest = body.drop(word.length).trim()
        val words = rest.split(spaces).filter { it.isNotEmpty() }
        fun unknown(extra: String): Nothing = throw IllegalArgumentException("\"$extra\" does not belong after $kind")
        fun count(number: String) = (number.toIntOrNull() ?: unknown(number)).coerceIn(1, 20)
        val content = when (kind) {
            "weather" -> Block.Content.Weather.also { if (rest.isNotEmpty()) unknown(rest) }
            "commute" -> commute(rest)
            "calendar" -> words.fold(Block.Content.Calendar()) { calendar, option ->
                val span = Regex("(\\d{1,4})[hH]").matchEntire(option)
                if (span == null) calendar.copy(count = count(option))
                else calendar.copy(hours = span.groupValues[1].toInt().coerceIn(1, 24 * 14))
            }
            "tasks" -> {
                val (options, contains) = matching(rest)
                options.fold(Block.Content.Tasks(contains = contains)) { tasks, option ->
                    val filter = TaskFilter.entries.find { it.name.equals(option, true) }
                    if (filter != null) tasks.copy(filter = filter) else tasks.copy(count = count(option))
                }
            }
            "habits" -> {
                val (options, contains) = matching(rest)
                options.fold(Block.Content.Habits(contains = contains)) { habits, option ->
                    when (option.lowercase()) {
                        "due" -> habits.copy(dueOnly = true)
                        "all" -> habits.copy(dueOnly = false)
                        else -> habits.copy(count = count(option))
                    }
                }
            }
            "news" -> {
                fun isCount(option: String) = option.all { it.isDigit() }
                val feeds = words.map { it.trimEnd(',') }.filter { it.isNotEmpty() && !isCount(it) }
                require(feeds.isNotEmpty()) { "Say which feed: news https://…" }
                Block.Content.News(feeds, words.map { it.trimEnd(',') }.lastOrNull { it.isNotEmpty() && isCount(it) }
                    ?.let(::count) ?: 3)
            }
            "text" -> Block.Content.Text(rest)
            "server" -> Block.Content.Pushed(rest)
            else -> throw IllegalArgumentException("Nothing is called \"$word\"")
        }
        return Block(content, title)
    }

    private val matchingWord = Regex("(^|\\s)matching\\s+", RegexOption.IGNORE_CASE)

    /** The options before `matching`, and the words searched for after it. */
    private fun matching(rest: String): Pair<List<String>, String> {
        val at = matchingWord.find(rest)
        val options = if (at == null) rest else rest.substring(0, at.range.first)
        var sought = if (at == null) "" else rest.substring(at.range.last + 1)
        val quoted = sought.length > 1 && (sought.first() == '"' && sought.last() == '"' ||
            sought.first() == '\u201c' && sought.last() == '\u201d')
        if (quoted) sought = sought.substring(1, sought.length - 1)
        return options.split(spaces).filter { it.isNotEmpty() } to sought
    }

    private val travelMinutes = Regex("(.*?)(?<!\\s)\\s+(\\d{1,4})\\s*(?:minutes|mins|min|m)", RegexOption.IGNORE_CASE)
    private val travelMode = Regex("(.*?)(?<!\\s)\\s+by\\s+(\\S+)", RegexOption.IGNORE_CASE)

    private fun commute(rest: String): Block.Content.Commute {
        // The leading space lets "by bike" with no place be seen for what it is.
        var left = " $rest"
        var minutes: Int? = null
        var mode: TravelMode? = null
        while (true) {
            val time = if (minutes == null) travelMinutes.matchEntire(left) else null
            if (time != null) {
                left = time.groupValues[1]
                minutes = time.groupValues[2].toInt()
                continue
            }
            val how = (if (mode == null) travelMode.matchEntire(left) else null) ?: break
            mode = requireNotNull(TravelMode.entries.find { it.name.equals(how.groupValues[2], true) }) {
                "Travel is by car, transit, bike or walk, not \"${how.groupValues[2]}\""
            }
            left = how.groupValues[1]
        }
        var places = left.trim()
        if (places.startsWith("to ", true)) places = places.substring(3)
        else if (places.startsWith("from ", true) && " to " in places) places = places.substring(5)
        require(" as " !in places) { "Put the heading in quotes: as \"Trip\"" }
        val ends = places.split(" to ", limit = 2)
        val to = ends.last().trim()
        require(to.isNotEmpty() && !to.equals("to", true)) { "Say where to: commute Home" }
        fun here(place: String) = if (place.equals(HERE, true)) HERE else place
        return Block.Content.Commute(
            if (ends.size == 2) here(ends[0].trim()) else HERE, here(to), mode ?: TravelMode.CAR, minutes ?: 0,
        )
    }

    private fun remaining(reader: JSONTokener): String = buildString { while (reader.more()) append(reader.next()) }

    /** The JSON object [text] starts with, and what follows it. */
    private fun jsonThen(text: String): Pair<JSONObject, String> {
        val reader = JSONTokener(text)
        val json = requireNotNull(reader.nextValue() as? JSONObject) { "Not a JSON object" }
        return json to remaining(reader).trim()
    }

    private fun unquoted(text: String): String {
        if (text.length < 2 || !text.startsWith("\"")) return text
        val reader = JSONTokener(text.substring(1))
        val read = reader.nextString('"')
        return if (reader.more()) text else read
    }
}
