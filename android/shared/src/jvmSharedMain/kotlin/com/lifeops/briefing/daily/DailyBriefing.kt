package com.lifeops.briefing.daily

import com.lifeops.briefing.ai.AiProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

private const val MAX_HISTORY = 2000

data class DailyBriefing(
    /** The local date it was made for. */
    val date: String,
    val agenda: Agenda,
    val news: NewsDigest,
    /** Only on the weekly day. */
    val weekly: NewsDigest? = null,
    val failed: List<String> = emptyList(),
    val aiProblem: String? = null,
) {
    fun toJson(): String = JSONObject()
        .put("date", date)
        .put("today", JSONArray(agenda.today)).put("week", JSONArray(agenda.week)).put("habits", JSONArray(agenda.habits))
        .put("news", news.json())
        .put("weekly", weekly?.json())
        .put("failed", JSONArray(failed))
        .put("aiProblem", aiProblem)
        .toString()

    companion object {
        fun fromJson(json: String?): DailyBriefing? = runCatching {
            val o = JSONObject(json!!)
            DailyBriefing(
                o.getString("date"),
                Agenda(o.strings("today"), o.strings("week"), o.strings("habits")),
                digestOf(o.getJSONObject("news")),
                o.optJSONObject("weekly")?.let(::digestOf),
                o.strings("failed"),
                o.optString("aiProblem").takeIf { o.has("aiProblem") },
            )
        }.getOrNull()
    }
}

private fun JSONObject.strings(name: String) = getJSONArray(name).let { list -> (0 until list.length()).map(list::getString) }

private fun <T> JSONArray.map(read: (JSONObject) -> T) = (0 until length()).map { read(getJSONObject(it)) }

private fun Link.json() = JSONObject().put("title", title).put("url", url).put("outlet", outlet)

private fun linkOf(o: JSONObject) = Link(o.getString("title"), o.getString("url"), o.getString("outlet"))

private fun NewsDigest.json() = JSONObject()
    .put(
        "stories",
        JSONArray(stories.map { story ->
            JSONObject().put("title", story.title).put("synthesis", story.synthesis)
                .put("links", JSONArray(story.links.map { it.json() }))
        }),
    )
    .put("notable", JSONArray(notable.map { it.link.json().put("kind", it.kind) }))

private fun digestOf(o: JSONObject) = NewsDigest(
    o.getJSONArray("stories").map { story ->
        Story(
            story.getString("title"),
            story.optString("synthesis").takeIf { story.has("synthesis") },
            story.getJSONArray("links").map(::linkOf),
        )
    },
    o.getJSONArray("notable").map { Notable(it.getString("kind"), linkOf(it)) },
)

/** The week's articles kept on the device, since most feeds only give the last day or so. */
fun historyToJson(items: List<NewsItem>): String = JSONArray(items.map {
    JSONObject().put("source", it.sourceId).put("outlet", it.outlet).put("title", it.title).put("url", it.url)
        .put("at", it.publishedAt?.toEpochMilli()).put("summary", it.summary).put("added", it.added)
}).toString()

fun historyFromJson(json: String?): List<NewsItem> = runCatching {
    JSONArray(json!!).map {
        NewsItem(
            it.getString("source"), it.getString("outlet"), it.getString("title"), it.getString("url"),
            if (it.has("at")) Instant.ofEpochMilli(it.getLong("at")) else null,
            it.getString("summary"), it.getBoolean("added"),
        )
    }
}.getOrDefault(emptyList())

data class Made(
    val briefing: DailyBriefing,
    /** To keep for the next one. */
    val history: List<NewsItem>,
    /** Sources are on and none answered, as when offline: worth trying again. */
    val nothingLoaded: Boolean,
)

/** Reads the switched-on sources and puts the day together. Blocks. */
fun makeBriefing(
    settings: NewsSettings, agenda: Agenda, reader: NewsReader, history: List<NewsItem>, ai: AiProvider?,
    now: Instant, zone: ZoneId,
): Made {
    val on = settings.sources().filter { it.on }
    val fetched = fetchNews(on, reader = reader)
    val ids = on.map { it.id }.toSet()
    val week = freshItems(fetched.items + history.filter { it.sourceId in ids }, now, WEEKLY_AGE).take(MAX_HISTORY)
    val today = now.atZone(zone).toLocalDate()
    val nothingLoaded = on.isNotEmpty() && fetched.failed.size == on.size
    // While offline this is retried often, so the model waits for fresh news.
    val model = ai.takeUnless { nothingLoaded }
    val daily = digest(unmuted(fetched.items, settings.muted), now, DAILY_AGE, model)
    val weekly = if (today.dayOfWeek == settings.weeklyDay) digest(unmuted(week, settings.muted), now, WEEKLY_AGE, model) else null
    return Made(
        DailyBriefing(
            today.toString(), agenda, daily.digest,
            weekly?.digest?.takeIf { it.stories.isNotEmpty() || it.notable.isNotEmpty() },
            fetched.failed, daily.aiProblem ?: weekly?.aiProblem,
        ),
        week,
        nothingLoaded = nothingLoaded,
    )
}

/** Says why a refresh threw. Never the message: it could quote a feed address with a key in it. */
fun refreshProblem(failure: Exception): String = "Couldn't refresh: " + when (failure) {
    is IOException -> "a file or the network could not be read"
    is SecurityException -> "permission was refused"
    else -> "unexpected error (${failure.javaClass.simpleName})"
}

/** The TODAY lines, for the notification. */
fun notificationText(briefing: DailyBriefing): String =
    briefing.agenda.today.joinToString("\n").ifEmpty { "Nothing due today" }

/** From the set time on, once a day, so a missed time is made up the same day. */
fun isDailyDue(now: LocalDateTime, minuteOfDay: Int, lastDate: String?): Boolean =
    now.hour * 60 + now.minute >= minuteOfDay && lastDate != now.toLocalDate().toString()
