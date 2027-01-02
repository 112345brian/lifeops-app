package com.lifeops.briefing.board

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A scheduled widget: [scenes] say which blocks show, and when. Stored and edited as JSON, so
 * anything the editor can build can also be written by hand or by a script.
 */
data class Board(
    val id: String,
    val name: String,
    val scenes: List<Scene>,
    /** True shows every matching scene's blocks in order; false only the first match's. */
    val stack: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("stack", stack)
        .put("scenes", JSONArray(scenes.map { it.toJson() }))

    companion object {
        /** Throws [IllegalArgumentException] saying what is wrong. */
        fun fromJson(text: String): Board = reading { fromJson(JSONObject(text)) }

        fun fromJson(json: JSONObject): Board = reading {
            Board(
                id = json.getString("id").also { require(it.isNotBlank()) { "The board needs an id" } },
                name = json.optString("name", "Widget"),
                scenes = json.getJSONArray("scenes").objects().map(Scene::fromJson),
                stack = json.optBoolean("stack", false),
            )
        }
    }
}

/** [condition] null means always. */
data class Scene(
    val name: String,
    val condition: Condition? = null,
    val blocks: List<Block> = emptyList(),
    val enabled: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("enabled", enabled)
        .put("when", condition?.toJson()).put("blocks", JSONArray(blocks.map { it.toJson() }))

    companion object {
        fun fromJson(json: JSONObject) = Scene(
            name = json.optString("name", "Scene"),
            // A condition of the wrong type is an error: dropped, the scene would show always.
            condition = if (json.isNull("when")) null else Condition.fromJson(json.getJSONObject("when")),
            blocks = (if (json.isNull("blocks")) JSONArray() else json.getJSONArray("blocks"))
                .objects().map(Block::fromJson),
            enabled = json.optBoolean("enabled", true),
        )
    }
}

enum class TaskFilter { OVERDUE, TODAY, OPEN }

sealed interface Condition {
    /** From [from] up to, not including, [to]. Crosses midnight when [from] is later; equal means all day. */
    data class Time(val from: LocalTime, val to: LocalTime) : Condition
    data class Days(val days: Set<DayOfWeek>) : Condition
    data class Dates(val from: LocalDate, val to: LocalDate) : Condition
    data class Near(val place: String) : Condition
    /** An event running now, or starting within [withinMinutes]; [title] narrows it. */
    data class Event(val withinMinutes: Int, val title: String = "") : Condition
    data class Tasks(val filter: TaskFilter, val atLeast: Int) : Condition
    data class HabitsDue(val atLeast: Int) : Condition
    data class Habit(val title: String, val done: Boolean) : Condition
    data class Weather(val contains: String = "", val below: Int? = null, val above: Int? = null) : Condition
    /** The self-hosted server has a card up under [key]; blank means any card. */
    data class Pushed(val key: String) : Condition
    /** JavaScript defining `function show(input)`; true when it returns something truthy. */
    data class Script(val code: String) : Condition
    data class All(val of: List<Condition>) : Condition
    data class Any(val of: List<Condition>) : Condition
    data class Not(val of: Condition) : Condition

    fun toJson(): JSONObject {
        fun json(type: String) = JSONObject().put("type", type)
        return when (this) {
            is Time -> json("time").put("from", from.format(CLOCK)).put("to", to.format(CLOCK))
            is Days -> json("days").put("days", JSONArray(DayOfWeek.entries.filter { it in days }.map { it.short() }))
            is Dates -> json("dates").put("from", from.toString()).put("to", to.toString())
            is Near -> json("near").put("place", place)
            is Event -> json("event").put("withinMinutes", withinMinutes).put("title", title)
            is Tasks -> json("tasks").put("which", filter.name.lowercase()).put("atLeast", atLeast)
            is HabitsDue -> json("habitsDue").put("atLeast", atLeast)
            is Habit -> json("habit").put("title", title).put("done", done)
            is Weather -> json("weather").put("contains", contains).put("below", below).put("above", above)
            is Pushed -> json("pushed").put("key", key)
            is Script -> json("script").put("code", code)
            is All -> json("all").put("of", JSONArray(of.map { it.toJson() }))
            is Any -> json("any").put("of", JSONArray(of.map { it.toJson() }))
            is Not -> json("not").put("of", of.toJson())
        }
    }

    companion object {
        fun fromJson(json: JSONObject): Condition = reading {
            fun list() = json.getJSONArray("of").objects().map(::fromJson)
            when (val type = json.getString("type")) {
                "time" -> Time(clock(json.getString("from")), clock(json.getString("to")))
                "days" -> Days(json.getJSONArray("days").strings().map(::day).toSet())
                "dates" -> Dates(LocalDate.parse(json.getString("from")), LocalDate.parse(json.getString("to")))
                "near" -> Near(json.getString("place"))
                "event" -> Event(json.optInt("withinMinutes", 0).coerceAtLeast(0), json.optString("title"))
                "tasks" -> Tasks(filter(json.optString("which", "open")), json.optInt("atLeast", 1))
                "habitsDue" -> HabitsDue(json.optInt("atLeast", 1))
                "habit" -> Habit(json.getString("title"), json.optBoolean("done", false))
                "weather" -> Weather(json.optString("contains"), json.intOrNull("below"), json.intOrNull("above"))
                "pushed" -> Pushed(json.optString("key"))
                "script" -> Script(json.getString("code"))
                "all" -> All(list())
                "any" -> Any(list())
                "not" -> Not(fromJson(json.getJSONObject("of")))
                else -> throw IllegalArgumentException("Unknown condition \"$type\"")
            }
        }
    }
}

enum class TravelMode { CAR, TRANSIT, BIKE, WALK }

/** What a block shows. [title] replaces the default heading; [showIf] can hide the one block. */
data class Block(val content: Content, val title: String = "", val showIf: Condition? = null) {
    sealed interface Content {
        data object Weather : Content
        /** [from] and [to] are place names; [HERE] is where the phone is. [minutes] is used by the manual source. */
        data class Commute(val from: String = HERE, val to: String, val mode: TravelMode = TravelMode.CAR,
                           val minutes: Int = 0) : Content
        data class Calendar(val hours: Int = 24, val count: Int = 3) : Content
        data class Tasks(val filter: TaskFilter = TaskFilter.TODAY, val count: Int = 5, val contains: String = "") : Content
        data class Habits(val dueOnly: Boolean = true, val count: Int = 5, val contains: String = "") : Content
        /** RSS or Atom feeds. */
        data class News(val feeds: List<String>, val count: Int = 3) : Content
        /** `{time}`, `{date}`, `{day}`, `{temp}`, `{condition}` are filled in. */
        data class Text(val text: String) : Content
        /** What the self-hosted server pushed under [key]; blank shows every pushed card. */
        data class Pushed(val key: String = "") : Content
        /** JavaScript defining `function show(input)`, returning a string, a list, or {title, lines}. */
        data class Script(val code: String) : Content
        /** Today's events and tasks as one list. Today itself lists them all; [count] is for widgets. */
        data class Agenda(val count: Int = 8) : Content
        /** What is left to spend. */
        data object Money : Content
        /** Gym sessions against the target. */
        data object Gym : Content
        /** The notable events ahead that the computer picked out. */
        data class ComingUp(val count: Int = 20) : Content
    }

    fun toJson(): JSONObject {
        val json = JSONObject()
        when (val c = content) {
            Content.Weather -> json.put("type", "weather")
            is Content.Commute -> json.put("type", "commute").put("from", c.from).put("to", c.to)
                .put("mode", c.mode.name.lowercase()).put("minutes", c.minutes)
            is Content.Calendar -> json.put("type", "calendar").put("hours", c.hours).put("count", c.count)
            is Content.Tasks -> json.put("type", "tasks").put("which", c.filter.name.lowercase())
                .put("count", c.count).put("contains", c.contains)
            is Content.Habits -> json.put("type", "habits").put("dueOnly", c.dueOnly).put("count", c.count)
                .put("contains", c.contains)
            is Content.News -> json.put("type", "news").put("feeds", JSONArray(c.feeds)).put("count", c.count)
            is Content.Text -> json.put("type", "text").put("text", c.text)
            is Content.Pushed -> json.put("type", "pushed").put("key", c.key)
            is Content.Script -> json.put("type", "script").put("code", c.code)
            is Content.Agenda -> json.put("type", "agenda").put("count", c.count)
            Content.Money -> json.put("type", "money")
            Content.Gym -> json.put("type", "gym")
            is Content.ComingUp -> json.put("type", "comingUp").put("count", c.count)
        }
        return json.put("title", title).put("showIf", showIf?.toJson())
    }

    companion object {
        fun fromJson(json: JSONObject): Block = reading {
            fun count(fallback: Int) = json.optInt("count", fallback).coerceIn(1, 20)
            val content = when (val type = json.getString("type")) {
                "weather" -> Content.Weather
                "commute" -> Content.Commute(
                    here(json.optString("from", HERE).ifBlank { HERE }), here(json.getString("to")),
                    TravelMode.entries.find { it.name.equals(json.optString("mode", "car"), true) }
                        ?: throw IllegalArgumentException("Unknown travel mode \"${json.optString("mode")}\""),
                    json.optInt("minutes", 0).coerceAtLeast(0),
                )
                "calendar" -> Content.Calendar(json.optInt("hours", 24).coerceIn(1, 24 * 14), count(3))
                "tasks" -> Content.Tasks(filter(json.optString("which", "today")), count(5), json.optString("contains"))
                "habits" -> Content.Habits(json.optBoolean("dueOnly", true), count(5), json.optString("contains"))
                "news" -> Content.News(json.getJSONArray("feeds").strings().filter { it.isNotBlank() }, count(3))
                "text" -> Content.Text(json.optString("text"))
                "pushed" -> Content.Pushed(json.optString("key"))
                "script" -> Content.Script(json.getString("code"))
                "agenda" -> Content.Agenda(count(8))
                "money" -> Content.Money
                "gym" -> Content.Gym
                "comingUp" -> Content.ComingUp(count(20))
                else -> throw IllegalArgumentException("Unknown block \"$type\"")
            }
            Block(
                content,
                if (json.isNull("title")) "" else json.optString("title"),
                if (json.isNull("showIf")) null else Condition.fromJson(json.getJSONObject("showIf")),
            )
        }
    }
}

/** The [Block.Content.Commute] end meaning the phone's current position. */
const val HERE = "here"

private fun here(place: String) = if (place.equals(HERE, ignoreCase = true)) HERE else place

private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")

fun clock(text: String): LocalTime = try {
    LocalTime.parse(text.trim().let { if (it.indexOf(':') == 1) "0$it" else it })
} catch (e: java.time.format.DateTimeParseException) {
    throw IllegalArgumentException("\"$text\" is not a time like 17:00")
}

fun DayOfWeek.short(): String = name.take(3).lowercase()

private fun day(text: String): DayOfWeek =
    DayOfWeek.entries.find { it.short() == text.trim().take(3).lowercase() }
        ?: throw IllegalArgumentException("\"$text\" is not a day")

private fun filter(text: String): TaskFilter = TaskFilter.entries.find { it.name.equals(text, true) }
    ?: throw IllegalArgumentException("Tasks are \"overdue\", \"today\" or \"open\", not \"$text\"")

private inline fun <T> reading(block: () -> T): T = try {
    block()
} catch (e: JSONException) {
    throw IllegalArgumentException(e.message ?: "Not valid JSON")
} catch (e: java.time.format.DateTimeParseException) {
    throw IllegalArgumentException("\"${e.parsedString}\" is not a date like 2027-01-31")
}

fun JSONObject.intOrNull(key: String): Int? = if (has(key) && !isNull(key)) getInt(key) else null
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }
fun JSONArray.strings(): List<String> = (0 until length()).map { getString(it) }
