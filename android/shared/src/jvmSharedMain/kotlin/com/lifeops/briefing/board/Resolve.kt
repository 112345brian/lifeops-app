package com.lifeops.briefing.board

import com.lifeops.briefing.gymSegments
import com.lifeops.briefing.rules.JavaScriptRuntime
import com.lifeops.briefing.rules.ScriptRuntime
import com.lifeops.briefing.ui.formatMoney
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import org.json.JSONArray
import org.json.JSONObject

data class BoardEvent(val title: String, val start: LocalDateTime, val end: LocalDateTime? = null)

/** [start] is when the planner put it, [due] its deadline. */
data class BoardTask(
    val title: String,
    val due: LocalDateTime? = null,
    val start: LocalDateTime? = null,
    /** Higher matters more. */
    val priority: Int = 0,
    /** Lets Today tick and open the task; widgets only read it. */
    val id: String? = null,
)

data class BoardHabit(val title: String, val due: Boolean, val doneToday: Boolean, val note: String = "")

data class BoardWeather(val temperatureF: Int, val highF: Int?, val lowF: Int?, val condition: String?)

/** Everything a board may look at, for the instant [now]. */
data class Moment(
    val now: LocalDateTime,
    val events: List<BoardEvent> = emptyList(),
    val tasks: List<BoardTask> = emptyList(),
    val habits: List<BoardHabit> = emptyList(),
    val weather: BoardWeather? = null,
    val location: GeoPoint? = null,
    val places: List<Place> = emptyList(),
    /** What the server has up, by key. */
    val pushed: Map<String, PushedCard> = emptyMap(),
    val money: Int? = null,
    val gymDone: Int? = null,
    val gymTarget: Int? = null,
    /** The computer's pick of events ahead; only the day of [BoardEvent.start] is meant. */
    val notable: List<BoardEvent> = emptyList(),
) {
    fun pushed(key: String): List<PushedCard> =
        if (key.isBlank()) pushed.values.toList() else listOfNotNull(pushed[key.trim()])

    fun place(name: String): Place? = places.find { it.name.equals(name.trim(), ignoreCase = true) }

    fun tasks(filter: TaskFilter): List<BoardTask> = when (filter) {
        TaskFilter.OPEN -> tasks
        TaskFilter.OVERDUE -> tasks.filter { it.due != null && it.due < now }
        TaskFilter.TODAY -> tasks.filter {
            val today = now.toLocalDate()
            it.due?.toLocalDate() == today || it.start?.toLocalDate() == today
        }
    }
}

/** What the network last said, keyed by [commuteKey] and by feed address. */
data class Fetched(
    val commutes: Map<String, CommuteReading> = emptyMap(),
    val news: Map<String, List<String>> = emptyMap(),
    val errors: Map<String, String> = emptyMap(),
)

fun commuteKey(c: Block.Content.Commute): String =
    "${c.from.trim().lowercase()}|${c.to.trim().lowercase()}|${c.mode.name}"

/** One drawn block. [headline] is the big figure, when there is one. */
data class Card(val kind: String, val title: String, val headline: String? = null, val lines: List<String> = emptyList())

data class BoardView(val scenes: List<String>, val cards: List<Card>, val errors: List<String> = emptyList())

private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
private val COMING_DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.US)
private val DAY_TIME = DateTimeFormatter.ofPattern("EEE h:mm a", Locale.US)

/**
 * A board's scripts only choose what is shown: they carry no actions, and are not the rule
 * script, which only RoutineRules may run.
 */
class BoardResolver(private val runtime: ScriptRuntime = JavaScriptRuntime()) {

    private class Run(val moment: Moment) {
        val errors = mutableListOf<String>()
        val scripts = mutableMapOf<String, Any?>()
    }

    /** The scenes showing now, and their blocks after each block's own condition. */
    suspend fun active(board: Board, moment: Moment): Pair<List<Scene>, List<Block>> = active(board, Run(moment))

    private suspend fun active(board: Board, run: Run): Pair<List<Scene>, List<Block>> {
        val scenes = mutableListOf<Scene>()
        for (scene in board.scenes) {
            if (!scene.enabled || !holds(scene.condition, run)) continue
            scenes += scene
            if (!board.stack) break
        }
        val blocks = scenes.flatMap { it.blocks }.filter { holds(it.showIf, run) }
        return scenes to blocks
    }

    /** The cards of one block, whatever its condition; no "Next" card. */
    suspend fun cards(block: Block, moment: Moment, fetched: Fetched = Fetched()): List<Card> =
        cards(block, Run(moment), fetched).map(::cut)

    private suspend fun cards(block: Block, run: Run, fetched: Fetched): List<Card> {
        val content = block.content
        return if (content is Block.Content.Pushed) {
            run.moment.pushed(content.key).map {
                Card("pushed", block.title.ifBlank { it.title }, it.headline, it.lines)
            }
        } else listOfNotNull(card(block, run, fetched))
    }

    suspend fun resolve(board: Board, moment: Moment, fetched: Fetched = Fetched()): BoardView {
        val run = Run(moment)
        val (scenes, blocks) = active(board, run)
        val cards = blocks.flatMap { cards(it, run, fetched) }
        return BoardView(
            scenes.map { it.name },
            withNext(cards, moment).take(MAX_CARDS).map(::cut),
            run.errors.distinct().take(MAX_ERRORS).map { it.take(MAX_TEXT) },
        )
    }

    /**
     * Every widget shows an upcoming event and an upcoming task. Whichever the first two cards do
     * not already cover goes in a "Next" card: after the card that covers the other, else first.
     */
    private fun withNext(cards: List<Card>, moment: Moment): List<Card> {
        val now = moment.now
        val top = cards.take(2).map { it.kind }
        val event = if ("calendar" in top) null else moment.events
            .filter { (it.end ?: it.start.plusHours(1)) > now }
            .minByOrNull { it.start }
            ?.let { "${whenLabel(it.start, now.toLocalDate())}  ${it.title}" }
        val task = if ("tasks" in top) null else moment.tasks
            .sortedWith(
                compareBy<BoardTask> { !(it.due != null && it.due < now) }
                    .thenByDescending { it.priority }
                    .thenBy { it.start ?: it.due ?: LocalDateTime.MAX },
            )
            .firstOrNull()
            ?.let { next ->
                val at = next.start ?: next.due
                if (at == null) next.title else "${whenLabel(at, now.toLocalDate())}  ${next.title}"
            }
        // An agenda card may already show either one.
        val shown = cards.take(2).flatMap { it.lines }
        val lines = listOfNotNull(event, task).filterNot { it in shown }
        if (lines.isEmpty()) return cards
        val after = if (cards.firstOrNull()?.kind.let { it == "calendar" || it == "tasks" || it == "agenda" }) 1 else 0
        return cards.take(after) + Card("next", "Next", lines = lines) + cards.drop(after)
    }

    // The widget goes to the launcher in one transaction with a size limit.
    private fun cut(card: Card) = card.copy(
        title = card.title.take(MAX_TEXT),
        headline = card.headline?.take(MAX_TEXT),
        lines = card.lines.take(MAX_LINES).map { it.take(MAX_TEXT) },
    )

    /** [day] is the day asked about: yesterday, in the small hours of a stretch that began then. */
    private suspend fun holds(
        condition: Condition?,
        run: Run,
        day: LocalDate = run.moment.now.toLocalDate(),
    ): Boolean {
        val moment = run.moment
        val now = moment.now
        return when (condition) {
            null -> true
            is Condition.Time -> inside(now.toLocalTime(), condition.from, condition.to)
            is Condition.Days -> day.dayOfWeek in condition.days
            is Condition.Dates -> day in condition.from..condition.to
            is Condition.Near -> {
                val place = moment.place(condition.place)
                if (place == null) run.errors += "No place called \"${condition.place}\""
                place != null && moment.location != null &&
                    place.point.metersTo(moment.location) <= place.radiusMeters
            }
            is Condition.Event -> moment.events.any {
                it.title.contains(condition.title, ignoreCase = true) &&
                    (it.end ?: it.start.plusHours(1)) > now &&
                    it.start <= now.plusMinutes(condition.withinMinutes.toLong())
            }
            is Condition.Tasks -> moment.tasks(condition.filter).size >= condition.atLeast
            is Condition.HabitsDue -> moment.habits.count { it.due && !it.doneToday } >= condition.atLeast
            is Condition.Habit -> moment.habits.any {
                it.title.equals(condition.title.trim(), ignoreCase = true) && it.doneToday == condition.done
            }
            is Condition.Weather -> moment.weather?.let { w ->
                (condition.contains.isBlank() || w.condition?.contains(condition.contains, ignoreCase = true) == true) &&
                    (condition.below == null || w.temperatureF < condition.below) &&
                    (condition.above == null || w.temperatureF > condition.above)
            } ?: false
            is Condition.Pushed -> moment.pushed(condition.key).isNotEmpty()
            is Condition.Script -> truthy(script(condition.code, run))
            // A loop, not all {}: each part may suspend.
            is Condition.All -> {
                var result = true
                // "fri 22-2" is Friday night: after midnight the days and dates are still Friday's.
                val began = if (condition.of.any { pastMidnight(it, now.toLocalTime()) }) {
                    now.toLocalDate().minusDays(1)
                } else day
                for (part in condition.of) if (!holds(part, run, began)) { result = false; break }
                result
            }
            is Condition.Any -> {
                var result = false
                for (part in condition.of) if (holds(part, run, day)) { result = true; break }
                result
            }
            is Condition.Not -> !holds(condition.of, run, day)
        }
    }

    private suspend fun card(block: Block, run: Run, fetched: Fetched): Card? {
        val moment = run.moment
        val now = moment.now
        fun card(kind: String, title: String, headline: String? = null, lines: List<String> = emptyList()) =
            Card(kind, block.title.ifBlank { title }, headline, lines)

        fun list(kind: String, title: String, lines: List<String>, empty: String) =
            card(kind, title, lines = lines.ifEmpty { listOf(empty) })

        return when (val c = block.content) {
            Block.Content.Weather -> moment.weather?.let { w ->
                val range = listOfNotNull(w.highF?.let { "High $it°" }, w.lowF?.let { "Low $it°" }).joinToString(" · ")
                card("weather", "Weather", "${w.temperatureF}°F", listOfNotNull(w.condition, range.ifEmpty { null }))
            } ?: card("weather", "Weather", lines = listOf("No weather yet: allow location in the app"))

            is Block.Content.Commute -> {
                val title = if (c.from == HERE) "To ${c.to}" else "${c.from} to ${c.to}"
                val key = commuteKey(c)
                val reading = fetched.commutes[key]
                val error = fetched.errors[key]
                if (reading == null) {
                    card("commute", title, lines = listOf(error ?: "Waiting for a travel time"))
                } else {
                    val delay = reading.delayMinutes?.takeIf { it > 0 }?.let { "$it min of traffic" }
                    val far = reading.meters?.let { "%.1f mi".format(Locale.US, it / 1609.344) }
                    card("commute", title, "${reading.minutes} min", listOfNotNull(
                        listOfNotNull(delay, far).joinToString(" · ").ifEmpty { null },
                        "Arrive about ${now.plusMinutes(reading.minutes.toLong()).format(TIME)}",
                        error,
                    ))
                }
            }

            is Block.Content.Calendar -> {
                val until = now.plusHours(c.hours.toLong())
                val lines = moment.events
                    .filter { (it.end ?: it.start.plusHours(1)) > now && it.start < until }
                    .sortedBy { it.start }.take(c.count)
                    .map { "${whenLabel(it.start, now.toLocalDate())}  ${it.title}" }
                list("calendar", "Coming up", lines, "Nothing on the calendar")
            }

            is Block.Content.Tasks -> {
                val lines = moment.tasks(c.filter)
                    .filter { it.title.contains(c.contains, ignoreCase = true) }
                    .sortedBy { it.start ?: it.due ?: LocalDateTime.MAX }.take(c.count)
                    .map { task ->
                        val at = task.start ?: task.due
                        if (at == null) task.title else "${whenLabel(at, now.toLocalDate())}  ${task.title}"
                    }
                val title = when (c.filter) {
                    TaskFilter.OVERDUE -> "Overdue"
                    TaskFilter.TODAY -> "Today's tasks"
                    TaskFilter.OPEN -> "Tasks"
                }
                list("tasks", title, lines, "Nothing here")
            }

            is Block.Content.Habits -> {
                val lines = moment.habits
                    .filter { !c.dueOnly || (it.due && !it.doneToday) }
                    .filter { it.title.contains(c.contains, ignoreCase = true) }
                    .take(c.count)
                    .map { h -> (if (h.doneToday) "✓ " else "○ ") + h.title + h.note.let { if (it.isBlank()) "" else " · $it" } }
                list("habits", "Habits", lines, "All caught up")
            }

            is Block.Content.News -> {
                val lines = c.feeds.flatMap { fetched.news[it].orEmpty() }.take(c.count)
                list("news", "News", lines, c.feeds.firstNotNullOfOrNull { fetched.errors[it] }
                    ?: if (c.feeds.isEmpty()) "Add a feed address" else "Waiting for headlines")
            }

            is Block.Content.Text -> {
                val values = mapOf(
                    "time" to now.format(TIME),
                    "date" to now.format(DateTimeFormatter.ofPattern("MMM d", Locale.US)),
                    "day" to now.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)),
                    "temp" to (moment.weather?.temperatureF?.let { "$it°" } ?: ""),
                    "condition" to (moment.weather?.condition ?: ""),
                )
                var text = c.text
                values.forEach { (k, v) -> text = text.replace("{$k}", v) }
                card("text", "", lines = text.lines())
            }

            is Block.Content.Agenda -> {
                val today = now.toLocalDate()
                val events = moment.events
                    .filter { (it.end ?: it.start.plusHours(1)) > now && it.start.toLocalDate() <= today }
                    .map { it.start as LocalDateTime? to it.title }
                val tasks = moment.tasks(TaskFilter.TODAY).map { (it.start ?: it.due) to it.title }
                val lines = (events + tasks).sortedBy { it.first ?: LocalDateTime.MAX }.take(c.count)
                    .map { (at, title) -> if (at == null) title else "${whenLabel(at, today)}  $title" }
                list("agenda", "Today", lines, "All caught up")
            }

            // Nothing to say is no card, not an empty one.
            Block.Content.Money -> moment.money?.let { card("money", "Left to spend", formatMoney(it)) }

            Block.Content.Gym -> {
                val done = moment.gymDone
                val target = moment.gymTarget
                if (done == null || target == null) null else {
                    val segments = gymSegments(done, target)?.joinToString("") { if (it) "■" else "□" }
                    card("gym", "Gym", "$done/$target", listOfNotNull(segments))
                }
            }

            is Block.Content.ComingUp -> moment.notable.take(c.count)
                .map { "${it.start.format(COMING_DAY)}  ${it.title}" }
                .takeIf { it.isNotEmpty() }?.let { card("comingUp", "Coming up", lines = it) }

            // Several cards at once, so resolve draws it.
            is Block.Content.Pushed -> null

            is Block.Content.Script -> when (val value = script(c.code, run)) {
                null, JSONObject.NULL, false -> null
                is JSONObject -> Card(
                    "script",
                    block.title.ifBlank { if (value.isNull("title")) "" else value.optString("title") },
                    if (value.isNull("headline")) null else value.optString("headline").ifBlank { null },
                    value.optJSONArray("lines")?.let(::said).orEmpty(),
                )
                is JSONArray -> card("script", "", lines = said(value))
                else -> card("script", "", lines = value.toString().lines())
            }
        }
    }

    private suspend fun script(code: String, run: Run): Any? {
        if (code in run.scripts) return run.scripts[code]
        val value = try {
            val wrapped = "$code\n;function rules(input) { const r = show(input); return { v: r === undefined ? null : r }; }"
            JSONObject(runtime.run(wrapped, input(run.moment))).opt("v")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            run.errors += "Script: ${e.message?.lineSequence()?.firstOrNull() ?: "failed"}"
            null
        }
        run.scripts[code] = value
        return value
    }

    /** What a script sees as `input`; also fits the rule helpers such as `eventsOn(day)`. */
    private fun input(moment: Moment): String {
        val events = JSONArray(moment.events.map {
            JSONObject().put("title", it.title).put("date", it.start.toLocalDate().toString())
                .put("start", it.start.toString()).put("end", it.end?.toString())
        })
        val tasks = JSONArray(moment.tasks.map {
            JSONObject().put("title", it.title).put("due", it.due?.toString()).put("start", it.start?.toString())
        })
        val habits = JSONArray(moment.habits.map {
            JSONObject().put("title", it.title).put("due", it.due).put("done", it.doneToday).put("note", it.note)
        })
        val weather = moment.weather?.let {
            JSONObject().put("temp", it.temperatureF).put("high", it.highF).put("low", it.lowF).put("condition", it.condition)
        }
        return JSONObject()
            .put("now", moment.now.toString())
            .put("today", moment.now.toLocalDate().toString())
            .put("weekday", moment.now.dayOfWeek.short())
            .put("hour", moment.now.hour)
            .put("events", events).put("tasks", tasks).put("habits", habits)
            .put("weather", weather ?: JSONObject.NULL)
            .put("near", JSONArray(moment.places.filter { p ->
                moment.location != null && p.point.metersTo(moment.location) <= p.radiusMeters
            }.map { it.name }))
            .put("pushed", JSONObject().apply {
                moment.pushed.forEach { (key, card) ->
                    put(key, JSONObject().put("title", card.title).put("headline", card.headline)
                        .put("lines", JSONArray(card.lines)))
                }
            })
            .put("history", JSONArray())
            .put("facts", JSONObject().put("events", events))
            .toString()
    }

    private fun said(values: JSONArray): List<String> = (0 until values.length())
        .mapNotNull { values.opt(it)?.takeIf { value -> value != JSONObject.NULL }?.toString() }

    private fun truthy(value: Any?): Boolean = when (value) {
        null, JSONObject.NULL, false, "" -> false
        is Number -> value.toDouble() != 0.0
        else -> true
    }
}

private const val MAX_CARDS = 20
private const val MAX_LINES = 20
private const val MAX_ERRORS = 5
private const val MAX_TEXT = 500

/** Whether [now] is in the part of a stretch of hours that falls after its midnight. */
private fun pastMidnight(condition: Condition, now: LocalTime): Boolean = when (condition) {
    is Condition.Time -> condition.from > condition.to && now < condition.to
    is Condition.Any -> condition.of.any { pastMidnight(it, now) }
    else -> false
}

private fun inside(now: LocalTime, from: LocalTime, to: LocalTime): Boolean = when {
    from == to -> true
    from < to -> now >= from && now < to
    else -> now >= from || now < to
}

private fun whenLabel(at: LocalDateTime, today: LocalDate): String =
    at.format(if (at.toLocalDate() == today) TIME else DAY_TIME)
